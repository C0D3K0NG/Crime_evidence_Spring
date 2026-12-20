"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useAuth } from "@/context/AuthContext";

/**
 * /dashboard with no user id (retest follow-up 1, D-115). Every dashboard page lives under /dashboard/[userId], so a bare
 * /dashboard used to render Next's 404. This page only routes: a signed-in user goes to their own dashboard, anyone else to
 * /login. It reads the session AuthContext already restored from sessionStorage, so it makes no API call. replace(), not
 * push(), so Back does not land on this blank page again.
 */
export default function DashboardIndex() {
    const { user, isAuthenticated, isLoading } = useAuth();
    const router = useRouter();

    useEffect(() => {
        if (isLoading) return;
        router.replace(isAuthenticated && user ? `/dashboard/${user.id}` : "/login");
    }, [isLoading, isAuthenticated, user, router]);

    return (
        <div className="flex h-screen items-center justify-center bg-background text-foreground">
            Loading...
        </div>
    );
}
