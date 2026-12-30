package com.tinyceo.platform;

import com.tinyceo.contracts.Birb;
import com.tinyceo.contracts.ChatMessage;
import com.tinyceo.contracts.Snapshot;
import com.tinyceo.contracts.Ticket;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class RestApiTest {
    private static final String API = "/api/v1";
    private static final String BIRB = UUID.randomUUID().toString();
    private static final String TICKET = UUID.randomUUID().toString();
    private static final String MESSAGE = UUID.randomUUID().toString();
    private static final String OFFER = UUID.randomUUID().toString();

    @Test void requestMappingPreservesIdentityAndExactVersions() {
        var recruit = RestApi.recruitRequest(recruit(BIRB));
        assertEquals(BIRB, recruit.getBirbId());
        assertEquals("Lulu", recruit.getName());
        assertEquals("cockatiel", recruit.getSpecies());
        assertEquals("lutino", recruit.getColour());

        var state = RestApi.stateRequest(BIRB, new JsonObject().put("state", "ONLINE")
            .put("version", "9007199254740993"));
        assertEquals(9007199254740993L, state.getExpectedVersion());
        assertEquals(BIRB, state.getBirbId());
        assertEquals("ONLINE", state.getState());

        var ticket = RestApi.ticketRequest(ticket(TICKET, MESSAGE));
        assertEquals(TICKET, ticket.getTicketId());
        assertEquals(MESSAGE, ticket.getFirstMessageId());
        assertEquals("CHAT", ticket.getChannel());
        assertEquals("Visitor", ticket.getCustomerName());
        assertEquals("demo@example.test", ticket.getCustomerEmail());
        assertEquals("Seeds", ticket.getSubject());
        assertEquals("Where are the seeds?", ticket.getMessage());

        var offer = RestApi.offerRequest(TICKET, new JsonObject().put("offerId", OFFER).put("version", "2"));
        assertEquals(TICKET, offer.getTicketId());
        assertEquals(OFFER, offer.getOfferId());
        assertEquals(2, offer.getExpectedVersion());

        var reply = RestApi.replyRequest(TICKET, new JsonObject().put("messageId", MESSAGE)
            .put("birbId", BIRB).put("body", "Here!"));
        assertEquals(TICKET, reply.getTicketId());
        assertEquals(MESSAGE, reply.getMessageId());
        assertEquals(BIRB, reply.getBirbId());
        assertEquals("Here!", reply.getBody());
        assertEquals(3, RestApi.closeRequest(TICKET, new JsonObject().put("version", "3")).getExpectedVersion());
    }

    @Test void invalidOrAmbiguousPayloadsRejectedBeforeStore() {
        assertInvalid(() -> RestApi.recruitRequest(recruit(BIRB).put("workspaceId", UUID.randomUUID().toString())));
        assertInvalid(() -> RestApi.recruitRequest(recruit("invalid")));
        assertInvalid(() -> RestApi.recruitRequest(recruit(BIRB).put("name", 42)));
        assertInvalid(() -> RestApi.ticketRequest(new JsonObject()));
        assertInvalid(() -> RestApi.closeRequest(TICKET, new JsonObject().put("version", 1)));
        for (String version : new String[]{"0", "-1", "01", "+1", "1e3", "9223372036854775808"}) {
            assertInvalid(() -> RestApi.closeRequest(TICKET, new JsonObject().put("version", version)));
        }
    }

    @Test void responseMappingHasOnlyContractFieldsAndStringVersions() {
        Birb b = Birb.newBuilder().setId(BIRB).setName("Lulu").setSpecies("cockatiel").setColour("lutino")
            .setState("ONLINE").setConnected(true).setRoom("hq").setX(13).setY(7)
            .setVersion(9007199254740993L).setChatMax(5).setEmailMax(5).setChatUsed(1).build();
        Ticket t = Ticket.newBuilder().setId(TICKET).setChannel("CHAT").setStatus("NEW").setRoutingPhase("OFFERED")
            .setSubject("Seeds").setOfferId(OFFER).setOfferedBirbId(BIRB).setVersion(2)
            .addMessages(ChatMessage.newBuilder().setId(MESSAGE).setSender("CUSTOMER").setBody("Seeds?")).build();
        JsonObject result = RestApi.snapshot(Snapshot.newBuilder().addBirbs(b).addTickets(t).build());
        assertEquals(Set.of("birbs", "tickets"), result.fieldNames());

        JsonObject bird = result.getJsonArray("birbs").getJsonObject(0);
        assertEquals(Set.of("id", "name", "species", "colour", "state", "connected", "room", "x", "y",
            "version", "chatUsed", "emailUsed", "chatMax", "emailMax"), bird.fieldNames());
        assertEquals("9007199254740993", bird.getValue("version"));
        assertEquals(1, bird.getInteger("chatUsed"));

        JsonObject ticket = result.getJsonArray("tickets").getJsonObject(0);
        assertEquals(Set.of("id", "channel", "status", "routingPhase", "subject", "birbId",
            "offerId", "offeredBirbId", "version", "messages"), ticket.fieldNames());
        assertEquals("", ticket.getString("birbId"));
        assertEquals(OFFER, ticket.getString("offerId"));
        assertEquals("2", ticket.getValue("version"));
        assertEquals(Set.of("id", "sender", "body"), ticket.getJsonArray("messages").getJsonObject(0).fieldNames());
    }

    @Test void httpGuardsFailClosedWithoutDatabaseAccess() throws Exception {
        // No actual database is needed: all these requests must be rejected at HTTP/body boundaries.
        try (Preview preview = new Preview(new Database("jdbc:invalid:", "", ""))) {
            var origin = preview.origin;
            var token = Access.OFFICE_COOKIE + "=" + "a".repeat(43);
            var wrongRole = Access.CUSTOMER_COOKIE + "=" + "a".repeat(43);
            var validBody = recruit(BIRB).encode();

            assertEquals(401, preview.send("GET", "/office", null, null, null, null).statusCode());
            assertEquals(403, preview.send("POST", "/birbs", validBody, token, "https://unrelated.invalid", "1").statusCode());
            assertEquals(403, preview.send("POST", "/birbs", validBody, token, origin, null).statusCode());
            assertEquals(403, preview.send("POST", "/birbs", null, token, origin, "1").statusCode());
            assertEquals(401, preview.send("POST", "/tickets", ticket(TICKET, MESSAGE).encode(), token, origin, "1").statusCode());
            assertEquals(401, preview.send("POST", "/birbs", validBody, wrongRole, origin, "1").statusCode());
            assertEquals(401, preview.send("POST", "/birbs", validBody, token + "; " + token, origin, "1").statusCode());
            assertEquals(400, preview.send("POST", "/birbs", "{", token, origin, "1").statusCode());
            assertEquals(400, preview.send("POST", "/birbs", "[]", token, origin, "1").statusCode());
            assertEquals(400, preview.send("POST", "/birbs", "{}", token, origin, "1").statusCode());
            assertEquals(400, preview.send("PATCH", "/birbs/" + BIRB + "/state", "{\"state\":\"ONLINE\",\"version\":1}", token, origin, "1").statusCode());
            assertEquals(413, preview.send("POST", "/birbs", "{\"name\":\"" + "A".repeat(20_000) + "\"}", token, origin, "1").statusCode());
            var response = preview.send("GET", "/not-a-route", null, null, null, null);
            assertEquals(404, response.statusCode());
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
            assertTrue(new JsonObject(response.body()).containsKey("error"));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+")
    void httpTicketLifecycleUsesExistingMySqlStateAndRoleIsolation() throws Exception {
        Database database = new Database(System.getenv("DB_TEST_URL"), System.getenv("DB_TEST_USER"), System.getenv("DB_TEST_PASSWORD"));
        database.migrate();
        String birdId = UUID.randomUUID().toString(), ticketId = UUID.randomUUID().toString(), messageId = UUID.randomUUID().toString();
        try (Preview owner = new Preview(database); Preview visitor = new Preview(database)) {
            owner.ok("POST", "/guest-sessions", new JsonObject());
            owner.ok("POST", "/customer-sessions", new JsonObject());
            visitor.ok("POST", "/guest-sessions", new JsonObject());
            assertEquals(0, owner.ok("GET", "/office", null).getJsonArray("birbs").size());

            JsonObject bird = owner.ok("POST", "/birbs", recruit(birdId));
            assertEquals(bird, owner.ok("POST", "/birbs", recruit(birdId)));
            bird = owner.ok("PATCH", "/birbs/" + birdId + "/state", new JsonObject().put("state", "ONLINE")
                .put("version", bird.getString("version")));
            assertTrue(bird.getBoolean("connected"));

            owner.ok("POST", "/tickets", ticket(ticketId, messageId));
            assertEquals(1, owner.ok("POST", "/tickets", ticket(ticketId, messageId)).getJsonArray("messages").size());
            RoutingStore routing = new RoutingStore(database, new TicketStore(database));
            JsonObject offer = null;
            for (int i = 0; i < 10; i++) {
                routing.drain();
                offer = owner.ok("GET", "/office", null).getJsonArray("tickets").getJsonObject(0);
                if ("OFFERED".equals(offer.getString("routingPhase"))) break;
            }
            assertNotNull(offer);
            assertEquals("OFFERED", offer.getString("routingPhase"));
            JsonObject accepted = owner.ok("POST", "/tickets/" + ticketId + "/accept", new JsonObject()
                .put("offerId", offer.getString("offerId")).put("version", offer.getString("version")));
            assertEquals(birdId, accepted.getString("birbId"));
            JsonObject reply = owner.ok("POST", "/tickets/" + ticketId + "/messages", new JsonObject()
                .put("birbId", birdId).put("messageId", UUID.randomUUID().toString()).put("body", "Seeds are here."));
            assertEquals(2, reply.getJsonArray("messages").size());

            assertEquals(0, visitor.ok("GET", "/office", null).getJsonArray("tickets").size());
            assertEquals(404, visitor.send("POST", "/tickets/" + ticketId + "/close",
                new JsonObject().put("version", reply.getString("version")).encode(), null, visitor.origin, "1").statusCode());
            JsonObject closed = owner.ok("POST", "/tickets/" + ticketId + "/close", new JsonObject()
                .put("version", reply.getString("version")));
            assertEquals("CLOSED", closed.getString("status"));
            assertEquals(0, owner.ok("GET", "/office", null).getJsonArray("birbs").getJsonObject(0).getInteger("chatUsed"));
        }
    }

    private static JsonObject recruit(String id) {
        return new JsonObject().put("birbId", id).put("name", "Lulu").put("species", "cockatiel").put("colour", "lutino");
    }

    private static JsonObject ticket(String id, String messageId) {
        return new JsonObject().put("ticketId", id).put("firstMessageId", messageId).put("channel", "CHAT")
            .put("customerName", "Visitor").put("customerEmail", "demo@example.test")
            .put("subject", "Seeds").put("message", "Where are the seeds?");
    }

    private static void assertInvalid(Runnable call) {
        assertEquals(Status.Code.INVALID_ARGUMENT, assertThrows(StatusRuntimeException.class, call::run).getStatus().getCode());
    }

    /** Actual Vert.x HTTP entry point with an independent Java cookie jar per visitor. */
    private static final class Preview implements AutoCloseable {
        private final Vertx vertx = Vertx.vertx();
        private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .connectTimeout(Duration.ofSeconds(5)).build();
        final String origin;

        Preview(Database db) {
            var server = vertx.createHttpServer().requestHandler(new PlatformMain(vertx, db, false, null, executor).router())
                .listen(0, "127.0.0.1").toCompletionStage().toCompletableFuture().join();
            origin = "http://127.0.0.1:" + server.actualPort();
        }

        HttpResponse<String> send(String method, String path, String body, String cookie, String originHeader, String unsafe)
                throws Exception {
            var req = HttpRequest.newBuilder(URI.create(origin + API + path)).timeout(Duration.ofSeconds(10));
            if (cookie != null) req.header("Cookie", cookie);
            if (originHeader != null) req.header("Origin", originHeader);
            if (unsafe != null) req.header("X-Tiny-Request", unsafe);
            if (body != null) req.header("Content-Type", "application/json");
            req.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            return client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        }

        JsonObject ok(String method, String path, JsonObject body) throws Exception {
            var response = send(method, path, body == null ? null : body.encode(), null, origin, "1");
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
            return new JsonObject(response.body());
        }

        @Override public void close() {
            client.close();
            vertx.close().toCompletionStage().toCompletableFuture().join();
            executor.close();
        }
    }
}
