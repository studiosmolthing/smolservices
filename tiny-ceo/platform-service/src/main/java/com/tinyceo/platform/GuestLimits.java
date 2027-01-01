package com.tinyceo.platform;

import io.grpc.Status;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import static com.tinyceo.platform.Database.one;

/** Hard resource ceilings; count checks and creation run in the same transaction. */
record GuestLimits(int activeGuests, int retainedGuests, int sessionsPerAccount, int outboxAdmissionWatermark) {
    private static final int DEFAULT_OUTBOX_WATERMARK = 50_000;

    GuestLimits(int activeGuests, int retainedGuests, int sessionsPerAccount) {
        this(activeGuests, retainedGuests, sessionsPerAccount, DEFAULT_OUTBOX_WATERMARK);
    }

    GuestLimits {
        if (activeGuests < 1 || retainedGuests < activeGuests || sessionsPerAccount < 2
                || outboxAdmissionWatermark < 1 || outboxAdmissionWatermark > 1_000_000)
            throw new IllegalArgumentException("Invalid guest limits");
    }

    static GuestLimits configured() {
        return new GuestLimits(limit("MAX_ACTIVE_GUESTS", 50),
            limit("MAX_RETAINED_GUESTS", 250), limit("MAX_GUEST_SESSIONS", 8),
            limit("OUTBOX_ADMISSION_WATERMARK", DEFAULT_OUTBOX_WATERMARK));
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

        // A soft storage watermark: stop admitting brand-new guests as the backlog grows.
        // Do not block existing work or worker recovery: either could prevent draining events.
        // LIMIT bounds the scan even if an older deployment already accumulated many rows.
        long outbox = one(connection, """
            SELECT COUNT(*) FROM (SELECT event_id FROM event_outbox LIMIT %d) AS backlog
            """.formatted(outboxAdmissionWatermark), row -> row.getLong(1));
        if (outbox >= outboxAdmissionWatermark)
            exhausted("Demo storage capacity reached. Try again later.");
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
