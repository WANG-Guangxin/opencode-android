# Reverse-proxy sign-in

A fork addition, not ported from iOS. It lets the app connect to an OpenCode server that sits
behind a reverse proxy that signs people in — an nginx `auth_request` in front of
[Authelia](https://www.authelia.com/), oauth2-proxy, Cloudflare Access, and the like.

## The problem it solves

With `auth_request` in front of the server, every request without the proxy's session cookie is
answered with a redirect to the proxy's own sign-in page:

```
$ curl -sD - https://opencode.example.com/api/info | head -4
HTTP/2 302
location: https://auth.example.com/?rd=https%3A%2F%2Fopencode.example.com%2Fapi%2Finfo
```

OkHttp follows that redirect, the app gets an HTML page with status 200 where it expected JSON,
and the connection fails with a decode error that says nothing about the real cause. A WebSocket
or SSE stream sees a page of HTML and reports "the event stream ended".

The app cannot sign in at the proxy on the server's behalf: the proxy owns that page, its password
form and its second factor.

## How it works

1. **Sign in where the proxy asks.** New Server (or Edit Server) → **Reverse Proxy** →
   **Sign In Through the Proxy** opens the server's own address in a `WebView`. The proxy's sign-in
   page comes up, the person signs in there, and the proxy sends the page back to the server.
2. **Keep what the proxy left.** When the page lands back on the server's origin, the app reads
   the cookies the `WebView`'s `CookieManager` holds for that address and saves the cookie header
   on the server (`OpenCodeServer.proxyCookie`), next to its name and password.
3. **Send it with every request.** `OpenCodeServer.authorize` adds `Cookie` to every request the
   app makes to that server — REST, the event stream, uploads, image reads, the client-tools
   WebSocket — and to nothing else: a request to another host never carries it.
4. **Say so when it expires.** A redirect, or an HTML page where JSON belongs, becomes
   `OpenCodeClientError.proxySignInRequired`. The connection screen shows the proxy's own message
   ("A sign-in page answered instead of the server…") and offers **Sign In Through the Proxy**
   again, which is the same one-line flow.

**Sign In Again** under the same heading replaces the cookie, for a session the proxy has
expired; **Sign Out** drops it, and the next connect asks for the sign-in again.

## Server setup

Nothing to change beyond what the proxy already does, as long as it signs people in by redirecting
(a browser flow) rather than by a challenge the app could answer (`401` + `WWW-Authenticate`).

The nginx side that this was built against, for reference:

```nginx
location /internal/authelia/authverify {
    internal;
    proxy_pass http://authelia:9091/api/authz/auth-request;
    proxy_set_header X-Original-Method $request_method;
    proxy_set_header X-Original-URL $scheme://$http_host$request_uri;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_set_header Content-Length "";
    proxy_set_header Connection "";
    # Never pass the app's own credentials to the proxy.
    proxy_set_header Authorization "";
    proxy_pass_request_body off;
}

location ^~ / {
    auth_request /internal/authelia/authverify;
    auth_request_set $redirect $upstream_http_location;
    error_page 401 =302 $redirect;
    proxy_pass http://opencode:4096;
    proxy_set_header Host $host;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $http_connection;
    proxy_http_version 1.1;
}
```

The proxy's session cookie must apply to the server's host — Authelia's
`session.cookies[].domain` (`example.com` covers `opencode.example.com` and `auth.example.com`
alike). `HttpOnly` is fine: the app reads the cookie from the platform, not from JavaScript.

### Alternative: a shared header token

Where a browser sign-in is not wanted (a kiosk, a headless test), a header the proxy accepts
skips it. Custom headers already ship (**Headers** in the server form); the proxy has to stop
asking for the sign-in when the header matches:

```nginx
map $http_x_opencode_token $opencode_signed_in {
    default 0;
    "REPLACE-WITH-A-LONG-RANDOM-SECRET" 1;
}

location = /internal/authelia/authverify {
    internal;
    if ($opencode_signed_in = 1) { return 204; }
    proxy_pass http://authelia:9091/api/authz/auth-request;
    # …
}
```

Any client holding that header is in without the second factor, so treat the value like a
password: only over HTTPS, and rotate it if the phone is lost.

## Limits

- **The cookie is a bearer credential.** It is stored with the server entry, in the same place and
  with the same protection as the server's password, and the interface never shows it back.
- **Proxy sessions expire.** Authelia's `session.inactivity` (7 days by default) and any restart
  of the proxy (Authelia keeps sessions in memory unless it has Redis) end the session; the
  connection screen asks for the sign-in again with the proxy's own message.
- **A session that expires while Home is open** shows as a failed connection in Home rather than
  a prompt. The way back: the drawer's server menu → **Manage Servers…** → **Edit** the server →
  **Sign In Again** → **Save and connect** (or the connection screen, when the app opens on it).
- **The sign-in page is rendered by the platform `WebView`.** Sites that refuse to run in a
  `WebView` (some banks, some SSO vendors) would need Custom Tabs and a different way to read the
  cookie back.

## Tests

`server/src/test/kotlin/ai/opencode/server/ProxySignInTests.kt`: the cookie goes to this server's
origins only and merges with a `Cookie` header the person set; a real request carries it; an HTML
answer or a redirect on an API route is reported as `proxySignInRequired`.
