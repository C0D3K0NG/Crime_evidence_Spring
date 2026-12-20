# Audit-log IP spoofing check (security review 2, item 9, D-113)

## The two halves
1. **The backend** believes X-Forwarded-For only when the TCP peer is the trusted proxy (RemoteIpValve + ClientIpResolver,
   D-087/D-105). This was already covered by `ForwardedClientIpIntegrationTest`:
   - `FromAnUntrustedPeer.spoofedForwardedForIsIgnored`: the audit row records the socket address, not the spoofed one;
   - `FromTheTrustedProxy.aClientPrependedFakeEntryIsIgnored`;
   - `Defaults`.
2. **Caddy** must overwrite, not append, a client-sent header. Until now this was only a comment and a manual check (DR.5).
   New: `CaddyForwardedForIntegrationTest`.

## The Caddyfile lines (deploy/Caddyfile, unchanged)
```
12  # X-Forwarded-For: Caddy SETS it to the address the TCP connection came from and, with no trusted_proxies here,
13  # ignores whatever a client sent ...
23  {$BLOCKEVIDENCE_PUBLIC_HOST} {$BLOCKEVIDENCE_LEGACY_HOSTS} {
24  	reverse_proxy backend:8080
```
There is no `trusted_proxies` in the global `servers` block and no `header_up X-Forwarded-For`. Caddy's default then
replaces the header with the peer's address. Neither side was wrong, so nothing was changed.

## Verified
Manual probe first: the real Caddyfile in `caddy:2.11.9` in front of an echo upstream.
```
no header:   xff=[172.21.0.1] xfp=[http] peer=[172.21.0.3]
spoofed:     xff=[172.21.0.1] xfp=[http] peer=[172.21.0.3]
spoof chain: xff=[172.21.0.1] xfp=[http] peer=[172.21.0.3]
```
Then the automated test, with the image tag read from docker-compose.prod.yml:
```
./mvnw test -Dtest='CaddyForwardedForIntegrationTest,ForwardedClientIpIntegrationTest*'
[INFO] Tests run: 3, ... CaddyForwardedForIntegrationTest
[INFO] Tests run: 3, ... ForwardedClientIpIntegrationTest$Defaults
[INFO] Tests run: 3, ... ForwardedClientIpIntegrationTest$FromAnUntrustedPeer
[INFO] Tests run: 4, ... ForwardedClientIpIntegrationTest$FromTheTrustedProxy
[INFO] Tests run: 1, ... ForwardedClientIpIntegrationTest$NativeWithNoTrustedProxy
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
Mutation check: making Caddy append, with
`reverse_proxy backend:8080 { header_up X-Forwarded-For "{http.request.header.X-Forwarded-For}, {remote_host}" }`,
gave `Tests run: 3, Failures: 3`. The Caddyfile was then restored and `git diff --stat -- deploy/Caddyfile` was empty.
