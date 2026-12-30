package com.tinyceo.gateway;

import io.grpc.Status;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class GatewaySecurityTest {
    private static final String TOKEN = "A".repeat(43);
    private static final String OTHER = "B".repeat(43);

    @Test
    void acceptsOnlyExactConfiguredOrigin() {
        assertTrue(GatewayMain.isSameOrigin("http://localhost:8080", "localhost:8080", "http://localhost:8080"));
        assertTrue(GatewayMain.isSameOrigin("https://office.example.test", "office.example.test", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin("https://office.example.test", "office.example.test", null));
        assertFalse(GatewayMain.isSameOrigin("http://office.example.test", "office.example.test", "https://office.example.test"));
        assertTrue(GatewayMain.isSameOrigin("https://office.example.test", "proxy", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin("https://evil.example.test", "office.example.test", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin("https://office.example.test:8080", "office.example.test:8080", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin("https://office.example.test/path", "office.example.test", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin("https://user@office.example.test", "office.example.test", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin("null", "office.example.test", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin(null, "office.example.test", "https://office.example.test"));
        assertFalse(GatewayMain.isSameOrigin("https://wrong.example.test", "proxy", "https://office.example.test"));
    }

    @Test
    void selectsScopedSessionAndRejectsMalformedOrAmbiguousCookie() {
        String raw = "tiny_customer=" + TOKEN + "; tiny_office=" + OTHER;
        assertEquals(TOKEN, GatewayMain.cookie(raw, "tiny_customer"));
        assertEquals(OTHER, GatewayMain.cookie(raw, "tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office=" + TOKEN, "tiny_customer"));
        assertNull(GatewayMain.cookie("tiny_office=bad; tiny_office=" + TOKEN, "tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office=" + TOKEN + "; tiny_office=" + OTHER, "tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office=" + TOKEN + "=", "tiny_office"));
        assertNull(GatewayMain.cookie(null, "tiny_office"));
    }

    @Test
    void acceptsJdkCookieManagerHeadersButRejectsMalformedOrDuplicateTokens() {
        String raw=String.join("; ",java.util.List.of("$Version=\"1\"",
            " tiny_office = \""+TOKEN+"\";$Path=\"/\";$Domain=\"127.0.0.1\"",
            "tiny_customer="+OTHER));
        assertEquals(TOKEN,GatewayMain.cookie(raw,"tiny_office"));
        assertEquals(OTHER,GatewayMain.cookie(raw,"tiny_customer"));
        assertNull(GatewayMain.cookie("tiny_office=\""+TOKEN,"tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office="+TOKEN+"\"","tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office=\"\""+TOKEN+"\"\"","tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office; tiny_office="+TOKEN,"tiny_office"));
        assertNull(GatewayMain.cookie(String.join("; ",java.util.List.of("tiny_office=\""+TOKEN+"\"","tiny_office="+OTHER)),"tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office="+TOKEN+"; tiny_office="+TOKEN,"tiny_office"));
        assertNull(GatewayMain.cookie("tiny_office="+TOKEN+"; unrelated="+"X".repeat(4096),"tiny_office"));
    }

    @Test
    void mapsPlatformFailuresToSafePublicMessages() {
        assertEquals("Session expired. Refresh the office.", PlatformResolvers.publicMessage(Status.Code.UNAUTHENTICATED));
        assertEquals("The office changed. Refresh and try again.", PlatformResolvers.publicMessage(Status.Code.ABORTED));
        assertEquals("The office is temporarily unavailable.", PlatformResolvers.publicMessage(Status.Code.INTERNAL));
    }
}
