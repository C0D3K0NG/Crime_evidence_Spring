# Feature: Privacy Policy page, footer link and privacy notice (frontend, D-103)

## Scope
Owner request (2026-12-14): public `/privacy`, a "Privacy Policy" footer link on every page and on login, a small
first-visit notice that is not a consent wall. No backend change. Rollback: `docs/ROLLBACK.md` top entry, tag
`pre-privacy-policy`.

## What was built
| File | What |
|---|---|
| `frontend/src/lib/site.ts` | `PRIVACY_CONTACT_EMAIL` (default `privacy@blockevidence.me`, the one place to change it), last-updated date, notice storage key |
| `frontend/src/components/site/SiteHeader.tsx` | the landing page's nav, extracted; logo now links home |
| `frontend/src/components/site/SiteFooter.tsx` | footer with the Privacy Policy link; used on `/`, `/privacy`, every dashboard page |
| `frontend/src/app/privacy/page.tsx` | the policy (server component, statically prerendered, no login) |
| `frontend/src/components/site/PrivacyNotice.tsx` | the notice, mounted in `app/layout.tsx`; hidden on `/privacy` |
| `app/page.tsx`, `app/login/page.tsx`, `app/dashboard/[userId]/layout.tsx` | use the shared header/footer; login gets a link under the form |

## How each policy claim was sourced (read before writing; re-check these if the code changes)
| Claim | Source |
|---|---|
| Account fields: name, email, department, role, created, enabled; bcrypt password hash | `model/User.java`, `SecurityConfig.passwordEncoder()` |
| Refresh tokens stored only as SHA-256 hash; access 15 min, refresh 7 days | `model/RefreshToken.java`, `application.yml` `jwt.access-ttl/refresh-ttl` |
| Audit log: VIEW, DOWNLOAD, ACCESS_DENIED, AUTH_FAILED, TOKEN_USED_AFTER_DEACTIVATION, with user id, email, resource, IP, time | `audit/AuditAction.java`, `audit/AuditLog.java`, `AuditService.currentIp()` (real client IP via RemoteIpValve) |
| Evidence details: type, description, location, notes, collectedAt, collector, file name/type/size/hash | `domain/EvidenceMetadata.java` |
| File + metadata AES-256-GCM per item, key wrapped per user | `EvidenceService.storeFile/storeMetadata`, `crypto/ContentKeyService` |
| IPFS not on the public network | `docker-compose.yml` `daemon --offline` (C-09) |
| Ledger holds ids, hashes, CIDs, statuses, times, actor account id + role; no names/emails | C-06, `scripts/fabric/enroll_users.sh` (`--id.name` = user id, `role` attr), A2 |
| In-app notifications (custody transfer, tamper alert, case activity) | `notification/NotificationService.java` |
| Services not internet-facing, only HTTPS | `deploy/health-check.sh` exposure stage (D-101), Caddy |
| AWS Mumbai | `deploy/README.md` (ap-south-1) |
| Cloudflare DNS only | D-102, `dns-update.sh` proxied=false |
| No cookies; sessionStorage holds tokens + profile; localStorage only the notice flag | `context/AuthContext.tsx`, `lib/api.ts`, `PrivacyNotice.tsx` |
| Fonts self-hosted, no third-party scripts | `next/font/google` (downloaded at build), grep of `frontend/src` for external URLs |
| No automatic deletion of accounts / audit rows; evidence never deleted (archive/dispose) | no `@Scheduled`/delete of those in `src/main/java`; C-02, B5 |
| Server logs rotate (10 MB x 3) | `docker-compose.prod.yml` `x-logging` |

Deliberately not claimed: a retention period, DPO, a fixed grievance response time (the text says "within the time
required by law"), encryption of the database at rest, analytics of any kind.

## Verification (2026-12-14, commands + actual output)
- `npx tsc --noEmit` -> `TSC_OK` (no output from tsc).
- `npm run lint` -> `✖ 9 problems (0 errors, 9 warnings)`. Baseline with the change stashed: the same
  `✖ 9 problems (0 errors, 9 warnings)` (all pre-existing unused vars / `<img>` in `app/page.tsx`, `SpotlightEffect.tsx`).
- `npm run build` -> success; route table includes `└ ○ /privacy` (static).
- `next start -p 3100`, Chrome:
  - `/` at 1536 px: notice visible at the bottom; footer link `Privacy Policy -> /privacy`.
  - `/privacy` at 1536 px: header, title, `Last updated: 14 December 2026`, 12-item contents box; notice NOT shown.
    DOM: `h1: 1`, `main h2: 13` (12 sections + "On this page"), no horizontal overflow.
  - 390 px (same-origin iframes): `/privacy` `{notice:false, overflowX:false}`, `/` `{notice:true, overflowX:false}`,
    `/login` `{notice:true, overflowX:false, privacyLinks:2}`; layout wraps cleanly (screenshot checked).
  - Clicking OK: `localStorage['be.privacyNoticeDismissed'] = "1"`, notice gone in all three frames (storage event).
  - Dashboard (fake session, no backend) at 389 px and 1098 px: footer link `/privacy` at the end of the scroll area.
  - Keyboard: notice button focusable, `outline: solid 1.6px` when focused; tab order link -> button.
  - Console after reload: no hydration errors (only the expected "GET /api/dashboard -> no response", no backend running).
- Test data (fake sessionStorage, the flag) cleared afterwards.

## Not verified
On the live Vercel deployment (owner check V14 in TEST_CHECKLIST). Real screen-reader pass not done.
