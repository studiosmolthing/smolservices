package com.tinyceo.platform;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.DriverManager;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SchemaTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+")
    void migrateFreshDatabaseAndReapply() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("DB_TEST_URL"),
                System.getenv("DB_TEST_USER"), System.getenv("DB_TEST_PASSWORD"))) {
            var database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase("db/changelog/db.changelog-master.yaml",
                    new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
                liquibase.update(new Contexts(), new LabelExpression());
                var names = new HashSet<String>();
                try (var result = connection.getMetaData().getTables(connection.getCatalog(), null, "%", new String[]{"TABLE"})) {
                    while (result.next()) names.add(result.getString("TABLE_NAME").toLowerCase());
                }
                assertTrue(names.containsAll(Set.of("accounts", "workspaces", "sessions", "rooms",
                        "states", "destinations", "birbs", "work_spots", "birb_sessions", "policies",
                        "appearance", "tickets", "messages", "offers", "channel_capacity",
                        "routing_cursor", "event_outbox", "event_outbox_ack")), names.toString());
                try (var statement = connection.createStatement();
                     var result = statement.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.table_constraints " +
                        "WHERE constraint_schema = DATABASE() AND table_name = 'channel_capacity' " +
                        "AND constraint_name = 'ck_capacity' AND constraint_type = 'CHECK'")) {
                    assertTrue(result.next());
                    assertEquals(1, result.getInt(1));
                }
            }
        }
    }
}
