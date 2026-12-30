package com.tinyceo.platform;

import io.grpc.Status;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;

import java.nio.ByteBuffer;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** A transaction per operation; UUIDs are stored as 16-byte MySQL keys. */
final class Database {
    private final String url;
    private final String user;
    private final String password;
    private final Semaphore transactions = new Semaphore(16, true);

    Database(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    Connection open() throws SQLException {
        Connection connection = DriverManager.getConnection(url, user, password);
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET time_zone = '+00:00'");
            statement.execute("SET SESSION innodb_lock_wait_timeout=5");
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    void migrate() throws Exception {
        try (Connection connection = open();
             Liquibase liquibase = new Liquibase("db/changelog/db.changelog-master.yaml",
                     new ClassLoaderResourceAccessor(),
                     DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            liquibase.update(new Contexts(), new LabelExpression());
        }
    }

    @FunctionalInterface interface Transaction<T> { T run(Connection connection) throws SQLException; }
    @FunctionalInterface interface Row<T> { T read(ResultSet row) throws SQLException; }

    <T> T tx(Transaction<T> task) {
        try {
            if (!transactions.tryAcquire(1, TimeUnit.SECONDS))
                throw Status.RESOURCE_EXHAUSTED.withDescription("Office busy; retry later").asRuntimeException();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw Status.CANCELLED.asRuntimeException();
        }
        try (Connection connection = open()) {
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            try {
                T result = task.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            // Avoid logging SQL parameters or driver exception messages containing input.
            System.err.println("DB transaction failed; SQL state: " + e.getSQLState());
            if ("40001".equals(e.getSQLState()) || e.getErrorCode()==1205)
                throw Status.ABORTED.withDescription("Concurrent operation; retry").asRuntimeException();
            throw Status.INTERNAL.withDescription("Database operation failed").asRuntimeException();
        } finally {
            transactions.release();
        }
    }

    static PreparedStatement prepare(Connection c, String sql, Object... args) throws SQLException {
        PreparedStatement statement = c.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) {
                Object value = args[i];
                if (value instanceof UUID id) statement.setBytes(i + 1, bytes(id));
                else if (value instanceof byte[] data) statement.setBytes(i + 1, data);
                else statement.setObject(i + 1, value);
            }
            return statement;
        } catch (SQLException e) {
            statement.close();
            throw e;
        }
    }

    static int execute(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement s = prepare(c, sql, args)) { return s.executeUpdate(); }
    }

    static <T> List<T> list(Connection c, String sql, Row<T> mapper, Object... args) throws SQLException {
        try (PreparedStatement s = prepare(c, sql, args); ResultSet rows = s.executeQuery()) {
            List<T> result = new ArrayList<>();
            while (rows.next()) result.add(mapper.read(rows));
            return result;
        }
    }

    static <T> T one(Connection c, String sql, Row<T> mapper, Object... args) throws SQLException {
        try (PreparedStatement s = prepare(c, sql, args); ResultSet rows = s.executeQuery()) {
            return rows.next() ? mapper.read(rows) : null;
        }
    }

    static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    static UUID uuid(ResultSet r, String column) throws SQLException {
        byte[] bytes = r.getBytes(column);
        if (bytes == null) return null;
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    static String id(ResultSet r, String column) throws SQLException {
        UUID id = uuid(r, column);
        return id == null ? "" : id.toString();
    }

    static UUID parseId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return id;
        } catch (RuntimeException e) {
            throw Status.INVALID_ARGUMENT.withDescription("Invalid UUID").asRuntimeException();
        }
    }
}
