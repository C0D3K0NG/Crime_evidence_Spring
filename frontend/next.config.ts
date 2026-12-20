import type { NextConfig } from "next";

// The source repo rewrote /api/:path* to its own Express backend on :3001. That backend does not
// exist in this project - every API call now goes straight to the real Spring Boot backend via the
// shared axios instance in src/lib/api.ts (baseURL = NEXT_PUBLIC_API_URL), so no rewrite is needed.

// D-07 (docs/DEPLOYMENT_READINESS.md): NEXT_PUBLIC_API_URL is inlined at BUILD time. Without this check a Vercel
// build that forgot the variable would succeed and ship a site whose every call goes to each visitor's own
// http://localhost:8080. So a production build (`next build`, NODE_ENV=production) fails instead, unless the URL
// is https - or plain http to localhost, which keeps a local `npm run build` against a local backend working.
// `next dev` is not affected. Locally the value comes from .env.local (loaded before this file is evaluated).
if (process.env.NODE_ENV === "production") {
    const apiUrl = process.env.NEXT_PUBLIC_API_URL;
    if (!apiUrl) {
        throw new Error(
            "NEXT_PUBLIC_API_URL is not set. A production build needs the backend's public https:// URL " +
            "(on Vercel: Project Settings -> Environment Variables), e.g. https://api.example.org");
    }
    const local = /^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?\/?$/.test(apiUrl);
    if (!apiUrl.startsWith("https://") && !local) {
        throw new Error(
            `NEXT_PUBLIC_API_URL=${apiUrl} is not https. Browsers block http API calls from an https page ` +
            "(mixed content); use the backend's https:// URL.");
    }
}

// K5 (live audit 2026-12-20, DECISIONS D-107): security headers on every route. The audit found only HSTS on
// blockevidence.me (Vercel's own default). Everything the page loads comes from this origin (next/font self-hosts the
// Google fonts at build time, the Lottie files are in public/), except API calls, which go to NEXT_PUBLIC_API_URL.
// So connect-src is 'self' plus exactly that origin, read at build time like the rest of the app reads it.
function apiOrigin(): string {
    const raw = process.env.NEXT_PUBLIC_API_URL ?? "http://localhost:8080";
    try {
        return new URL(raw).origin;
    } catch {
        // The production check above already refused a missing/odd URL; in `next dev` fall back to the default.
        return "http://localhost:8080";
    }
}

const isDev = process.env.NODE_ENV !== "production";

const contentSecurityPolicy = [
    "default-src 'self'",
    // SCRIPT-SRC: see D-107 for what the production-build browser check proved is needed here and why.
    // 'unsafe-eval' is dev only: React's dev build and Fast Refresh evaluate code; `next build` output does not.
    // 'unsafe-inline' is PROVEN necessary (TEST_CHECKLIST LA.3.2): `next build` output carries inline
    // `self.__next_f.push(...)` bootstrap scripts whose content differs per page and per build, so no hash list can cover
    // them; with 'self' alone the browser blocks them and React never hydrates (login form dead). The only stricter
    // option is a per-request nonce set in proxy.ts, which forces every static page to render dynamically - logged as
    // the follow-up in D-107, not done here.
    // 'wasm-unsafe-eval' is PROVEN necessary too (LA.3.3): LottieLoader's DotLottie renderer is WebAssembly, and the
    // browser refuses to compile any WebAssembly without it. It allows WebAssembly compilation only, not JS eval().
    `script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'${isDev ? " 'unsafe-eval'" : ""}`,
    `connect-src 'self' ${apiOrigin()}`,
    "img-src 'self' data: blob:",
    // framer-motion, Recharts and Next's own font/layout code write inline style attributes.
    "style-src 'self' 'unsafe-inline'",
    "font-src 'self'",
    "frame-ancestors 'none'",
    "object-src 'none'",
    "base-uri 'self'",
    "form-action 'self'",
].join("; ");

const securityHeaders = [
    { key: "Content-Security-Policy", value: contentSecurityPolicy },
    { key: "X-Frame-Options", value: "DENY" },
    { key: "X-Content-Type-Options", value: "nosniff" },
    { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
    { key: "Permissions-Policy", value: "camera=(), microphone=(), geolocation=()" },
    // Two years, every subdomain (api.blockevidence.me is HTTPS-only behind Caddy already). No `preload`: that is a
    // one-way submission to browser lists and was not asked for.
    { key: "Strict-Transport-Security", value: "max-age=63072000; includeSubDomains" },
];

const nextConfig: NextConfig = {
    async headers() {
        return [{ source: "/:path*", headers: securityHeaders }];
    },
};

export default nextConfig;
