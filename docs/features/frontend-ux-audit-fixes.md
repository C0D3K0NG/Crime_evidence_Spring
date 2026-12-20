# Frontend UX fixes from the live audit (2026-12-20)

## 5a. "No access" vs "storage unavailable"
**Found:** every `metadataAvailable=false` showed "Metadata unavailable (storage unreachable)", including when the user simply had no content key.
**Built:** `EvidenceResponse.metadataUnavailableReason` (NO_KEY / STORAGE_UNAVAILABLE / CONTENT_MISSING / UNREADABLE). This is additive, so the old field keeps its meaning (D-109). The key check runs first, so a NO_KEY read never touches IPFS. The evidence page shows "You don't have access to this item's content. The ledger information on this page is still shown and verifiable." and disables Download File for NO_KEY. The storage message appears only for STORAGE_UNAVAILABLE.
**Verified:** `EvidenceServiceTest.theUnavailableReasonSeparatesNoKeyFromStorageTrouble` (IPFS down = STORAGE_UNAVAILABLE, no key = NO_KEY). In the browser as FORENSIC_ANALYST on EV-5a43… (screenshot), the no-access text was shown, not the storage text.

## 5b. Role-gated write buttons
`frontend/src/lib/permissions.ts` copies the role sets of `Permissions.java` (D-109):

| Control | Visible to |
|---|---|
| Log New Item | COLLECTOR, FORENSIC_ANALYST |
| Request Transfer | custody roles, and disabled unless you are the current custodian |
| Request Disposal | COLLECTOR, PROSECUTOR |
| Approve/Reject | JUDGE only; others see "Awaiting a judge's decision." |
| New Case, case Edit, Add/Remove member | ADMIN, PROSECUTOR |

There is no evidence "Edit" or "status change" UI in the frontend (never built), so nothing was hidden there (KNOWN_GAPS E2).
**Verified in the browser:**
- FORENSIC_ANALYST:
  - cases list: no New Case
  - case detail: no Edit, no member controls, 0 selects
  - evidence list: Log New Item
  - evidence detail: `Request Transfer [disabled]`, `Download File`, and no Request Disposal / Approve / Reject
- PROSECUTOR on EV-c4e8…: `Request Transfer [disabled] | Request Disposal | Download File | Verify Integrity | Generate Report`. After requesting, they see "Awaiting a judge's decision".
- JUDGE: `Approve`, `Reject` with the decrypted description "Knife photo".

## 5c. Login
`apiErrorMessage`/`loginErrorMessage` in `lib/api.ts` give 401 "Invalid email or password.", a no-response error "Server unreachable, try again.", and otherwise the backend's message. The inputs use `autocomplete="username"` / `"current-password"`. While there, `logApiError` was fixed to read `.error` (it read a nonexistent `.code`).
**Verified:**
- A wrong password shows "Invalid email or password." (zoomed screenshot).
- After stopping the local backend (PID I started), the same submit shows "Server unreachable, try again." (screenshot).
- The served HTML has `autoComplete="current-password"`, and the DOM email input has `autocomplete=username`.

## 5d. Dropdowns and names
- `GET /api/users` (D-110, only id/name/role of enabled users). The frontend has `useUserDirectory()` (module-cached), `nameOf(id)` and `UserSelect`.
- Transfer recipient: custody roles, excluding yourself. Add member: excludes existing members. New Case lead officer: COLLECTOR/FORENSIC_ANALYST/PROSECUTOR.
- Names replace ids in the case team, lead officer, current custodian, disposal requester, history actor and incoming custody sender.

**Verified:**
- The integration test asserts the JSON has exactly `id`, `name` and `role`, with no `email`, and that an anonymous request gets 401.
- In the browser, the add-member select listed `Choose a user to add | Dev ADMIN (ADMIN) | Dev AUDITOR (AUDITOR) | Dev FORENSIC_ANALYST (FORENSIC ANALYST) | Dev JUDGE (JUDGE)`, with existing members excluded. The team list showed `Dev COLLECTOR (COLLECTOR)`, `Dev PROSECUTOR (PROSECUTOR)`.

## 5e. Toasts
`components/ui/Toast.tsx` is home-built, with no new dependency: it uses React context + framer-motion + lucide, which were already installed. It has `aria-live`, role alert/status, success 4 s / error 7 s, and at most 4 at once. It is mounted in the dashboard layout and used for transfer request/accept/reject, disposal request/decision, verify, case create/edit and member add/remove.
**Verified in the browser** (text read from the live region):
- "Integrity verified: stored content matches the ledger hashes."
- "Dev FORENSIC_ANALYST (FORENSIC ANALYST) added to the team."
- "Disposal requested. A judge must approve or reject it."
- "Disposal rejected - status unchanged."

One false alarm: my first screenshot after Reject showed no toast. Polling the live region every 250 ms showed toasts appear at once and persist, so the gap was the screenshot timing.

## Build
```
npx tsc --noEmit                  -> (no output, exit 0)
npm run lint                      -> ✖ 9 problems (0 errors, 9 warnings)   (same 9 as the PP.2 baseline, none new)
npm run build                     -> ✓ Compiled successfully in 10.7s; ✓ Generating static pages (7/7)
```
