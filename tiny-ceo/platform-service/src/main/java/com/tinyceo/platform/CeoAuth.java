package com.tinyceo.platform;

import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;

import java.time.Clock;

import static com.tinyceo.platform.Access.*;
import static com.tinyceo.platform.PlatformMain.*;

/** Optional browser-facing OIDC routes. Guest routes and credentials remain unchanged. */
final class CeoAuth {
    static final String BASE="/api/v1/ceo";
    static final String BINDING="tiny_oidc";
    private final PlatformMain platform;
    private final CeoConfig config;
    private final CeoStore store;
    private final LoginAttempts attempts;
    private final GoogleIdentity identity;

    CeoAuth(Database database, PlatformMain platform, CeoConfig config) {
        this.platform=platform; this.config=config;
        this.store=config==null?null:new CeoStore(database,config.subject());
        this.identity=config==null?null:new GoogleIdentity(config);
        this.attempts=new LoginAttempts(Clock.systemUTC());
    }

    void install(Router router) {
        router.get(BASE+"/status").handler(ctx->{
            if (config==null) json(ctx,200,new JsonObject().put("enabled",false)
                .put("ceo",false).put("publicOfficeAvailable",false));
            else {
                String token=cookie(ctx.request(),OFFICE_COOKIE);
                platform.async(ctx,()->store.status(token),view->json(ctx,200,view));
            }
        });
        if (config==null) return;
        router.get(BASE+"/office").handler(ctx->platform.async(ctx,store::publicOffice,view->json(ctx,200,view)));
        // Separate guard route: Vert.x 5 requires the BodyHandler first on its route.
        router.post(BASE+"/login").handler(platform::unsafeRequest);
        router.post(BASE+"/login").handler(BodyHandler.create(false).setBodyLimit(2048)).handler(this::start);
        router.post(BASE+"/logout").handler(platform::unsafeRequest);
        router.post(BASE+"/logout").handler(BodyHandler.create(false).setBodyLimit(2048)).handler(this::logout);
        router.get(CeoConfig.CALLBACK).handler(this::callback);
    }

    private void start(RoutingContext ctx) {
        if (!emptyBody(ctx)) return;
        platform.async(ctx,attempts::create,attempt->{
            ctx.response().headers().add("Set-Cookie", bindingCookie(attempt.binding(),LoginAttempts.TTL.toSeconds()));
            json(ctx,200,new JsonObject().put("authorizationUrl",identity.authorizationUrl(attempt)));
        });
    }

    private void callback(RoutingContext ctx) {
        ctx.response().headers().add("Set-Cookie",bindingCookie("",0));
        LoginAttempts.Attempt attempt;
        String code;
        try {
            attempt=attempts.consume(cookie(ctx.request(),BINDING),singleQuery(ctx,"state"));
            code=singleQuery(ctx,"code");
            if (attempt==null || code==null || ctx.queryParams().contains("error")) {
                redirect(ctx,false); return;
            }
        } catch (RuntimeException malformed) { redirect(ctx,false); return; }

        platform.async(ctx,()->{
            // All failure modes redirect cleanly: avoid leaving an authorization code in a browser page.
            try { return store.login(identity.authenticate(code,attempt)); }
            catch (RuntimeException rejected) { return null; }
        },session->{
            if (session==null) { redirect(ctx,false); return; }
            ctx.response().headers().add("Set-Cookie",roleCookie(OFFICE_COOKIE,session.token(),SESSION_SECONDS));
            ctx.response().headers().add("Set-Cookie",roleCookie(CUSTOMER_COOKIE,"",0));
            redirect(ctx,true);
        });
    }

    private void logout(RoutingContext ctx) {
        if (!emptyBody(ctx)) return;
        String office=cookie(ctx.request(),OFFICE_COOKIE), customer=cookie(ctx.request(),CUSTOMER_COOKIE);
        platform.async(ctx,()->{store.logout(office,customer);return true;},ok->{
            ctx.response().headers().add("Set-Cookie",roleCookie(OFFICE_COOKIE,"",0));
            ctx.response().headers().add("Set-Cookie",roleCookie(CUSTOMER_COOKIE,"",0));
            json(ctx,200,new JsonObject().put("ok",true));
        });
    }

    private static boolean emptyBody(RoutingContext ctx) {
        try {
            JsonObject body=ctx.body().asJsonObject();
            if (body!=null && body.isEmpty()) return true;
        } catch (RuntimeException ignored) { }
        json(ctx,400,new JsonObject().put("error","Request rejected"));
        return false;
    }

    private static String singleQuery(RoutingContext ctx,String key) {
        var values=ctx.queryParams().getAll(key);
        return values.size()==1?values.get(0):null;
    }

    static String bindingCookie(String value,long age) {
        return BINDING+"="+value+"; Path="+CeoConfig.CALLBACK+"; HttpOnly; Secure; SameSite=Lax; Max-Age="+age;
    }

    static String roleCookie(String name,String value,long age) {
        return name+"="+value+"; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age="+age;
    }

    private static void redirect(RoutingContext ctx,boolean success) {
        ctx.response().setStatusCode(303).putHeader("Location",success?"/":"/?ceoLogin=failed")
            .putHeader("Cache-Control","no-store").putHeader("Referrer-Policy","no-referrer").end();
    }
}
