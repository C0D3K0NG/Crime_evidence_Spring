"use client";

import Link from "next/link";
import { useAuth } from "@/context/AuthContext";
import { FingerprintLogo } from "@/components/ui/FingerprintLogo";

// The public pages' top bar (landing page and /privacy). Extracted unchanged from the landing page so both pages
// share one header. It is `fixed`, so a page using it must leave room at the top (the landing hero is full-screen
// and centred; /privacy pads its main content). The dashboard has its own sidebar header and does not use this.
export default function SiteHeader() {
  const { user } = useAuth();

  return (
    <nav className="fixed top-0 left-0 right-0 z-50 px-6 py-4 flex items-center justify-between bg-background/0 backdrop-blur-sm">
      <Link
        href="/"
        className="text-xl font-black tracking-tighter text-foreground flex items-center gap-2 rounded-md focus-visible:outline-2 focus-visible:outline-offset-4 focus-visible:outline-ring"
      >
        <span className="w-8 h-8 rounded-lg flex items-center justify-center text-primary">
          <FingerprintLogo className="w-8 h-8" />
        </span>
        BlockEvidence
      </Link>
      <div className="flex items-center gap-4">
        {user ? (
          <Link href={`/dashboard/${user.id}`} className="text-sm font-bold hover:text-primary transition-colors">
            Dashboard
          </Link>
        ) : (
          <Link href="/login" className="text-sm font-bold hover:text-primary transition-colors">
            Login
          </Link>
        )}
      </div>
    </nav>
  );
}
