package com.tinyceo.platform;

import io.grpc.Status;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import static com.tinyceo.platform.Database.one;

/** Hard resource ceilings; count checks and creation run in the same transaction. */
record GuestLimits(int activeGuests, int retainedGuests, int sessionsPerAccount) {
    GuestLimits {
        if (activeGuests < 1 || retainedGuests < activeGuests || sessionsPerAccount < 2)
            throw new IllegalArgumentException("Invalid guest limits");
    }

    static GuestLimits configured() {
        return new GuestLimits(limit("MAX_ACTIVE_GUESTS", 50),
            limit("MAX_RETAINED_GUESTS", 250), limit("MAX_GUEST_SESSIONS", 8));
    }

    private static int limit(String key, int fallback) {
        return Integer.parseInt(System.getenv().getOrDefault(key, Integer.toString(fallback)));
    }

    void reserveGuest(Connection connection) throws SQLException {
        // A schema-scoped named lock, held until the non-pooled JDBC connection closes
        // after commit/rollback. A future pooled implementation MUST explicitly release it.
        Integer acquired = one(connection,
            "SELECT GET_LOCK(SHA2(CONCAT(DATABASE(), ':tinyceo_guest_limit'),256),2)",
            row -> row.getInt(1));
        if (acquired == null || acquired != 1) exhausted("Guest admission busy. Try again later.");
        long retained = one(connection, "SELECT COUNT(*) FROM accounts WHERE type='PUBLIC'",
            row -> row.getLong(1));
        long active = one(connection, """
            SELECT COUNT(*) FROM accounts WHERE type='PUBLIC'
            AND (expires_at IS NULL OR expires_at>UTC_TIMESTAMP(3))
            """, row -> row.getLong(1));
        if (active >= activeGuests || retained >= retainedGuests)
            exhausted("Demo guest capacity reached. Try again later.");
    }

    // Serialize issuance for the account: a burst cannot pass the count check concurrently.
    void reserveSession(Connection connection, UUID account) throws SQLException {
        Integer found = one(connection, "SELECT 1 FROM accounts WHERE account_id=? FOR UPDATE",
            row -> row.getInt(1), account);
        if (found == null) throw Status.UNAUTHENTICATED.asRuntimeException();
        long total = one(connection, "SELECT COUNT(*) FROM sessions WHERE account_id=?",
            row -> row.getLong(1), account);
        if (total >= sessionsPerAccount)
            exhausted("Demo session limit reached. Resume an existing session.");
    }

    private static void exhausted(String message) {
        throw Status.RESOURCE_EXHAUSTED.withDescription(message).asRuntimeException();
    }
}
