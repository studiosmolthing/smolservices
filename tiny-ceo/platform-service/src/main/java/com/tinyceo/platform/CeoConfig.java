package com.tinyceo.platform;

import java.net.URI;
import java.util.Map;

/** Optional owner login. Unconfigured environments remain guest-only. */
record CeoConfig(String clientId, String clientSecret, String subject, URI redirectUri) {
    static final String CALLBACK = "/api/v1/ceo/callback";

    static CeoConfig from(Map<String, String> env, boolean cookieSecure, String publicOrigin) {
        String id = env.getOrDefault("CEO_GOOGLE_CLIENT_ID", "");
        String secret = env.getOrDefault("CEO_GOOGLE_CLIENT_SECRET", "");
        String subject = env.getOrDefault("CEO_GOOGLE_SUBJECT", "");
        if (id.isBlank() && secret.isBlank() && subject.isBlank()) return null;
        try {
            URI origin = URI.create(publicOrigin == null ? "" : publicOrigin);
            if (!cookieSecure || !"https".equals(origin.getScheme()) || origin.getHost() == null
                    || origin.getUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || !origin.getRawPath().isEmpty() || id.isBlank() || id.length() > 512 || secret.isBlank()
                    || secret.length() > 512 || !subject.matches("[A-Za-z0-9_-]{1,255}")) throw new IllegalArgumentException();
            return new CeoConfig(id, secret, subject, URI.create(origin + CALLBACK));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("CEO login requires all Google settings, COOKIE_SECURE=true and exact HTTPS PUBLIC_ORIGIN");
        }
    }

    @Override public String toString() { return "CEO Google OIDC config (redacted)"; }
}
