# /dashboard redirect and wrong-user URLs (retest follow-up 1, D-115)

## Found
A live retest found that https://blockevidence.me/dashboard rendered Next's "404 This page could not be found": every
dashboard page lives under `/dashboard/[userId]`, and nothing handled the bare path.

## Built
- `frontend/src/app/dashboard/page.tsx` (client component): once AuthContext has restored the session, `router.replace`
  sends the user to `/dashboard/<own id>`, or to `/login` if there is no session. No API call.
- `frontend/src/app/dashboard/[userId]/layout.tsx`: if the URL's id is not the signed-in user's, it replaces that one
  segment and keeps the rest (`/dashboard/<other>/cases` becomes `/dashboard/<me>/cases`), rendering nothing in between.

## Verified
`npm run build` lists the new static route `○ /dashboard`. The browser checks ran against `npm run start` plus a local
backend on a throwaway, freshly seeded Postgres:

| Check | Result |
|---|---|
| Signed out, open /dashboard | lands on `/login`, 0 CSP violations |
| Signed in as ADMIN, open /dashboard | lands on `/dashboard/5b70b8c5-…`, 0 CSP violations |
| ADMIN opens `/dashboard/00000000-…-0001/cases` | lands on `/dashboard/5b70b8c5-…/cases`; nav links use the ADMIN id; the other id is not in visible text or links (only in Next's inline payload of the first response); 0 CSP violations |
| Signed in as FORENSIC_ANALYST, open /dashboard | lands on `/dashboard/f4553902-…`, 0 CSP violations |

**How violations were counted:** a buffered `ReportingObserver({types:["csp-violation"], buffered:true})` per document
(the redirect is client-side, so one document covers both pages).
- **Control:** adding `<img src="https://csp-control.invalid/probe.png">` was reported as `["img-src", ...]`, so an empty
  result is real.
- **Header present:** `curl -sI` showed `Content-Security-Policy: default-src 'self'; script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'; connect-src 'self' http://localhost:8080; ...`
  on `/dashboard`, `/dashboard/x/cases` and `/login`.

## Observation, not caused by this change
In the automated Chrome every page's load event took about 5–6 s, the existing pages included: `/dashboard/<id>` loaded
directly hit `loadEventEnd` at 14 s while the tab was in the background, and 5.8 s once it was in front. No single
resource took more than 1 s, and the server answered in under 0.3 s (`curl` timings). The redirect fires about 1.6 s after
the load event, once React hydrates. The slowness is in this browser session, not in the redirect.
