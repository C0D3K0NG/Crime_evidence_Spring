# Feature: frontend on blockevidence.me (Vercel), backend on api.blockevidence.me (EC2)

**Requested 2026-12-14 by the owner** before the Vercel step (D-102). Before: the backend (Caddy) served the apex
`blockevidence.me`, and `dns-update.sh` rewrote the apex A record on every boot. After:
- `https://blockevidence.me` + `www`: the frontend on Vercel. DNS records are set by hand once, DNS only.
- `https://api.blockevidence.me`: the backend. `dns-update.sh` keeps its A record current, DNS only, TTL 60.

## Scope
- **`deploy/lib.sh` `backend_host_problem`:** the backend name must have 3+ labels and not be `www.*`.
  - `dns-update.sh` refuses before any Cloudflare call, so it can never repoint the frontend's records. It only ever
    queries and writes `name=<backend host>`.
  - `vm-setup.sh` uses the same check; its defaults are now host `api.blockevidence.me` and CORS
    `https://blockevidence.me,https://www.blockevidence.me`.
- **`deploy/Caddyfile` + `docker-compose.prod.yml`:** an optional `BLOCKEVIDENCE_LEGACY_HOSTS` that Caddy serves
  alongside, used only during the switch, so the apex keeps answering until its DNS has moved to Vercel.
- **CORS:** a comma-separated list of three exact origins (apex, www, `<project>.vercel.app`). No application code:
  `CorsProperties` binds the list, `SecurityConfig` uses `setAllowedOrigins` (exact match), and RealLedgerGuard checks
  every entry (its test already covers a comma list).
- **Runbook:**
  - new 5.0: switch an existing VM;
  - 5.1: Vercel with `NEXT_PUBLIC_API_URL=https://api.blockevidence.me`;
  - 5.2: CORS;
  - new 5.3: Vercel domains and Cloudflare records;
  - new 5.4: remove the legacy name;
  - 5.5: the smoke test on the new URLs.
  - SSH and `scp` now use `api.blockevidence.me`.
- **Other files:** `.env.example`, comments in boot.sh and health-check.sh.

## Order of the switch (no moment where the API is unreachable)
1. Pull, then `.env`: host → api, CORS → apex+www, legacy → apex.
2. `dns-update.sh` creates `api`.
3. Restart: Caddy serves api + apex.
4. Verify both names.
5. Vercel project, then append `vercel.app` to CORS.
6. Vercel domains; Cloudflare: add the `www` CNAME, then **edit** the apex A record to Vercel's IP (editing in place,
   so the apex never has no record).
7. Valid Configuration, then remove the legacy name.

The backend is on `api` from step 3 on. The apex moves only in step 6, and until then Caddy still serves it.

## Verified (2026-12-14), actual output
```
EC2-L.27 dns-update.sh vs stand-ins (zone seeded: A blockevidence.me 13.201.34.134, CNAME www -> cname.vercel-dns.com)
D1 host=blockevidence.me      exit=1 "... is a zone apex, which belongs to the frontend on Vercel (D-102); use api.blockevidence.me.
                              Nothing was sent to Cloudflare"   API calls: 0
D2 host=www.blockevidence.me  exit=1 "... is the www name ...; use api.blockevidence.me ..."   API calls: 0
D3 host=api, no record        exit=0 create A api.blockevidence.me -> 203.0.113.9; calls: GET type=A&name=api..., GET type=AAAA&name=api..., POST
D4 second run                 exit=0 already correct; calls: 2 GETs (api only)
D5 new boot IP                exit=0 update; calls: GET, GET, PUT (api record id)
   after every run: ('blockevidence.me','A','13.201.34.134',False,60) and ('www.blockevidence.me','CNAME',...) unchanged
   token in any output: 0
EC2-L.28 caddy adapt (caddy:2.11.9): LEGACY empty -> [['api.blockevidence.me']]; LEGACY=blockevidence.me ->
         [['api.blockevidence.me', 'blockevidence.me']]; protocols ['h1','h2']
EC2-L.29 local prod-overlay backend, CORS = apex,www,blockevidence.vercel.app (guard on, backend healthy):
  https://blockevidence.me                    -> 200  allow-origin: https://blockevidence.me
  https://www.blockevidence.me                -> 200  allow-origin: https://www.blockevidence.me
  https://blockevidence.vercel.app            -> 200  allow-origin: https://blockevidence.vercel.app
  http://blockevidence.me                     -> 403  (none)
  https://api.blockevidence.me                -> 403  (none)
  https://blockevidence.me.evil.com           -> 403  (none)
  https://evil.example                        -> 403  (none)
  https://blockevidence-git-main-x.vercel.app -> 403  (none)
shellcheck -x -S style deploy/*.sh deploy/tests/*.sh: exit 0
```
**Not verifiable here:** real Cloudflare, Vercel's domain verification and certificates, and Let's Encrypt for `api.`
(TEST_CHECKLIST R10b, R11, R11b).
