package com.tinyceo.platform;

import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import org.junit.jupiter.api.Test;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PlatformCookieTest {
    private static final String TOKEN="A".repeat(43), OTHER="B".repeat(43);

    @Test void acceptsOpaqueTokensWithLegacyCookieAttributesAndRejectsAmbiguity() {
        String legacy=String.join("; ",List.of("$Version=\"1\"",
            " tiny_office = \""+TOKEN+"\";$Path=\"/\";$Domain=\"127.0.0.1\"",
            "tiny_customer="+OTHER));
        assertEquals(TOKEN,PlatformMain.parseCookie(legacy,"tiny_office"));
        assertEquals(OTHER,PlatformMain.parseCookie(legacy,"tiny_customer"));
        assertEquals(TOKEN,PlatformMain.parseCookie("tiny_oidc=\""+TOKEN+"\"","tiny_oidc"));
        assertEquals(TOKEN,PlatformMain.parseCookie("tiny_office="+TOKEN,"tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office=\""+TOKEN,"tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office="+TOKEN+"\"","tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office=\"\""+TOKEN+"\"\"","tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office="+TOKEN+"=","tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office=bad; tiny_office="+TOKEN,"tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office; tiny_office="+TOKEN,"tiny_office"));
        assertNull(PlatformMain.parseCookie(String.join("; ",List.of("tiny_office=\""+TOKEN+"\"","tiny_office="+OTHER)),"tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office="+TOKEN+"; tiny_office="+TOKEN,"tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office="+TOKEN+"; unrelated="+"X".repeat(4096),"tiny_office"));
        assertNull(PlatformMain.parseCookie("tiny_office="+TOKEN,"tiny_customer"));
    }

    @Test void realJdkCookieManagerRoundTripAndMultipleHeaderRejection() throws Exception {
        Vertx vertx=Vertx.vertx();
        try (HttpClient managed=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
             HttpClient raw=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            Router router=Router.router(vertx);
            router.get("/issue").handler(ctx->{
                ctx.response().headers().add("Set-Cookie","tiny_office="+TOKEN+"; Path=/; HttpOnly; SameSite=Strict; Max-Age=86400");
                ctx.response().headers().add("Set-Cookie","tiny_customer="+OTHER+"; Path=/; HttpOnly; SameSite=Strict; Max-Age=86400");
                ctx.response().end();
            });
            router.get("/probe").handler(ctx->ctx.response().putHeader("Content-Type","application/json")
                .end(new JsonObject().put("office",TOKEN.equals(PlatformMain.cookie(ctx.request(),"tiny_office")))
                    .put("customer",OTHER.equals(PlatformMain.cookie(ctx.request(),"tiny_customer"))).encode()));
            var server=vertx.createHttpServer().requestHandler(router).listen(0,"127.0.0.1")
                .toCompletionStage().toCompletableFuture().join();
            String base="http://127.0.0.1:"+server.actualPort();
            assertEquals(200,managed.send(HttpRequest.newBuilder(URI.create(base+"/issue")).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
            var jar=(CookieManager)managed.cookieHandler().orElseThrow();
            List<String> cookieFields=jar.get(URI.create(base+"/probe"),Map.of()).get("Cookie");
            assertEquals(TOKEN,PlatformMain.parseCookie(String.join("; ",cookieFields),"tiny_office"));
            var accepted=managed.send(HttpRequest.newBuilder(URI.create(base+"/probe")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,accepted.statusCode());
            var body=new JsonObject(accepted.body());
            assertTrue(body.getBoolean("office")); assertTrue(body.getBoolean("customer"));

            var duplicate=raw.send(HttpRequest.newBuilder(URI.create(base+"/probe"))
                .header("Cookie","tiny_office=\""+TOKEN+"\"")
                .header("Cookie","tiny_office="+OTHER)
                .header("Cookie","tiny_customer="+OTHER).GET().build(),HttpResponse.BodyHandlers.ofString());
            var rejected=new JsonObject(duplicate.body());
            assertFalse(rejected.getBoolean("office"));
            assertTrue(rejected.getBoolean("customer"));
        } finally { vertx.close().toCompletionStage().toCompletableFuture().join(); }
    }
}
