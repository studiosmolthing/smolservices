package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import com.tinyceo.telemetry.Metrics;
import io.grpc.Status;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Pattern;

import static com.tinyceo.platform.Database.*;
import static com.tinyceo.platform.Access.*;
import static com.tinyceo.platform.Domain.*;

final class TicketStore {
    private final Database db;
    // Private preview sends one bounded snapshot. A future cursor-based inbox will page history.
    static final long MAX_WORKSPACE_MESSAGE_BYTES = 750_000;
    static final int MAX_WORKSPACE_MESSAGES = 4_000;
    private static final Pattern DEMO_EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.test$", Pattern.CASE_INSENSITIVE);
    private static final String TICKETS = """
        SELECT t.ticket_id,t.channel,t.status,t.routing_phase,t.subject,t.birb_id,t.active_offer_id,t.version,t.chat_active,
               CASE WHEN t.routing_phase='OFFERED' THEN o.birb_id ELSE NULL END AS offered_birb_id,
               COALESCE(assignee.name,'') AS assignee_name,
               (t.routing_phase='QUEUED' AND t.offer_attempts>=%d
                 AND t.offer_eligibility_version=rc.eligibility_version) AS retry_paused
        FROM tickets t LEFT JOIN offers o ON o.workspace_id=t.workspace_id AND o.offer_id=t.active_offer_id
        LEFT JOIN birbs assignee ON assignee.workspace_id=t.workspace_id AND assignee.birb_id=t.birb_id
        JOIN routing_cursor rc ON rc.workspace_id=t.workspace_id AND rc.channel=t.channel
        WHERE t.workspace_id=?
        """.formatted(OfferRetry.MAX_ATTEMPTS);
    private static final String MESSAGES = """
        SELECT m.message_id,m.ticket_id,m.sender_type,m.body,m.created_at,
               COALESCE(sender.name,t.customer_name,'') AS sender_name
        FROM messages m JOIN tickets t ON t.workspace_id=m.workspace_id AND t.ticket_id=m.ticket_id
        LEFT JOIN birbs sender ON sender.workspace_id=m.workspace_id AND sender.birb_id=m.sender_birb_id
        WHERE m.workspace_id=?
        """;

    TicketStore(Database db) { this.db = db; }

    private record CreatedTicket(Ticket ticket,boolean created) {}

    Ticket create(String session, TicketRequest r) {
        UUID ticket = parseId(r.getTicketId()), messageId = parseId(r.getFirstMessageId());
        String channel = choice(r.getChannel(),Set.of("CHAT","EMAIL"),"channel");
        String name = text(r.getCustomerName(),"Customer name",80);
        String email = text(r.getCustomerEmail(),"Customer email",255).toLowerCase(Locale.ROOT);
        if (!DEMO_EMAIL.matcher(email).matches())
            throw Status.INVALID_ARGUMENT.withDescription("Use a fictional .test email address").asRuntimeException();
        String subject = text(r.getSubject(),"Subject",255);
        String message = text(r.getMessage(),"Message",2000);
        CreatedTicket result=db.tx(c -> {
            Actor actor = require(c,session,CUSTOMER);
            UUID workspace = actor.workspace();
            lockWorkspace(c,workspace);
            byte[] previous = one(c,"SELECT create_hash FROM tickets WHERE workspace_id=? AND ticket_id=?",
                row->row.getBytes(1),workspace,ticket);
            String[] fields = {channel,name,email,subject,message,messageId.toString()};
            if (previous != null) {
                requireCustomer(c,actor,ticket);
                requireHash(previous,fields);
                return new CreatedTicket(ticket(c,workspace,ticket),false);
            }
            Integer existingMessage = one(c,"SELECT 1 FROM messages WHERE workspace_id=? AND message_id=?",
                row->row.getInt(1),workspace,messageId);
            if (existingMessage != null)
                throw Status.ALREADY_EXISTS.withDescription("Message ID already used").asRuntimeException();
            requireMessageBudget(c,workspace,message);
            int count = one(c,"SELECT COUNT(*) FROM tickets WHERE workspace_id=?",row->row.getInt(1),workspace);
            if (count >= 200) throw Status.RESOURCE_EXHAUSTED.withDescription("Demo ticket limit reached").asRuntimeException();
            int inactiveSeconds=one(c,"SELECT COALESCE(chat_inactive_seconds,3600) FROM policies WHERE workspace_id=?",
                row->row.getInt(1),workspace);
            execute(c,"""
                INSERT INTO tickets(workspace_id,ticket_id,customer_account_id,customer_name,customer_email,channel,status,
                    routing_phase,subject,chat_active,chat_inactive_at,create_hash)
                VALUES (?,?,?,?,?,?,'NEW','QUEUED',?,?,IF(?='CHAT',TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(3)),NULL),?)
                """,workspace,ticket,actor.account(),name,email,channel,subject,channel.equals("CHAT"),channel,inactiveSeconds,digest(fields));
            execute(c,"""
                INSERT INTO messages(workspace_id,message_id,ticket_id,sender_type,sender_account_id,body)
                VALUES (?,?,?,'CUSTOMER',?,?)
                """,workspace,messageId,ticket,actor.account(),message);
            wakeRouting(c,workspace,channel);
            event(c,workspace,ticket,"ticket",1,"TICKET_CREATED");
            return new CreatedTicket(ticket(c,workspace,ticket),true);
        });
        if(result.created())Metrics.INSTANCE.increment(Metrics.Counter.TICKETS_CREATED);
        return result.ticket();
    }

    Ticket accept(String session, OfferRequest r) {
        UUID ticketId = parseId(r.getTicketId()), offerId = parseId(r.getOfferId());
        return db.tx(c -> {
            UUID workspace = require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Ticket t = ticket(c,workspace,ticketId);
            if (t.getRoutingPhase().equals("ASSIGNED") && t.getOfferId().equals(offerId.toString())) return t;
            version(r.getExpectedVersion(),t.getVersion());
            require(t.getRoutingPhase().equals("OFFERED") && t.getOfferId().equals(offerId.toString()),"Offer is no longer active");
            Offer offer = exists(offer(c,workspace,offerId),"Offer not found");
            require(offer.status().equals("OFFERED") && !offer.expired(),"Offer expired");
            if(t.getChannel().equals("CHAT"))
                require(Boolean.TRUE.equals(one(c,"""
                    SELECT chat_active AND chat_inactive_at>UTC_TIMESTAMP(3)
                    FROM tickets WHERE workspace_id=? AND ticket_id=?
                    """,row->row.getBoolean(1),workspace,ticketId)),"Chat is inactive");
            require(eligible(c,workspace,offer.birb(),t.getChannel()),"Birb is no longer eligible");
            execute(c,"UPDATE offers SET status='ACCEPTED',version=version+1 WHERE workspace_id=? AND offer_id=?",workspace,offerId);
            execute(c,"""
                UPDATE tickets SET birb_id=?,status='OPEN',routing_phase='ASSIGNED',version=version+1
                WHERE workspace_id=? AND ticket_id=?
                """,offer.birb(),workspace,ticketId);
            event(c,workspace,ticketId,"ticket",t.getVersion()+1,"TICKET_ACCEPTED");
            return ticket(c,workspace,ticketId);
        });
    }

    Ticket reply(String session, ReplyRequest r) {
        UUID ticketId=parseId(r.getTicketId()),messageId=parseId(r.getMessageId()),birb=parseId(r.getBirbId());
        String body=text(r.getBody(),"Message",2000);
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            return appendMessage(c,workspace,ticketId,messageId,null,birb,body);
        });
    }

    Ticket customerReply(String session,CustomerReplyRequest r) {
        UUID ticketId=parseId(r.getTicketId()),messageId=parseId(r.getMessageId());
        String body=text(r.getBody(),"Message",2000);
        return db.tx(c->{
            Actor actor=require(c,session,CUSTOMER);
            lockWorkspace(c,actor.workspace());
            requireCustomer(c,actor,ticketId);
            return appendMessage(c,actor.workspace(),ticketId,messageId,actor.account(),null,body);
        });
    }

    /** Both senders share stable message identity, limits and the activity transaction. */
    private Ticket appendMessage(Connection c,UUID workspace,UUID ticketId,UUID messageId,UUID customer,UUID birb,String body) throws SQLException {
        Ticket t=ticket(c,workspace,ticketId);
        String sender=customer==null?"BIRB":"CUSTOMER";
        MessageIdentity previous=one(c,"""
            SELECT ticket_id,sender_account_id,sender_birb_id,body,sender_type FROM messages WHERE workspace_id=? AND message_id=?
            """,row->new MessageIdentity(uuid(row,"ticket_id"),uuid(row,"sender_account_id"),uuid(row,"sender_birb_id"),
                row.getString("body"),row.getString("sender_type")),workspace,messageId);
        if(previous!=null) {
            if(!previous.equals(new MessageIdentity(ticketId,customer,birb,body,sender)))
                throw Status.ALREADY_EXISTS.withDescription("Message ID already has different content").asRuntimeException();
            return t;
        }
        require(!t.getStatus().equals("CLOSED"),"Closed tickets cannot receive new messages");
        if(birb!=null)require(t.getRoutingPhase().equals("ASSIGNED")&&t.getBirbId().equals(birb.toString()),
            "Ticket is not assigned to this birb");
        requireMessageBudget(c,workspace,body);
        int count=one(c,"SELECT COUNT(*) FROM messages WHERE workspace_id=? AND ticket_id=?",row->row.getInt(1),workspace,ticketId);
        if(count>=100)throw Status.RESOURCE_EXHAUSTED.withDescription("Demo message limit reached").asRuntimeException();

        boolean chat=t.getChannel().equals("CHAT");
        boolean reactivate=chat&&!chatIsLive(c,workspace,ticketId);
        boolean reopen=customer!=null&&t.getStatus().equals("PENDING");
        boolean requeue=customer!=null&&t.getBirbId().isEmpty()&&t.getOfferId().isEmpty()&&
            (reactivate||reopen||t.getRoutingPhase().equals("NONE"));
        execute(c,"""
            INSERT INTO messages(workspace_id,message_id,ticket_id,sender_type,sender_account_id,sender_birb_id,body)
            VALUES (?,?,?,?,?,?,?)
            """,workspace,messageId,ticketId,sender,customer,birb,body);
        execute(c,"""
            UPDATE tickets t JOIN policies p ON p.workspace_id=t.workspace_id
            SET t.version=t.version+1,t.last_activity_at=UTC_TIMESTAMP(3),t.chat_active=(t.channel='CHAT'),
                t.chat_inactive_at=IF(t.channel='CHAT',TIMESTAMPADD(SECOND,COALESCE(p.chat_inactive_seconds,3600),UTC_TIMESTAMP(3)),NULL),
                t.status=IF(?,'OPEN',t.status),t.routing_phase=IF(?,'QUEUED',t.routing_phase),
                t.offer_attempts=IF(?,0,t.offer_attempts),t.offer_retry_at=IF(?,NULL,t.offer_retry_at)
            WHERE t.workspace_id=? AND t.ticket_id=?
            """,reopen,requeue,requeue,requeue,workspace,ticketId);
        if(requeue)wakeRouting(c,workspace,t.getChannel());
        event(c,workspace,ticketId,"ticket",t.getVersion()+1,"MESSAGE_CREATED");
        return ticket(c,workspace,ticketId);
    }

    Ticket changeStatus(String session,TicketStatusRequest r) {
        UUID ticketId=parseId(r.getTicketId());
        String desired=choice(r.getStatus(),Set.of("OPEN","PENDING"),"ticket status");
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Ticket t=ticket(c,workspace,ticketId);
            require(t.getRoutingPhase().equals("ASSIGNED")&&Set.of("OPEN","PENDING").contains(t.getStatus()),
                "Only assigned tickets can change between Open and Pending");
            if(t.getStatus().equals(desired)&&r.getExpectedVersion()>=1&&
                (r.getExpectedVersion()==t.getVersion()||r.getExpectedVersion()==t.getVersion()-1))return t;
            version(r.getExpectedVersion(),t.getVersion());
            execute(c,"UPDATE tickets SET status=?,version=version+1 WHERE workspace_id=? AND ticket_id=?",desired,workspace,ticketId);
            event(c,workspace,ticketId,"ticket",t.getVersion()+1,"TICKET_STATUS_CHANGED");
            return ticket(c,workspace,ticketId);
        });
    }

    Ticket close(String session, CloseRequest r) {
        UUID ticketId=parseId(r.getTicketId());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            return closeLocked(c,workspace,ticket(c,workspace,ticketId),r.getExpectedVersion());
        });
    }

    Ticket endChat(String session,EndChatRequest r) {
        UUID ticketId=parseId(r.getTicketId());
        return db.tx(c->{
            Actor actor=require(c,session,CUSTOMER);
            UUID workspace=actor.workspace();
            lockWorkspace(c,workspace);
            requireCustomer(c,actor,ticketId);
            Ticket t=ticket(c,workspace,ticketId);
            if(t.getChannel().equals("EMAIL")&&wasConverted(c,workspace,ticketId))return t;
            require(t.getChannel().equals("CHAT"),"Only Chat tickets can end a chat");
            if(t.getStatus().equals("CLOSED"))return t;
            ConversionPolicy policy=conversionPolicy(c,workspace);
            // The customer confirmed a particular end-chat policy. A settings edit must never
            // silently turn a confirmed conversion into a destructive close.
            version(r.getExpectedPolicyVersion(),policy.version());
            return policy.enabled()&&policy.endMode().equals("CONVERT")
                ?convertLocked(c,workspace,t,r.getExpectedVersion(),policy)
                :closeLocked(c,workspace,t,r.getExpectedVersion());
        });
    }

    Ticket convert(String session,CloseRequest r) {
        UUID ticketId=parseId(r.getTicketId());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            return convertLocked(c,workspace,ticket(c,workspace,ticketId),r.getExpectedVersion(),conversionPolicy(c,workspace));
        });
    }

    private Ticket closeLocked(Connection c,UUID workspace,Ticket t,long expectedVersion) throws SQLException {
        if(t.getStatus().equals("CLOSED"))return t;
        version(expectedVersion,t.getVersion());
        UUID ticketId=parseId(t.getId());
        releaseAllocation(c,workspace,t,true);
        execute(c,"""
            UPDATE tickets SET status='CLOSED',routing_phase='NONE',active_offer_id=NULL,
                chat_active=FALSE,chat_inactive_at=NULL,offer_retry_at=NULL,version=version+1
            WHERE workspace_id=? AND ticket_id=?
            """,workspace,ticketId);
        event(c,workspace,ticketId,"ticket",t.getVersion()+1,"TICKET_CLOSED");
        return ticket(c,workspace,ticketId);
    }

    private Ticket convertLocked(Connection c,UUID workspace,Ticket t,long expectedVersion,ConversionPolicy policy) throws SQLException {
        UUID ticketId=parseId(t.getId());
        if(t.getChannel().equals("EMAIL")&&wasConverted(c,workspace,ticketId))return t;
        require(t.getChannel().equals("CHAT"),"Only Chat tickets can convert to Email");
        require(!t.getStatus().equals("CLOSED"),"Closed tickets cannot be converted");
        require(policy.enabled(),"Chat-to-email conversion is disabled");
        version(expectedVersion,t.getVersion());
        releaseAllocation(c,workspace,t,true);
        execute(c,"""
            UPDATE tickets SET channel='EMAIL',converted_at=UTC_TIMESTAMP(3),status=IF(status='NEW','NEW','OPEN'),
                birb_id=NULL,active_offer_id=NULL,routing_phase='QUEUED',chat_active=FALSE,chat_inactive_at=NULL,
                offer_attempts=0,offer_retry_at=NULL,version=version+1
            WHERE workspace_id=? AND ticket_id=?
            """,workspace,ticketId);
        wakeRouting(c,workspace,"EMAIL");
        event(c,workspace,ticketId,"ticket",t.getVersion()+1,"TICKET_CHANNEL_CHANGED");
        return ticket(c,workspace,ticketId);
    }

    /** Removing a birb releases its reservations once; the same tickets can be picked up by others. */
    void removeBirbAllocations(Connection c,UUID workspace,UUID birb) throws SQLException {
        List<UUID> allocated=list(c,"""
            SELECT t.ticket_id FROM tickets t LEFT JOIN offers o ON o.workspace_id=t.workspace_id AND o.offer_id=t.active_offer_id
            WHERE t.workspace_id=? AND t.status<>'CLOSED' AND (t.birb_id=? OR (o.birb_id=? AND o.released_at IS NULL))
            ORDER BY t.ticket_id
            """,r->uuid(r,"ticket_id"),workspace,birb,birb);
        for(UUID ticketId:allocated) {
            Ticket t=ticket(c,workspace,ticketId);
            require((t.getRoutingPhase().equals("ASSIGNED")&&t.getBirbId().equals(birb.toString()))
                ||(t.getRoutingPhase().equals("OFFERED")&&t.getOfferedBirbId().equals(birb.toString())),"Capacity invariant violated");
            boolean chat=t.getChannel().equals("CHAT"),active=chat&&chatIsLive(c,workspace,ticketId);
            boolean requeue=!chat||active;
            releaseAllocation(c,workspace,t,false); // deleted capacity cannot reset other exhausted tickets
            execute(c,"""
                UPDATE tickets SET birb_id=NULL,active_offer_id=NULL,status=IF(status='NEW','NEW','OPEN'),
                    routing_phase=IF(?,'QUEUED','NONE'),chat_active=?,chat_inactive_at=IF(?,chat_inactive_at,NULL),
                    offer_attempts=0,offer_retry_at=NULL,version=version+1
                WHERE workspace_id=? AND ticket_id=?
                """,requeue,active,active,workspace,ticketId);
            event(c,workspace,ticketId,"ticket",t.getVersion()+1,"TICKET_BIRB_REMOVED");
        }
    }

    /** Read only a customer-owned ticket in the currently authenticated office. */
    CustomerTicketResult getCustomerTicket(String session,String officeSession,CustomerTicketRequest request) {
        UUID id=parseId(request.getTicketId());
        return db.tx(c->{
            Actor customer=require(c,session,CUSTOMER),office=require(c,officeSession,OFFICE);
            if(!customer.equals(office))throw Status.PERMISSION_DENIED.withDescription("Session mismatch").asRuntimeException();
            lockWorkspace(c,customer.workspace());
            // A session may expire or be revoked while waiting for the workspace lock.
            if(!customer.equals(lookup(c,session,CUSTOMER))||!office.equals(lookup(c,officeSession,OFFICE)))
                throw Status.UNAUTHENTICATED.asRuntimeException();
            // Missing and other customers' IDs are intentionally indistinguishable.
            if(!customerOwns(c,customer,id))return CustomerTicketResult.getDefaultInstance();
            return CustomerTicketResult.newBuilder().setTicket(ticket(c,customer.workspace(),id)).build();
        });
    }

    private static void requireCustomer(Connection c,Actor actor,UUID ticketId) throws SQLException {
        if(!customerOwns(c,actor,ticketId))throw Status.NOT_FOUND.withDescription("Ticket not found").asRuntimeException();
    }

    private static boolean customerOwns(Connection c,Actor actor,UUID ticketId) throws SQLException {
        Integer owned=one(c,"SELECT 1 FROM tickets WHERE workspace_id=? AND ticket_id=? AND customer_account_id=?",
            row->row.getInt(1),actor.workspace(),ticketId,actor.account());
        return owned!=null;
    }

    private static boolean chatIsLive(Connection c,UUID workspace,UUID id) throws SQLException {
        return Boolean.TRUE.equals(one(c,"SELECT chat_active AND chat_inactive_at>UTC_TIMESTAMP(3) FROM tickets WHERE workspace_id=? AND ticket_id=?",
            row->row.getBoolean(1),workspace,id));
    }

    private static boolean wasConverted(Connection c,UUID workspace,UUID id) throws SQLException {
        return Boolean.TRUE.equals(one(c,"SELECT converted_at IS NOT NULL FROM tickets WHERE workspace_id=? AND ticket_id=?",
            row->row.getBoolean(1),workspace,id));
    }

    private static ConversionPolicy conversionPolicy(Connection c,UUID workspace) throws SQLException {
        return exists(one(c,"SELECT convert_enabled,end_chat_mode,version FROM policies WHERE workspace_id=?",
            row->new ConversionPolicy(row.getBoolean(1),row.getString(2),row.getLong(3)),workspace),"Settings unavailable");
    }

    private static void releaseAllocation(Connection c,UUID workspace,Ticket t,boolean explicit) throws SQLException {
        boolean assigned=t.getRoutingPhase().equals("ASSIGNED"),offered=t.getRoutingPhase().equals("OFFERED");
        require((assigned||offered)==!t.getOfferId().isEmpty(),"Capacity invariant violated");
        if(assigned||offered) {
            Offer offer=exists(offer(c,workspace,parseId(t.getOfferId())),"Offer not found");
            require(!offer.released()&&offer.ticket().toString().equals(t.getId())&&offer.channel().equals(t.getChannel())
                &&offer.status().equals(assigned?"ACCEPTED":"OFFERED")
                &&offer.birb().toString().equals(assigned?t.getBirbId():t.getOfferedBirbId()),"Capacity invariant violated");
            releaseCapacity(c,workspace,offer,"RELEASED",explicit);
        }
    }

    private record ConversionPolicy(boolean enabled,String endMode,long version) {}

    private static void requireMessageBudget(Connection c, UUID workspace, String text) throws SQLException {
        MessageUsage used=one(c,"SELECT COALESCE(SUM(OCTET_LENGTH(body)),0) AS bytes,COUNT(*) AS items FROM messages WHERE workspace_id=?",
            row->new MessageUsage(row.getLong("bytes"),row.getInt("items")),workspace);
        validateMessageBudget(used.bytes(),used.items(),text);
    }

    private record MessageUsage(long bytes,int items) {}

    static void validateMessageBudget(long used,int items,String text) {
        // Sender names are carried in the snapshot, so also cap metadata cardinality.
        if(items>=MAX_WORKSPACE_MESSAGES)
            throw Status.RESOURCE_EXHAUSTED.withDescription("Demo workspace message limit reached").asRuntimeException();
        validateMessageBudget(used,text);
    }

    static void validateMessageBudget(long used,String text) {
        if (used+text.getBytes(StandardCharsets.UTF_8).length>MAX_WORKSPACE_MESSAGE_BYTES)
            throw Status.RESOURCE_EXHAUSTED.withDescription("Demo workspace message limit reached").asRuntimeException();
    }

    List<Ticket> all(Connection c, UUID workspace) throws SQLException {
        List<Ticket.Builder> tickets = list(c,TICKETS+" ORDER BY t.created_at,t.ticket_id",TicketStore::map,workspace);
        Map<String,Ticket.Builder> byId = new HashMap<>();
        tickets.forEach(t->byId.put(t.getId(),t));
        list(c,MESSAGES+" ORDER BY m.created_at,m.message_id", row -> {
            Ticket.Builder t = byId.get(id(row,"ticket_id"));
            if (t != null) t.addMessages(message(row));
            return 1;
        },workspace);
        return tickets.stream().map(Ticket.Builder::build).toList();
    }

    Ticket ticket(Connection c, UUID workspace, UUID ticket) throws SQLException {
        Ticket.Builder builder = exists(one(c,TICKETS+" AND t.ticket_id=?",TicketStore::map,workspace,ticket),"Ticket not found");
        return builder.addAllMessages(list(c,MESSAGES+" AND m.ticket_id=? ORDER BY m.created_at,m.message_id",
            TicketStore::message,workspace,ticket)).build();
    }

    /** Only virtual laptop presence limits live chat; away may still receive asynchronous email. */
    static boolean eligible(Connection c, UUID workspace, UUID birb, String channel) throws SQLException {
        Integer found = one(c,"""
            SELECT 1 FROM birbs b JOIN states s ON s.workspace_id=b.workspace_id AND s.state_id=b.state_id
            JOIN birb_sessions bs ON bs.workspace_id=b.workspace_id AND bs.birb_id=b.birb_id
            WHERE b.workspace_id=? AND b.birb_id=? AND b.deleted_at IS NULL AND s.deleted_at IS NULL
            AND ((?='CHAT' AND s.chat_eligible AND bs.connected) OR (?='EMAIL' AND s.email_eligible))
            """,row->row.getInt(1),workspace,birb,channel,channel);
        return found != null;
    }

    void releaseIneligibleOffers(Connection c, UUID workspace, UUID birb) throws SQLException {
        List<Offer> offers = list(c,OFFERS+" AND birb_id=? AND status='OFFERED'",TicketStore::offer,workspace,birb);
        for (Offer offer : offers) {
            if (!eligible(c,workspace,birb,offer.channel())) requeue(c,workspace,offer,"DECLINED");
        }
    }

    /** Inactivity stops new chat offers; assigned work keeps its reservation until close. */
    void expireInactiveChats(Connection c,UUID workspace) throws SQLException {
        List<Inactive> due=list(c,"""
            SELECT ticket_id,version,routing_phase,active_offer_id FROM tickets
            WHERE workspace_id=? AND channel='CHAT' AND chat_active AND status<>'CLOSED'
                AND chat_inactive_at<=UTC_TIMESTAMP(3) LIMIT 100
            """,row->new Inactive(uuid(row,"ticket_id"),row.getLong("version"),
                row.getString("routing_phase"),uuid(row,"active_offer_id")),workspace);
        for(Inactive inactive:due) {
            boolean assigned=inactive.phase().equals("ASSIGNED");
            if(inactive.phase().equals("OFFERED"))
                releaseCapacity(c,workspace,exists(offer(c,workspace,inactive.offer()),"Offer not found"),"RELEASED",false);
            execute(c,"""
                UPDATE tickets SET chat_active=FALSE,chat_inactive_at=NULL,offer_retry_at=NULL,version=version+1,
                    routing_phase=IF(?,'ASSIGNED','NONE'),active_offer_id=IF(?,active_offer_id,NULL)
                WHERE workspace_id=? AND ticket_id=?
                """,assigned,assigned,workspace,inactive.id());
            event(c,workspace,inactive.id(),"ticket",inactive.version()+1,"TICKET_CHAT_INACTIVE");
        }
    }

    private record Inactive(UUID id,long version,String phase,UUID offer) {}

    int expireOffers(Connection c, UUID workspace) throws SQLException {
        List<Offer> offers = list(c,OFFERS+" AND status='OFFERED' AND expires_at<=UTC_TIMESTAMP(3) LIMIT 100",
            TicketStore::offer,workspace);
        for (Offer offer:offers) requeue(c,workspace,offer,"EXPIRED");
        return offers.size();
    }

    private void requeue(Connection c, UUID workspace, Offer offer, String status) throws SQLException {
        Ticket t = ticket(c,workspace,offer.ticket());
        if (!t.getRoutingPhase().equals("OFFERED") || !t.getOfferId().equals(offer.id().toString())) return;
        releaseCapacity(c,workspace,offer,status,false);
        execute(c,"""
             UPDATE tickets SET routing_phase='QUEUED',active_offer_id=NULL,version=version+1,
                 offer_retry_at=IF(offer_attempts>=?,NULL,
                    TIMESTAMPADD(SECOND,IF(offer_attempts<=1,5,15),UTC_TIMESTAMP(3)))
             WHERE workspace_id=? AND ticket_id=?
             """,OfferRetry.MAX_ATTEMPTS,workspace,offer.ticket());
        event(c,workspace,offer.ticket(),"ticket",t.getVersion()+1,"OFFER_"+status);
    }

    private static void releaseCapacity(Connection c, UUID workspace, Offer offer, String status,
                                        boolean explicitClose) throws SQLException {
        if (offer.released()) return;
        int released = execute(c,"""
            UPDATE offers SET status=?,released_at=UTC_TIMESTAMP(3),version=version+1
            WHERE workspace_id=? AND offer_id=? AND released_at IS NULL
            """,status,workspace,offer.id());
        if (released==1) {
            int updated = execute(c,"""
                UPDATE channel_capacity SET used=used-1 WHERE workspace_id=? AND birb_id=? AND channel=? AND used>0
                """,workspace,offer.birb(),offer.channel());
            require(updated==1,"Capacity invariant violated");
            // Automatic expiry/ineligibility releases wake ordinary queued work but never
            // reset an exhausted ticket's retry budget. Explicit close frees real capacity.
            if (explicitClose && eligible(c,workspace,offer.birb(),offer.channel()))
                OfferRetry.eligibilityImproved(c,workspace,offer.channel());
            else wakeRouting(c,workspace,offer.channel());
        }
    }

    private static final String OFFERS = """
        SELECT offer_id,ticket_id,birb_id,channel,status,expires_at<=UTC_TIMESTAMP(3) AS expired,
               released_at IS NOT NULL AS released
        FROM offers WHERE workspace_id=?
        """;

    private static Offer offer(Connection c, UUID workspace, UUID offerId) throws SQLException {
        return one(c,OFFERS+" AND offer_id=?",TicketStore::offer,workspace,offerId);
    }

    private static Offer offer(ResultSet r) throws SQLException {
        return new Offer(uuid(r,"offer_id"),uuid(r,"ticket_id"),uuid(r,"birb_id"),r.getString("channel"),
            r.getString("status"),r.getBoolean("expired"),r.getBoolean("released"));
    }

    private record MessageIdentity(UUID ticket,UUID customer,UUID birb,String body,String sender) {}
    private record Offer(UUID id,UUID ticket,UUID birb,String channel,String status,boolean expired,boolean released) {}

    private static Ticket.Builder map(ResultSet r) throws SQLException {
        return Ticket.newBuilder().setId(id(r,"ticket_id")).setChannel(r.getString("channel"))
            .setStatus(r.getString("status")).setRoutingPhase(r.getString("routing_phase"))
            .setChatActive(r.getBoolean("chat_active")).setRetryPaused(r.getBoolean("retry_paused"))
            .setSubject(Objects.toString(r.getString("subject"),"")).setBirbId(id(r,"birb_id"))
            .setOfferId(id(r,"active_offer_id")).setOfferedBirbId(id(r,"offered_birb_id"))
            .setAssigneeName(r.getString("assignee_name")).setVersion(r.getLong("version"));
    }

    private static ChatMessage message(ResultSet row) throws SQLException {
        return ChatMessage.newBuilder().setId(id(row,"message_id")).setSender(row.getString("sender_type"))
            .setBody(row.getString("body")).setSenderName(row.getString("sender_name"))
            .setCreatedAt(row.getObject("created_at",LocalDateTime.class).toInstant(ZoneOffset.UTC).toString()).build();
    }
}
