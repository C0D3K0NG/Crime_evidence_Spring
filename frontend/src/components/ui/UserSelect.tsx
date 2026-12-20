"use client";

// Live audit item 5d: a <select> of directory users, replacing the raw-UUID text inputs. `allowedRoles` mirrors the
// backend's own rule for that field (e.g. a transfer receiver must hold a HOLD_CUSTODY role, a lead officer one of
// CaseService.CAN_LEAD), so the list offers only people the server would accept; the server still re-checks.

import type { DirectoryUser } from "@/lib/users";

interface Props {
    users: DirectoryUser[];
    value: string;
    onChange: (id: string) => void;
    allowedRoles?: string[];
    excludeIds?: string[];
    placeholder: string;
    loading?: boolean;
    className?: string;
    id?: string;
    ariaLabel?: string;
}

export default function UserSelect({ users, value, onChange, allowedRoles, excludeIds = [], placeholder, loading,
    className, id, ariaLabel }: Props) {
    const options = users.filter((u) => (!allowedRoles || allowedRoles.includes(u.role)) && !excludeIds.includes(u.id));
    return (
        <select id={id} aria-label={ariaLabel} value={value} onChange={(e) => onChange(e.target.value)}
            className={className ?? "flex h-10 w-full rounded-md border border-input bg-background px-3 py-2 text-sm"}>
            <option value="">{loading ? "Loading users..." : options.length ? placeholder : "No eligible users"}</option>
            {options.map((u) => (
                <option key={u.id} value={u.id}>{u.name} ({u.role.replace("_", " ")})</option>
            ))}
        </select>
    );
}
