package com.tinyceo.platform;

import com.google.auth.oauth2.TokenVerifier;
import io.grpc.StatusRuntimeException;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class CeoAuthTest {
    private static final String ORIGIN="https://office.example.test";
    private static final String CLIENT="example-client.apps.googleusercontent.com";
    private static final String SECRET="synthetic-secret-unused";
    private static final String SUBJECT="1234567890";
    private static final String ISSUER="https://accounts.google.com";
    private static final Map<String,String> ENV=Map.of("CEO_GOOGLE_CLIENT_ID",CLIENT,
        "CEO_GOOGLE_CLIENT_SECRET",SECRET,"CEO_GOOGLE_SUBJECT",SUBJECT);

    @Test void disabledByDefaultAndConfiguredOnlyForExactHttpsOrigin() {
        assertNull(CeoConfig.from(Map.of(),false,null));
        assertThrows(IllegalStateException.class,()->CeoConfig.from(Map.of("CEO_GOOGLE_CLIENT_ID",CLIENT),true,ORIGIN));
        assertThrows(IllegalStateException.class,()->CeoConfig.from(ENV,false,ORIGIN));
        assertThrows(IllegalStateException.class,()->CeoConfig.from(ENV,true,"http://office.example.test"));
        assertThrows(IllegalStateException.class,()->CeoConfig.from(ENV,true,ORIGIN+"/path"));
        assertThrows(IllegalStateException.class,()->CeoConfig.from(ENV,true,ORIGIN+"?next=evil"));
        var cfg=CeoConfig.from(ENV,true,ORIGIN);
        assertEquals(URI.create(ORIGIN+CeoConfig.CALLBACK),cfg.redirectUri());
        assertFalse(cfg.toString().contains(SECRET));
        assertFalse(cfg.toString().contains(SUBJECT));
    }

    @Test void browserBoundStateIsOneUseAndExpires() {
        MutableClock clock=new MutableClock();
        LoginAttempts attempts=new LoginAttempts(clock);
        var a=attempts.create();
        var b=attempts.create();
        assertEquals(43,a.binding().length());
        assertNotEquals(a.binding(),a.state());
        assertNotEquals(a.state(),a.nonce());
        assertNotEquals(a.nonce(),a.verifier());
        assertNull(attempts.consume(a.binding(),b.state()));
        assertNull(attempts.consume(a.binding(),a.state()));
        assertEquals(b,attempts.consume(b.binding(),b.state()));
        assertNull(attempts.consume(b.binding(),b.state()));
        var expired=attempts.create();
        clock.now=clock.now.plus(LoginAttempts.TTL);
        assertNull(attempts.consume(expired.binding(),expired.state()));
        // RFC 7636 S256 example.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            LoginAttempts.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
        for(int i=0;i<LoginAttempts.MAX_PENDING;i++) attempts.create();
        assertThrows(StatusRuntimeException.class,attempts::create);
        clock.now=clock.now.plus(LoginAttempts.TTL);
        assertNotNull(attempts.create());
    }

    @Test void authorizationAndExchangeUseCorrectFixedProviderBindings() {
        var cfg=CeoConfig.from(ENV,true,ORIGIN);
        var attempt=new LoginAttempts(Clock.systemUTC()).create();
        GoogleIdentity identity=new GoogleIdentity(cfg);
        URI uri=URI.create(identity.authorizationUrl(attempt));
        assertEquals("https",uri.getScheme()); assertEquals("accounts.google.com",uri.getHost());
        var auth=parseForm(uri.getRawQuery());
        assertEquals(CLIENT,auth.get("client_id"));
        assertEquals(ORIGIN+CeoConfig.CALLBACK,auth.get("redirect_uri"));
        assertEquals("code",auth.get("response_type")); assertEquals("openid",auth.get("scope"));
        assertEquals(attempt.state(),auth.get("state")); assertEquals(attempt.nonce(),auth.get("nonce"));
        assertEquals("S256",auth.get("code_challenge_method"));
        assertEquals(LoginAttempts.challenge(attempt.verifier()),auth.get("code_challenge"));
        assertFalse(auth.containsKey("client_secret")); assertFalse(auth.containsKey("code_verifier"));
        var exchange=parseForm(identity.exchangeForm("synthetic-code",attempt));
        assertEquals("authorization_code",exchange.get("grant_type"));
        assertEquals("synthetic-code",exchange.get("code"));
        assertEquals(attempt.verifier(),exchange.get("code_verifier"));
        assertEquals(SECRET,exchange.get("client_secret"));
        assertEquals(ORIGIN+CeoConfig.CALLBACK,exchange.get("redirect_uri"));
    }

    @Test void signedTokenMustHaveExpectedSubjectNonceAudienceIssuerAndLiveTimestamps() throws Exception {
        KeyPairGenerator rsa=KeyPairGenerator.getInstance("RSA"); rsa.initialize(2048);
        KeyPair key=rsa.generateKeyPair(), other=rsa.generateKeyPair();
        var cfg=CeoConfig.from(ENV,true,ORIGIN);
        TokenVerifier verifier=TokenVerifier.newBuilder().setPublicKey(key.getPublic())
            .setAudience(CLIENT).setIssuer(ISSUER).build();
        GoogleIdentity identity=new GoogleIdentity(cfg,verifier,Clock.systemUTC());
        String nonce=new LoginAttempts(Clock.systemUTC()).create().nonce();
        long now=Instant.now().getEpochSecond();
        JsonObject claims=new JsonObject().put("iss",ISSUER).put("aud",CLIENT).put("sub",SUBJECT)
            .put("iat",now).put("exp",now+300).put("nonce",nonce);
        assertEquals(SUBJECT,identity.verify(sign(key,claims),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims),"other-nonce"));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims.copy().put("sub","stranger")),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims.copy().put("aud","other-client")),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims.copy().put("iss","https://invalid.test")),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims.copy().put("exp",now-1)),nonce));
        JsonObject missing=claims.copy();missing.remove("exp");
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,missing),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims.copy().put("iat",now-900)),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims.copy().put("nbf",now+120)),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(key,claims.copy().put("azp","other-client")),nonce));
        assertThrows(StatusRuntimeException.class,()->identity.verify(sign(other,claims),nonce));
    }

    @Test void actualRoutesStayDisabledOrRejectInvalidCallbacksWithoutExternalLogin() throws Exception {
        Database noDatabase=new Database("jdbc:invalid:","","");
        Vertx vertx=Vertx.vertx();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor();
            var client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER).build()) {
            PlatformMain platform=new PlatformMain(vertx,noDatabase,true,ORIGIN,executor);
            var disabled=vertx.createHttpServer().requestHandler(platform.router()).listen(0,"127.0.0.1")
                .toCompletionStage().toCompletableFuture().join();
            String disabledBase="http://127.0.0.1:"+disabled.actualPort()+CeoAuth.BASE;
            var status=client.send(HttpRequest.newBuilder(URI.create(disabledBase+"/status")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200,status.statusCode());
            assertFalse(new JsonObject(status.body()).getBoolean("enabled"));

            Router router=Router.router(vertx);
            new CeoAuth(noDatabase,platform,CeoConfig.from(ENV,true,ORIGIN)).install(router);
            var server=vertx.createHttpServer().requestHandler(router).listen(0,"127.0.0.1")
                .toCompletionStage().toCompletableFuture().join();
            String base="http://127.0.0.1:"+server.actualPort()+CeoAuth.BASE;
            var denied=client.send(HttpRequest.newBuilder(URI.create(base+"/login"))
                .header("Content-Type","application/json").header("X-Tiny-Request","1")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(403,denied.statusCode());
            var start=client.send(HttpRequest.newBuilder(URI.create(base+"/login")).header("Origin",ORIGIN)
                .header("Content-Type","application/json").header("X-Tiny-Request","1")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,start.statusCode());
            String binding=start.headers().firstValue("Set-Cookie").orElseThrow();
            assertTrue(binding.contains("HttpOnly"));assertTrue(binding.contains("Secure"));assertTrue(binding.contains("SameSite=Lax"));
            var url=new JsonObject(start.body()).getString("authorizationUrl");
            var state=parseForm(URI.create(url).getRawQuery()).get("state");
            // A provider cancellation consumes the attempt but never reads a real token.
            var cancelled=client.send(HttpRequest.newBuilder(URI.create(base+"/callback?state="+state+"&error=access_denied"))
                .header("Cookie",binding.split(";")[0]).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(303,cancelled.statusCode());
            assertEquals("/?ceoLogin=failed",cancelled.headers().firstValue("Location").orElseThrow());
            assertTrue(cancelled.headers().firstValue("Set-Cookie").orElseThrow().contains("Max-Age=0"));
            // Valid-looking code with a consumed state must fail without contacting Google.
            var replay=client.send(HttpRequest.newBuilder(URI.create(base+"/callback?state="+state+"&code=fake"))
                .header("Cookie",binding.split(";")[0]).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(303,replay.statusCode());
            assertEquals("/?ceoLogin=failed",replay.headers().firstValue("Location").orElseThrow());
        } finally { vertx.close().toCompletionStage().toCompletableFuture().join(); }
    }

    private static String sign(KeyPair pair,JsonObject claims) throws Exception {
        String signed=b64(new JsonObject().put("alg","RS256").put("kid","test-key").encode().getBytes(StandardCharsets.UTF_8))
            +"."+b64(claims.encode().getBytes(StandardCharsets.UTF_8));
        Signature signer=Signature.getInstance("SHA256withRSA");signer.initSign(pair.getPrivate());
        signer.update(signed.getBytes(StandardCharsets.US_ASCII));
        return signed+"."+b64(signer.sign());
    }
    private static String b64(byte[] raw){ return Base64.getUrlEncoder().withoutPadding().encodeToString(raw); }
    private static Map<String,String> parseForm(String query){
        Map<String,String> result=new HashMap<>();
        for(String field:query.split("&")){String[] p=field.split("=",2);
            result.put(URLDecoder.decode(p[0],StandardCharsets.UTF_8),URLDecoder.decode(p[1],StandardCharsets.UTF_8));}
        return result;
    }
    private static final class MutableClock extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
}
