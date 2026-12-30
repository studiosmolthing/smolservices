package com.tinyceo.platform;

import com.tinyceo.contracts.Birb;
import com.tinyceo.contracts.DeskPresenceRequest;
import com.tinyceo.contracts.LaptopConnectionRequest;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static com.tinyceo.platform.Access.*;
import static com.tinyceo.platform.Database.*;
import static com.tinyceo.platform.Domain.*;

/**
 * Simulated virtual laptop and desk presence are independent of availability state.
 * The worker drives persistent deadlines and heartbeats, never browser activity.
 */
final class PresenceStore {
    private final Database db;
    private final TicketStore tickets;

    PresenceStore(Database db, TicketStore tickets) { this.db=db; this.tickets=tickets; }

    Birb setLaptop(String session,LaptopConnectionRequest r) {
        UUID id=parseId(r.getBirbId());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Birb before=OfficeStore.birb(c,workspace,id);
            if (sameRetry(before.getConnected()==r.getConnected(),r.getExpectedVersion(),before.getVersion())) return before;
            version(r.getExpectedVersion(),before.getVersion());
            if (before.getConnected()==r.getConnected()) return before;

            var eligibleBefore=OfferRetry.eligibility(c,workspace,id);
            // Closing stops virtual heartbeats immediately, then the configured state is applied at the deadline.
            // Opening cancels disconnect but never restores a previous availability state.
            execute(c,"""
                UPDATE birb_sessions bs JOIN policies p ON p.workspace_id=bs.workspace_id
                SET bs.connected=?,bs.generation=bs.generation+1,bs.version=bs.version+1,
                    bs.last_heartbeat_at=IF(?,UTC_TIMESTAMP(3),bs.last_heartbeat_at),
                    bs.last_activity_at=UTC_TIMESTAMP(3),
                    bs.idle_due_at=IF(? AND NOT bs.at_desk AND COALESCE(p.idle_seconds,600)>0,
                        TIMESTAMPADD(SECOND,COALESCE(p.idle_seconds,600),UTC_TIMESTAMP(3)),NULL),
                    bs.disconnect_due_at=IF(?,NULL,TIMESTAMPADD(SECOND,COALESCE(p.disconnect_seconds,30),UTC_TIMESTAMP(3)))
                WHERE bs.workspace_id=? AND bs.birb_id=?
                """,r.getConnected(),r.getConnected(),r.getConnected(),r.getConnected(),workspace,id);
            bump(c,workspace,id,before.getVersion(),"BIRB_LAPTOP_CONNECTION_CHANGED");
            tickets.releaseIneligibleOffers(c,workspace,id);
            OfferRetry.wakeImprovements(c,workspace,id,eligibleBefore);
            return OfficeStore.birb(c,workspace,id);
        });
    }

    Birb setAtDesk(String session,DeskPresenceRequest r) {
        UUID id=parseId(r.getBirbId());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Birb before=OfficeStore.birb(c,workspace,id);
            if (sameRetry(before.getAtDesk()==r.getAtDesk(),r.getExpectedVersion(),before.getVersion())) return before;
            version(r.getExpectedVersion(),before.getVersion());
            if (before.getAtDesk()==r.getAtDesk()) return before;
            UUID destination=r.getAtDesk()?null:breakSpot(c,workspace,id,"COFFEE");
            execute(c,"UPDATE birbs SET destination_id=? WHERE workspace_id=? AND birb_id=?",destination,workspace,id);
            execute(c,"""
                UPDATE birb_sessions bs JOIN policies p ON p.workspace_id=bs.workspace_id
                SET bs.at_desk=?,bs.last_activity_at=UTC_TIMESTAMP(3),bs.generation=bs.generation+1,bs.version=bs.version+1,
                    bs.idle_due_at=IF(NOT ? AND bs.connected AND COALESCE(p.idle_seconds,600)>0,
                        TIMESTAMPADD(SECOND,COALESCE(p.idle_seconds,600),UTC_TIMESTAMP(3)),NULL)
                WHERE bs.workspace_id=? AND bs.birb_id=?
                """,r.getAtDesk(),r.getAtDesk(),workspace,id);
            bump(c,workspace,id,before.getVersion(),"BIRB_DESK_PRESENCE_CHANGED");
            return OfficeStore.birb(c,workspace,id);
        });
    }

    /** Called in the routing transaction under the same workspace lock as all presence mutations. */
    void processDue(Connection c,UUID workspace) throws SQLException {
        // A virtual heartbeat belongs to an open laptop, not a WebSocket or browser request.
        execute(c,"""
            UPDATE birb_sessions bs JOIN birbs b ON b.workspace_id=bs.workspace_id AND b.birb_id=bs.birb_id
            SET bs.last_heartbeat_at=UTC_TIMESTAMP(3)
            WHERE bs.workspace_id=? AND b.deleted_at IS NULL AND bs.connected AND
                (bs.last_heartbeat_at IS NULL OR bs.last_heartbeat_at<=TIMESTAMPADD(SECOND,-10,UTC_TIMESTAMP(3)))
            """,workspace);
        List<Deadline> due=list(c,"""
            SELECT bs.birb_id,
                (NOT bs.connected AND bs.disconnect_due_at IS NOT NULL AND bs.disconnect_due_at<=UTC_TIMESTAMP(3)) AS disconnected
            FROM birb_sessions bs JOIN birbs b ON b.workspace_id=bs.workspace_id AND b.birb_id=bs.birb_id
            WHERE bs.workspace_id=? AND b.deleted_at IS NULL AND (
                (NOT bs.connected AND bs.disconnect_due_at<=UTC_TIMESTAMP(3))
                OR (bs.connected AND NOT bs.at_desk AND bs.idle_due_at<=UTC_TIMESTAMP(3)))
            """,r->new Deadline(uuid(r,"birb_id"),r.getBoolean("disconnected")),workspace);
        for(Deadline deadline:due) {
            Birb before=OfficeStore.birb(c,workspace,deadline.birb());
            StateTarget target=policyTarget(c,workspace,deadline.disconnected());
            applyState(c,workspace,deadline.birb(),before,target.id(),target.name(),
                deadline.disconnected()?"BIRB_DISCONNECT_TIMEOUT":"BIRB_IDLE_TIMEOUT",true,tickets);
        }
    }

    /**
     * Explicit availability change cancels an idle timer as an intentional user decision.
     * Timeout state changes clear applicable deadlines and keep the laptop connection itself unchanged.
     */
    static void applyState(Connection c,UUID workspace,UUID id,Birb before,UUID stateId,String state,
                           String eventType,boolean timeout,TicketStore tickets) throws SQLException {
        var eligibleBefore=OfferRetry.eligibility(c,workspace,id);
        UUID destination=state.equals("ONLINE")?null:breakSpot(c,workspace,id,state.equals("AWAY")?"COFFEE":"SOFA");
        execute(c,"""
            UPDATE birbs SET state_id=?,destination_id=?,version=version+1 WHERE workspace_id=? AND birb_id=?
            """,stateId,destination,workspace,id);
        execute(c,"""
            UPDATE birb_sessions SET at_desk=?,idle_due_at=NULL,
                disconnect_due_at=IF(?,NULL,disconnect_due_at),
                last_activity_at=UTC_TIMESTAMP(3),version=version+1,generation=generation+1
            WHERE workspace_id=? AND birb_id=?
            """,destination==null,timeout&&eventType.equals("BIRB_DISCONNECT_TIMEOUT"),workspace,id);
        tickets.releaseIneligibleOffers(c,workspace,id);
        OfferRetry.wakeImprovements(c,workspace,id,eligibleBefore);
        event(c,workspace,id,"birb",before.getVersion()+1,eventType);
    }

    private static StateTarget policyTarget(Connection c,UUID workspace,boolean disconnected) throws SQLException {
        StateTarget target=one(c,"""
            SELECT s.state_id,s.name FROM policies p JOIN states s ON s.workspace_id=p.workspace_id
              AND s.state_id=IF(?,p.disconnect_state_id,p.idle_state_id)
            WHERE p.workspace_id=? AND s.deleted_at IS NULL
            """,r->new StateTarget(uuid(r,"state_id"),r.getString("name")),disconnected,workspace);
        return target==null?new StateTarget(OfficeStore.stateId(c,workspace,"OFFLINE"),"OFFLINE"):target;
    }

    private static void bump(Connection c,UUID workspace,UUID birb,long beforeVersion,String type) throws SQLException {
        execute(c,"UPDATE birbs SET version=version+1 WHERE workspace_id=? AND birb_id=?",workspace,birb);
        event(c,workspace,birb,"birb",beforeVersion+1,type);
    }

    private static boolean sameRetry(boolean same,long expected,long current) {
        return same && expected>=1 && (expected==current || expected==current-1);
    }

    /** Use an actual available leisure destination or a map waiting tile, never overlap another birb. */
    private static UUID breakSpot(Connection c,UUID workspace,UUID birb,String preferred) throws SQLException {
        UUID destination=availableDestination(c,workspace,birb,preferred);
        if(destination!=null)return destination;

        UUID room=exists(one(c,"SELECT room_id FROM work_spots WHERE workspace_id=? AND birb_id=?",
            r->uuid(r,"room_id"),workspace,birb),"Birb desk unavailable");
        // These four arrival tiles are common to HQ, Annex and Studio blueprints.
        Integer seeded=one(c,"SELECT 1 FROM destinations WHERE workspace_id=? AND room_id=? AND kind='WAITING' LIMIT 1",
            r->r.getInt(1),workspace,room);
        if(seeded==null) {
            for(int x=18;x<=21;x++) execute(c,"""
                INSERT INTO destinations(workspace_id,destination_id,room_id,kind,action_key,tile_x,tile_y,max_occupancy)
                VALUES (?,?,?,'WAITING','REST',?,27,1)
                """,workspace,UUID.randomUUID(),room,x);
        }
        return exists(availableDestination(c,workspace,birb,preferred),"No break location available");
    }

    private static UUID availableDestination(Connection c,UUID workspace,UUID birb,String preferred) throws SQLException {
        return one(c,"""
            SELECT d.destination_id FROM destinations d
            JOIN work_spots sp ON sp.workspace_id=d.workspace_id AND sp.room_id=d.room_id AND sp.birb_id=?
            WHERE d.workspace_id=? AND d.kind IN ('COFFEE','SOFA','WAITING') AND d.deleted_at IS NULL
            AND NOT EXISTS(SELECT 1 FROM birbs b WHERE b.workspace_id=d.workspace_id
                AND b.destination_id=d.destination_id AND b.deleted_at IS NULL AND b.birb_id<>?)
            ORDER BY CASE WHEN d.kind=? THEN 0 WHEN d.kind IN ('COFFEE','SOFA') THEN 1 ELSE 2 END,d.tile_x,d.tile_y LIMIT 1
            """,r->uuid(r,"destination_id"),birb,workspace,birb,preferred);
    }

    private record Deadline(UUID birb,boolean disconnected) {}
    private record StateTarget(UUID id,String name) {}
}
