package com.tinyceo.platform;

import io.grpc.Status;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

import static com.tinyceo.platform.Access.*;
import static com.tinyceo.platform.Database.*;

/** Permanent owner workspace plus an allow-listed, read-only projection for visitors. */
final class CeoStore {
    static final int MAX_ACTIVE_SESSIONS=8;
    private final Database db;
    private final String subject;
    CeoStore(Database db, String subject) { this.db = db; this.subject = subject; }

    /** Called once at boot. Disabling or changing the account allowlist invalidates old owner sessions. */
    static void revokeUnexpectedSubjects(Database db, String allowedSubject) {
        db.tx(c -> execute(c, """
            UPDATE sessions s JOIN accounts a ON a.account_id=s.account_id
            SET s.revoked_at=UTC_TIMESTAMP(3)
            WHERE a.type='CEO' AND s.revoked_at IS NULL
              AND (? IS NULL OR a.google_sub IS NULL OR BINARY a.google_sub<>?)
            """, allowedSubject, allowedSubject));
    }

    // Login attempts live in one platform instance; serialize the first owner bootstrap there.
    synchronized Session login(String verifiedSubject) {
        if (!LoginAttempts.equal(subject, verifiedSubject)) throw Status.PERMISSION_DENIED.asRuntimeException();
        return db.tx(c -> {
            Actor actor = one(c, """
                SELECT account_id,active_workspace_id FROM accounts
                WHERE type='CEO' AND BINARY google_sub=? FOR UPDATE
                """, r -> new Actor(uuid(r,"account_id"),uuid(r,"active_workspace_id")), subject);
            if (actor == null) {
                UUID account=UUID.randomUUID(), workspace=UUID.randomUUID();
                execute(c,"INSERT INTO accounts(account_id,type,google_sub) VALUES (?,'CEO',?)",account,subject);
                execute(c,"INSERT INTO workspaces(workspace_id,account_id,generation) VALUES (?,?,1)",workspace,account);
                execute(c,"UPDATE accounts SET active_workspace_id=? WHERE account_id=?",workspace,account);
                seed(c,workspace);
                actor = new Actor(account,workspace);
            }
            Actor active=owner(c);
            if (!actor.equals(active)) throw Status.FAILED_PRECONDITION.asRuntimeException();
            // Permanent owner accounts must not exhaust a lifetime session quota.
            // Only remove invalid owner sessions; never touch guest records.
            execute(c,"DELETE FROM sessions WHERE account_id=? AND (revoked_at IS NOT NULL OR expires_at<=UTC_TIMESTAMP(3))",actor.account());
            long sessions=one(c,"SELECT COUNT(*) FROM sessions WHERE account_id=?",r->r.getLong(1),actor.account());
            if (sessions>=MAX_ACTIVE_SESSIONS)
                throw Status.RESOURCE_EXHAUSTED.withDescription("Owner session limit reached").asRuntimeException();
            // The existing role session model grants write access only to this permanent workspace.
            return new Session(issue(c,actor.account(),actor.workspace(),OFFICE),actor);
        });
    }

    JsonObject status(String officeToken) {
        return db.tx(c -> {
            Actor owner=owner(c), actor=lookup(c,officeToken,OFFICE);
            return new JsonObject().put("enabled",true)
                .put("ceo",owner!=null && owner.equals(actor)).put("publicOfficeAvailable",owner!=null);
        });
    }

    void logout(String officeToken, String customerToken) {
        db.tx(c -> {
            Actor actor=require(c,officeToken,OFFICE);
            if (!actor.equals(owner(c))) throw Status.PERMISSION_DENIED.asRuntimeException();
            revoke(c,actor,officeToken,OFFICE);
            if (actor.equals(lookup(c,customerToken,CUSTOMER))) revoke(c,actor,customerToken,CUSTOMER);
            return null;
        });
    }

    private static void revoke(Connection c, Actor actor, String token, String scope) throws SQLException {
        execute(c, """
            UPDATE sessions SET revoked_at=UTC_TIMESTAMP(3)
            WHERE account_id=? AND workspace_id=? AND token_hash=? AND scope=? AND revoked_at IS NULL
            """,actor.account(),actor.workspace(),digest(token),scope);
    }

    private Actor owner(Connection c) throws SQLException {
        return one(c, """
            SELECT a.account_id,a.active_workspace_id FROM accounts a
            JOIN workspaces w ON w.account_id=a.account_id AND w.workspace_id=a.active_workspace_id
            WHERE a.type='CEO' AND BINARY a.google_sub=? AND a.expires_at IS NULL AND w.retired_at IS NULL
            """, r -> new Actor(uuid(r,"account_id"),uuid(r,"active_workspace_id")), subject);
    }

    JsonObject publicOffice() {
        return db.tx(c -> {
            Actor owner=owner(c);
            if (owner==null) return new JsonObject().put("available",false).put("birbs",new JsonArray());
            var birds=list(c, """
                SELECT b.name,b.breed,b.colour,s.name AS state,bs.connected,rm.map_key,
                    COALESCE(d.tile_x,sp.tile_x) AS tile_x,COALESCE(d.tile_y,sp.tile_y) AS tile_y
                FROM birbs b
                JOIN workspaces w ON w.workspace_id=b.workspace_id AND w.retired_at IS NULL
                JOIN states s ON s.workspace_id=b.workspace_id AND s.state_id=b.state_id AND s.deleted_at IS NULL
                JOIN birb_sessions bs ON bs.workspace_id=b.workspace_id AND bs.birb_id=b.birb_id
                JOIN work_spots sp ON sp.workspace_id=b.workspace_id AND sp.birb_id=b.birb_id
                JOIN rooms rm ON rm.workspace_id=sp.workspace_id AND rm.room_id=sp.room_id
                LEFT JOIN destinations d ON d.workspace_id=b.workspace_id AND d.destination_id=b.destination_id
                WHERE b.workspace_id=? AND b.deleted_at IS NULL AND rm.deleted_at IS NULL
                ORDER BY b.created_at,b.birb_id LIMIT 24
                """,CeoStore::publicBirb,owner.workspace());
            JsonArray projected=new JsonArray();
            for(int i=0;i<birds.size();i++) projected.add(birds.get(i).put("id","public-"+(i+1)));
            return new JsonObject().put("available",true).put("birbs",projected);
        });
    }

    private static JsonObject publicBirb(ResultSet r) throws SQLException {
        String state=r.getString("state");
        // Public DTO intentionally excludes ticket data, actual birb IDs, capacities, custom labels and account/workspace identifiers.
        return new JsonObject().put("name",r.getString("name")).put("species",r.getString("breed"))
            .put("colour",r.getString("colour")).put("state",Set.of("ONLINE","AWAY","OFFLINE").contains(state)?state:"CUSTOM")
            .put("connected",r.getBoolean("connected")).put("room",r.getString("map_key"))
            .put("x",r.getInt("tile_x")).put("y",r.getInt("tile_y"));
    }
}
