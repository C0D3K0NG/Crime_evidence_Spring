"use client";

import { useEffect, useState } from "react";
import { useRouter, usePathname, useParams } from "next/navigation";
import Link from "next/link";
import { useAuth } from "@/context/AuthContext";
import {
    LayoutDashboard,
    FileText,
    Activity,
    LogOut,
    Menu,
    X,
    FolderOpen,
    BarChart2,
    Bell,
    Rss,
    ShieldAlert,
} from "lucide-react";
import { cn } from "@/lib/utils";
import { FingerprintLogo } from "@/components/ui/FingerprintLogo";
import SiteFooter from "@/components/site/SiteFooter";
import { ToastProvider } from "@/components/ui/Toast";

export default function DashboardLayout({
    children,
}: {
    children: React.ReactNode;
}) {
    const { user, isAuthenticated, isLoading, logout } = useAuth();
    const router = useRouter();
    const pathname = usePathname();
    const params = useParams();
    const [sidebarOpen, setSidebarOpen] = useState(false);
    const userId = params.userId as string;

    useEffect(() => {
        if (!isLoading && !isAuthenticated) {
            router.push("/login");
        }
    }, [isLoading, isAuthenticated, router]);

    // Retest follow-up 1 (D-115): the id in the URL is only a path segment - every API call is made as the JWT's user, so
    // another user's id never showed their data. It did leave a misleading URL (and nav links built from it), so swap
    // that one segment for the signed-in user's id and keep the rest of the path (/dashboard/<other>/cases ->
    // /dashboard/<me>/cases). replace() so Back does not bounce between the two.
    const wrongUser = !isLoading && isAuthenticated && !!user && !!userId && userId !== user.id;
    useEffect(() => {
        if (wrongUser && user) {
            const rest = pathname.split("/").slice(3).join("/");
            router.replace(`/dashboard/${user.id}${rest ? `/${rest}` : ""}`);
        }
    }, [wrongUser, user, pathname, router]);

    if (isLoading) {
        return (
            <div className="flex h-screen items-center justify-center bg-background text-foreground">
                Loading...
            </div>
        );
    }

    if (!isAuthenticated || wrongUser) return null;

    const navigation = [
        { name: "Dashboard", href: `/dashboard/${userId}`, icon: LayoutDashboard },
        { name: "Evidence", href: `/dashboard/${userId}/evidence`, icon: FileText },
        { name: "Cases", href: `/dashboard/${userId}/cases`, icon: FolderOpen },
        { name: "Chain of Custody", href: `/dashboard/${userId}/custody`, icon: Activity },
        { name: "Analytics", href: `/dashboard/${userId}/analytics`, icon: BarChart2 },
        { name: "Activity Feed", href: `/dashboard/${userId}/activity`, icon: Rss },
        { name: "Notifications", href: `/dashboard/${userId}/notifications`, icon: Bell },
        // Shown to every role, same principle as every other authorization check in this app - a
        // non-ADMIN/AUDITOR gets a real 403 back from the page itself, not hidden by a client-side guess.
        { name: "Audit Log", href: `/dashboard/${userId}/audit`, icon: ShieldAlert },
    ];

    return (
        <ToastProvider>
        <div className="flex h-screen overflow-hidden bg-background">
            {/* Mobile Sidebar Overlay */}
            {sidebarOpen && (
                <div
                    className="fixed inset-0 z-40 bg-background/80 backdrop-blur-sm lg:hidden"
                    onClick={() => setSidebarOpen(false)}
                />
            )}

            {/* Sidebar */}
            <aside
                className={cn(
                    "fixed inset-y-0 left-0 z-50 w-64 transform border-r border-border bg-card transition-transform duration-300 lg:static lg:translate-x-0",
                    sidebarOpen ? "translate-x-0" : "-translate-x-full"
                )}
            >
                <div className="flex h-16 items-center justify-between px-6 border-b border-border">
                    <Link href={`/dashboard/${userId}`} className="flex items-center gap-2">
                        <FingerprintLogo className="h-8 w-8 text-primary" />
                        <span className="text-lg font-bold text-primary">BlockEvidence</span>
                    </Link>
                    <button
                        className="lg:hidden text-muted-foreground hover:text-primary"
                        onClick={() => setSidebarOpen(false)}
                    >
                        <X className="h-6 w-6" />
                    </button>
                </div>

                <nav className="flex-1 space-y-1 px-4 py-6">
                    {navigation.map((item) => {
                        const isActive = pathname === item.href;
                        return (
                            <Link
                                key={item.name}
                                href={item.href}
                                className={cn(
                                    "group flex items-center gap-3 px-4 py-3 text-sm font-medium rounded-lg transition-all duration-200",
                                    isActive
                                        ? "bg-primary/10 text-primary"
                                        : "text-muted-foreground hover:bg-muted hover:text-foreground"
                                )}
                            >
                                <item.icon
                                    className={cn(
                                        "h-5 w-5 transition-colors",
                                        isActive ? "text-primary" : "text-muted-foreground group-hover:text-white"
                                    )}
                                />
                                {item.name}
                            </Link>
                        );
                    })}
                </nav>


                <div className="p-4 border-t border-border mt-auto">
                    <div className="mb-4">
                        <div className="flex items-center gap-3 px-2 py-2">
                            <div className="h-8 w-8 rounded-md bg-muted flex items-center justify-center text-primary font-bold border border-border">
                                {user?.fullName?.charAt(0) || "U"}
                            </div>
                            <div className="overflow-hidden">
                                <p className="truncate text-sm font-medium text-foreground">{user?.fullName}</p>
                                <p className="truncate text-xs text-muted-foreground capitalize">{user?.role}</p>
                            </div>
                        </div>
                    </div>
                    <button
                        onClick={logout}
                        className="flex w-full items-center gap-3 px-4 py-2 text-sm font-medium text-destructive hover:bg-destructive/10 rounded-lg transition-colors"
                    >
                        <LogOut className="h-4 w-4" />
                        Sign Out
                    </button>
                </div>
            </aside>

            {/* Main Content */}
            <div className="flex flex-1 flex-col overflow-hidden">
                <header className="flex h-16 items-center justify-between border-b border-border bg-card px-4 lg:px-6">
                    <button
                        className="rounded-md p-2 text-muted-foreground hover:bg-muted lg:hidden"
                        onClick={() => setSidebarOpen(true)}
                    >
                        <Menu className="h-6 w-6" />
                    </button>
                    <div className="flex items-center gap-4">
                        <span className="text-sm text-muted-foreground hidden sm:inline-block">
                            {user?.fullName}
                        </span>
                        <span className="text-xs px-2 py-0.5 rounded-full bg-primary/10 text-primary border border-primary/20 capitalize">
                            {user?.role?.replace('_', ' ')}
                        </span>
                    </div>
                </header>

                <main className="flex-1 overflow-y-auto bg-background p-4 lg:p-8">
                    {children}
                    {/* Site footer (Privacy Policy link) at the end of every dashboard page's scroll area. */}
                    <SiteFooter className="mt-12 -mx-4 -mb-4 lg:-mx-8 lg:-mb-8" />
                </main>
            </div>
        </div>
        </ToastProvider>
    );
}
