"use client";

// Live audit item 5e (DECISIONS D-109): success/error toasts for transfers, disposal, status changes, verify and
// case actions. Built here rather than adding a toast library (C-04: no new dependency); it uses only what the app
// already ships (React context, framer-motion, lucide). Mounted once in the dashboard layout, so every dashboard page
// can call useToast(). Announced to screen readers through an aria-live region; errors use role="alert".

import { createContext, useCallback, useContext, useMemo, useRef, useState } from "react";
import { AnimatePresence, motion } from "framer-motion";
import { CheckCircle2, AlertTriangle, X } from "lucide-react";

type ToastKind = "success" | "error";
interface ToastItem {
    id: number;
    kind: ToastKind;
    message: string;
}
interface ToastApi {
    success: (message: string) => void;
    error: (message: string) => void;
}

const ToastContext = createContext<ToastApi | null>(null);

/** Errors stay longer: they usually carry the backend's reason, which takes longer to read. */
const DURATION_MS: Record<ToastKind, number> = { success: 4000, error: 7000 };
const MAX_VISIBLE = 4;

export function ToastProvider({ children }: { children: React.ReactNode }) {
    const [toasts, setToasts] = useState<ToastItem[]>([]);
    const nextId = useRef(1);

    const dismiss = useCallback((id: number) => {
        setToasts((all) => all.filter((t) => t.id !== id));
    }, []);

    const push = useCallback((kind: ToastKind, message: string) => {
        const id = nextId.current++;
        setToasts((all) => [...all, { id, kind, message }].slice(-MAX_VISIBLE));
        window.setTimeout(() => dismiss(id), DURATION_MS[kind]);
    }, [dismiss]);

    const api = useMemo<ToastApi>(() => ({
        success: (m) => push("success", m),
        error: (m) => push("error", m),
    }), [push]);

    return (
        <ToastContext.Provider value={api}>
            {children}
            <div aria-live="polite" className="fixed bottom-4 right-4 z-[100] flex w-[min(24rem,calc(100vw-2rem))] flex-col gap-2">
                <AnimatePresence initial={false}>
                    {toasts.map((t) => (
                        <motion.div
                            key={t.id}
                            role={t.kind === "error" ? "alert" : "status"}
                            initial={{ opacity: 0, y: 12 }}
                            animate={{ opacity: 1, y: 0 }}
                            exit={{ opacity: 0, x: 24 }}
                            className={`flex items-start gap-3 rounded-lg border px-4 py-3 text-sm shadow-lg backdrop-blur ${
                                t.kind === "success"
                                    ? "border-green-500/30 bg-green-950/80 text-green-100"
                                    : "border-red-500/30 bg-red-950/80 text-red-100"
                            }`}
                        >
                            {t.kind === "success"
                                ? <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0 text-green-400" />
                                : <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-red-400" />}
                            <span className="flex-1 break-words">{t.message}</span>
                            <button type="button" onClick={() => dismiss(t.id)} aria-label="Dismiss notification"
                                className="shrink-0 rounded p-0.5 text-current/70 hover:text-current focus-visible:outline focus-visible:outline-2">
                                <X className="h-4 w-4" />
                            </button>
                        </motion.div>
                    ))}
                </AnimatePresence>
            </div>
        </ToastContext.Provider>
    );
}

export function useToast(): ToastApi {
    const ctx = useContext(ToastContext);
    if (!ctx) {
        throw new Error("useToast must be used inside <ToastProvider> (mounted by the dashboard layout)");
    }
    return ctx;
}
