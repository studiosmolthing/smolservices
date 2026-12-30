# CEO login and visitor view

Optional owner sign-in. The local guest demo works without Google credentials.
This code does not create a Google application, provision a host or publish the office.

## Configure when ready

1. In [Google Cloud Console](https://console.cloud.google.com/auth/clients), create a Web application OAuth client for your approved private HTTPS preview. Register the exact callback: `https://<preview-host>/api/v1/ceo/callback`.
2. Obtain the owner's stable Google `sub` from an independently verified ID token for their own account. Don't trust email, client-supplied identity or the first successful login. Never paste a token or secret into chat or commit it.
3. Run the guest stack once to create its gitignored `.env`. Set the following configuration there (keep the existing database/worker secrets):
   ```dotenv
   COOKIE_SECURE=true
   PUBLIC_ORIGIN=https://<preview-host>
   CEO_GOOGLE_CLIENT_ID=<web-client-id>
   CEO_GOOGLE_CLIENT_SECRET=<client-secret>
   CEO_GOOGLE_SUBJECT=<verified-owner-sub>
   ```
   Keep `.env` private; never expose these configuration values in frontend code, screenshots or PRs.
4. Restart with `./run-local.sh`. Click **CEO sign in** while using the exact private preview URL. Complete Google sign-in yourself only when ready.

Leaving the three CEO variables unset keeps guest mode. Partial or insecure configuration fails startup rather than silently enabling owner access. Removing/changing the allowlist revokes previous mismatched owner sessions on service restart. The owner can hold up to eight active role sessions; expired/revoked owner sessions are removed at the next sign-in, while guest session quotas are unchanged.

## How it works

- Login starts through a same-origin JSON POST and returns Google's fixed authorization URL.
- A five-minute, one-use server attempt binds random browser cookie, state, nonce and PKCE challenge; the cookie is Secure, HttpOnly and SameSite=Lax for the Google callback.
- The server exchanges the code at Google's token endpoint and checks the signed ID token, issuer, audience, expiration, issued-at, nonce and exact subject. No Google access/ID token is persisted or sent to the browser.
- The verified subject creates or reopens a permanent CEO workspace. A fresh 24-hour Secure HttpOnly SameSite=Strict office cookie grants access to that workspace; logout revokes current owner/customer sessions and starts a fresh guest workspace.
- Visitors keep their isolated guest account and may open a read-only CEO office. The projection contains only display-safe birb names, appearance, core availability and map position. It excludes real resource/account IDs, customer/ticket data, private custom labels and capacities. Use only names you intend to share.
- OAuth callback request logs are disabled in Nginx and its proxy response uses no-referrer. The callback redirects to a fixed local URL; authentication failures never echo provider payloads or tokens.

## Routes

| Method and path | Access |
| --- | --- |
| GET /api/v1/ceo/status | Login availability and current owner role |
| POST /api/v1/ceo/login | Same-origin JSON; start browser login |
| GET /api/v1/ceo/callback | One-use state, browser binding and Google code |
| POST /api/v1/ceo/logout | Current CEO session; revoke roles |
| GET /api/v1/ceo/office | Read-only redacted visitor projection |

## Tests and limits

- Local tests cover configuration, one-use state expiry, PKCE, signed-token rejection cases and real HTTP route/guard behavior without contacting Google.
- Real MySQL CI tests cover permanent workspace reuse, logout, guest isolation and the projected fields.
- A genuine provider login and deployment behind an approved HTTPS host still require the owner's configuration and verification.
- Pending login attempts currently live in one platform replica, capped at 128 and expired after five minutes. Restart loses them safely. Before enabling multiple replicas, move attempts into a shared, bounded one-use store.

References: [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect), [Google TokenVerifier Java reference](https://docs.cloud.google.com/java/docs/reference/google-auth-library/latest/com.google.auth.oauth2.TokenVerifier).
