import axios, { type InternalAxiosRequestConfig } from "axios";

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

// ---------------------------------------------------------------------------------------------------------
// N-05 (docs/DEPLOYMENT_READINESS.md): access tokens live 15 minutes (JWT_ACCESS_TTL). Without this, every page
// silently failed after that until the user logged out and in again - which looks broken mid-demo.
//
// On a 401 the request is retried ONCE with a refreshed access token (`_authRetried` marks it, so a retried
// request that 401s again is rejected, never refreshed again - no loop). The refresh call uses bare `axios`,
// not this instance, so a 401 from /api/auth/refresh itself can never re-enter this interceptor.
//
// Concurrency matters here: the backend ROTATES refresh tokens and treats a second use of a retired one as
// theft, revoking every session of that user (AuthService.refresh -> revokeAllAndReject). A page that fires
// several requests at once would otherwise send several refreshes with the same token and log itself out. So
// all 401s that arrive while a refresh is running wait on that ONE refresh (`refreshInFlight`).
//
// If the refresh fails (expired after JWT_REFRESH_TTL, revoked, user deactivated) the session is ended exactly
// like AuthContext.logout's local part, and the browser goes to /login.
// ---------------------------------------------------------------------------------------------------------

type RetriableConfig = InternalAxiosRequestConfig & { _authRetried?: boolean };

/** Endpoints whose 401 means "bad credentials/token", not "access token expired": never refresh for these. */
const NO_REFRESH = ["/api/auth/login", "/api/auth/refresh", "/api/auth/logout"];

let refreshInFlight: Promise<string> | null = null;

function refreshAccessToken(): Promise<string> {
    if (!refreshInFlight) {
        refreshInFlight = (async () => {
            const refreshToken = sessionStorage.getItem("refreshToken");
            if (!refreshToken) {
                throw new Error("no refresh token in this tab's session");
            }
            const response = await axios.post(`${API_BASE_URL}/api/auth/refresh`, { refreshToken });
            const { accessToken, refreshToken: rotated } = response.data as { accessToken: string; refreshToken: string };
            sessionStorage.setItem("accessToken", accessToken);
            sessionStorage.setItem("refreshToken", rotated);
            api.defaults.headers.common["Authorization"] = `Bearer ${accessToken}`;
            return accessToken;
        })().finally(() => {
            refreshInFlight = null;
        });
    }
    return refreshInFlight;
}

function endSession(): void {
    sessionStorage.removeItem("accessToken");
    sessionStorage.removeItem("refreshToken");
    sessionStorage.removeItem("user");
    delete api.defaults.headers.common["Authorization"];
    if (window.location.pathname !== "/login") {
        window.location.assign("/login");
    }
}

api.interceptors.response.use(
    (response) => response,
    async (error) => {
        const original = error.config as RetriableConfig | undefined;
        const unauthorized = axios.isAxiosError(error) && error.response?.status === 401;
        if (!unauthorized || !original || original._authRetried || typeof window === "undefined"
            || NO_REFRESH.some((path) => original.url?.startsWith(path))) {
            return Promise.reject(error);
        }
        original._authRetried = true;
        let accessToken: string;
        try {
            accessToken = await refreshAccessToken();
        } catch {
            endSession();
            return Promise.reject(error);
        }
        // The failed request still carries the OLD token (axios copied the defaults into it when it was sent).
        original.headers.set("Authorization", `Bearer ${accessToken}`);
        return api(original);
    },
);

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
        // K1's ApiError names its machine code `error` (ApiError.java); this read `code` before, which never existed.
        const code = (error.response?.data as { error?: string } | undefined)?.error;
        const method = error.config?.method?.toUpperCase() ?? "";
        console.error(`${context}: ${method} ${error.config?.url ?? ""} -> ${status}${code ? ` ${code}` : ""}`);
    } else {
        console.error(`${context}: ${error instanceof Error ? error.message : String(error)}`);
    }
}

/**
 * Live audit item 5 (toasts, login): the one human-readable message for a failed call. A request that got NO
 * response (backend down, DNS, CORS refusal, offline) is a connectivity problem and must never be reported as the
 * backend's verdict - the login page used to say "Invalid email or password" for that. Otherwise the backend's own
 * K1 `message` is shown (it is written for users, e.g. the 429's "Try again in 40 seconds"), else `fallback`.
 */
export function apiErrorMessage(error: unknown, fallback = "Something went wrong. Please try again."): string {
    if (axios.isAxiosError(error)) {
        if (!error.response) {
            return "Server unreachable, try again.";
        }
        const message = (error.response.data as { message?: string } | undefined)?.message;
        return message || fallback;
    }
    return fallback;
}

/** Login: the only case where a 401 has a fixed meaning (wrong email or password, never "session expired"). */
export function loginErrorMessage(error: unknown): string {
    if (axios.isAxiosError(error) && error.response?.status === 401) {
        return "Invalid email or password.";
    }
    return apiErrorMessage(error, "Sign-in failed. Please try again.");
}
