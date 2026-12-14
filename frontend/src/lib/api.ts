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

/**
 * S-11 (docs/DEPLOYMENT_READINESS.md): the ONE way pages log a failed call. Logging the raw axios error object
 * prints its `config`, and `config.headers.Authorization` is the user's bearer token - visible in the console,
 * and so in screenshots and screen-shares during a demo. This logs only what helps debugging: method, path,
 * HTTP status and the backend's error code (K1's ApiError.code, never a secret).
 */
export function logApiError(context: string, error: unknown): void {
    if (axios.isAxiosError(error)) {
        const status = error.response?.status ?? "no response";
        const code = (error.response?.data as { code?: string } | undefined)?.code;
        const method = error.config?.method?.toUpperCase() ?? "";
        console.error(`${context}: ${method} ${error.config?.url ?? ""} -> ${status}${code ? ` ${code}` : ""}`);
    } else {
        console.error(`${context}: ${error instanceof Error ? error.message : String(error)}`);
    }
}
