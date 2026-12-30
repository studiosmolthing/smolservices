package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;

import java.util.Set;
import java.util.function.Function;

import static com.tinyceo.platform.Access.CUSTOMER_COOKIE;
import static com.tinyceo.platform.Access.OFFICE_COOKIE;
import static com.tinyceo.platform.PlatformMain.cookie;
import static com.tinyceo.platform.PlatformMain.json;

/** Versioned developer-facing HTTP façade; the existing domain stores own authorization and writes. */
final class RestApi {
    static final String PREFIX = "/api/v1";
    static final int MAX_BODY_BYTES = 16_384;
    private final PlatformMain platform;
    private final OfficeStore office;
    private final TicketStore tickets;

    RestApi(Database database, PlatformMain platform) {
        this.platform = platform;
        tickets = new TicketStore(database);
        office = new OfficeStore(database, tickets);
    }

    void install(Router router) {
        router.get(PREFIX + "/office").handler(ctx -> {
            String token = session(ctx, OFFICE_COOKIE);
            if (token != null) platform.async(ctx, () -> snapshot(office.snapshot(token)), dto -> json(ctx, 200, dto));
        });

        mutation(router, HttpMethod.POST, "/birbs", OFFICE_COOKIE, i ->
            birb(office.recruit(i.session(), recruitRequest(i.body()))));
        mutation(router, HttpMethod.PATCH, "/birbs/:id/state", OFFICE_COOKIE, i ->
            birb(office.changeState(i.session(), stateRequest(i.id(), i.body()))));
        mutation(router, HttpMethod.POST, "/tickets", CUSTOMER_COOKIE, i ->
            ticket(tickets.create(i.session(), ticketRequest(i.body()))));
        mutation(router, HttpMethod.POST, "/tickets/:id/accept", OFFICE_COOKIE, i ->
            ticket(tickets.accept(i.session(), offerRequest(i.id(), i.body()))));
        mutation(router, HttpMethod.POST, "/tickets/:id/messages", OFFICE_COOKIE, i ->
            ticket(tickets.reply(i.session(), replyRequest(i.id(), i.body()))));
        mutation(router, HttpMethod.POST, "/tickets/:id/close", OFFICE_COOKIE, i ->
            ticket(tickets.close(i.session(), closeRequest(i.id(), i.body()))));
    }

    private record Input(String session, String id, JsonObject body) {}

    private void mutation(Router router, HttpMethod method, String path, String cookieName,
                          Function<Input, JsonObject> operation) {
        // Vert.x 5 requires BODY to be first on its route. A separate guard route rejects unsafe requests before reading.
        router.route(method, PREFIX + path).handler(platform::unsafeRequest);
        router.route(method, PREFIX + path)
            .handler(BodyHandler.create().setBodyLimit(MAX_BODY_BYTES))
            .handler(ctx -> {
                String token = session(ctx, cookieName);
                if (token == null) return;
                JsonObject body;
                try {
                    body = ctx.body().asJsonObject();
                    if (body == null) throw invalid();
                } catch (RuntimeException malformed) {
                    json(ctx, 400, new JsonObject().put("error", "Request rejected"));
                    return;
                }
                Input input = new Input(token, ctx.pathParam("id"), body);
                platform.async(ctx, () -> operation.apply(input), dto -> json(ctx, 200, dto));
            });
    }

    private static String session(RoutingContext ctx, String cookieName) {
        String token = cookie(ctx.request(), cookieName);
        if (token == null || token.isEmpty()) {
            json(ctx, 401, new JsonObject().put("error", "Request rejected"));
            return null;
        }
        return token;
    }

    static RecruitRequest recruitRequest(JsonObject body) {
        fields(body, "birbId", "name", "species", "colour");
        return RecruitRequest.newBuilder().setBirbId(uuid(string(body, "birbId")))
            .setName(string(body, "name")).setSpecies(string(body, "species"))
            .setColour(string(body, "colour")).build();
    }

    static StateRequest stateRequest(String birbId, JsonObject body) {
        fields(body, "state", "version");
        return StateRequest.newBuilder().setBirbId(uuid(birbId)).setState(string(body, "state"))
            .setExpectedVersion(version(body)).build();
    }

    static TicketRequest ticketRequest(JsonObject body) {
        fields(body, "ticketId", "firstMessageId", "channel", "customerName", "customerEmail", "subject", "message");
        return TicketRequest.newBuilder().setTicketId(uuid(string(body, "ticketId")))
            .setFirstMessageId(uuid(string(body, "firstMessageId"))).setChannel(string(body, "channel"))
            .setCustomerName(string(body, "customerName")).setCustomerEmail(string(body, "customerEmail"))
            .setSubject(string(body, "subject")).setMessage(string(body, "message")).build();
    }

    static OfferRequest offerRequest(String ticketId, JsonObject body) {
        fields(body, "offerId", "version");
        return OfferRequest.newBuilder().setTicketId(uuid(ticketId)).setOfferId(uuid(string(body, "offerId")))
            .setExpectedVersion(version(body)).build();
    }

    static ReplyRequest replyRequest(String ticketId, JsonObject body) {
        fields(body, "messageId", "birbId", "body");
        return ReplyRequest.newBuilder().setTicketId(uuid(ticketId))
            .setMessageId(uuid(string(body, "messageId"))).setBirbId(uuid(string(body, "birbId")))
            .setBody(string(body, "body")).build();
    }

    static CloseRequest closeRequest(String ticketId, JsonObject body) {
        fields(body, "version");
        return CloseRequest.newBuilder().setTicketId(uuid(ticketId)).setExpectedVersion(version(body)).build();
    }

    private static void fields(JsonObject body, String... names) {
        if (!body.fieldNames().equals(Set.of(names))) throw invalid();
    }

    private static String string(JsonObject body, String name) {
        if (!(body.getValue(name) instanceof String value)) throw invalid();
        return value;
    }

    private static long version(JsonObject body) {
        String value = string(body, "version");
        // JSON number loses precision beyond JavaScript's safe integer range.
        if (!value.matches("[1-9][0-9]{0,18}")) throw invalid();
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException malformed) {
            throw invalid();
        }
    }

    private static String uuid(String value) {
        return Database.parseId(value).toString();
    }

    private static io.grpc.StatusRuntimeException invalid() {
        return Status.INVALID_ARGUMENT.withDescription("Invalid request body").asRuntimeException();
    }

    static JsonObject snapshot(Snapshot snapshot) {
        JsonArray birbs = new JsonArray(), tickets = new JsonArray();
        snapshot.getBirbsList().forEach(b -> birbs.add(birb(b)));
        snapshot.getTicketsList().forEach(t -> tickets.add(ticket(t)));
        return new JsonObject().put("birbs", birbs).put("tickets", tickets);
    }

    static JsonObject birb(Birb b) {
        return new JsonObject().put("id", b.getId()).put("name", b.getName()).put("species", b.getSpecies())
            .put("colour", b.getColour()).put("state", b.getState()).put("connected", b.getConnected())
            .put("room", b.getRoom()).put("x", b.getX()).put("y", b.getY())
            .put("version", Long.toString(b.getVersion())).put("chatUsed", b.getChatUsed())
            .put("emailUsed", b.getEmailUsed()).put("chatMax", b.getChatMax()).put("emailMax", b.getEmailMax());
    }

    static JsonObject ticket(Ticket ticket) {
        JsonArray messages = new JsonArray();
        ticket.getMessagesList().forEach(m -> messages.add(new JsonObject().put("id", m.getId())
            .put("sender", m.getSender()).put("body", m.getBody())));
        // No customer contact data, opaque credentials, workspace IDs or internal routing metadata.
        return new JsonObject().put("id", ticket.getId()).put("channel", ticket.getChannel())
            .put("status", ticket.getStatus()).put("routingPhase", ticket.getRoutingPhase())
            .put("subject", ticket.getSubject()).put("birbId", ticket.getBirbId())
            .put("offerId", ticket.getOfferId()).put("offeredBirbId", ticket.getOfferedBirbId())
            .put("version", Long.toString(ticket.getVersion())).put("messages", messages);
    }
}
