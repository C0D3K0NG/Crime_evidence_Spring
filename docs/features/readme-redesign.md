# Feature: root README redesign (docs only)

## Scope
Owner request (2026-12-14): rewrite `README.md` as a product README with the owner-supplied banner and lifecycle SVGs
(`docs/assets/`, committed unchanged in this branch), Mermaid diagrams, role matrix, feature cards, API table, getting
started, production summary, structure, docs index, roadmap and contributing. No code touched.

## Where each claim comes from
| README part | Source read |
|---|---|
| Status diagram | `chaincode/evidence/policy.go` `statusTransitions`; `evidence.go` `RequestDisposal` (any non-DISPOSED status, no pending request), `ApproveDisposal` (JUDGE, not the requester, only path to DISPOSED), `RejectDisposal`, `loadEditable` (DISPOSED is final) |
| Role matrix | `policy.go` `can*` sets and `security/Permissions.java` (+ `MANAGE_CASES`, `READ_AUDIT_LOG`) |
| API table | every `@*Mapping` in `src/main/java/**/controller` (37 endpoints) + `/actuator/health` |
| Registration sequence | `EvidenceService.register/storeFile/storeMetadata` (hash over the ciphertext), `ContentKeyService`, `sync/EventProcessor` (activity, projection, notifications, checkpoint in one transaction), `VerificationStatus` |
| Versions | `pom.xml` (Boot 4.1.1, Java 21), `deploy/lib.sh` (Fabric 2.5.15, channel crimechannel), `docker-compose.yml` (postgres:16-alpine, kubo offline), `frontend/package.json` (next 16.1.6), `chaincode/evidence/go.mod` |
| Production | `deploy/boot.sh`, `update.sh`, `backup-identities.sh`, `health-check.sh`, `vm-setup.sh` (.env root 0600) |
| Roadmap | `docs/KNOWN_GAPS.md`, `docs/HANDOVER.md` (A4, A5, K4, L4, I2, J1-J2, Polygon/web3j) |
| Tier 1 / Tier 2 | previous README, unchanged in substance |

## Verification (2026-12-14)
- Relative links and images: script over every `](...)`, `src=`, `href=` -> 16/16 `OK`, 0 `MISS`.
- Mermaid: a local page (scratchpad, Mermaid 11 + marked from jsdelivr) ran `mermaid.parse` on the 3 blocks ->
  `[{i:0,ok:true},{i:1,ok:true},{i:2,ok:true}]`, and rendered each on white and on `#0d1117`: 6 SVGs, 0 render errors.
  Fixed from the first look: architecture and state diagram switched to top-to-bottom (were too wide to read), the
  sequence actor became a boxed participant (its label was invisible on white).
- Images in the page: `{total:12, loaded:12, broken:[]}` (banner, lifecycle, 10 shields.io badges).
- Scan for IPs, tokens, Zone ID, and the wording the owner excluded: only `127.0.0.1` (loopback, intended).
- Not checked: GitHub's own renderer (alerts are GitHub-only; syntax `> [!NOTE]` on its own line). Check on the PR's
  "Files changed" → rich diff, or the branch page, before merging.
