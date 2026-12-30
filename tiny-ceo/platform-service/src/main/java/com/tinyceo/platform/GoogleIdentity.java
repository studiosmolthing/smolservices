package com.tinyceo.platform;

import com.google.auth.oauth2.TokenVerifier;
import com.google.api.client.json.webtoken.JsonWebSignature;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.vertx.core.json.JsonObject;

import javax.net.ssl.HttpsURLConnection;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;

/** Server-side authorization-code exchange and signed Google ID-token verification. */
final class GoogleIdentity {
    private static final URI AUTH = URI.create("https://accounts.google.com/o/oauth2/v2/auth");
    private static final URI TOKEN = URI.create("https://oauth2.googleapis.com/token");
    private static final String ISSUER = "https://accounts.google.com";
    private final CeoConfig config;
    private final TokenVerifier verifier;
    private final Clock clock;

    GoogleIdentity(CeoConfig config) {
        this(config, TokenVerifier.newBuilder().setAudience(config.clientId()).setIssuer(ISSUER).build(), Clock.systemUTC());
    }

    GoogleIdentity(CeoConfig config, TokenVerifier verifier, Clock clock) {
        this.config = config; this.verifier = verifier; this.clock = clock;
    }

    String authorizationUrl(LoginAttempts.Attempt attempt) {
        return AUTH + "?" + encoded(Map.of(
            "client_id", config.clientId(), "redirect_uri", config.redirectUri().toString(),
            "response_type", "code", "scope", "openid", "state", attempt.state(), "nonce", attempt.nonce(),
            "code_challenge", LoginAttempts.challenge(attempt.verifier()), "code_challenge_method", "S256",
            "prompt", "select_account"));
    }

    String exchangeForm(String code, LoginAttempts.Attempt attempt) {
        return encoded(Map.of(
            "grant_type", "authorization_code", "client_id", config.clientId(), "client_secret", config.clientSecret(),
            "redirect_uri", config.redirectUri().toString(), "code", code, "code_verifier", attempt.verifier()));
    }

    String authenticate(String code, LoginAttempts.Attempt attempt) {
        if (code == null || code.isBlank() || code.length() > 4096) throw denied();
        HttpsURLConnection connection = null;
        try {
            // Fixed provider URL, no redirects, bounded response; keep codes and tokens out of logs.
            connection = (HttpsURLConnection) TOKEN.toURL().openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            connection.setRequestProperty("Accept", "application/json");
            connection.setDoOutput(true);
            byte[] request = exchangeForm(code, attempt).getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(request.length);
            try (var output = connection.getOutputStream()) { output.write(request); }
            if (connection.getResponseCode() != 200) throw denied();
            try (InputStream input = connection.getInputStream()) {
                byte[] response = input.readNBytes(32_769);
                if (response.length > 32_768) throw denied();
                String token = new JsonObject(new String(response, StandardCharsets.UTF_8)).getString("id_token");
                return verify(token, attempt.nonce());
            }
        } catch (Exception failed) { throw denied(); }
        finally { if (connection != null) connection.disconnect(); }
    }

    String verify(String token, String expectedNonce) {
        try {
            if (token == null || token.length() > 16_384) throw denied();
            JsonWebSignature jwt = verifier.verify(token);
            var claims = jwt.getPayload();
            long now = clock.instant().getEpochSecond();
            Long expires = claims.getExpirationTimeSeconds(), issued = claims.getIssuedAtTimeSeconds(),
                notBefore = claims.getNotBeforeTimeSeconds();
            List<String> audience = claims.getAudienceAsList();
            Object nonce = claims.get("nonce"), authorizedParty = claims.get("azp");
            if (!"RS256".equals(jwt.getHeader().getAlgorithm()) || !ISSUER.equals(claims.getIssuer())
                    || !List.of(config.clientId()).equals(audience)
                    || (authorizedParty != null && !config.clientId().equals(authorizedParty))
                    || expires == null || expires <= now || issued == null || issued > now + 60
                    || issued < now - LoginAttempts.TTL.toSeconds() - 60
                    || expires <= issued || (notBefore != null && notBefore > now)
                    || !(nonce instanceof String receivedNonce) || !LoginAttempts.equal(expectedNonce, receivedNonce)
                    || !LoginAttempts.equal(config.subject(), claims.getSubject())) throw denied();
            return claims.getSubject();
        } catch (Exception failed) { throw denied(); }
    }

    private static String encoded(Map<String, String> values) {
        return String.join("&", values.entrySet().stream().map(e ->
            URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).toList());
    }

    private static StatusRuntimeException denied() {
        return Status.UNAUTHENTICATED.withDescription("CEO login rejected").asRuntimeException();
    }
}
