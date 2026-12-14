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

const nextConfig: NextConfig = {};

export default nextConfig;
