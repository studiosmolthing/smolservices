package com.tinyceo.gateway;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.analysis.MaxQueryComplexityInstrumentation;
import graphql.analysis.MaxQueryDepthInstrumentation;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import io.grpc.ManagedChannelBuilder;
import io.vertx.core.Vertx;
import com.tinyceo.telemetry.Metrics;
import io.vertx.core.VertxOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;

import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class GatewayMain {
    private static final int MAX_BODY_BYTES = 65_536;
    private static final String CONTEXT_KEY = "credentials";

    private GatewayMain() {}

    public static void main(String[] args) throws Exception {
        var expectedOrigin = System.getenv("PUBLIC_ORIGIN");
        if (!isValidOrigin(expectedOrigin)) {
            throw new IllegalStateException("PUBLIC_ORIGIN must be the exact browser origin (scheme, host and port).");
        }
        var channel = ManagedChannelBuilder
            .forAddress(env("GRPC_HOST", "platform-service"), Integer.parseInt(env("GRPC_PORT", "9090")))
            .usePlaintext() // Private network for the demo; mTLS is a later deployment gate.
            .build();
        var platform = new PlatformResolvers(channel);
        var graphQL = createGraphQL(platform);
        var vertx = Vertx.vertx(new VertxOptions().setWorkerPoolSize(16));
        var router = Router.router(vertx);
        router.route().handler(ctx->{
            long started=System.nanoTime();
            ctx.addBodyEndHandler(ignored->Metrics.INSTANCE.recordHttp(ctx.response().getStatusCode(),System.nanoTime()-started));
            ctx.next();
        });
        router.get("/health/ready").handler(ctx -> respond(ctx, 200, new JsonObject().put("status", "ready")));
        router.post("/graphql")
            .handler(ctx -> {
                if (!isSameOrigin(ctx.request().getHeader("Origin"), ctx.request().getHeader("Host"), expectedOrigin)
                    || !"1".equals(ctx.request().getHeader("X-Tiny-Request"))) {
                    respond(ctx, 403, error("Request origin not permitted."));
                    return;
                }
                String contentType = ctx.request().getHeader("Content-Type");
                if (contentType == null || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
                    respond(ctx, 415, error("Expected application/json."));
                    return;
                }
                ctx.next();
            });
        router.post("/graphql")
            .handler(BodyHandler.create(false).setBodyLimit(MAX_BODY_BYTES))
            .handler(ctx -> execute(ctx, vertx, graphQL))
            .failureHandler(ctx -> respond(ctx, ctx.statusCode() == 413 ? 413 : 400,
                error(ctx.statusCode() == 413 ? "Request too large." : "Invalid request.")));

        var realtime = new Realtime(vertx, channel, expectedOrigin, System.getenv("KAFKA_BOOTSTRAP_SERVERS"));
        router.get("/events").handler(ctx -> respond(ctx, 426, error("WebSocket upgrade required.")));
        vertx.createHttpServer(new io.vertx.core.http.HttpServerOptions()
                .setMaxWebSocketFrameSize(512).setMaxWebSocketMessageSize(512))
            .webSocketHandshakeHandler(realtime::upgrade)
            .requestHandler(router)
            .listen(Integer.parseInt(env("PORT", "8081")))
            .toCompletionStage().toCompletableFuture().join();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            realtime.close();
            channel.shutdownNow();
            vertx.close();
        }));
        Metrics.startIfEnabled();
        System.out.println("GraphQL gateway ready");
    }

    static GraphQL createGraphQL(PlatformResolvers platform) throws Exception {
        // The Maven build adds contracts/graphql to this module's resources.
        try (var reader = new InputStreamReader(
            Objects.requireNonNull(GatewayMain.class.getResourceAsStream("/schema.graphqls")),
            StandardCharsets.UTF_8
        )) {
            var types = new SchemaParser().parse(reader);
            RuntimeWiring wiring = platform.wiring();
            var schema = new SchemaGenerator().makeExecutableSchema(types, wiring);
            return GraphQL.newGraphQL(schema)
                .instrumentation(new ChainedInstrumentation(List.of(
                    new MaxQueryDepthInstrumentation(8),
                    new MaxQueryComplexityInstrumentation(120))))
                .build();
        }
    }

    private static void execute(RoutingContext ctx, Vertx vertx, GraphQL graphQL) {
        final ExecutionInput input;
        try {
            JsonObject body = ctx.body().asJsonObject();
            if (body == null || !(body.getValue("query") instanceof String query)
                || query.isBlank() || query.length() > 16_384) {
                respond(ctx, 400, error("Invalid GraphQL query."));
                return;
            }
            var vars = body.getValue("variables");
            if (vars != null && !(vars instanceof JsonObject)) {
                respond(ctx, 400, error("Invalid GraphQL variables."));
                return;
            }
            String operation = body.getString("operationName");
            String cookieHeader = String.join("; ", ctx.request().headers().getAll("Cookie"));
            var credentials = new Credentials(
                cookie(cookieHeader, "tiny_office"), cookie(cookieHeader, "tiny_customer"));
            var builder = ExecutionInput.newExecutionInput()
                .query(query)
                .variables(vars instanceof JsonObject json ? json.getMap() : Map.of())
                .graphQLContext(Map.of(CONTEXT_KEY, credentials));
            if (operation != null) builder.operationName(operation);
            input = builder.build();
        } catch (RuntimeException malformed) {
            respond(ctx, 400, error("Invalid GraphQL request."));
            return;
        }

        // gRPC blocking stubs and GraphQL execution stay off the Vert.x event loop.
        vertx.executeBlocking(() -> {
            var result=graphQL.execute(input);
            Metrics.INSTANCE.recordGraphql(!result.getErrors().isEmpty());
            return new JsonObject(result.toSpecification());
        }, false)
            .onSuccess(result -> respond(ctx, 200, result))
            .onFailure(ignored -> respond(ctx, 503, error("The office is temporarily unavailable.")));
    }

    static boolean isSameOrigin(String origin, String host, String configured) {
        return host != null && isValidOrigin(origin) && isValidOrigin(configured)
            && configured.equalsIgnoreCase(origin);
    }

    private static boolean isValidOrigin(String origin) {
        if (origin == null) return false;
        try {
            var uri = URI.create(origin);
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                && uri.getHost() != null && uri.getRawUserInfo() == null
                && uri.getRawPath().isEmpty() && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String cookie(String raw, String key) {
        if (raw == null || raw.length() > 4096) return null;
        String found = null;
        for (String pair : raw.split(";")) {
            int equals = pair.indexOf('=');
            String name = (equals < 0 ? pair : pair.substring(0, equals)).trim();
            if (!key.equals(name)) continue;
            if (equals < 0 || found != null) return null;
            String value = pair.substring(equals + 1).trim();
            // Accept paired legacy quotes only around the exact opaque token; never log values.
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\""))
                value = value.substring(1, value.length() - 1);
            if (!value.matches("[A-Za-z0-9_-]{43}")) return null;
            found = value;
        }
        return found;
    }

    record Credentials(String office, String customer) {}

    private static JsonObject error(String message) {
        return new JsonObject().put("errors", List.of(new JsonObject().put("message", message)));
    }

    private static void respond(RoutingContext ctx, int status, JsonObject body) {
        if (ctx.response().ended()) return;
        ctx.response().setStatusCode(status)
            .putHeader("Content-Type", "application/json; charset=utf-8")
            .putHeader("Cache-Control", "no-store")
            .putHeader("X-Content-Type-Options", "nosniff")
            .end(body.encode());
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    static Credentials credentials(graphql.schema.DataFetchingEnvironment env) {
        return env.getGraphQlContext().get(CONTEXT_KEY);
    }
}
