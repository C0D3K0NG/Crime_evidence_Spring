"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import api, { apiErrorMessage, logApiError } from "@/lib/api";
import { useToast } from "@/components/ui/Toast";
import { Loader2, ShieldCheck, ShieldAlert, ShieldQuestion } from "lucide-react";

// Matches com.blockevidence.backend.integrity.IntegritySweepReport (GET /api/admin/integrity; 204 before the first run).
interface SweepReport {
    startedAt: string;
    finishedAt: string;
    itemsChecked: number;
    verified: number;
    tampered: string[];
    contentNotFound: string[];
    missingOnLedger: string[];
    resynced: string[];
    orphanPins: string[];
    errors: string[];
}

function result(r: SweepReport): "ALERTS" | "INCOMPLETE" | "CLEAN" {
    // Same order as IntegritySweepReport.result(): an alert outranks an incomplete run.
    if (r.tampered.length || r.contentNotFound.length || r.missingOnLedger.length) return "ALERTS";
    if (r.errors.length) return "INCOMPLETE";
    return "CLEAN";
}

const POLL_MS = 3000;
const POLL_LIMIT = 40; // two minutes; a sweep of the demo data takes seconds

/**
 * Retest follow-up 3 (D-117): the ADMIN dashboard's view of the C5 integrity sweep - when it last ran, its result, and
 * a button for POST /api/admin/integrity/run. Rendered only for ADMIN (the page checks the role); the backend refuses
 * anyone else anyway. After a 202 it polls the report until a newer finishedAt appears, then toasts the result.
 */
export default function IntegrityCard() {
    const toast = useToast();
    const [report, setReport] = useState<SweepReport | null>(null);
    const [loaded, setLoaded] = useState(false);
    const [running, setRunning] = useState(false);
    const timer = useRef<ReturnType<typeof setTimeout> | null>(null);

    const fetchReport = useCallback(async (): Promise<SweepReport | null> => {
        const r = await api.get("/api/admin/integrity");
        return r.status === 204 || !r.data ? null : (r.data as SweepReport);
    }, []);

    useEffect(() => {
        fetchReport()
            .then(setReport)
            .catch(e => logApiError("Failed to load integrity report", e))
            .finally(() => setLoaded(true));
        return () => {
            if (timer.current) clearTimeout(timer.current);
        };
    }, [fetchReport]);

    const wait = (ms: number) => new Promise<void>(resolve => { timer.current = setTimeout(resolve, ms); });

    const runNow = async () => {
        setRunning(true);
        try {
            await api.post("/api/admin/integrity/run");
        } catch (e) {
            setRunning(false);
            // 409 SWEEP_RUNNING arrives here with the backend's own message ("already running").
            toast.error(apiErrorMessage(e, "Could not start the integrity check."));
            return;
        }
        toast.success("Integrity check started.");
        // 202 only means "started": poll the report until one newer than the last appears.
        const previous = report?.finishedAt;
        for (let attempt = 0; attempt < POLL_LIMIT; attempt++) {
            await wait(POLL_MS);
            try {
                const latest = await fetchReport();
                if (latest && latest.finishedAt !== previous) {
                    setReport(latest);
                    setRunning(false);
                    const outcome = result(latest);
                    if (outcome === "CLEAN") toast.success(`Integrity check clean: ${latest.verified} of ${latest.itemsChecked} items verified.`);
                    else toast.error(`Integrity check finished: ${outcome}. See the details below.`);
                    return;
                }
            } catch (e) {
                logApiError("Failed to poll integrity report", e);
            }
        }
        setRunning(false);
        toast.error("The integrity check is taking longer than expected. Refresh later for its result.");
    };

    const outcome = report ? result(report) : null;
    const Icon = outcome === "CLEAN" ? ShieldCheck : outcome ? ShieldAlert : ShieldQuestion;
    const tone = outcome === "CLEAN" ? "text-green-500" : outcome === "ALERTS" ? "text-red-500" : "text-yellow-500";

    return (
        <div className="rounded-lg border border-border bg-card p-6">
            <div className="flex flex-wrap items-start justify-between gap-4">
                <div className="flex items-start gap-3">
                    <Icon className={`h-6 w-6 shrink-0 ${report ? tone : "text-muted-foreground"}`} aria-hidden />
                    <div>
                        <h3 className="font-medium text-foreground">Integrity check</h3>
                        {!loaded ? (
                            <p className="text-sm text-muted-foreground">Loading...</p>
                        ) : report ? (
                            <p className="text-sm text-muted-foreground">
                                Last run {new Date(report.finishedAt).toLocaleString()}:{" "}
                                <span className={`font-semibold ${tone}`}>{outcome}</span>, {report.verified} of{" "}
                                {report.itemsChecked} items verified
                            </p>
                        ) : (
                            <p className="text-sm text-muted-foreground">
                                No check has completed since the server started. The first scheduled run is a few
                                minutes after startup.
                            </p>
                        )}
                    </div>
                </div>
                <button
                    type="button"
                    onClick={runNow}
                    disabled={running}
                    className="inline-flex items-center gap-2 rounded-md bg-primary px-4 py-2 text-sm font-medium text-primary-foreground hover:bg-primary/90 disabled:opacity-50"
                >
                    {running && <Loader2 className="h-4 w-4 animate-spin" aria-hidden />}
                    {running ? "Checking..." : "Run integrity check now"}
                </button>
            </div>
            {report && outcome !== "CLEAN" && (
                <ul className="mt-4 space-y-1 text-sm text-foreground">
                    {report.tampered.length > 0 && <li>Tampered: {report.tampered.join(", ")}</li>}
                    {report.contentNotFound.length > 0 && <li>Content missing: {report.contentNotFound.join(", ")}</li>}
                    {report.missingOnLedger.length > 0 && <li>No ledger record: {report.missingOnLedger.join(", ")}</li>}
                    {report.errors.length > 0 && <li>Could not check: {report.errors.length} (see the server log)</li>}
                </ul>
            )}
            {report && (report.resynced.length > 0 || report.orphanPins.length > 0) && (
                <p className="mt-2 text-xs text-muted-foreground">
                    {report.resynced.length} read-model rows repaired from the ledger; {report.orphanPins.length} unreferenced
                    IPFS pins (reported only, never removed).
                </p>
            )}
        </div>
    );
}
