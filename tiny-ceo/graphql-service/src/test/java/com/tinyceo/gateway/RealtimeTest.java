package com.tinyceo.gateway;

import io.vertx.core.Vertx;
import io.vertx.core.http.WebSocketClientOptions;
import io.vertx.core.http.WebSocketConnectOptions;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.ConcurrentHashMap;
import static org.junit.jupiter.api.Assertions.*;

class RealtimeTest {
    @Test void validatesPartitionKeyAndDomainType() {
        String workspace = UUID.randomUUID().toString(), entity = UUID.randomUUID().toString();
        var event = com.tinyceo.contracts.DomainEvent.newBuilder().setEventId(UUID.randomUUID().toString())
            .setWorkspaceId(workspace).setAggregateId(entity).setType("SETTINGS_APPEARANCE_UPDATED").setVersion(1).build();
        assertTrue(Realtime.validRecord("tinyceo.settings", workspace+":"+entity, event));
        assertFalse(Realtime.validRecord("tinyceo.ticket", workspace+":"+entity, event));
        assertFalse(Realtime.validRecord("tinyceo.settings", UUID.randomUUID()+":"+entity, event));
        assertFalse(Realtime.validRecord("tinyceo.settings", workspace+":"+entity, event.toBuilder().setVersion(0).build()));
    }

    @Test void authenticatesAndScopesRealWebSocketFrames() throws Exception {
        String a = "a".repeat(43), b = "b".repeat(43);
        String wa = UUID.randomUUID().toString(), wb = UUID.randomUUID().toString();
        var sessions = new ConcurrentHashMap<String, String>();
        sessions.put(a, wa); sessions.put(b, wb);
        var vertx = Vertx.vertx();
        var realtime = new Realtime(vertx, "http://localhost", sessions::get);
        realtime.setReady(true);
        var server = vertx.createHttpServer().webSocketHandshakeHandler(realtime::upgrade)
            .requestHandler(req -> req.response().setStatusCode(404).end())
            .listen(0).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        var client = vertx.createWebSocketClient(new WebSocketClientOptions().setConnectTimeout(2000));
        try {
            java.util.function.BiFunction<String, String, WebSocketConnectOptions> options = (token, origin) ->
                new WebSocketConnectOptions().setHost("localhost").setPort(server.actualPort()).setURI("/events")
                    .addHeader("Origin", origin).addHeader("Cookie", "tiny_office=" + token);
            assertThrows(ExecutionException.class, () -> client.connect(options.apply(a,"https://wrong.example"))
                .toCompletionStage().toCompletableFuture().get(5,TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> client.connect(options.apply("x".repeat(43),"http://localhost"))
                .toCompletionStage().toCompletableFuture().get(5,TimeUnit.SECONDS));

            var first = client.connect(options.apply(a,"http://localhost")).toCompletionStage().toCompletableFuture().get(5,TimeUnit.SECONDS);
            var second = client.connect(options.apply(b,"http://localhost")).toCompletionStage().toCompletableFuture().get(5,TimeUnit.SECONDS);
            var firstMessage = new CompletableFuture<String>();
            var secondMessage = new CompletableFuture<String>();
            first.textMessageHandler(firstMessage::complete);
            second.textMessageHandler(secondMessage::complete);
            // Wait for server-side completion of both handshake callbacks before publishing.
            Thread.sleep(200);
            realtime.publish(Set.of(wa));
            assertEquals(Realtime.INVALIDATION, firstMessage.get(5,TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> secondMessage.get(500, TimeUnit.MILLISECONDS));

            var closed = new CompletableFuture<Void>();
            first.closeHandler(closed::complete);
            sessions.remove(a);
            realtime.publish(Set.of(wa, wb));
            assertEquals(Realtime.INVALIDATION, secondMessage.get(5, TimeUnit.SECONDS));
            closed.get(5, TimeUnit.SECONDS); // revoked session gets no future notification
            second.close();
        } finally {
            realtime.close();
            client.close();
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }
}
