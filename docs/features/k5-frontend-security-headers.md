# K5 — Frontend security headers and CSP (live audit 2026-12-20)

**Found:** blockevidence.me (Vercel) sent only HSTS. There was no CSP, X-Frame-Options, nosniff, Referrer-Policy or Permissions-Policy.

**Built:** `frontend/next.config.ts` has `headers()` for `/:path*`:
- `Content-Security-Policy`:
  - `default-src 'self'`
  - `script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'` (+ `'unsafe-eval'` only under `next dev`)
  - `connect-src 'self' <origin of NEXT_PUBLIC_API_URL>`
  - `img-src 'self' data: blob:`; `style-src 'self' 'unsafe-inline'`; `font-src 'self'`
  - `frame-ancestors 'none'`; `object-src 'none'`; `base-uri 'self'`; `form-action 'self'`
- `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin`, `Permissions-Policy: camera=(), microphone=(), geolocation=()`
- `Strict-Transport-Security: max-age=63072000; includeSubDomains` (no `preload`)

## Loosened only on proof (D-107)
1. **Started with `script-src 'self'`.** `npm run build && npm run start` in Chrome: 6 inline `self.__next_f.push(...)` scripts were blocked and the login form never hydrated (no React fiber on the inputs). Next's App Router needs these inline bootstrap scripts, so `'unsafe-inline'` was added. A per-request nonce via `proxy.ts` is the documented follow-up.
2. **Dashboard sweep with a `securitypolicyviolation` listener** (as FORENSIC_ANALYST, client-side navigation through every page):
   ```
   connect-src  https://cdn.jsdelivr.net/npm/@lottiefiles/dotlottie-web@0.64.1/dist/dotlottie-player.wasm
   script-src   wasm-eval
   connect-src  https://unpkg.com/@lottiefiles/dotlottie-web@0.64.1/dist/dotlottie-player.wasm
   ```
   The LottieLoader's renderer downloads its WebAssembly from two public CDNs. Instead of trusting those CDNs, `scripts/copy-dotlottie-wasm.mjs` (npm `prebuild`, so it also runs on Vercel) copies the .wasm shipped in the installed package to `public/` (gitignored), and `LottieLoader` calls `setWasmUrl('/dotlottie-player.wasm')`. `'wasm-unsafe-eval'` is still required to compile any WebAssembly. It does not allow JS `eval()`.

## Verified (after the fixes)
```
npm run build
copied ...\node_modules\@lottiefiles\dotlottie-web\dist\dotlottie-player.wasm -> public/dotlottie-player.wasm
✓ Compiled successfully in 10.7s
✓ Generating static pages using 11 workers (7/7)
git check-ignore -v frontend/public/dotlottie-player.wasm
frontend/.gitignore:52:/public/dotlottie-player.wasm
```
`npm run start`, Chrome, listener installed, then every dashboard page visited:
- the dashboard, evidence, cases, custody, analytics, activity, notifications, audit
- evidence/new, cases/[caseId], and two evidence/[id] pages

Result:
```
violations: []
wasm: ["http://localhost:3000/dotlottie-player.wasm"]   (status 200)
```
Hard loads of `/`, `/privacy`, `/login` and `/dashboard/.../analytics` all hydrated, with no broken images, no font errors, and the 3 Recharts charts rendered. `curl -sI http://localhost:3000/login` showed all six headers (the first build). Chrome does not put CSP reports in the extension's console reader, so the in-page `securitypolicyviolation` listener was the check.

**Production note:** the CSP's connect-src is fixed at build time from `NEXT_PUBLIC_API_URL`, so Vercel must have `NEXT_PUBLIC_API_URL=https://api.blockevidence.me` set for the Production build. If it is missing, every API call is blocked. Rollback: promote the previous Vercel deployment (ROLLBACK.md).
