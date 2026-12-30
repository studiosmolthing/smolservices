package com.tinyceo.platform;

import io.grpc.Status;
import com.tinyceo.telemetry.Metrics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

import static com.tinyceo.platform.Database.*;

/** Private demo identities. A browser's office and customer roles share only its own workspace. */
final class Access {
    static final String OFFICE = "OFFICE";
    static final String CUSTOMER = "CUSTOMER";
    static final String OFFICE_COOKIE = "tiny_office";
    static final String CUSTOMER_COOKIE = "tiny_customer";
    static final int SESSION_SECONDS = 86_400;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Database db;
    private final GuestLimits limits;

    record Actor(UUID account, UUID workspace) { }
    record Session(String token, Actor actor) { }

    Access(Database db) { this(db, GuestLimits.configured()); }

    Access(Database db, GuestLimits limits) { this.db = db; this.limits = limits; }

    private record GuestAdmission(Session session,boolean created) {}

    Session guest(String current) {
        GuestAdmission admission=db.tx(c -> {
            Actor existing = lookup(c, current, OFFICE);
            if (existing != null) return new GuestAdmission(new Session(current, existing),false);

            limits.reserveGuest(c);
            UUID account = UUID.randomUUID(), workspace = UUID.randomUUID();
            execute(c, "INSERT INTO accounts(account_id,type,is_demo_guest,expires_at) VALUES (?, 'PUBLIC', TRUE, DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 DAY))", account);
            execute(c, "INSERT INTO workspaces(workspace_id,account_id,generation) VALUES (?,?,1)", workspace, account);
            execute(c, "UPDATE accounts SET active_workspace_id=? WHERE account_id=?", workspace, account);
            seed(c, workspace);
            return new GuestAdmission(new Session(issue(c, account, workspace, OFFICE), new Actor(account, workspace)),true);
        });
        Metrics.INSTANCE.increment(Metrics.Counter.OFFICE_BOOTSTRAPS);
        if(admission.created())Metrics.INSTANCE.increment(Metrics.Counter.GUEST_ADMISSIONS);
        return admission.session();
    }

    /** One reset per synthetic Public account; keep the old workspace retired for retention cleanup. */
    Session resetGuest(String token) {
        return db.tx(c->{
            Actor before=require(c,token,OFFICE);
            // Lock account first, matching customer-session issuance and guest cleanup.
            Boolean eligible=one(c,"""
                SELECT type='PUBLIC' AND is_demo_guest AND google_sub IS NULL
                FROM accounts WHERE account_id=? FOR UPDATE
                """,r->r.getBoolean(1),before.account());
            if(!Boolean.TRUE.equals(eligible))
                throw Status.PERMISSION_DENIED.withDescription("Only demo guests can reset").asRuntimeException();
            if(!before.equals(lookup(c,token,OFFICE)))
                throw Status.UNAUTHENTICATED.withDescription("Session expired or missing").asRuntimeException();
            lockWorkspace(c,before.workspace());
            long generation=one(c,"SELECT generation FROM workspaces WHERE workspace_id=?",
                r->r.getLong(1),before.workspace());
            long workspaces=one(c,"SELECT COUNT(*) FROM workspaces WHERE account_id=?",r->r.getLong(1),before.account());
            long sessions=one(c,"SELECT COUNT(*) FROM sessions WHERE account_id=?",r->r.getLong(1),before.account());
            // Reserve both new office and customer roles without weakening the lifetime session ceiling.
            if(generation!=1 || workspaces>=2 || sessions>limits.sessionsPerAccount()-2)
                throw Status.RESOURCE_EXHAUSTED.withDescription("Demo reset limit reached").asRuntimeException();
            UUID fresh=UUID.randomUUID();
            execute(c,"UPDATE workspaces SET retired_at=UTC_TIMESTAMP(3) WHERE workspace_id=?",before.workspace());
            execute(c,"UPDATE sessions SET revoked_at=UTC_TIMESTAMP(3) WHERE account_id=? AND workspace_id=? AND revoked_at IS NULL",
                before.account(),before.workspace());
            execute(c,"INSERT INTO workspaces(workspace_id,account_id,generation,replaces_workspace_id) VALUES (?,?,?,?)",
                fresh,before.account(),generation+1,before.workspace());
            seed(c,fresh);
            execute(c,"UPDATE accounts SET active_workspace_id=? WHERE account_id=?",fresh,before.account());
            return new Session(issue(c,before.account(),fresh,OFFICE),new Actor(before.account(),fresh));
        });
    }

    Session customer(String officeToken, String current) {
        return db.tx(c -> {
            Actor office = require(c, officeToken, OFFICE);
            Actor customer = lookup(c, current, CUSTOMER);
            if (office.equals(customer)) return new Session(current, office);
            limits.reserveSession(c, office.account());
            // Revalidate after obtaining the account lock: expiry/reset must not mint new sessions.
            if (!office.equals(lookup(c, officeToken, OFFICE)))
                throw Status.UNAUTHENTICATED.withDescription("Session expired or missing").asRuntimeException();
            return new Session(issue(c, office.account(), office.workspace(), CUSTOMER), office);
        });
    }

    static Actor require(Connection c, String token, String scope) throws SQLException {
        Actor actor = lookup(c, token, scope);
        if (actor == null) throw Status.UNAUTHENTICATED.withDescription("Session expired or missing").asRuntimeException();
        return actor;
    }

    static Actor lookup(Connection c, String token, String scope) throws SQLException {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return null;
        return one(c, """
            SELECT s.account_id, s.workspace_id FROM sessions s
            JOIN accounts a ON a.account_id=s.account_id AND a.active_workspace_id=s.workspace_id
            JOIN workspaces w ON w.workspace_id=s.workspace_id AND w.account_id=a.account_id
            WHERE s.token_hash=? AND s.scope=? AND s.revoked_at IS NULL
              AND s.expires_at>UTC_TIMESTAMP(3) AND w.retired_at IS NULL
              AND (a.expires_at IS NULL OR a.expires_at>UTC_TIMESTAMP(3))
            """, r -> new Actor(uuid(r,"account_id"),uuid(r,"workspace_id")), digest(token),scope);
    }

    static void lockWorkspace(Connection c, UUID workspace) throws SQLException {
        if (!lockLiveWorkspace(c,workspace))
            throw Status.NOT_FOUND.withDescription("Workspace unavailable").asRuntimeException();
    }

    /** Revalidate a preselected workspace under its write lock; cleanup/reset can race selection. */
    static boolean lockLiveWorkspace(Connection c,UUID workspace) throws SQLException {
        UUID found=one(c,"""
            SELECT workspace_id FROM workspaces WHERE workspace_id=? AND retired_at IS NULL FOR UPDATE
            """,r->uuid(r,"workspace_id"),workspace);
        if(found==null)return false;
        Integer live=one(c,"""
            SELECT 1 FROM workspaces w JOIN accounts a ON a.account_id=w.account_id
            WHERE w.workspace_id=? AND a.active_workspace_id=w.workspace_id AND w.retired_at IS NULL
            AND (a.expires_at IS NULL OR a.expires_at>UTC_TIMESTAMP(3))
            """,r->r.getInt(1),workspace);
        return live!=null;
    }

    static String issue(Connection c, UUID account, UUID workspace, String scope) throws SQLException {
        byte[] entropy = new byte[32];
        RANDOM.nextBytes(entropy);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        execute(c, """
            INSERT INTO sessions(session_id,account_id,scope,workspace_id,token_hash,expires_at)
            VALUES (?,?,?,?,?, DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 1 DAY))
            """, UUID.randomUUID(),account,scope,workspace,digest(token));
        return token;
    }

    static byte[] digest(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    static void requireHash(byte[] given, String... fields) {
        if (!Arrays.equals(given, digest(fields)))
            throw Status.ALREADY_EXISTS.withDescription("Request ID already has different content").asRuntimeException();
    }

    static void seed(Connection c, UUID workspace) throws SQLException {
        UUID offline = UUID.randomUUID();
        execute(c, """
            INSERT INTO states(workspace_id,state_id,name,colour,action_key,destination_kind,is_core,chat_eligible,email_eligible)
            VALUES (?,?, 'ONLINE','#68A878','WORK','DESK',TRUE,TRUE,TRUE),
                   (?,?, 'AWAY','#C69F54','BREAK','COFFEE',TRUE,FALSE,TRUE),
                   (?,?, 'OFFLINE','#8296AA','REST','SOFA',TRUE,FALSE,FALSE)
            """, workspace,UUID.randomUUID(),workspace,UUID.randomUUID(),workspace,offline);
        execute(c, "INSERT INTO policies(workspace_id,idle_state_id,disconnect_state_id) VALUES (?,?,?)",workspace,offline,offline);
        execute(c, "INSERT INTO appearance(workspace_id) VALUES (?)",workspace);
        execute(c, "INSERT INTO routing_cursor(workspace_id,channel) VALUES (?,'CHAT'),(?,'EMAIL')",workspace,workspace);
        addRoom(c, workspace, "hq", "Headquarters");
    }

    static UUID addRoom(Connection c, UUID workspace, String key, String name) throws SQLException {
        UUID room = UUID.randomUUID();
        execute(c, "INSERT INTO rooms(workspace_id,room_id,name,map_key) VALUES (?,?,?,?)",workspace,room,name,key);
        int[][] desks = switch (key) {
            case "annex" -> new int[][]{{6,7},{12,7},{18,7},{6,15},{12,15},{18,15},{13,23},{19,23}};
            case "studio" -> new int[][]{{16,7},{22,7},{28,7},{16,15},{22,15},{28,15},{16,23},{22,23}};
            default -> new int[][]{{13,7},{19,7},{25,7},{13,15},{19,15},{25,15},{33,7},{33,12}};
        };
        for (int i = 0; i < desks.length; i++) {
            execute(c, "INSERT INTO work_spots(workspace_id,spot_id,room_id,kind,tile_x,tile_y) VALUES (?,?,?,?,?,?)",
                workspace,UUID.randomUUID(),room,i<6?"DESK":"STANDING",desks[i][0],desks[i][1]);
        }
        int[][] coffee = key.equals("annex") ? new int[][]{{29,6},{32,6}} : new int[][]{{4,6},{7,6}};
        int[][] sofa = key.equals("annex") ? new int[][]{{29,12},{31,12}} : new int[][]{{3,12},{5,12}};
        addDestinations(c, workspace, room, "COFFEE", "BREAK", coffee);
        addDestinations(c, workspace, room, "SOFA", "REST", sofa);
        return room;
    }
    private static void addDestinations(Connection c, UUID workspace, UUID room, String kind,
                                        String action, int[][] slots) throws SQLException {
        for (int[] slot : slots)
            execute(c, """
                INSERT INTO destinations(workspace_id,destination_id,room_id,kind,action_key,tile_x,tile_y,max_occupancy)
                VALUES (?,?,?,?,?,?,?,1)
                """, workspace,UUID.randomUUID(),room,kind,action,slot[0],slot[1]);
    }
}
