import Link from "next/link";
import { cn } from "@/lib/utils";

// The site footer, shown on every page: the landing page, /privacy and every dashboard page (the dashboard layout
// renders it under the page content). The login page is a full-height split screen with no room for a footer, so
// it links to /privacy directly under the sign-in form instead.
// No hooks, so it works inside both server and client components.
export default function SiteFooter({ className }: { className?: string }) {
  return (
    <footer className={cn("py-8 px-6 text-xs text-muted-foreground border-t border-border/30", className)}>
      <div className="flex flex-col items-center gap-3 sm:flex-row sm:justify-center sm:gap-6">
        <span>© 2026 BlockEvidence Systems. All rights reserved.</span>
        <nav aria-label="Legal">
          <Link
            href="/privacy"
            className="underline-offset-4 hover:text-primary hover:underline rounded-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          >
            Privacy Policy
          </Link>
        </nav>
      </div>
    </footer>
  );
}
