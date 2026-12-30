package com.tinyceo.platform;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import static com.tinyceo.platform.Database.execute;

/** Persisted automatic retries are bounded within each genuinely improved eligibility epoch. */
final class OfferRetry {
    static final int MAX_ATTEMPTS = 3;
    private OfferRetry() {}

    static void eligibilityImproved(Connection connection, UUID workspace, String channel) throws SQLException {
        execute(connection,"""
            UPDATE routing_cursor
            SET eligibility_version=eligibility_version+1,wake_version=wake_version+1
            WHERE workspace_id=? AND channel=?
            """,workspace,channel);
    }

    // Wake on an actual eligibility increase, never on heartbeat, attachment or mere state revision.
    static Eligibility eligibility(Connection connection, UUID workspace, UUID birb) throws SQLException {
        return new Eligibility(TicketStore.eligible(connection,workspace,birb,"CHAT"),
            TicketStore.eligible(connection,workspace,birb,"EMAIL"));
    }

    static void wakeImprovements(Connection connection, UUID workspace, UUID birb, Eligibility before) throws SQLException {
        Eligibility after=eligibility(connection,workspace,birb);
        if (!before.chat() && after.chat()) eligibilityImproved(connection,workspace,"CHAT");
        if (!before.email() && after.email()) eligibilityImproved(connection,workspace,"EMAIL");
    }

    record Eligibility(boolean chat, boolean email) {}
}
