package com.tinyceo.platform;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.vertx.core.Vertx;
import com.tinyceo.telemetry.Metrics;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;

import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import static com.tinyceo.platform.Access.*;

/** HTTP session bootstrap and private gRPC server, using one database source of truth. */
public final class PlatformMain {
    private final Vertx vertx;
    private final Database database;
    private final Access access;
    private final boolean secureCookie;
    private final String publicOrigin;
    private final ExecutorService executor;
    private CeoConfig ceoConfig;

    PlatformMain(Vertx vertx,Database db,boolean secureCookie,String publicOrigin,ExecutorService executor) {
        this.vertx=vertx;
        this.database=db;
        this.access=new Access(db);
        this.secureCookie=secureCookie;
        this.publicOrigin=publicOrigin;
        this.executor=executor;
    }

    public static void main(String[] args) throws Exception {
        boolean secureCookie=Boolean.parseBoolean(System.getenv().getOrDefault("COOKIE_SECURE","true"));
        String publicOrigin=System.getenv("PUBLIC_ORIGIN");
        requirePublicTls(Boolean.parseBoolean(System.getenv().getOrDefault("PUBLIC_DEMO","false")),
            secureCookie,publicOrigin);
        Database db=new Database(env("DB_URL"),env("DB_USER"),env("DB_PASSWORD"));
        String workerToken=env("WORKER_TOKEN");
        if (workerToken.length()<32) throw new IllegalArgumentException("WORKER_TOKEN must contain at least 32 characters");
        db.migrate();
        GuestCleanup cleanup=GuestCleanup.configured(db);
        OutboxRetention retention=OutboxRetention.configured(db);
        CeoConfig ceo=CeoConfig.from(System.getenv(),secureCookie,publicOrigin);
        CeoStore.revokeUnexpectedSubjects(db,ceo==null?null:ceo.subject());

        Vertx vertx=Vertx.vertx();
        ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
        GrpcServices grpc=new GrpcServices(db,workerToken);
        Server server=ServerBuilder.forPort(port("GRPC_PORT","9090"))
            .maxInboundMessageSize(16_384).executor(executor)
            .addService(ServerInterceptors.intercept(grpc.office(),grpc))
            .addService(ServerInterceptors.intercept(grpc.tickets(),grpc))
            .addService(ServerInterceptors.intercept(grpc.routing(),grpc))
            .build().start();
        try {
            int httpPort=port("HTTP_PORT",System.getenv().getOrDefault("PORT","8080"));
            PlatformMain platform=new PlatformMain(vertx,db,
                secureCookie,publicOrigin,executor);
            platform.ceoConfig=ceo;
            vertx.createHttpServer().requestHandler(platform.router())
                .listen(httpPort).toCompletionStage().toCompletableFuture().join();
            Runtime.getRuntime().addShutdownHook(new Thread(()->{
                server.shutdown();
                vertx.close();
                executor.shutdown();
            }));
            cleanup.start(vertx,executor);
            retention.start(vertx,executor);
            Metrics.startIfEnabled();
            System.out.println("platform-service ready");
        } catch (RuntimeException e) {
            server.shutdownNow();
            vertx.close();
            executor.shutdown();
            throw e;
        }
    }

    Router router() {
        Router router=Router.router(vertx);
        router.route().handler(ctx->{
            long started=System.nanoTime();
            ctx.addBodyEndHandler(ignored->Metrics.INSTANCE.recordHttp(ctx.response().getStatusCode(),System.nanoTime()-started));
            ctx.next();
        });
        router.get("/health/ready").handler(ctx->{
            async(ctx,()->{
                database.tx(c->Database.one(c,"SELECT 1",r->r.getInt(1)));
                return null;
            }, ignored->json(ctx,200,new JsonObject().put("status","UP")));
        });
        router.post("/api/v1/guest-sessions").handler(this::unsafeRequest);
        router.post("/api/v1/guest-sessions").handler(BodyHandler.create().setBodyLimit(2048)).handler(ctx->{
                String current=cookie(ctx.request(),OFFICE_COOKIE);
                async(ctx,()->access.guest(current),session->sessionResponse(ctx,OFFICE_COOKIE,session));
            });
        router.post("/api/v1/guest-sessions/reset").handler(this::unsafeRequest);
        router.post("/api/v1/guest-sessions/reset").handler(BodyHandler.create().setBodyLimit(2048)).handler(ctx->{
            String token=cookie(ctx.request(),OFFICE_COOKIE);
            if(token==null){json(ctx,401,new JsonObject().put("error","Request rejected"));return;}
            try {
                JsonObject body=ctx.body().asJsonObject();
                if(body==null || body.size()!=1 || !Boolean.TRUE.equals(body.getValue("confirm")))
                    throw new IllegalArgumentException("Confirmation required");
            } catch(RuntimeException malformed) {
                json(ctx,400,new JsonObject().put("error","Reset confirmation required"));return;
            }
            async(ctx,()->access.resetGuest(token),session->{
                ctx.response().headers().add("Set-Cookie",roleCookie(OFFICE_COOKIE,session.token(),SESSION_SECONDS));
                ctx.response().headers().add("Set-Cookie",roleCookie(CUSTOMER_COOKIE,"",0));
                json(ctx,200,new JsonObject().put("ok",true).put("workspaceId",session.actor().workspace().toString()));
            });
        });
        router.post("/api/v1/customer-sessions").handler(this::unsafeRequest);
        router.post("/api/v1/customer-sessions").handler(BodyHandler.create().setBodyLimit(2048)).handler(ctx->{
                String office=cookie(ctx.request(),OFFICE_COOKIE),customer=cookie(ctx.request(),CUSTOMER_COOKIE);
                async(ctx,()->access.customer(office,customer),session->sessionResponse(ctx,CUSTOMER_COOKIE,session));
            });
        new RestApi(database,this).install(router);
        new CeoAuth(database,this,ceoConfig).install(router);
        router.route().failureHandler(ctx->json(ctx,ctx.statusCode()>0?ctx.statusCode():500,
            new JsonObject().put("error","Request failed")));
        router.route().handler(ctx->json(ctx,404,new JsonObject().put("error","Not found")));
        return router;
    }

    void unsafeRequest(RoutingContext ctx) {
        HttpServerRequest req=ctx.request();
        String origin=req.getHeader("Origin"), contentType=req.getHeader("Content-Type");
        // Non-simple custom header forces cross-origin fetch to preflight, which this service does not allow.
        // Secure HTTPS contexts require Origin; local HTTP CLI clients may omit it.
        if (!"1".equals(req.getHeader("X-Tiny-Request")) || !allowedOrigin(req,origin)
                || contentType==null || !contentType.split(";")[0].strip().equalsIgnoreCase("application/json")) {
            json(ctx,403,new JsonObject().put("error","Same-origin JSON request required"));
            return;
        }
        ctx.next();
    }

    static void requirePublicTls(boolean publicDemo, boolean secureCookie, String publicOrigin) {
        if (!publicDemo) return;
        try {
            URI uri=URI.create(publicOrigin==null?"":publicOrigin);
            if (secureCookie && "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost()!=null
                    && uri.getRawPath().isEmpty() && uri.getUserInfo()==null
                    && uri.getRawQuery()==null && uri.getRawFragment()==null) return;
        } catch (IllegalArgumentException ignored) { }
        throw new IllegalStateException("Public demo requires COOKIE_SECURE=true and an exact HTTPS PUBLIC_ORIGIN");
    }

    private boolean allowedOrigin(HttpServerRequest req,String origin) {
        // Public HTTPS mode also rejects missing origins. Local HTTP preview permits CLI clients.
        if (origin==null) return !secureCookie;
        if (publicOrigin!=null && !publicOrigin.isBlank()) return publicOrigin.equals(origin);
        try {
            URI parsed=URI.create(origin);
            String scheme=parsed.getScheme(), host=req.getHeader("Host");
            return host!=null && host.equalsIgnoreCase(parsed.getRawAuthority())
                && parsed.getUserInfo()==null && parsed.getRawQuery()==null && parsed.getRawFragment()==null
                && (parsed.getRawPath()==null || parsed.getRawPath().isEmpty())
                && ("https".equals(scheme) || (!secureCookie && "http".equals(scheme)));
        } catch (IllegalArgumentException e) { return false; }
    }

    private void sessionResponse(RoutingContext ctx,String cookie,Session session) {
        ctx.response().putHeader("Set-Cookie",roleCookie(cookie,session.token(),SESSION_SECONDS));
        json(ctx,200,new JsonObject().put("ok",true).put("workspaceId",session.actor().workspace().toString()));
    }

    private String roleCookie(String name,String value,int maxAge) {
        return name+"="+value+"; Path=/; HttpOnly; SameSite=Strict; Max-Age="+maxAge+(secureCookie?"; Secure":"");
    }

    static String cookie(HttpServerRequest req,String name) {
        return parseCookie(String.join("; ",req.headers().getAll("Cookie")),name);
    }

    static String parseCookie(String raw,String name) {
        if (raw==null || raw.length()>4096) return null;
        String result=null;
        for (String pair:raw.split(";")) {
            int equals=pair.indexOf('=');
            String key=(equals<0?pair:pair.substring(0,equals)).trim();
            if (!name.equals(key)) continue;
            // A named malformed pair or a duplicate anywhere in the header is ambiguous.
            if (equals<0 || result!=null) return null;
            String value=pair.substring(equals+1).trim();
            // JDK's RFC 2965 CookieManager quotes valid opaque tokens and emits $Version/$Path/$Domain fields.
            if (value.length()>=2 && value.startsWith("\"") && value.endsWith("\""))
                value=value.substring(1,value.length()-1);
            if (!value.matches("[A-Za-z0-9_-]{43}")) return null;
            result=value;
        }
        return result;
    }

    <T> void async(RoutingContext ctx,Supplier<T> task,java.util.function.Consumer<T> success) {
        io.vertx.core.Context context=Vertx.currentContext();
        executor.submit(()->{
            try {
                T result=task.get();
                context.runOnContext(ignored->success.accept(result));
            } catch (RuntimeException e) {
                context.runOnContext(ignored->{
                    int status=e instanceof StatusRuntimeException grpc?code(grpc.getStatus()):500;
                    json(ctx,status,new JsonObject().put("error",status==500?"Operation failed":"Request rejected"));
                });
            }
        });
    }

    private static int code(Status status) {
        return switch(status.getCode()) {
            case UNAUTHENTICATED -> 401;
            case PERMISSION_DENIED -> 403;
            case INVALID_ARGUMENT -> 400;
            case RESOURCE_EXHAUSTED -> 429;
            case ABORTED, FAILED_PRECONDITION, ALREADY_EXISTS -> 409;
            case NOT_FOUND -> 404;
            default -> 500;
        };
    }

    static void json(RoutingContext ctx,int status,JsonObject body) {
        if (!ctx.response().ended()) {
            ctx.response().setStatusCode(status).putHeader("Content-Type","application/json")
                .putHeader("Cache-Control","no-store").putHeader("X-Content-Type-Options","nosniff").end(body.encode());
        }
    }

    private static String env(String key) {
        String value=System.getenv(key);
        if (value==null || value.isBlank()) throw new IllegalArgumentException("Missing "+key);
        return value;
    }

    private static int port(String key,String fallback) {
        return Integer.parseInt(System.getenv().getOrDefault(key,fallback));
    }
}
