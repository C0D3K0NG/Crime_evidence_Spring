"use client";

// Live audit item 5d: GET /api/users (id, name, role of ENABLED users) - feeds the recipient / member / lead pickers
// and turns raw user ids into names wherever the UI shows one. Fetched once per tab and shared by every page
// (`cached`), since the directory changes only when an account is seeded or disabled.
//
// A disabled or unknown id is not in the directory: nameOf() then falls back to a shortened id, so history rows
// written by since-disabled accounts still render (the ledger keeps their id forever, C-06).

import { useEffect, useState } from "react";
import api, { logApiError } from "@/lib/api";

export interface DirectoryUser {
    id: string;
    name: string;
    role: string;
}

let cached: Promise<DirectoryUser[]> | null = null;

function loadDirectory(): Promise<DirectoryUser[]> {
    if (!cached) {
        cached = api.get<DirectoryUser[]>("/api/users").then((r) => r.data).catch((e) => {
            logApiError("Failed to load the user directory", e);
            cached = null; // let a later page try again instead of caching the failure
            return [];
        });
    }
    return cached;
}

export function useUserDirectory() {
    const [users, setUsers] = useState<DirectoryUser[]>([]);
    const [loading, setLoading] = useState(true);

    useEffect(() => {
        let alive = true;
        loadDirectory().then((list) => {
            if (alive) {
                setUsers(list);
                setLoading(false);
            }
        });
        return () => {
            alive = false;
        };
    }, []);

    const byId = new Map(users.map((u) => [u.id, u]));
    /** "Name (ROLE)" for a known id, else the first 8 characters of the id. */
    const nameOf = (id: string | null | undefined): string => {
        if (!id) return "-";
        const u = byId.get(id);
        return u ? `${u.name} (${u.role.replace("_", " ")})` : `${id.substring(0, 8)}...`;
    };
    return { users, loading, nameOf };
}
