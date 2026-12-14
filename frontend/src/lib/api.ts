import axios from "axios";

// Single source of truth for the backend's base URL. Every page imports THIS instance instead of
// bare axios, so there is exactly one place that knows where the Spring Boot backend lives (never
// the source repo's :3000 fallback or :3001 rewrite - both pointed at things that don't exist here).
// D-07: the localhost fallback is for `next dev` only. A production build without NEXT_PUBLIC_API_URL already
// failed in next.config.ts, so in production this is always the configured URL, never a silent localhost.
export const API_BASE_URL =
    process.env.NEXT_PUBLIC_API_URL ||
    (process.env.NODE_ENV === "production" ? "" : "http://localhost:8080");

const api = axios.create({
    baseURL: API_BASE_URL,
});

export default api;
