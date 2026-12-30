package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;

import static com.tinyceo.platform.Database.*;
import static com.tinyceo.platform.Access.*;
import static com.tinyceo.platform.Domain.*;

final class TicketStore {
    private final Database db;
    // Private preview sends one bounded snapshot. A future cursor-based inbox will page history.
    static final long MAX_WORKSPACE_MESSAGE_BYTES = 750_000;
    private static final Pattern DEMO_EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.test$", Pattern.CASE_INSENSITIVE);
    private static final String TICKETS = """
        SELECT t.ticket_id,t.channel,t.status,t.routing_phase,t.subject,t.birb_id,t.active_offer_id,t.version,t.chat_active,
               CASE WHEN t.routing_phase='OFFERED' THEN o.birb_id ELSE NULL END AS offered_birb_id,
               (t.routing_phase='QUEUED' AND t.offer_attempts>=%d
                 AND t.offer_eligibility_version=rc.eligibility_version) AS retry_paused
        FROM tickets t LEFT JOIN offers o ON o.workspace_id=t.workspace_id AND o.offer_id=t.active_offer_id
        JOIN routing_cursor rc ON rc.workspace_id=t.workspace_id AND rc.channel=t.channel
        WHERE t.workspace_id=?
        """.formatted(OfferRetry.MAX_ATTEMPTS);
    private static final String MESSAGES = """
        SELECT message_id,ticket_id,sender_type,body
        FROM messages WHERE workspace_id=?
        """;

    TicketStore(Database db) { this.db = db; }

    Ticket create(String session, TicketRequest r) {
        UUID ticket = parseId(r.getTicketId()), messageId = parseId(r.getFirstMessageId());
        String channel = choice(r.getChannel(),Set.of("CHAT","EMAIL"),"channel");
        String name = text(r.getCustomerName(),"Customer name",80);
        String email = text(r.getCustomerEmail(),"Customer email",255).toLowerCase(Locale.ROOT);
        if (!DEMO_EMAIL.matcher(email).matches())
            throw Status.INVALID_ARGUMENT.withDescription("Use a fictional .test email address").asRuntimeException();
        String subject = text(r.getSubject(),"Subject",255);
        String message = text(r.getMessage(),"Message",2000);
        return db.tx(c -> {
            Actor actor = require(c,session,CUSTOMER);
            UUID workspace = actor.workspace();
            lockWorkspace(c,workspace);
            byte[] previous = one(c,"SELECT create_hash FROM tickets WHERE workspace_id=? AND ticket_id=?",
                row->row.getBytes(1),workspace,ticket);
            String[] fields = {channel,name,email,subject,message,messageId.toString()};
            if (previous != null) {
                requireHash(previous,fields);
                return ticket(c,workspace,ticket);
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
            return ticket(c,workspace,ticket);
        });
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
        UUID ticketId = parseId(r.getTicketId()), messageId = parseId(r.getMessageId()), birb = parseId(r.getBirbId());
        String body = text(r.getBody(),"Message",2000);
        return db.tx(c -> {
            UUID workspace = require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Ticket t = ticket(c,workspace,ticketId);
            MessageIdentity previous = one(c,"""
                SELECT ticket_id,sender_birb_id,body,sender_type FROM messages WHERE workspace_id=? AND message_id=?
                """,row->new MessageIdentity(uuid(row,"ticket_id"),uuid(row,"sender_birb_id"),row.getString("body"),row.getString("sender_type")),workspace,messageId);
            if (previous != null) {
                if (!previous.equals(new MessageIdentity(ticketId,birb,body,"BIRB")))
                    throw Status.ALREADY_EXISTS.withDescription("Message ID already has different content").asRuntimeException();
                return t;
            }
            require(t.getRoutingPhase().equals("ASSIGNED") && t.getBirbId().equals(birb.toString()) && !t.getStatus().equals("CLOSED"),
                "Ticket is not assigned to this birb");
            requireMessageBudget(c,workspace,body);
            int count = one(c,"SELECT COUNT(*) FROM messages WHERE workspace_id=? AND ticket_id=?",row->row.getInt(1),workspace,ticketId);
            if (count >= 100) throw Status.RESOURCE_EXHAUSTED.withDescription("Demo message limit reached").asRuntimeException();
            execute(c,"""
                INSERT INTO messages(workspace_id,message_id,ticket_id,sender_type,sender_birb_id,body)
                VALUES (?,?,?,'BIRB',?,?)
                """,workspace,messageId,ticketId,birb,body);
            execute(c,"""
                UPDATE tickets t JOIN policies p ON p.workspace_id=t.workspace_id
                SET t.version=t.version+1,t.last_activity_at=UTC_TIMESTAMP(3),t.chat_active=(t.channel='CHAT'),
                    t.chat_inactive_at=IF(t.channel='CHAT',TIMESTAMPADD(SECOND,COALESCE(p.chat_inactive_seconds,3600),UTC_TIMESTAMP(3)),NULL)
                WHERE t.workspace_id=? AND t.ticket_id=?
                """,workspace,ticketId);
            event(c,workspace,ticketId,"ticket",t.getVersion()+1,"MESSAGE_CREATED");
            return ticket(c,workspace,ticketId);
        });
    }

    Ticket close(String session, CloseRequest r) {
        UUID ticketId = parseId(r.getTicketId());
        return db.tx(c -> {
            UUID workspace = require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Ticket t = ticket(c,workspace,ticketId);
            if (t.getStatus().equals("CLOSED")) return t;
            version(r.getExpectedVersion(),t.getVersion());
            if (!t.getOfferId().isEmpty()) {
                Offer offer = exists(offer(c,workspace,parseId(t.getOfferId())),"Offer not found");
                releaseCapacity(c,workspace,offer,"RELEASED",true);
            }
            execute(c,"""
                UPDATE tickets SET status='CLOSED',routing_phase='NONE',active_offer_id=NULL,
                    chat_active=FALSE,chat_inactive_at=NULL,offer_retry_at=NULL,version=version+1
                WHERE workspace_id=? AND ticket_id=?
                """,workspace,ticketId);
            event(c,workspace,ticketId,"ticket",t.getVersion()+1,"TICKET_CLOSED");
            return ticket(c,workspace,ticketId);
        });
    }

    private static void requireMessageBudget(Connection c, UUID workspace, String text) throws SQLException {
        long used=one(c,"SELECT COALESCE(SUM(OCTET_LENGTH(body)),0) FROM messages WHERE workspace_id=?",
            row->row.getLong(1),workspace);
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
        list(c,MESSAGES+" ORDER BY created_at,message_id", row -> {
            Ticket.Builder t = byId.get(id(row,"ticket_id"));
            if (t != null) t.addMessages(message(row));
            return 1;
        },workspace);
        return tickets.stream().map(Ticket.Builder::build).toList();
    }

    Ticket ticket(Connection c, UUID workspace, UUID ticket) throws SQLException {
        Ticket.Builder builder = exists(one(c,TICKETS+" AND t.ticket_id=?",TicketStore::map,workspace,ticket),"Ticket not found");
        return builder.addAllMessages(list(c,MESSAGES+" AND ticket_id=? ORDER BY created_at,message_id",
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

    private record MessageIdentity(UUID ticket,UUID birb,String body,String sender) {}
    private record Offer(UUID id,UUID ticket,UUID birb,String channel,String status,boolean expired,boolean released) {}

    private static Ticket.Builder map(ResultSet r) throws SQLException {
        return Ticket.newBuilder().setId(id(r,"ticket_id")).setChannel(r.getString("channel"))
            .setStatus(r.getString("status")).setRoutingPhase(r.getString("routing_phase"))
            .setChatActive(r.getBoolean("chat_active")).setRetryPaused(r.getBoolean("retry_paused"))
            .setSubject(Objects.toString(r.getString("subject"),"")).setBirbId(id(r,"birb_id"))
            .setOfferId(id(r,"active_offer_id")).setOfferedBirbId(id(r,"offered_birb_id")).setVersion(r.getLong("version"));
    }

    private static ChatMessage message(ResultSet row) throws SQLException {
        return ChatMessage.newBuilder().setId(id(row,"message_id")).setSender(row.getString("sender_type"))
            .setBody(row.getString("body")).build();
    }
}
