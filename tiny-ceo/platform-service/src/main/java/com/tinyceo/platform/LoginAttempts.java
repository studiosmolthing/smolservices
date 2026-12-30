package com.tinyceo.platform;

import io.grpc.Status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** Single-process, bounded, one-use OIDC handshake state; never persisted in the browser. */
final class LoginAttempts {
    static final Duration TTL = Duration.ofMinutes(5);
    static final int MAX_PENDING = 128;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Clock clock;
    private final Map<String, Attempt> attempts = new HashMap<>();

    record Attempt(String binding, String state, String nonce, String verifier, Instant expires) {
        @Override public String toString() { return "OIDC attempt (redacted)"; }
    }

    LoginAttempts(Clock clock) { this.clock = clock; }

    synchronized Attempt create() {
        Instant now = clock.instant();
        attempts.values().removeIf(a -> !a.expires().isAfter(now));
        if (attempts.size() >= MAX_PENDING)
            throw Status.RESOURCE_EXHAUSTED.withDescription("Try login again in a few minutes").asRuntimeException();
        Attempt attempt = new Attempt(random(), random(), random(), random(), now.plus(TTL));
        attempts.put(attempt.binding(), attempt);
        return attempt;
    }

    synchronized Attempt consume(String binding, String state) {
        if (binding == null || !binding.matches("[A-Za-z0-9_-]{43}")) return null;
        Attempt attempt = attempts.remove(binding);
        if (attempt == null || !attempt.expires().isAfter(clock.instant()) || !equal(attempt.state(), state)) return null;
        return attempt;
    }

    static String challenge(String verifier) {
        try {
            return base64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static boolean equal(String expected, String actual) {
        return expected != null && actual != null && MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String random() {
        byte[] data = new byte[32];
        RANDOM.nextBytes(data);
        return base64(data);
    }

    private static String base64(byte[] data) { return Base64.getUrlEncoder().withoutPadding().encodeToString(data); }
}
