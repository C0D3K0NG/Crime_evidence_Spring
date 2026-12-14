"use client";

import { useSyncExternalStore } from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { PRIVACY_NOTICE_STORAGE_KEY } from "@/lib/site";

// First-visit privacy notice, mounted once in the root layout so it can appear on any page.
//
// It is an informational notice, NOT a consent banner: the site sets no cookies and loads no analytics or
// advertising scripts, so there is nothing to accept or reject. It never blocks the page (no overlay, no focus
// trap) and is not shown on /privacy itself, where it would only repeat the page.
//
// Dismissal is remembered in localStorage. Reading it goes through useSyncExternalStore rather than
// useEffect + setState: the server snapshot says "dismissed", so the server HTML never contains the notice (no
// hydration mismatch, no flash for returning visitors), and the client snapshot reads the real value right after
// hydration. localStorage can throw (blocked storage, some private modes), so every access is wrapped; if it
// throws, the dismissal is kept in memory for this page load and the notice comes back on the next visit.

let dismissedInMemory = false;
const listeners = new Set<() => void>();

function readDismissed(): boolean {
  if (dismissedInMemory) return true;
  try {
    return window.localStorage.getItem(PRIVACY_NOTICE_STORAGE_KEY) === "1";
  } catch {
    return false;
  }
}

function subscribe(onChange: () => void): () => void {
  listeners.add(onChange);
  // Another tab dismissing it hides it here too.
  window.addEventListener("storage", onChange);
  return () => {
    listeners.delete(onChange);
    window.removeEventListener("storage", onChange);
  };
}

function dismiss(): void {
  dismissedInMemory = true;
  try {
    window.localStorage.setItem(PRIVACY_NOTICE_STORAGE_KEY, "1");
  } catch {
    // Storage unavailable: the in-memory flag above still hides it for this page load.
  }
  listeners.forEach((notify) => notify());
}

export default function PrivacyNotice() {
  const dismissed = useSyncExternalStore(subscribe, readDismissed, () => true);
  const pathname = usePathname();

  if (dismissed || pathname === "/privacy") return null;

  return (
    <div className="pointer-events-none fixed inset-x-0 bottom-0 z-[60] flex justify-center p-4">
      <section
        aria-label="Privacy notice"
        className="pointer-events-auto flex w-full max-w-xl flex-col gap-3 rounded-lg border border-border bg-card/95 p-4 text-sm text-card-foreground shadow-lg shadow-black/40 backdrop-blur sm:flex-row sm:items-center sm:gap-4"
      >
        <p className="flex-1 leading-relaxed">
          We only use essential browser storage to keep you signed in. No advertising or analytics.{" "}
          <Link
            href="/privacy"
            className="font-medium text-primary underline underline-offset-4 hover:brightness-110 rounded-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          >
            Privacy Policy
          </Link>
        </p>
        <button
          type="button"
          onClick={dismiss}
          className="self-end rounded-md bg-primary px-4 py-2 text-sm font-semibold text-primary-foreground transition hover:brightness-110 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring sm:self-auto"
        >
          OK
        </button>
      </section>
    </div>
  );
}
