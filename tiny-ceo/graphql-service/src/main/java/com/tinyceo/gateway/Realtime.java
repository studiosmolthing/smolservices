package com.tinyceo.gateway;

import com.tinyceo.contracts.DomainEvent;
import com.tinyceo.contracts.Empty;
import com.tinyceo.contracts.OfficeRpcGrpc;
import io.grpc.Channel;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import io.vertx.core.Context;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.ServerWebSocket;
import io.vertx.core.http.ServerWebSocketHandshake;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Private CDC invalidation stream. Clients receive no data; GraphQL is authoritative. */
final class Realtime implements AutoCloseable {
    static final String INVALIDATION = "{\"type\":\"office_changed\"}";
    private static final List<String> TOPICS = List.of("tinyceo.birb", "tinyceo.ticket", "tinyceo.settings");
    private static final int MAX_SOCKETS = 64, PER_SESSION = 3;
    private final Vertx vertx;
    private final String origin;
    private final Function<String, String> resolve;
    private final Set<Connection> sockets = ConcurrentHashMap.newKeySet();
    private final Map<String, Integer> reservations = new HashMap<>();
    private int total;
    private volatile boolean ready, closed;
    private Thread thread;

    Realtime(Vertx vertx, Channel channel, String origin, String brokers) {
        this(vertx, origin, token -> {
            var metadata = new Metadata();
            metadata.put(Metadata.Key.of("x-tiny-session", Metadata.ASCII_STRING_MARSHALLER), token);
            return OfficeRpcGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata))
                .withDeadlineAfter(2, TimeUnit.SECONDS)
                .resolveOfficeSession(Empty.getDefaultInstance()).getWorkspaceId();
        });
        if (brokers != null && !brokers.isBlank()) {
            thread = new Thread(() -> consume(brokers), "office-cdc-invalidation");
            thread.setDaemon(true);
            thread.start();
        }
    }

    // Separate constructor allows tests to exercise real handshakes and fan-out with a fake private resolver.
    Realtime(Vertx vertx, String origin, Function<String, String> resolve) {
        this.vertx = vertx;
        this.origin = origin;
        this.resolve = resolve;
    }

    void setReady(boolean value) { ready = value; }

    void upgrade(ServerWebSocketHandshake handshake) {
        if (!"/events".equals(handshake.uri()) ||
            !GatewayMain.isSameOrigin(handshake.headers().get("Origin"), handshake.headers().get("Host"), origin)) {
            handshake.reject(403);
            return;
        }
        if (!ready || closed) { handshake.reject(503); return; }
        String token = GatewayMain.cookie(String.join("; ", handshake.headers().getAll("Cookie")), "tiny_office");
        if (token == null) { handshake.reject(401); return; }
        if (!reserve(token)) { handshake.reject(429); return; }
        vertx.executeBlocking(() -> verifiedWorkspace(token), false).onComplete(result -> {
            if (result.failed() || result.result() == null || closed) {
                release(token);
                handshake.reject(401);
                return;
            }
            handshake.accept().onComplete(accepted -> {
                if (accepted.failed()) { release(token); return; }
                var connection = new Connection(token, result.result(), accepted.result(), Vertx.currentContext());
                sockets.add(connection);
                connection.start();
                if (closed) connection.stop();
            });
        });
    }

    private String verifiedWorkspace(String token) {
        try {
            String workspace = resolve.apply(token);
            return UUID.fromString(workspace).toString().equals(workspace) ? workspace : null;
        } catch (RuntimeException e) { return null; }
    }

    private synchronized boolean reserve(String token) {
        int n = reservations.getOrDefault(token, 0);
        if (total >= MAX_SOCKETS || n >= PER_SESSION) return false;
        reservations.put(token, n + 1); total++;
        return true;
    }

    private synchronized void release(String token) {
        int n = reservations.getOrDefault(token, 0);
        if (n <= 1) reservations.remove(token); else reservations.put(token, n - 1);
        if (n > 0) total--;
    }

    void publish(Set<String> workspaces) {
        // Other workspaces cause no frame and no session lookup on this connection.
        for (var connection : sockets) {
            if (workspaces.contains(connection.workspace)) connection.notifyChanged();
        }
    }

    private final class Connection {
        final String token, workspace;
        final ServerWebSocket socket;
        final Context context;
        final AtomicBoolean queued = new AtomicBoolean();
        final AtomicBoolean released = new AtomicBoolean();
        long timer;
        long lastPong = System.nanoTime();

        Connection(String token, String workspace, ServerWebSocket socket, Context context) {
            this.token=token; this.workspace=workspace; this.socket=socket; this.context=context;
        }

        void start() {
            socket.closeHandler(v -> cleanup());
            socket.exceptionHandler(e -> stop());
            socket.textMessageHandler(ignored -> stop());
            socket.binaryMessageHandler(ignored -> stop());
            socket.pongHandler(ignored -> lastPong = System.nanoTime());
            timer = vertx.setPeriodic(15_000, id -> {
                if (System.nanoTime() - lastPong > TimeUnit.SECONDS.toNanos(40)) { stop(); return; }
                // Periodic revalidation closes expired or replaced guest/CEO sessions without waiting for data.
                vertx.executeBlocking(() -> verifiedWorkspace(token), false).onComplete(result -> {
                    if (released.get()) return;
                    if (result.failed() || !workspace.equals(result.result())) { stop(); return; }
                    socket.writePing(Buffer.buffer("alive")).onFailure(e -> stop());
                });
            });
        }

        void notifyChanged() {
            // Coalesce only this session's updates; no unbounded queue or global broadcast.
            if (released.get() || !queued.compareAndSet(false, true)) return;
            context.runOnContext(v -> vertx.setTimer(200, id -> {
                if (released.get()) { queued.set(false); return; }
                vertx.executeBlocking(() -> verifiedWorkspace(token), false).onComplete(result -> {
                    queued.set(false);
                    if (released.get()) return;
                    if (result.failed() || !workspace.equals(result.result()) || socket.writeQueueFull()) {
                        stop(); return;
                    }
                    socket.writeTextMessage(INVALIDATION).onFailure(e -> stop());
                });
            }));
        }

        void stop() {
            cleanup();
            if (!socket.isClosed()) socket.close((short)1008, "Connection closed");
        }

        void cleanup() {
            if (!released.compareAndSet(false, true)) return;
            sockets.remove(this);
            vertx.cancelTimer(timer);
            release(token);
        }
    }

    private void consume(String brokers) {
        // All gateway replicas must see all new changes; this is deliberately NOT a routing consumer group.
        // No commits or replay: GraphQL polling repairs gaps during restart or disconnection.
        Map<String, Object> config = Map.of(
            ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers,
            ConsumerConfig.GROUP_ID_CONFIG, "tinyceo-ws-" + UUID.randomUUID(),
            ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
            ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest",
            ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed",
            ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 200,
            ConsumerConfig.FETCH_MAX_BYTES_CONFIG, 1_048_576,
            ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, 262_144);
        while (!closed) {
            try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new ByteArrayDeserializer())) {
                consumer.subscribe(TOPICS);
                Set<TopicPartition> initialized = Set.of();
                while (!closed) {
                    var batch = consumer.poll(Duration.ofMillis(500));
                    Set<TopicPartition> assigned = consumer.assignment();
                    if (!assigned.equals(initialized)) {
                        ready = false;
                        // Do not accept sockets before initial offsets (latest) are actually resolved.
                        for (var partition : assigned) consumer.position(partition, Duration.ofSeconds(2));
                        initialized = Set.copyOf(assigned);
                    }
                    ready = !initialized.isEmpty();
                    Set<String> workspaces = new HashSet<>();
                    for (var record : batch) {
                        try {
                            if (record.value() == null || record.value().length > 4096) continue;
                            var event = DomainEvent.parseFrom(record.value());
                            if (validRecord(record.topic(), record.key(), event))
                                workspaces.add(event.getWorkspaceId());
                        } catch (Exception invalid) { /* invalidation is optional; never log raw messages */ }
                    }
                    publish(workspaces);
                }
            } catch (RuntimeException failed) {
                ready = false;
                try { Thread.sleep(3000); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); return; }
            }
        }
    }

    static boolean validRecord(String topic, String key, DomainEvent event) {
        try {
            String workspace = UUID.fromString(event.getWorkspaceId()).toString();
            String aggregate = UUID.fromString(event.getAggregateId()).toString();
            String eventId = UUID.fromString(event.getEventId()).toString();
            if (!workspace.equals(event.getWorkspaceId()) || !aggregate.equals(event.getAggregateId()) ||
                !eventId.equals(event.getEventId()) || !Objects.equals(key, workspace + ":" + aggregate) ||
                event.getVersion() < 1 || !event.getType().matches("[A-Z][A-Z0-9_]{1,79}")) return false;
            return switch (topic) {
                case "tinyceo.birb" -> event.getType().startsWith("BIRB_");
                case "tinyceo.settings" -> event.getType().startsWith("SETTINGS_");
                case "tinyceo.ticket" -> event.getType().startsWith("TICKET_") ||
                    event.getType().startsWith("OFFER_") || event.getType().startsWith("MESSAGE_");
                default -> false;
            };
        } catch (RuntimeException invalid) { return false; }
    }

    @Override public void close() {
        closed = true; ready = false;
        if (thread != null) thread.interrupt();
        for (var connection : sockets) connection.context.runOnContext(v -> connection.stop());
    }
}
