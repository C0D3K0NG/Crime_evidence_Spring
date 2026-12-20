# Security review 2: index and the two items not implemented

| Item | Status | Trace |
|---|---|---|
| 1. Case-scoped reads (A5, BOLA) | Built | `a5-case-scoped-reads.md`, D-111, FLOW §24 |
| 2. Integrity and sync sweep (C5) | Built | `c5-integrity-sweep.md`, D-112, FLOW §25 |
| 3. Key rotation on member removal | Stopped (needs a chaincode change); owner chose (c), keep it as a documented gap | this file §3, D-114 |
| 4. XFF spoofing check | Test added, no fix needed | `xff-proxy-spoofing-test.md`, D-113 |
| 5. Server-held keys | Proposal only; owner deferred it (no dependency added) | `docs/THREAT_MODEL.md` §5 |

## 3. Why key rotation stopped

What the brief asks for, step by step: a new content key, re-encrypt the current file and metadata, pin the new
ciphertext, then write a new ledger version via the existing update path.

What the code allows today:
- The ledger stores the **ciphertext** file CID and SHA-256 (F2: verify re-hashes what IPFS returns).
- The chaincode's `UpdateEvidence` changes only `metadataCid` and `metadataSha256`. The file fields are fixed at
  `CreateEvidence`.
- So a re-encrypted file can be pinned, but the ledger cannot be made to point at it, and GET /verify would keep hashing
  the old ciphertext.
- `canCreateOrUpdate` allows COLLECTOR and FORENSIC_ANALYST only. A PROSECUTOR or ADMIN removing a member would have to
  sign as someone else, which breaks C-05/C-08.

**Options for the owner (none started):**
- **(a) A chaincode change:** a `RotateContent` transaction allowing new file and metadata CIDs and hashes with a reason,
  permitted to the case lead's role. It must keep the old values in history. This is the only option that delivers what
  item 3 asks.
- **(b) Metadata-only rotation:** possible today, but the file stays under the old key. I would not ship this, because it
  claims more than it does.
- **(c) Leave it as a documented gap:** member removal already deletes the member's wrapped keys. KNOWN_GAPS E3 says
  plainly that copies already downloaded cannot be revoked by any design.

Because item 3 was not built, the `rotateKeys` flag and the UI checkbox were not added either.
