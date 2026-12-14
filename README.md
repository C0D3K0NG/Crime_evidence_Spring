<div align="center">

<img src="docs/assets/readme-banner.svg" alt="BlockEvidence: tamper-evident chain of custody on Hyperledger Fabric" width="100%">

### Tamper-evident digital evidence management: every action signed by the person who took it, on a permissioned blockchain.

<p>
  <img alt="Java 21" src="https://img.shields.io/badge/Java-21-22c55e?style=for-the-badge&logo=openjdk&logoColor=white">
  <img alt="Spring Boot 4.1.1" src="https://img.shields.io/badge/Spring%20Boot-4.1.1-22c55e?style=for-the-badge&logo=springboot&logoColor=white">
  <img alt="Hyperledger Fabric 2.5" src="https://img.shields.io/badge/Hyperledger%20Fabric-2.5-4fbf4a?style=for-the-badge">
  <img alt="Go chaincode" src="https://img.shields.io/badge/Chaincode-Go-4fbf4a?style=for-the-badge&logo=go&logoColor=white">
  <img alt="Next.js 16" src="https://img.shields.io/badge/Next.js-16-8fba2a?style=for-the-badge&logo=nextdotjs&logoColor=white">
  <img alt="PostgreSQL 16" src="https://img.shields.io/badge/PostgreSQL-16-8fba2a?style=for-the-badge&logo=postgresql&logoColor=white">
  <img alt="IPFS" src="https://img.shields.io/badge/IPFS-Kubo%20offline-c9a51a?style=for-the-badge&logo=ipfs&logoColor=white">
  <img alt="Docker" src="https://img.shields.io/badge/Docker-Compose-c9a51a?style=for-the-badge&logo=docker&logoColor=white">
  <img alt="AWS EC2" src="https://img.shields.io/badge/AWS-EC2-f59e0b?style=for-the-badge">
  <img alt="Vercel" src="https://img.shields.io/badge/Vercel-frontend-f59e0b?style=for-the-badge&logo=vercel&logoColor=white">
</p>

**[Live site](https://blockevidence.me)** · **[API health](https://api.blockevidence.me/actuator/health)** · **[Swagger](https://api.blockevidence.me/swagger-ui.html)** · **[Docs](docs/HANDOVER.md)** · **[Deployment runbook](deploy/README.md)**

</div>

---

## 🔍 What it is

BlockEvidence records digital and physical evidence and its full chain of custody. Files are encrypted and stored
off-chain on IPFS. Their hashes, every status change and every custody hand-over are written to a permissioned
Hyperledger Fabric ledger, signed with the acting user's own certificate. Anyone with access can later prove that a
file is byte-for-byte what was registered, and see exactly who held it, when.

> [!NOTE]
> The chaincode enforces the rules, not just the UI. A forbidden role, an illegal status jump or a stale update is
> rejected by the ledger itself, even if a request gets past the API.

## ⚙️ How it works

<div align="center">
  <img src="docs/assets/custody-chain.svg" alt="Lifecycle of one piece of evidence: COLLECTED, PROCESSING, ANALYZED, ARCHIVED, RELEASED, with DISPOSED only through a judge-approved disposal" width="100%">
</div>

### Architecture

```mermaid
%%{init: {'theme':'base','themeVariables':{'fontFamily':'ui-sans-serif, system-ui, sans-serif','fontSize':'14px','lineColor':'#8b949e','primaryTextColor':'#e7f3ef','textColor':'#8b949e','clusterBkg':'#0b1512','clusterBorder':'#22c55e','titleColor':'#22c55e','edgeLabelBackground':'#0d1117'}}}%%
flowchart TB
  browser(["Browser"]):::client
  dns["Cloudflare DNS<br/>DNS only, not proxied"]:::edge
  vercel["Vercel<br/>Next.js 16 · blockevidence.me"]:::edge

  browser --> dns
  dns -- "blockevidence.me" --> vercel
  dns -- "api.blockevidence.me" --> caddy

  subgraph ec2["AWS EC2 · api.blockevidence.me"]
    caddy["Caddy<br/>Let's Encrypt TLS"]:::edge
    api["Spring Boot 4.1.1<br/>Java 21"]:::core
    pg[("PostgreSQL 16")]:::store
    ipfs[("IPFS Kubo<br/>offline · encrypted files")]:::store
    subgraph fabric["Hyperledger Fabric 2.5 · channel crimechannel"]
      peers["2 peers<br/>chaincode: evidence (Go)"]:::ledger
      orderer["1 orderer"]:::ledger
      cas["3 CAs"]:::ledger
    end
    caddy --> api
    api --> pg
    api --> ipfs
    api -- "Fabric Gateway<br/>signed per user" --> peers
    peers --> orderer
    cas -. "X.509 identities" .-> peers
  end

  classDef client fill:#0d1117,stroke:#8b949e,color:#e7f3ef
  classDef edge fill:#10231d,stroke:#22c55e,color:#e7f3ef
  classDef core fill:#1d2a10,stroke:#8fba2a,color:#e7f3ef
  classDef store fill:#2a230c,stroke:#c9a51a,color:#e7f3ef
  classDef ledger fill:#2b1d07,stroke:#f59e0b,color:#e7f3ef
```

The browser loads the static Next.js site from Vercel and calls the API directly at `api.blockevidence.me`. The API
accepts only the site's own origins (CORS allow-list). On the server, only Caddy faces the internet.

### Registering a piece of evidence

```mermaid
%%{init: {'theme':'base','themeVariables':{'fontFamily':'ui-sans-serif, system-ui, sans-serif','actorBkg':'#10231d','actorBorder':'#22c55e','actorTextColor':'#e7f3ef','actorLineColor':'#8b949e','signalColor':'#8b949e','signalTextColor':'#8b949e','noteBkgColor':'#2a230c','noteBorderColor':'#f59e0b','noteTextColor':'#f5e6c4','labelBoxBkgColor':'#10231d','labelBoxBorderColor':'#22c55e','labelTextColor':'#e7f3ef','loopTextColor':'#8b949e','activationBkgColor':'#1d2a10','activationBorderColor':'#8fba2a','sequenceNumberColor':'#0d1117'}}}%%
sequenceDiagram
  autonumber
  participant U as Collector / Analyst
  participant API as Spring Boot
  participant IPFS as IPFS (offline)
  participant F as Fabric peers + orderer
  participant L as Event listener
  participant DB as PostgreSQL

  U->>API: POST /api/evidence (file + metadata)
  Note over API: new AES-256-GCM key for this item
  API->>API: encrypt file, SHA-256 of the encrypted bytes
  API->>IPFS: pin encrypted file + encrypted metadata
  IPFS-->>API: CIDs
  API->>DB: wrap the item key with the RSA key of the registrant and case members
  API->>F: CreateEvidence, signed with the user's own Fabric certificate
  F-->>API: endorsed, ordered, block committed
  API-->>U: 201 Created (evidence ID, tx ID)
  F--)L: chaincode event
  L->>DB: activity row, search projection, notifications, checkpoint (one transaction)
  Note over U,DB: later, at any time
  U->>API: GET /api/evidence/{id}/verify
  API->>IPFS: fetch the stored bytes
  API->>F: read the recorded hash
  API-->>U: VERIFIED or TAMPERED (NOT_FOUND if the content is gone)
```

> [!TIP]
> The hash is taken over the **encrypted** bytes, so verification never needs a decryption key. Anyone allowed to
> read the record can check its integrity.

### Evidence status, as the chaincode enforces it

```mermaid
%%{init: {'theme':'base','themeVariables':{'fontFamily':'ui-sans-serif, system-ui, sans-serif','lineColor':'#8b949e','primaryColor':'#10231d','primaryBorderColor':'#22c55e','primaryTextColor':'#e7f3ef','textColor':'#8b949e','stateLabelColor':'#e7f3ef','transitionColor':'#8b949e','transitionLabelColor':'#8b949e','compositeBackground':'#0b1512','altBackground':'#0b1512','compositeTitleBackground':'#10231d','compositeBorder':'#22c55e','stateBorder':'#22c55e','noteBkgColor':'#2a230c','noteBorderColor':'#f59e0b','noteTextColor':'#f5e6c4'}}}%%
stateDiagram-v2
  direction TB
  state "Active: each step is UpdateStatus" as Active {
    direction LR
    [*] --> COLLECTED : CreateEvidence
    COLLECTED --> PROCESSING
    PROCESSING --> ANALYZED
    ANALYZED --> ARCHIVED
    ARCHIVED --> RELEASED
  }
  state "Disposal pending" as Pending
  [*] --> Active
  Active --> Pending : RequestDisposal (Collector, Prosecutor)
  Pending --> Active : RejectDisposal (Judge)
  Pending --> DISPOSED : ApproveDisposal (Judge, not the requester)
  DISPOSED --> [*]
  note right of Pending
    a flag on the record,
    the status itself is unchanged
  end note

  classDef disposed fill:#3a1414,stroke:#f87171,color:#fecaca
  class DISPOSED disposed
```

Only the forward steps shown are legal; anything else returns `INVALID_STATE`. `DISPOSED` is reachable only through
`ApproveDisposal` and is final: the record stays on the ledger and can no longer change.

## 🛡️ Who can do what

Enforced twice, with the same table: by Spring's `@PreAuthorize` rules ([`Permissions.java`](src/main/java/com/blockevidence/backend/security/Permissions.java))
and again by the chaincode ([`policy.go`](chaincode/evidence/policy.go)).

| Role | Register / update | Change status | Hold custody | Request disposal | Approve disposal | Read evidence | Audit log | Manage cases |
|---|:-:|:-:|:-:|:-:|:-:|:-:|:-:|:-:|
| **Collector** | ✅ | ✅ | ✅ | ✅ | — | ✅ | — | — |
| **Forensic Analyst** | ✅ | ✅ | ✅ | — | — | ✅ | — | — |
| **Prosecutor** | — | ✅ | ✅ | ✅ | — | ✅ | — | ✅ |
| **Judge** | — | — | ✅ | — | ✅ | ✅ | — | — |
| **Auditor** | — | — | — | — | — | ✅ | ✅ | — |
| **Admin** | — | — | — | — | — | ✅ | ✅ | ✅ |

> [!IMPORTANT]
> A judge can never approve a disposal they requested. Auditors and admins can read everything but can never write
> to the ledger or hold evidence. Downloading a file also needs a content key wrapped for that specific user.

## ✨ Features

<table>
<tr>
<td width="50%" valign="top"><b>Tamper-evident ledger</b><br>Hashes, CIDs, statuses and custody events on Fabric; history and transaction IDs for every change.</td>
<td width="50%" valign="top"><b>Per-user signing identity</b><br>Each user has a CA-issued certificate; every write is signed as that user, and the chaincode checks role and ID against it.</td>
</tr>
<tr>
<td valign="top"><b>Envelope encryption</b><br>A fresh AES-256-GCM key per item, wrapped with each authorised user's RSA key; files and metadata are encrypted before IPFS.</td>
<td valign="top"><b>Versioned updates</b><br>Metadata edits create a new version; old versions stay readable, and a stale update is rejected.</td>
</tr>
<tr>
<td valign="top"><b>Two-step custody transfer</b><br>The holder initiates, the named receiver accepts or rejects, the sender can cancel; each step is a ledger transaction.</td>
<td valign="top"><b>Verify endpoint</b><br>Re-hashes the stored content and compares it with the ledger: <code>VERIFIED</code> or <code>TAMPERED</code>.</td>
</tr>
<tr>
<td valign="top"><b>Chain-of-custody PDF</b><br>A downloadable report of the item and its full custody timeline, built from ledger history.</td>
<td valign="top"><b>Search, dashboard, notifications</b><br>A Postgres projection kept in sync from ledger events powers search, the dashboard and in-app alerts.</td>
</tr>
<tr>
<td valign="top"><b>Audit log with the real client IP</b><br>Views, downloads, refused requests and rejected authentication, with the real client IP even behind the reverse proxy.</td>
<td valign="top"><b>Never-delete disposal</b><br>No delete exists. Disposal is requested, then approved or rejected by a judge, and the record remains.</td>
</tr>
</table>

## 🧱 Why this stack

| Technology | Role | Why |
|---|---|---|
| **Hyperledger Fabric 2.5** | Ledger | Permissioned: only enrolled identities can transact. No tokens or gas; endorsement plus ordering gives finality. |
| **Go chaincode** | Business rules on-chain | Fabric's first-class contract API; the role table and status machine run where nobody can bypass them. |
| **Spring Boot 4.1.1 · Java 21** | API | Method-level security, JPA + Flyway, and the official `fabric-gateway` Java client. |
| **PostgreSQL 16** | Off-chain data | Users, cases, audit log, wrapped keys and the event-synced search projection. |
| **IPFS (Kubo, offline)** | File storage | Content addressing ties each file to the CID on the ledger; offline mode keeps it off the public network. |
| **Next.js 16 on Vercel** | Frontend | Static site on a global CDN, with a preview build for every pull request. |
| **Caddy** | Edge | Automatic Let's Encrypt certificates and correct forwarded headers in a few lines of config. |
| **Docker Compose · AWS EC2 · Cloudflare DNS** | Hosting | One Compose overlay for production, one VM, and an A record updated automatically on every boot. |

## 🔐 Security by design

- **Permissioned ledger.** Only identities issued by the network's own CAs can submit transactions.
- **No personal data on-chain.** The ledger holds IDs, hashes and CIDs only; names and emails stay in Postgres.
- **Envelope encryption.** Per-item AES-256-GCM keys, wrapped per user; IPFS only ever sees ciphertext.
- **Minimal attack surface.** Only ports 22, 80 and 443 are public. Postgres, IPFS, Fabric and the backend listen on
  `127.0.0.1` or private Docker networks, and a health check fails if anything else is exposed.
- **Startup guard.** With `BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true` the backend refuses to start against the in-memory
  ledger or a wrong Fabric configuration, naming the setting at fault.
- **Secrets stay off the repo.** Production secrets live only in `/opt/blockevidence/.env` on the server (root-only);
  the app refuses to start without its signing secret instead of falling back to a default.
- **Protected `main`.** Every change goes through a pull request.

> [!WARNING]
> The server holds the master key that protects every user's private key, and the backend custodies users' Fabric
> keys. A compromised server is outside what the ledger can protect against. See
> [`docs/CONSTRAINTS.md`](docs/CONSTRAINTS.md) (C-08, C-10).

## 📡 API at a glance

<details>
<summary><b>All endpoints</b> (full schemas in <a href="https://api.blockevidence.me/swagger-ui.html">Swagger UI</a>)</summary>
<br>

`{id}` is an evidence ID of the form `EV-<uuid>`. Every `/api` endpoint except login, refresh and logout needs a bearer
token.

| Area | Method | Path | Purpose |
|---|---|---|---|
| **Auth** | `POST` | `/api/auth/login` | Log in, returns access + refresh token |
| | `POST` | `/api/auth/refresh` | Rotate the refresh token |
| | `POST` | `/api/auth/logout` | Revoke a refresh token |
| | `GET` | `/api/auth/me` | Current user's profile |
| **Evidence** | `POST` | `/api/evidence` | Register evidence (multipart: metadata + file) |
| | `GET` | `/api/evidence/search` | Search evidence |
| | `GET` | `/api/evidence/{id}` | Get evidence |
| | `PUT` | `/api/evidence/{id}` | Update metadata (new version) |
| | `GET` | `/api/evidence/{id}/versions/{version}` | Get one historical version |
| | `GET` | `/api/evidence/{id}/history` | Full ledger history |
| | `GET` | `/api/evidence/by-cid/{cid}` | Find evidence by CID |
| | `GET` | `/api/evidence/{id}/file` | Download the decrypted file |
| | `GET` | `/api/evidence/{id}/verify` | Verify integrity |
| | `GET` | `/api/evidence/{id}/report` | Chain-of-custody PDF report |
| **Lifecycle** | `POST` | `/api/evidence/{id}/status` | Change status |
| | `POST` | `/api/evidence/{id}/disposal` | Request disposal (step 1 of 2) |
| | `POST` | `/api/evidence/{id}/disposal/approve` | Approve disposal (step 2 of 2) |
| | `POST` | `/api/evidence/{id}/disposal/reject` | Reject disposal |
| **Custody** | `POST` | `/api/evidence/{id}/transfers` | Initiate a custody transfer |
| | `POST` | `/api/evidence/{id}/transfers/accept` | Accept a pending transfer |
| | `POST` | `/api/evidence/{id}/transfers/reject` | Reject a pending transfer |
| | `POST` | `/api/evidence/{id}/transfers/cancel` | Cancel a pending transfer |
| | `GET` | `/api/transfers/pending` | My pending transfers |
| | `GET` | `/api/evidence/{id}/chain-of-custody` | Custody timeline |
| **Cases** | `POST` | `/api/cases` | Create a case |
| | `GET` | `/api/cases` | List cases |
| | `GET` | `/api/cases/{id}` | Get a case |
| | `PUT` | `/api/cases/{id}` | Update a case |
| | `GET` | `/api/cases/{id}/evidence` | Evidence linked to a case |
| | `POST` | `/api/cases/{id}/members` | Add a team member |
| | `DELETE` | `/api/cases/{id}/members/{userId}` | Remove a team member |
| **Overview** | `GET` | `/api/dashboard` | Dashboard summary |
| | `GET` | `/api/activity` | Recent activity |
| | `GET` | `/api/notifications` | My notifications |
| | `POST` | `/api/notifications/{id}/read` | Mark a notification read |
| **Audit** | `GET` | `/api/audit` | Search the audit log |
| **Ops** | `GET` | `/actuator/health` | Health (component detail for admins) |

</details>

## 🚀 Getting started

> [!NOTE]
> Cloning gives you the application code only. There are no secrets in this repo, ever
> ([C-07](docs/CONSTRAINTS.md)): you create your own `.env`, and for the full stack your own Fabric network and wallet.

<details>
<summary><b>Tier 1: quick local run, no Fabric (~10 minutes)</b></summary>
<br>

For trying the app: the UI, registering evidence, encryption and custody transfers. The ledger is `memory-ledger`, an
in-JVM stand-in with no persistence of its own (a backend restart loses evidence records; users and cases in Postgres
survive). It is not evidence that the blockchain layer works.

```bash
cp .env.example .env
# fill in real values; the file's comments give the exact `openssl rand` command for each:
#   DB_PASSWORD, BLOCKEVIDENCE_JWT_SECRET, BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY,
#   BLOCKEVIDENCE_DEV_SEED_PASSWORD (required: the password the seeded dev users log in with)
docker compose up --build
```

This starts backend + Postgres + IPFS with `SPRING_PROFILES_ACTIVE: dev,memory-ledger` already set in
`docker-compose.yml`. The backend answers on `http://localhost:8080` once `/actuator/health` shows everything `UP` (a
cold first build took 3m31s when last measured; warm restarts are much faster).

Then, in a second terminal, the frontend (not part of the Compose stack):

```bash
cd frontend
cp .env.local.example .env.local   # NEXT_PUBLIC_API_URL=http://localhost:8080 by default, correct as-is
npm install
npm run dev                        # http://localhost:3000
```

Log in as any seeded dev user (one per role; [`TESTING_GUIDE.md`](TESTING_GUIDE.md) Part 1 lists them) with the
password you set as `BLOCKEVIDENCE_DEV_SEED_PASSWORD`.

</details>

<details>
<summary><b>Tier 2: full stack with real Fabric</b></summary>
<br>

Manual by design: Fabric is not part of `docker compose` and never starts automatically
([D-067](docs/DECISIONS.md) explains why).

**Prerequisites**

- **WSL2 (Windows) or native Linux.** On Windows, run the backend itself from a WSL terminal too, not PowerShell or a
  Windows IntelliJ run configuration: the JVM resolves `FABRIC_*_PATH` on its own OS, and the network lives in the WSL
  filesystem ([bug write-up](docs/bugs/fabric-env-wsl-paths.md)). From WSL, `./mvnw spring-boot:run` works unmodified.
- **Docker** with enough resources for 3 CAs + 1 orderer + 2 peers + chaincode containers.
- **The Fabric binaries and `fabric-samples`** (`peer`, `fabric-ca-client`, `configtxgen`, …), installed per
  Hyperledger Fabric's own instructions; they do not come from this repo, `npm` or Maven.
- **Go**, to build and test the chaincode in `chaincode/evidence/`.

**Then follow, in order**

1. [`docs/FABRIC_RUNBOOK.md`](docs/FABRIC_RUNBOOK.md): bring the network up, deploy the chaincode, and run the A2
   user-enrollment sequence (enroll every user *before* deploying the chaincode version that enforces certificate
   auth).
2. [`TESTING_GUIDE.md`](TESTING_GUIDE.md): a copy-paste cold start for the whole stack (Fabric, Postgres/IPFS,
   backend, frontend), a smoke test, and recovery when a CA registrar secret or a user's wallet goes missing.

You register your own CA registrar, enroll your own users and hold your own wallet. No credentials of any kind ship
with the repo.

</details>

## ☁️ How production runs

| Piece | Where | How |
|---|---|---|
| Frontend | Vercel | Builds `frontend/` from `main`; `NEXT_PUBLIC_API_URL` points at the API. A build without an https API URL fails. |
| API + data | One AWS EC2 instance | Fabric network plus a Compose stack (backend, Postgres, IPFS, Caddy), using the production overlay `docker-compose.prod.yml`. |
| DNS | Cloudflare | DNS only. The apex and `www` point at Vercel; the `api` record is rewritten on every boot. |
| Boot | `blockevidence.service` (systemd) | Runs `deploy/boot.sh`: update DNS → restart the existing Fabric network → start the stack → health check. |

- **Stop/start safe.** The instance can be stopped and started at any time; Fabric is restarted, never recreated, and
  DNS follows the new IP.
- **Updates.** `deploy/update.sh` pulls and rebuilds the backend without restarting Postgres or Fabric.
- **Backups.** `deploy/backup-identities.sh` saves identities, Fabric crypto material and a database dump in one
  file; `--full` adds the ledgers and the encrypted evidence files. The archive is copied off the server.
- **Health.** `deploy/health-check.sh` checks ledger, wallet, event sync, the public certificate and port exposure.

The full, step-by-step runbook (first setup, switch-over, troubleshooting) is in **[`deploy/README.md`](deploy/README.md)**.

## 🗂️ Project structure

```text
.
├── src/main/java/com/blockevidence/backend/
│   ├── controller/      # REST endpoints (auth, evidence, lifecycle, cases, audit, dashboard, …)
│   ├── service/         # evidence, custody, cases, auth: the business logic
│   ├── ledger/          # LedgerService + Fabric and in-memory implementations (the only Fabric code)
│   ├── crypto/          # AES-256-GCM codec, per-user keys, content-key wrapping
│   ├── storage/         # IPFS client
│   ├── sync/            # ledger event listener → Postgres projection
│   ├── security/        # JWT, role permissions (Permissions.java), CORS
│   ├── config/          # typed settings and the real-ledger startup guard
│   ├── audit/           # audit log (A6)
│   └── notification/    # in-app notifications
├── src/main/resources/  # application.yml, Flyway migrations (db/migration)
├── chaincode/evidence/  # Go chaincode: roles, status machine, custody, disposal
├── frontend/            # Next.js 16 app (deployed on Vercel)
├── deploy/              # EC2 scripts: setup, Fabric up/restart, boot, update, backups, health
├── scripts/fabric/      # CA registrar bootstrap and user enrollment
├── scripts/live/        # live end-to-end check scripts against a running stack
├── postman/             # Postman collection
├── docs/                # architecture, decisions, constraints, runbooks, test evidence
├── docker-compose.yml       # backend + Postgres + IPFS (local)
├── docker-compose.prod.yml  # production overlay (real Fabric, Caddy, loopback ports)
└── Dockerfile               # backend image
```

## 📚 Documentation

| Document | What's in it |
|---|---|
| [`docs/HANDOVER.md`](docs/HANDOVER.md) | Current state, end-of-project summary, session log. Start here. |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Modules, services and data flow |
| [`docs/DECISIONS.md`](docs/DECISIONS.md) | Every design choice: what was chosen, what was rejected, why |
| [`docs/FEATURE_LIST.md`](docs/FEATURE_LIST.md) | The full feature list, priorities and build order |
| [`docs/KNOWN_GAPS.md`](docs/KNOWN_GAPS.md) | Known limitations and open items, stated plainly |
| [`docs/TEST_CHECKLIST.md`](docs/TEST_CHECKLIST.md) | Every check, with the command and its real output |
| [`docs/FABRIC_RUNBOOK.md`](docs/FABRIC_RUNBOOK.md) | Bringing up Fabric, deploying chaincode, enrolling users |
| [`deploy/README.md`](deploy/README.md) | Production runbook for EC2, Cloudflare and Vercel |

## 🗺️ Roadmap

Not built yet ([`docs/FEATURE_LIST.md`](docs/FEATURE_LIST.md), [`docs/KNOWN_GAPS.md`](docs/KNOWN_GAPS.md)):

- [ ] **A4: admin user management.** Create and deactivate users and assign roles through the API.
- [ ] **A5: case-level access.** Today any signed-in role can read any evidence record.
- [ ] **K4: rate limiting** of logins and requests (upload size limits already exist).
- [ ] **L4: CI pipeline** to build and test on every push.
- [ ] **I2: QR code labels** for physical evidence tags.
- [ ] **J1–J2: dispute flag and reviewer-panel voting.**
- [ ] **A Polygon / web3j `LedgerService`** alongside Fabric, behind the same interface.

## 🤝 Contributing

`main` is protected: direct pushes are rejected.

1. Branch from the latest `main`: `feature/<short-name>` or `fix/<short-name>`.
2. Commit there in small, focused commits, then `git push -u origin <branch>` and open a pull request.
3. Vercel builds a preview of the frontend for each pull request. The production API only accepts the production
   origins, so preview pages can't call it.

Project conventions (docs to update, decision log, rollback notes, constraints) are in [`CLAUDE.md`](CLAUDE.md).

---

<div align="center">
<sub><a href="https://blockevidence.me">blockevidence.me</a> · Built with Hyperledger Fabric</sub>
</div>
