package com.tinyceo.platform;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static com.tinyceo.platform.Access.lockLiveWorkspace;
import static com.tinyceo.platform.Database.*;
import static com.tinyceo.platform.Domain.*;

/** Bounded round-robin drain. The workspace lock protects reservations and capacity counters. */
final class RoutingStore {
    private final Database db;
    private final TicketStore tickets;
    private final PresenceStore presence;
    RoutingStore(Database db, TicketStore tickets) { this.db=db; this.tickets=tickets; this.presence=new PresenceStore(db,tickets); }

    int drain() {
        // Only visit workspaces with durable work. Expired sessions and retired workspaces are ignored.
        List<UUID> workspaces = db.tx(c -> list(c,"""
            SELECT w.workspace_id FROM workspaces w JOIN accounts a ON a.account_id=w.account_id
            WHERE w.retired_at IS NULL AND a.active_workspace_id=w.workspace_id
              AND (a.expires_at IS NULL OR a.expires_at>UTC_TIMESTAMP(3))
              AND (EXISTS(SELECT 1 FROM routing_cursor r WHERE r.workspace_id=w.workspace_id AND r.wake_version>r.handled_version)
                OR EXISTS(SELECT 1 FROM offers o WHERE o.workspace_id=w.workspace_id AND o.status='OFFERED' AND o.expires_at<=UTC_TIMESTAMP(3))
                OR EXISTS(SELECT 1 FROM birb_sessions bs JOIN birbs b ON b.workspace_id=bs.workspace_id AND b.birb_id=bs.birb_id
                    WHERE bs.workspace_id=w.workspace_id AND b.deleted_at IS NULL AND (
                        (bs.connected AND (bs.last_heartbeat_at IS NULL OR bs.last_heartbeat_at<=TIMESTAMPADD(SECOND,-10,UTC_TIMESTAMP(3))))
                        OR (NOT bs.connected AND bs.disconnect_due_at<=UTC_TIMESTAMP(3))
                        OR (bs.connected AND NOT bs.at_desk AND bs.idle_due_at<=UTC_TIMESTAMP(3))))
                OR EXISTS(SELECT 1 FROM tickets t WHERE t.workspace_id=w.workspace_id AND t.channel='CHAT'
                    AND t.chat_active AND t.status<>'CLOSED' AND t.chat_inactive_at<=UTC_TIMESTAMP(3))
                OR EXISTS(SELECT 1 FROM tickets t WHERE t.workspace_id=w.workspace_id
                    AND t.routing_phase='QUEUED' AND t.offer_retry_at<=UTC_TIMESTAMP(3)))
            ORDER BY w.updated_at,w.workspace_id LIMIT 50
            """,row->uuid(row,"workspace_id")));
        int result = 0;
        for (UUID workspace : workspaces) {
            result += db.tx(c -> {
                if(!lockLiveWorkspace(c,workspace))return 0; // stale selection after expiry/reset
                // Inactive chats are removed before regular offer expiry can requeue them.
                tickets.expireInactiveChats(c,workspace);
                presence.processDue(c,workspace);
                tickets.expireOffers(c,workspace);
                // Consume due retry timestamps once. If no capacity is available, normal
                // eligibility/capacity events will wake the ticket instead of a tight timer loop.
                execute(c,"""
                    UPDATE tickets SET offer_retry_at=NULL WHERE workspace_id=?
                    AND routing_phase='QUEUED' AND offer_retry_at<=UTC_TIMESTAMP(3)
                    """,workspace);
                int assigned = drainChannel(c,workspace,"CHAT")+drainChannel(c,workspace,"EMAIL");
                // Rotation prevents older busy workspaces from starving later ones.
                execute(c,"UPDATE workspaces SET updated_at=UTC_TIMESTAMP(3) WHERE workspace_id=?",workspace);
                return assigned;
            });
        }
        return result;
    }

    private static int drainChannel(Connection c, UUID workspace, String channel) throws SQLException {
        int routed=0;
        while (routed<10) {
            Cursor cursor=exists(one(c,"""
                SELECT last_birb_id,eligibility_version FROM routing_cursor WHERE workspace_id=? AND channel=?
                """,r->new Cursor(uuid(r,"last_birb_id"),r.getLong("eligibility_version")),workspace,channel),"Routing cursor unavailable");
            Pending pending=one(c,"""
                SELECT ticket_id,version FROM tickets
                WHERE workspace_id=? AND channel=? AND routing_phase='QUEUED' AND status IN ('NEW','OPEN')
                AND birb_id IS NULL AND (channel='EMAIL' OR (chat_active AND chat_inactive_at>UTC_TIMESTAMP(3)))
                AND (offer_eligibility_version<>? OR (offer_attempts<? AND offer_retry_at IS NULL))
                ORDER BY created_at,ticket_id LIMIT 1
                """,r->new Pending(uuid(r,"ticket_id"),r.getLong("version")),workspace,channel,
                cursor.eligibilityVersion(),OfferRetry.MAX_ATTEMPTS);
            if (pending==null) break;
            UUID birb=one(c,"""
                SELECT b.birb_id FROM birbs b
                JOIN states s ON s.workspace_id=b.workspace_id AND s.state_id=b.state_id
                JOIN birb_sessions bs ON bs.workspace_id=b.workspace_id AND bs.birb_id=b.birb_id
                JOIN channel_capacity cc ON cc.workspace_id=b.workspace_id AND cc.birb_id=b.birb_id
                WHERE b.workspace_id=? AND b.deleted_at IS NULL AND s.deleted_at IS NULL
                  AND cc.channel=? AND cc.used<cc.max_slots
                  AND ((?='CHAT' AND s.chat_eligible AND bs.connected) OR (?='EMAIL' AND s.email_eligible))
                ORDER BY CASE WHEN (? IS NULL OR b.birb_id>?) THEN 0 ELSE 1 END,b.birb_id LIMIT 1
                """,r->uuid(r,"birb_id"),workspace,channel,channel,channel,cursor.last(),cursor.last());
            if (birb==null) break;
            require(execute(c,"""
                UPDATE channel_capacity SET used=used+1 WHERE workspace_id=? AND birb_id=? AND channel=? AND used<max_slots
                """,workspace,birb,channel)==1,"Capacity reservation failed");
            UUID offer=UUID.randomUUID();
            execute(c,"""
                INSERT INTO offers(workspace_id,offer_id,ticket_id,birb_id,channel,status,expires_at)
                SELECT ?,?,?,?,?,'OFFERED',TIMESTAMPADD(SECOND,offer_seconds,UTC_TIMESTAMP(3))
                FROM policies WHERE workspace_id=?
                """,workspace,offer,pending.id(),birb,channel,workspace);
            execute(c,"""
                UPDATE tickets SET active_offer_id=?,routing_phase='OFFERED',version=version+1,
                    offer_attempts=IF(offer_eligibility_version=?,offer_attempts+1,1),
                    offer_eligibility_version=?,offer_retry_at=NULL
                WHERE workspace_id=? AND ticket_id=?
                """,offer,cursor.eligibilityVersion(),cursor.eligibilityVersion(),workspace,pending.id());
            execute(c,"UPDATE routing_cursor SET last_birb_id=? WHERE workspace_id=? AND channel=?",birb,workspace,channel);
            event(c,workspace,pending.id(),"ticket",pending.version()+1,"TICKET_OFFERED");
            routed++;
        }
        // Keep the wake pending if the batch was exhausted. Otherwise only changes to eligibility,
        // ticket creation, or released capacity should trigger another scan.
        if(routed<10) execute(c,"""
            UPDATE routing_cursor SET handled_version=wake_version WHERE workspace_id=? AND channel=?
            """,workspace,channel);
        return routed;
    }

    private record Cursor(UUID last,long eligibilityVersion) {}
    private record Pending(UUID id,long version) {}
}
