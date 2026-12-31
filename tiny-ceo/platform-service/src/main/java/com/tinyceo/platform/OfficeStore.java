package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.tinyceo.platform.Access.*;
import static com.tinyceo.platform.Database.*;
import static com.tinyceo.platform.Domain.*;

final class OfficeStore {
    private final Database db;
    private final TicketStore tickets;

    private static final Map<String, Set<String>> BREEDS = Map.of(
        "cockatiel",Set.of("lutino","grey","white","light_grey"),
        "lovebird",Set.of("peach_mint","sky_blue","yellow_green"),
        "myna",Set.of("brown"),"crow",Set.of("charcoal"),"pigeon",Set.of("classic"));

    private static final String BIRBS = """
        SELECT b.birb_id,b.name,b.breed,b.colour,s.name AS state,bs.connected,b.version,
               bs.at_desk,bs.idle_due_at,bs.disconnect_due_at,rm.map_key,COALESCE(d.tile_x,sp.tile_x) AS tile_x,COALESCE(d.tile_y,sp.tile_y) AS tile_y,
               cc.used AS chat_used, ec.used AS email_used,cc.max_slots AS chat_max,ec.max_slots AS email_max
        FROM birbs b
        JOIN states s ON s.workspace_id=b.workspace_id AND s.state_id=b.state_id
        JOIN birb_sessions bs ON bs.workspace_id=b.workspace_id AND bs.birb_id=b.birb_id
        JOIN work_spots sp ON sp.workspace_id=b.workspace_id AND sp.birb_id=b.birb_id
        JOIN rooms rm ON rm.workspace_id=sp.workspace_id AND rm.room_id=sp.room_id
        LEFT JOIN destinations d ON d.workspace_id=b.workspace_id AND d.destination_id=b.destination_id
        JOIN channel_capacity cc ON cc.workspace_id=b.workspace_id AND cc.birb_id=b.birb_id AND cc.channel='CHAT'
        JOIN channel_capacity ec ON ec.workspace_id=b.workspace_id AND ec.birb_id=b.birb_id AND ec.channel='EMAIL'
        WHERE b.workspace_id=? AND b.deleted_at IS NULL
        """;

    OfficeStore(Database db, TicketStore tickets) { this.db = db; this.tickets = tickets; }

    Snapshot snapshot(String session) {
        return db.tx(c -> {
            Actor actor = require(c,session,OFFICE);
            lockWorkspace(c,actor.workspace());
            return Snapshot.newBuilder()
                .addAllBirbs(list(c,BIRBS+" ORDER BY b.created_at,b.birb_id",OfficeStore::map,actor.workspace()))
                .addAllTickets(tickets.all(c,actor.workspace()))
                .setSettings(SettingsStore.snapshot(c,actor.workspace())).build();
        });
    }

    Birb recruit(String session, RecruitRequest r) {
        UUID id = parseId(r.getBirbId());
        String name = text(r.getName(),"Name",80);
        String breed = r.getSpecies(), colour = r.getColour();
        validateBreed(breed,colour);

        return db.tx(c -> {
            Actor actor = require(c,session,OFFICE);
            UUID workspace = actor.workspace();
            lockWorkspace(c,workspace);
            byte[] previous = one(c,"SELECT create_hash FROM birbs WHERE workspace_id=? AND birb_id=?",
                row->row.getBytes(1),workspace,id);
            if (previous != null) {
                requireHash(previous,name,breed,colour);
                return birb(c,workspace,id);
            }

            int lifetime=one(c,"SELECT COUNT(*) FROM birbs WHERE workspace_id=?",row->row.getInt(1),workspace);
            if(lifetime>=200)throw Status.RESOURCE_EXHAUSTED.withDescription("Demo birb recruitment limit reached").asRuntimeException();
            UUID spot = freeSpot(c,workspace);
            if (spot == null) {
                Integer roomCount = one(c,"SELECT COUNT(*) FROM rooms WHERE workspace_id=? AND deleted_at IS NULL",
                    row->row.getInt(1),workspace);
                if (roomCount >= 3) throw Status.RESOURCE_EXHAUSTED.withDescription("Office is full").asRuntimeException();
                addRoom(c,workspace,roomCount==1?"annex":"studio",roomCount==1?"Annex":"Studio");
                spot = freeSpot(c,workspace);
            }
            UUID offline = stateId(c,workspace,"OFFLINE");
            execute(c,"""
                INSERT INTO birbs(workspace_id,birb_id,name,breed,colour,state_id,create_hash)
                VALUES (?,?,?,?,?,?,?)
                """,workspace,id,name,breed,colour,offline,digest(name,breed,colour));
            execute(c,"UPDATE work_spots SET birb_id=? WHERE workspace_id=? AND spot_id=?",id,workspace,spot);
            execute(c,"""
                INSERT INTO birb_sessions(workspace_id,birb_id,connected,at_desk,last_heartbeat_at,last_activity_at)
                VALUES (?,?,TRUE,TRUE,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """,workspace,id);
            execute(c,"""
                INSERT INTO channel_capacity(workspace_id,birb_id,channel,max_slots)
                SELECT workspace_id,?,'CHAT',chat_limit FROM policies WHERE workspace_id=?
                UNION ALL SELECT workspace_id,?,'EMAIL',email_limit FROM policies WHERE workspace_id=?
                """,id,workspace,id,workspace);
            event(c,workspace,id,"birb",1,"BIRB_RECRUITED");
            return birb(c,workspace,id);
        });
    }

    Birb edit(String session,EditBirbRequest r) {
        UUID id=parseId(r.getBirbId());
        String name=text(r.getName(),"Name",80),breed=r.getSpecies(),colour=r.getColour();
        validateBreed(breed,colour);
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Birb before=birb(c,workspace,id);
            boolean same=name.equals(before.getName())&&breed.equals(before.getSpecies())&&colour.equals(before.getColour());
            if(same&&r.getExpectedVersion()>=1&&(r.getExpectedVersion()==before.getVersion()||r.getExpectedVersion()==before.getVersion()-1))
                return before;
            version(r.getExpectedVersion(),before.getVersion());
            execute(c,"UPDATE birbs SET name=?,breed=?,colour=?,version=version+1 WHERE workspace_id=? AND birb_id=?",
                name,breed,colour,workspace,id);
            event(c,workspace,id,"birb",before.getVersion()+1,"BIRB_UPDATED");
            return birb(c,workspace,id);
        });
    }

    BirbRemoval remove(String session,RemoveBirbRequest r) {
        UUID id=parseId(r.getBirbId());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Tombstone before=exists(one(c,"SELECT version,deleted_at IS NOT NULL AS deleted FROM birbs WHERE workspace_id=? AND birb_id=?",
                row->new Tombstone(row.getLong("version"),row.getBoolean("deleted")),workspace,id),"Birb not found");
            if(before.deleted())return BirbRemoval.newBuilder().setId(id.toString()).setVersion(before.version()).build();
            version(r.getExpectedVersion(),before.version());
            tickets.removeBirbAllocations(c,workspace,id);
            Long remaining=one(c,"SELECT COALESCE(SUM(used),0) FROM channel_capacity WHERE workspace_id=? AND birb_id=?",
                row->row.getLong(1),workspace,id);
            require(remaining==0,"Capacity invariant violated");
            execute(c,"UPDATE work_spots SET birb_id=NULL WHERE workspace_id=? AND birb_id=?",workspace,id);
            execute(c,"""
                UPDATE birb_sessions SET connected=FALSE,at_desk=FALSE,idle_due_at=NULL,disconnect_due_at=NULL,
                    version=version+1,generation=generation+1 WHERE workspace_id=? AND birb_id=?
                """,workspace,id);
            execute(c,"""
                UPDATE birbs SET deleted_at=UTC_TIMESTAMP(3),destination_id=NULL,state_id=?,version=version+1
                WHERE workspace_id=? AND birb_id=?
                """,stateId(c,workspace,"OFFLINE"),workspace,id);
            event(c,workspace,id,"birb",before.version()+1,"BIRB_REMOVED");
            return BirbRemoval.newBuilder().setId(id.toString()).setVersion(before.version()+1).build();
        });
    }

    private static void validateBreed(String breed,String colour) {
        if(!BREEDS.getOrDefault(breed,Set.of()).contains(colour))
            throw Status.INVALID_ARGUMENT.withDescription("Unknown birb species or colour").asRuntimeException();
    }

    private record Tombstone(long version,boolean deleted) {}

    Birb changeState(String session, StateRequest r) {
        UUID id = parseId(r.getBirbId());
        String state = SettingsStore.normalizeName(r.getState());
        return db.tx(c -> {
            UUID workspace = require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Birb before = birb(c,workspace,id);
            if (before.getState().equals(state) && before.getVersion()==r.getExpectedVersion()+1) return before;
            version(r.getExpectedVersion(),before.getVersion());
            if (before.getState().equals(state)) return before;
            PresenceStore.applyState(c,workspace,id,before,stateId(c,workspace,state),
                "BIRB_STATE_CHANGED",false,tickets);
            return birb(c,workspace,id);
        });
    }

    static UUID stateId(Connection c, UUID workspace, String state) throws SQLException {
        return exists(one(c,"SELECT state_id FROM states WHERE workspace_id=? AND name=? AND deleted_at IS NULL",
            row->uuid(row,"state_id"),workspace,state),"State unavailable");
    }

    private static UUID freeSpot(Connection c, UUID workspace) throws SQLException {
        return one(c,"""
            SELECT sp.spot_id FROM work_spots sp JOIN rooms r ON r.workspace_id=sp.workspace_id AND r.room_id=sp.room_id
            WHERE sp.workspace_id=? AND sp.birb_id IS NULL AND r.deleted_at IS NULL
            ORDER BY r.created_at,FIELD(sp.kind,'DESK','STANDING'),sp.tile_y,sp.tile_x LIMIT 1
            """,row->uuid(row,"spot_id"),workspace);
    }

    static Birb birb(Connection c, UUID workspace, UUID id) throws SQLException {
        return exists(one(c,BIRBS+" AND b.birb_id=?",OfficeStore::map,workspace,id),"Birb not found");
    }

    private static Birb map(ResultSet r) throws SQLException {
        return Birb.newBuilder().setId(id(r,"birb_id")).setName(r.getString("name"))
            .setSpecies(r.getString("breed")).setColour(r.getString("colour")).setState(r.getString("state"))
            .setConnected(r.getBoolean("connected")).setAtDesk(r.getBoolean("at_desk"))
            .setIdleDueAt(utc(r,"idle_due_at")).setDisconnectDueAt(utc(r,"disconnect_due_at")).setRoom(r.getString("map_key")).setX(r.getInt("tile_x"))
            .setY(r.getInt("tile_y")).setVersion(r.getLong("version")).setChatUsed(r.getInt("chat_used"))
            .setEmailUsed(r.getInt("email_used")).setChatMax(r.getInt("chat_max")).setEmailMax(r.getInt("email_max")).build();
    }
    private static String utc(ResultSet r,String column) throws SQLException {
        java.time.LocalDateTime value=r.getObject(column,java.time.LocalDateTime.class);
        return value==null?"":value.toInstant(java.time.ZoneOffset.UTC).toString();
    }
}
