package com.tinyceo.platform;

import io.vertx.core.Vertx;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.tinyceo.platform.Database.*;

/** Opt-in disposal of explicitly marked, long-expired synthetic guest data. */
final class GuestCleanup {
    private static final int ACCOUNTS_PER_TICK = 5;
    private static final int WORKSPACES_PER_ACCOUNT = 2;
    private static final long PERIOD_MS = 60_000;
    private static final String ELIGIBLE = """
        type='PUBLIC' AND is_demo_guest=TRUE AND google_sub IS NULL
        AND expires_at IS NOT NULL AND expires_at<=TIMESTAMPADD(HOUR,?,UTC_TIMESTAMP(3))
        """;
    // Fixed child tables only. Never remove outbox data without CDC acknowledgement.
    private static final List<String> CHILDREN = List.of("messages","offers","tickets","routing_cursor",
        "channel_capacity","birb_sessions","work_spots","birbs","policies","appearance",
        "destinations","rooms","states");

    private final Database db;
    private final boolean enabled;
    private final int graceHours;
    private final AtomicBoolean running = new AtomicBoolean();

    GuestCleanup(Database db,boolean enabled,int graceHours) {
        if (graceHours<48 || graceHours>168) throw new IllegalArgumentException("Cleanup grace must be 48–168 hours");
        this.db=db;this.enabled=enabled;this.graceHours=graceHours;
    }

    static GuestCleanup configured(Database db) {
        boolean enabled=Boolean.parseBoolean(System.getenv().getOrDefault("ENABLE_GUEST_CLEANUP","false"));
        int hours=Integer.parseInt(System.getenv().getOrDefault("GUEST_CLEANUP_GRACE_HOURS","48"));
        return new GuestCleanup(db,enabled,hours);
    }

    void start(Vertx vertx,ExecutorService executor) {
        if (!enabled) return;
        System.out.println("Synthetic guest cleanup enabled; retention grace hours: "+graceHours);
        vertx.setPeriodic(PERIOD_MS,id->executor.submit(this::maintenanceTick));
    }

    private void maintenanceTick() {
        if (!running.compareAndSet(false,true)) return;
        try {
            var result=cleanupOnce();
            if(result.accounts()>0 || result.workspaces()>0)
                System.out.println("Expired synthetic demo cleanup: "+result.accounts()+" accounts, "+
                    result.workspaces()+" workspaces");
        } catch(RuntimeException failure) {
            // Fail closed and retry next timer. Report aggregates only, never IDs, inputs or tokens.
            System.err.println("Expired demo cleanup deferred: "+failure.getClass().getSimpleName());
        } finally { running.set(false); }
    }

    /** Package-private solely for deterministic tests; still respects disabled mode. */
    Result cleanupOnce() {
        if (!enabled) return new Result(0,0);
        List<UUID> candidates=db.tx(c->list(c,"SELECT account_id FROM accounts WHERE "+ELIGIBLE+
            " ORDER BY expires_at,account_id LIMIT "+ACCOUNTS_PER_TICK,r->uuid(r,"account_id"),-graceHours));
        var result=new Result(0,0);
        for(UUID candidate:candidates) result=result.plus(db.tx(c->cleanupAccount(c,candidate)));
        return result;
    }

    private Result cleanupAccount(Connection c, UUID account) throws SQLException {
        // Same account-first order as session issuance. Re-check type, expiry and marker under lock.
        UUID found=one(c,"SELECT account_id FROM accounts WHERE account_id=? AND "+ELIGIBLE+
            " FOR UPDATE SKIP LOCKED",r->uuid(r,"account_id"),account,-graceHours);
        if(found==null) return new Result(0,0);

        // Lock owned workspaces in a stable order. A concurrent routing transaction either
        // completes first or sees expired/retired/missing workspace and skips it.
        List<UUID> workspaces=list(c,"""
            SELECT workspace_id FROM workspaces WHERE account_id=?
            ORDER BY workspace_id LIMIT %d FOR UPDATE
            """.formatted(WORKSPACES_PER_ACCOUNT),r->uuid(r,"workspace_id"),account);
        if(workspaces.size()>WORKSPACES_PER_ACCOUNT)throw new IllegalStateException("Unexpected cleanup batch");

        // Break circular accounts -> active workspace FK. Expired tokens are already invalid.
        execute(c,"UPDATE accounts SET active_workspace_id=NULL WHERE account_id=? AND "+ELIGIBLE,
            account,-graceHours);
        for(UUID workspace:workspaces) cleanupWorkspace(c,account,workspace);

        Integer remaining=one(c,"SELECT 1 FROM workspaces WHERE account_id=? LIMIT 1",r->r.getInt(1),account);
        if(remaining!=null) return new Result(0,workspaces.size()); // next tick continues
        execute(c,"DELETE FROM sessions WHERE account_id=?",account);
        int deleted=execute(c,"DELETE FROM accounts WHERE account_id=? AND "+ELIGIBLE,account,-graceHours);
        if(deleted!=1)throw new IllegalStateException("Expired demo account deletion rejected");
        return new Result(1,workspaces.size());
    }

    private static void cleanupWorkspace(Connection c,UUID account,UUID workspace) throws SQLException {
        execute(c,"""
            UPDATE workspaces SET retired_at=COALESCE(retired_at,UTC_TIMESTAMP(3))
            WHERE workspace_id=? AND account_id=?
            """,workspace,account);
        // Break the circular tickets -> active offer FK before deleting offers.
        execute(c,"UPDATE tickets SET active_offer_id=NULL WHERE workspace_id=?",workspace);
        for(String table:CHILDREN) execute(c,"DELETE FROM "+table+" WHERE workspace_id=?",workspace);
        execute(c,"DELETE FROM sessions WHERE account_id=? AND workspace_id=?",account,workspace);
        int deleted=execute(c,"DELETE FROM workspaces WHERE workspace_id=? AND account_id=?",
            workspace,account);
        if(deleted!=1)throw new IllegalStateException("Expired demo workspace deletion rejected");
    }

    record Result(int accounts,int workspaces) {
        Result plus(Result other){return new Result(accounts+other.accounts,workspaces+other.workspaces);}
    }
}
