# BlockEvidence on AWS EC2: deployment runbook

Real Hyperledger Fabric, the Spring Boot backend, Postgres, IPFS (`--offline`) and Caddy on one EC2 instance in
**ap-south-1 (Mumbai)**, with the Next.js frontend on Vercel. The deployment never runs `memory-ledger`: the backend
refuses to start if it does (`BLOCKEVIDENCE_REQUIRE_REAL_LEDGER`, RealLedgerGuard).

Every command is meant to be copied and pasted as is. `PS>` marks a command for **Windows PowerShell on your laptop**.
`$` marks a command for **the EC2 instance**, run over SSH as `ubuntu`. The domain is **`blockevidence.me`**
(registered at Namecheap, DNS hosted by Cloudflare; D-099), split in two (D-102):
- **`https://blockevidence.me`** (and `www.blockevidence.me`): the Next.js frontend, on **Vercel**.
- **`https://api.blockevidence.me`**: the backend on this instance, behind Caddy. Also the SSH name.

`<project>` is your Vercel project name.

| Step | What | Time |
|---|---|---|
| 0 | Before you start | 2 min |
| [1](#1-aws-console-key-pair-security-group-instance-ssh) | AWS console: key pair, security group, instance, SSH from Windows | 15 min |
| [2](#2-cloudflare-dns-for-blockevidenceme) | Cloudflare DNS: zone active, Zone ID, API token | 5 min |
| [3](#3-vm-setup-and-the-fabric-checkpoint) | `vm-setup.sh`, then the **FABRIC CHECKPOINT** (Fabric, one real write, backup on your laptop) | 30-40 min |
| [4](#4-backend-postgres-ipfs-and-caddy-public-https) | Public HTTPS (Caddy), the boot service, ADMIN health check | 10 min |
| [5](#5-vercel-frontend-and-cors) | (5.0 switch an older VM to `api.`), Vercel frontend, CORS, `blockevidence.me` on Vercel, the live smoke test (V1-V13) | 45 min |
| [6](#6-daily-use-stop-start-redeploy-back-up) | Daily use: stop, start, redeploy, back up | - |
| [7](#7-troubleshooting) | Troubleshooting | - |
| [8](#8-restore-from-a-backup-not-rehearsed) | Restore from a backup (not rehearsed) | - |
| [9](#9-cost-credits-and-the-end-of-the-free-plan-9-june-2027) | Cost, credits, and the end of the Free plan (**9 June 2027**) | read once |

**Never touch the other project in this account.** The EC2 instance named `whymatch` and everything that belongs to it
(its security group, key pair, volumes and network interface) must not be selected, reused, modified, stopped or
deleted. Everything created here gets the tag **`Project=BlockEvidence`** and a name starting with `blockevidence`.
Before every action in the console, check that the selected row says `blockevidence`.

---

## 0. Before you start

- **The deploy kit must be on GitHub.** The instance clones the repo from GitHub, so push your local commits first.
  Pushing them is the force-push you are holding back for the history rewrite (TEST_CHECKLIST DR.9).
- **Instance type: m7i-flex.large** (2 vCPU, 8 GiB, x86_64; owner decision D-096). It is on AWS's "free tier
  eligible" list for accounts created after 15 July 2025, and it has no CPU-credit setting that can bill extra. Under
  the Free plan it draws on your credits like everything else. **Fallback only:** if the console shows no m7i-flex.large
  capacity in ap-south-1, t3.large is the same size and works with every script here. Set its *Credit specification*
  to **Standard**, though the Free plan may refuse it, because t3.large is not on the eligible list.
- You need: an SSH client (built into Windows 10/11 PowerShell), a GitHub account for Vercel, and the Cloudflare account that hosts `blockevidence.me`
  (step 2).

### What lives where on the instance

| Path | What | Owner / mode |
|---|---|---|
| `~/blockevidence` | the git clone (scripts, compose files, Caddyfile, source) | ubuntu |
| `/opt/blockevidence/.env` | the production environment: **every secret** (DB, JWT, F2/F3 master key, seed password, Cloudflare API token) | root, 0600 |
| `/opt/blockevidence/fabric/` | what the backend mounts read-only: `tls/ca.crt`, `service/` (reads, health, events), `wallet/` (one identity per user, A2) | root:10001, files 0640 |
| `/opt/blockevidence/secrets/be-registrar-secret` | the A2 registrar's secret (enrollment only; the app never sees it) | root, 0600 |
| `/opt/blockevidence/fabric-samples/` | pinned fabric-samples, Fabric 2.5.15 / CA 1.5.17 binaries, the network's crypto and CA databases | root |
| `/opt/blockevidence/logs/` | full output of `fabric-up.sh` and `reset-all.sh` runs | root, 0700 |
| `/opt/blockevidence/repo` | symlink to the clone (the systemd unit uses this path) | root |
| `~/blockevidence-backups/` | backups, ready for `scp` | ubuntu, 0700 / files 0600 |
| Docker volumes | `compose_orderer.example.com`, `compose_peer0.org{1,2}.example.com` (the ledger), `blockevidence_postgres-data`, `blockevidence_ipfs-data` (evidence files), `blockevidence_caddy-data` (certificates) | Docker |

What is reachable from the internet: **only 80 and 443 (Caddy)**, and SSH from your IP. Everything else is
published on 127.0.0.1 only: `vm-setup.sh` sets Docker's defaults so that every port published without an address
binds to 127.0.0.1, also on Fabric's own network `fabric_test` (`default-network-opts`; `"ip"` alone does not cover it,
docs/bugs/fabric-ports-on-all-interfaces.md). The security group blocks the other ports a second time, and
`health-check.sh` fails if anything but 22/80/443 faces the network.

---

## 1. AWS console: key pair, security group, instance, SSH

Sign in to the AWS console. **Top right, set the region to Asia Pacific (Mumbai) `ap-south-1`.**

### 1.1 Key pair (a new one, only for this project)

EC2 → Network & Security → **Key Pairs** → **Create key pair**:

- Name: `blockevidence-key`
- Key pair type: `ED25519`
- Private key file format: `.pem`
- Tags → Add new tag: Key `Project`, Value `BlockEvidence`

The browser downloads `blockevidence-key.pem`, once only. Move it into your `.ssh` folder and make it readable by
you alone; Windows OpenSSH refuses a key that other accounts can read:

```powershell
PS> New-Item -ItemType Directory -Force "$HOME\.ssh" | Out-Null
PS> Move-Item "$HOME\Downloads\blockevidence-key.pem" "$HOME\.ssh\blockevidence-key.pem"
PS> icacls "$HOME\.ssh\blockevidence-key.pem" /inheritance:r
PS> icacls "$HOME\.ssh\blockevidence-key.pem" /grant:r "$($env:USERNAME):(R)"
PS> icacls "$HOME\.ssh\blockevidence-key.pem"
```

The last command must list exactly one entry: your own user with `(R)`. Back the key up somewhere private, such as a
password manager. Without it you cannot log in.

### 1.2 Security group (a new one, never the whymatch one)

EC2 → Network & Security → **Security Groups** → **Create security group**:

- Security group name: `blockevidence-sg`
- Description: `BlockEvidence: SSH from my IP, HTTP/HTTPS from anywhere`
- VPC: the default VPC. Selecting it only places the group there; nothing else in it changes.
- **Inbound rules:** exactly these three.

  | Type | Port | Source | Why |
  |---|---|---|---|
  | SSH | 22 | **My IP** | your laptop only |
  | HTTP | 80 | Anywhere-IPv4 (`0.0.0.0/0`) | Let's Encrypt's HTTP-01 check, and the redirect to https |
  | HTTPS | 443 | Anywhere-IPv4 (`0.0.0.0/0`) | the site |

  **Never add** 7050, 7051, 7053, 7054, 8054, 9051, 9054, 9443-9445, 5001, 5432/5433 or 8080. Those are the orderer,
  peers, CAs (admin password `adminpw`), IPFS's unauthenticated API, Postgres and the plain-http backend.
- Outbound rules: leave the default (all traffic).
- Tags: `Project` = `BlockEvidence`.

### 1.3 Launch the instance

EC2 → Instances → **Launch instances**:

| Setting | Value |
|---|---|
| Name and tags | Name `blockevidence`. Then **Add additional tags**: `Project` = `BlockEvidence`, resource types **Instances, Volumes, Network interfaces** |
| Application and OS image | Quick Start → **Ubuntu** → **Ubuntu Server 22.04 LTS (HVM), SSD Volume Type**, architecture **64-bit (x86)**. Make sure it says 22.04, not 24.04 |
| Instance type | **m7i-flex.large** (search "m7i-flex" in the type list). t3.large only as the fallback in step 0 |
| Key pair | **blockevidence-key**, not the whymatch one |
| Network settings → Edit | VPC: default. Subnet: No preference. **Auto-assign public IP: Enable**. Firewall: **Select existing security group** → **blockevidence-sg only** (remove any other group that is pre-selected) |
| Configure storage | **30 GiB, gp3** (3000 IOPS / 125 MB/s are included in gp3's price), Delete on termination: Yes, Encrypted: Yes (default AWS key) |
| Advanced details → Credit specification | Not shown for m7i-flex (only T-family types have it). On the t3.large fallback: **Standard**, because "Unlimited" bills extra when the CPU stays busy, which Maven and chaincode builds can cause |
| Advanced details → Metadata version | **V2 only (token required)**. `dns-update.sh` uses IMDSv2 |
| Advanced details → Metadata response hop limit | **1**: the host can read the metadata, containers cannot |
| Advanced details → Termination protection | **Enable**: Terminate would delete the disk and the ledger with it |

**Launch instance.** Wait until Instance state is *Running* and Status check is *2/2 checks passed*.

**Why 30 GiB.** These figures are measured on the local copy of this stack:
- Fabric images: about 2.1 GB (ccenv 1.0 GB, CA 0.4 GB, baseos 0.26 GB, peer 0.23 GB, orderer 0.18 GB).
- Chaincode images: about 0.1 GB per chaincode version.
- Application images: backend 0.86 GB, Postgres 0.44 GB, IPFS 0.19 GB, Caddy 0.09 GB.
- Docker build cache for the backend: about 1-1.5 GB.
- Ubuntu itself: about 2.5 GB.
- The 4 GiB swap file, Go 0.25 GB and the Fabric binaries 0.2 GB.

That comes to roughly 12-13 GB before any data. The rest covers evidence files (each up to 50 MB), Postgres, the
ledger, rotated logs and a few backups. Docker images grow with every rebuild until pruned (`update.sh` prunes).
20 GiB would be tight after a few redeploys; 30 GiB leaves room for about 2x. A volume can be grown later without
downtime (section 7), but never shrunk.

### 1.4 First SSH from Windows

EC2 → Instances → select **blockevidence** → copy **Public IPv4 DNS** (for example
`ec2-13-xx-xx-xx.ap-south-1.compute.amazonaws.com`).

```powershell
PS> ssh -i "$HOME\.ssh\blockevidence-key.pem" ubuntu@<Public IPv4 DNS>
```

Answer `yes` to the host-key question. From step 2 on, use the stable name instead:
`ssh -i "$HOME\.ssh\blockevidence-key.pem" ubuntu@api.blockevidence.me` (the apex belongs to Vercel).

Optional, so you can type `ssh blockevidence`: add this to `$HOME\.ssh\config`:

```
Host blockevidence
    HostName api.blockevidence.me
    User ubuntu
    IdentityFile ~/.ssh/blockevidence-key.pem
```

**If SSH stops connecting later,** your home IP has probably changed. Fix it in EC2 → Security Groups →
**blockevidence-sg** → Inbound rules → Edit → the SSH rule → Source **My IP** → Save.

---

## 2. Cloudflare DNS for blockevidence.me

`blockevidence.me` is registered at Namecheap with its nameservers moved to Cloudflare (`cheryl.ns.cloudflare.com`,
`zeus.ns.cloudflare.com`). On every boot, `deploy/dns-update.sh` points one **A record** for **`api.blockevidence.me`**
at the instance's current public IP, as **DNS only** (grey cloud) with **TTL 60**. It never reads or writes any other
name, and refuses to run if `BLOCKEVIDENCE_PUBLIC_HOST` is the apex or `www`: those two records point at Vercel and
you set them by hand once (step 5.3). Not proxied: Caddy holds the Let's
Encrypt certificate itself, and the audit log must see the visitor's real IP.

In the Cloudflare dashboard (<https://dash.cloudflare.com> → `blockevidence.me`):

1. **Zone active.** The Overview page must say **Active**, not *Pending Nameserver Update*. Check from PowerShell:
   `PS> nslookup -type=NS blockevidence.me 1.1.1.1` must list the two `ns.cloudflare.com` servers. (On 14 Dec 2026
   1.1.1.1 and 8.8.8.8 already answered both.) Until the zone is active, the record is saved but nobody resolves it, and
   Let's Encrypt cannot issue the certificate.
2. **Zone ID.** Overview → right-hand column → *API* → **Zone ID** (32 hex characters). `vm-setup.sh` asks for it.
3. **API token.** Use the one you already have, scoped to **Zone → DNS → Edit**, **Include → Specific zone →
   blockevidence.me**, expiring Dec 2027. **It is a secret:** whoever has it can repoint the domain. Paste it only
   into `vm-setup.sh`'s hidden prompt, or into `/opt/blockevidence/.env` with nano. Never into the repo, a chat or a
   screenshot. When it expires, create a new one with the same scope and replace the `CLOUDFLARE_API_TOKEN=` line
   (section 7).
4. **Records (DNS → Records).** For **`api`** (`api.blockevidence.me`):
   - **at most one A record.** Creating it is not needed; the script creates or overwrites it. If there are two or
     more, delete the extras (the script refuses rather than guess which to keep).
   - **no AAAA record and no CNAME** for `api`. The instance has no IPv6, and Let's Encrypt tries IPv6 first.
   - If there is a **CAA** record, it must allow `letsencrypt.org` (Caddy and Vercel both use Let's Encrypt).
   - The apex (`@`) and `www` are Vercel's (step 5.3). Leave mail records alone.
5. SSL/TLS settings in Cloudflare do not apply: they only affect proxied (orange-cloud) records.

---

## 3. VM setup and the FABRIC CHECKPOINT

SSH into the instance (step 1.4), then:

```bash
$ sudo apt-get update && sudo apt-get install -y git
$ git clone https://github.com/debopamghosh12/Crime_evidence_Spring.git ~/blockevidence
$ cd ~/blockevidence
$ sudo deploy/vm-setup.sh
```

`vm-setup.sh` takes about 3-5 minutes. It asks for the Cloudflare **Zone ID** and the **API token** (hidden as you
type); `BLOCKEVIDENCE_PUBLIC_HOST` is set to `api.blockevidence.me` without asking, and the CORS list to
`https://blockevidence.me,https://www.blockevidence.me`.

*Alternative to the prompts:* write the two Cloudflare values into the file with nano **before** running
`vm-setup.sh`. It keeps every key that already has a value, generates the rest, and resets the file to root:root 0600:

```bash
$ sudo install -d -m 700 -o root -g root /opt/blockevidence
$ sudo test -e /opt/blockevidence/.env || sudo install -m 600 -o root -g root /dev/null /opt/blockevidence/.env   # never overwrites an existing .env
$ sudo nano /opt/blockevidence/.env
```

Type two lines, without quotes or spaces around `=`:
- `CLOUDFLARE_ZONE_ID=<32 hex characters>`
- `CLOUDFLARE_API_TOKEN=<the token>`

Save with **Ctrl+O, Enter**, exit with **Ctrl+X**. Never put secrets on a command line (`export ...`, `echo ... >`):
they end up in `~/.bash_history`. It installs Docker and the Compose plugin, Go 1.25.0, the Fabric 2.5.15 / CA 1.5.17
binaries and images (checksum-verified, same bytes as the local proven setup), a 4 GiB swap file, and writes
`/opt/blockevidence/.env` with freshly generated secrets. It is safe to run again: it skips what is done and never
changes a value already in the `.env`.

```bash
$ sudo deploy/dns-update.sh --wait-dns
```

Expected: `Cloudflare: create A api.blockevidence.me -> <ip>` (or `update` / `already correct`), `Cloudflare record OK`,
`blockevidence.me is delegated to Cloudflare`, then `api.blockevidence.me resolves to <ip> at 1.1.1.1 8.8.8.8`. A
`FAILED` names the cause: a refused token, an unknown Zone ID, or duplicate A records (section 7).

```bash
$ sudo deploy/fabric-up.sh
```

This is the first-time Fabric bring-up and takes about 10-15 minutes. Its eight stages print `=== [time] n/8 ...`,
and each one checks its own result:

1. `network.sh` creates the orderer, both peers and `crimechannel`.
2. The CAs are running.
3. Chaincode `evidence` 1.3 (the A2-enforcing version) is committed at sequence 1.
4. The registrar `be-registrar` is set up.
5. The backend's Fabric material is copied into `/opt/blockevidence/fabric`.
6. The backend image is built and Postgres, IPFS and the backend start.
7. The six seeded users are enrolled.
8. ADMIN health shows ledger, wallet and eventSync UP.

On a failure it stops and names the stage and the command. The full log is in `/opt/blockevidence/logs/`.

Then one real write, verified, with the signer checked straight from the peer:

```bash
$ sudo deploy/smoke-ledger-write.sh
```

Expected last lines:

```
=== [..] who signed it, read from the peer itself (qscc), not from the backend
    signer CN=<collector's user id> role=COLLECTOR
=== [..] CHECKPOINT WRITE PASSED
```

The record (case `EC2-CHECK-<timestamp>`) is permanent, as every ledger write is.

Then the first backup, copied to your laptop:

```bash
$ sudo deploy/backup-identities.sh
```

It prints the exact `scp` line. Run it **on your laptop**, from the folder you want the backup in:

```powershell
PS> cd "$HOME\Documents"
PS> scp -i "$HOME\.ssh\blockevidence-key.pem" ubuntu@api.blockevidence.me:/home/ubuntu/blockevidence-backups/blockevidence-<timestamp>.tar .
```

Then the exposure check. Nothing but SSH may listen on a public address yet (Caddy's 80/443 come in step 4):

```bash
$ sudo deploy/health-check.sh
$ sudo ss -tlnp | awk 'NR==1 || $4 !~ /^(127\.|\[::1\]|\[::ffff:127\.)/'
```

`health-check.sh` must end with `=== [..] healthy`; its exposure stage lists any listener off loopback as `EXPOSED:`.
In the `ss` output, the only lines left are the header and `0.0.0.0:22` / `[::]:22` (sshd). **If Fabric's ports
(7050, 7051, 7053, 7054, 8054, 9051, 9054, 9443-9445, 17054, 18054, 19054) are listed:** the network was created before
the Docker defaults covered it. Fix it in place, keeping the ledger, channel, CA databases and wallet:

```bash
$ sudo deploy/fabric-rebind.sh
```

It takes a backup first (copy it with the `scp` line it prints), stops everything cleanly, updates the Docker defaults,
recreates only the Fabric containers and `fabric_test` on the same volumes, and ends with `same` for the ledger
(height and block hash), chaincode, crypto, CA databases and wallet, then
`=== [..] done: Fabric publishes on 127.0.0.1 only; ...`. Run the two checks above again afterwards.

### FABRIC CHECKPOINT: do not continue until all of these are true

- [ ] `fabric-up.sh` ended with `=== FABRIC UP` and `8/8` printed ledger, wallet and eventSync as `UP`
- [ ] `smoke-ledger-write.sh` ended with `CHECKPOINT WRITE PASSED`
- [ ] the backup `.tar` is on your laptop, and its size matches the one `backup-identities.sh` printed
- [ ] `free -h` shows `Swap: 4.0Gi`
- [ ] `sudo deploy/health-check.sh` ends `healthy`, and `sudo ss -tlnp` shows nothing but 22 on `0.0.0.0` / `[::]`

If one fails, read section 7 first; don't re-run things at random. `fabric-up.sh` refuses to run twice by design.
- **It failed at stage 6, 7 or 8** (the application side: image build, backend start, enrollment, health): fix the
  cause, then `sudo deploy/fabric-up.sh --resume-from <that stage>`. It first proves, read-only, that stages 1..N-1
  completed (an earlier log reached stage N, plus the live state each stage leaves). Then it runs N..8 exactly as a
  normal run would, never touching the network, channel, chaincode or crypto. `sudo deploy/fabric-up.sh --check 5`
  runs only that proof (no log, no change).
- **It failed at stage 1-5:** `sudo deploy/reset-all.sh` cleans up and starts over.

---

## 4. Backend, Postgres, IPFS and Caddy: public HTTPS

`fabric-up.sh` started Postgres, IPFS and the backend through the prod overlay. Now install the boot service, which
also starts Caddy:

```bash
$ cd ~/blockevidence
$ sudo cp deploy/blockevidence.service /etc/systemd/system/
$ sudo systemctl daemon-reload
$ sudo systemctl enable blockevidence
$ sudo systemctl start blockevidence
$ journalctl -u blockevidence -b --no-pager | tail -40
```

`systemctl start` runs exactly what every future boot runs (`deploy/boot.sh`):

1. Cloudflare DNS update (`dns-update.sh`).
2. `fabric-restart.sh`, which finds Fabric already up and only checks it.
3. `docker compose up -d`, which adds Caddy.
4. The health check: ADMIN health plus `https://api.blockevidence.me`.

Caddy gets its Let's Encrypt certificate on the first request; that takes a few seconds to a minute. The journal ends
with `everything is up: https://api.blockevidence.me`.

Check it yourself:

```bash
$ sudo deploy/health-check.sh --public
$ sudo docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}\t{{.CPUPerc}}'
$ free -h
```

`health-check.sh` signs in as the seeded ADMIN and prints every component. **ledger, wallet and eventSync must be UP**,
and the last block prints the certificate (`issuer=... Let's Encrypt ...`, `notAfter=...`). Note the memory figures
from `docker stats` / `free -h`; nobody has measured them on 8 GB yet.

From your laptop, open `https://api.blockevidence.me/actuator/health` in a browser. It must show
`{"status":"UP",...}` with a valid padlock. Swagger UI is at `https://api.blockevidence.me/swagger-ui.html`.

The seeded users' shared password, which you need for the frontend:

```bash
$ sudo grep '^BLOCKEVIDENCE_DEV_SEED_PASSWORD=' /opt/blockevidence/.env
```

This is the demo-only login model (DEPLOYMENT_READINESS ops notes): all six roles share one password.

---

## 5. Vercel frontend and CORS

The frontend is a static Next.js site on Vercel, served at **`https://blockevidence.me`** (`www` redirects to it).
The visitor's browser calls the backend directly at **`https://api.blockevidence.me`**; Vercel never proxies the API.
Three things tie them together:

| Where | What | Value |
|---|---|---|
| Vercel (build time) | `NEXT_PUBLIC_API_URL` | `https://api.blockevidence.me`, no trailing slash, no path |
| Cloudflare DNS (by hand, once) | apex `@` and `www` records | the values Vercel shows under Settings → Domains, **DNS only** (grey cloud) |
| EC2 `/opt/blockevidence/.env` | `BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS` | `https://blockevidence.me,https://www.blockevidence.me,https://<project>.vercel.app` |

Do step 4 first: the API must already answer on `https://api.blockevidence.me`. **A VM set up before this layout
(the backend on the apex) does 5.0 first**; the steps are in an order that keeps the API reachable throughout.

### 5.0 Switching an existing VM from the apex to api.blockevidence.me (only VMs set up before D-102)

Run 1-4 together, without rebooting in between: after `git pull`, `dns-update.sh` refuses the apex, so the boot
service fails until the `.env` names `api.blockevidence.me`.

1. On the laptop, switch SSH to the new name now (the apex will stop pointing here in 5.3): in `$HOME\.ssh\config`,
   `HostName api.blockevidence.me`. Use `ssh -i "$HOME\.ssh\blockevidence-key.pem" ubuntu@api.blockevidence.me`
   once `api` resolves (after 3), and answer `yes` to the host-key question: it is the same instance, the same key.
2. Pull the code and point the `.env` at the new layout. `BLOCKEVIDENCE_LEGACY_HOSTS` keeps Caddy serving the apex
   too, until DNS has moved:

   ```bash
   $ cd ~/blockevidence && git pull --ff-only && git log --oneline -1
   $ sudo sed -i 's|^BLOCKEVIDENCE_PUBLIC_HOST=.*|BLOCKEVIDENCE_PUBLIC_HOST=api.blockevidence.me|' /opt/blockevidence/.env
   $ sudo sed -i 's|^BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS=.*|BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS=https://blockevidence.me,https://www.blockevidence.me|' /opt/blockevidence/.env
   $ sudo grep -q '^BLOCKEVIDENCE_LEGACY_HOSTS=' /opt/blockevidence/.env || echo 'BLOCKEVIDENCE_LEGACY_HOSTS=blockevidence.me' | sudo tee -a /opt/blockevidence/.env >/dev/null
   $ sudo grep -E '^(BLOCKEVIDENCE_PUBLIC_HOST|BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS|BLOCKEVIDENCE_LEGACY_HOSTS)=' /opt/blockevidence/.env
   ```

   Expect exactly three lines: `...PUBLIC_HOST=api.blockevidence.me`, the two-origin CORS line,
   `...LEGACY_HOSTS=blockevidence.me`. (None of the three is a secret.)
3. Create the `api` record (the apex record is not touched):

   ```bash
   $ sudo deploy/dns-update.sh --wait-dns
   ```

   Expect `Cloudflare: create A api.blockevidence.me -> <ip> (DNS only, TTL 60)` and
   `api.blockevidence.me resolves to <ip> at 1.1.1.1 8.8.8.8`.
4. Restart through the boot service. Compose recreates Caddy (now serving both names) and the backend (new CORS):

   ```bash
   $ sudo systemctl restart blockevidence
   $ journalctl -u blockevidence -b --no-pager | tail -20        # ends: everything is up: https://api.blockevidence.me
   $ sudo deploy/health-check.sh --public                         # "certificate: issuer=... Let's Encrypt ..."
   $ echo | openssl s_client -connect api.blockevidence.me:443 -servername api.blockevidence.me 2>/dev/null | openssl x509 -noout -subject -issuer -enddate
   $ curl -s https://api.blockevidence.me/actuator/health; echo; curl -s https://blockevidence.me/actuator/health; echo
   ```

   `subject=CN = api.blockevidence.me`, an `issuer` naming Let's Encrypt, and `{"status":"UP"}` from **both** URLs.
   The old name still works at this point.

Then continue with 5.1-5.3. Step 5.3 moves the apex to Vercel; step 5.4 removes the legacy name afterwards.

### 5.1 Create the Vercel project

1. Open <https://vercel.com> and sign up or log in **with GitHub** (the Hobby plan is enough).
2. **Add New… → Project → Import Git Repository**. If `Crime_evidence_Spring` is not listed, click **Adjust GitHub App
   Permissions** and grant access to that one repository only.
3. Click **Import** on `debopamghosh12/Crime_evidence_Spring`, then on the **Configure Project** screen:

   | Setting | Value |
   |---|---|
   | Project Name | for example `blockevidence`. This gives `https://blockevidence.vercel.app`; if the name is taken, Vercel adds a suffix |
   | Framework Preset | **Next.js** (detected once the root directory is set) |
   | Root Directory | **Edit → `frontend`** → Continue. This is the most important setting: the repo root is the Spring Boot backend |
   | Build and Output Settings | leave every default (`next build`, `.next`, install = `npm install`, which uses `frontend/package-lock.json`) |
   | Environment Variables | Key `NEXT_PUBLIC_API_URL`, Value **`https://api.blockevidence.me`** → **Add** |

4. **Deploy.** The build takes 1-2 minutes. If it fails with `NEXT_PUBLIC_API_URL is not set` or `... is not https`,
   the variable is missing or wrong. That message is a deliberate guard (D-07), not a bug: fix the variable and
   redeploy.
5. Then open the project → **Settings**:
   - **Build and Deployment → Node.js Version → 22.x** → Save. Next 16 needs at least 20.9, and 22 is the LTS.
   - **Environment Variables:** make sure `NEXT_PUBLIC_API_URL` is ticked for **Production and Preview**. Without it a
     Preview build fails on the same guard. Preview deployments still cannot *use* the API, because CORS admits
     only the production origins (D-098).
   - **Domains:** note the `<project>.vercel.app` production domain. It is the fallback in CORS; the long
     per-deployment URLs (`blockevidence-git-main-…vercel.app`, `blockevidence-abc123….vercel.app`) are refused by
     design.

`NEXT_PUBLIC_API_URL` is baked into the JavaScript at build time. If you change it, you must **redeploy**
(Deployments → ⋯ → Redeploy); saving the variable is not enough. Each `git push` to `main` redeploys the site
automatically.

### 5.2 Add the vercel.app fallback to CORS (on the instance)

```bash
$ sudo sed -i 's|^BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS=.*|BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS=https://blockevidence.me,https://www.blockevidence.me,https://<project>.vercel.app|' /opt/blockevidence/.env
$ sudo grep '^BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS=' /opt/blockevidence/.env
$ cd ~/blockevidence && sudo deploy/update.sh --no-pull
```

Each origin is exactly an address-bar origin: `https://`, the host, nothing after it; commas between them, no
spaces. A trailing `/`, a path, `http://` or `*` makes the startup guard refuse to start the backend (section 7 shows
how to read the message). `update.sh --no-pull` recreates only the backend and Caddy with the new `.env`, then runs
the health check.

Check the preflight from PowerShell, once per origin (`https://blockevidence.me`, `https://www.blockevidence.me`,
`https://<project>.vercel.app`):

```powershell
PS> curl.exe -s -o NUL -D - -X OPTIONS "https://api.blockevidence.me/api/auth/login" -H "Origin: https://blockevidence.me" -H "Access-Control-Request-Method: POST" -H "Access-Control-Request-Headers: content-type"
```

Expected: `HTTP/1.1 200` with `Access-Control-Allow-Origin: <that origin>`. Any other `Origin` (for example
`https://evil.example`) gets `403 Invalid CORS request` and no such header. Now `https://<project>.vercel.app` already
works end to end: open it and log in.

### 5.3 Put blockevidence.me and www on Vercel (Vercel + Cloudflare)

1. Vercel → the project → **Settings → Domains → Add Domain** → `blockevidence.me` → Add. When Vercel offers the
   `www` variant, choose to **add `www.blockevidence.me` and redirect it to `blockevidence.me`** (the apex is the
   primary name). If it does not offer it, add `www.blockevidence.me` separately and set **Redirect to**
   `blockevidence.me` (308).
2. Both rows now say **Invalid Configuration** and show the records they need. **Copy the values Vercel shows**;
   they are typically an **A** record for the apex (an IP such as `216.198.79.1` or `76.76.21.21`) and a **CNAME** for
   `www` (`cname.vercel-dns.com.` or a project-specific `….vercel-dns-0xx.com.`). If Vercel also asks for a **TXT**
   record named `_vercel` (domain verification), add it exactly as shown.
3. Cloudflare → `blockevidence.me` → **DNS → Records**:
   - **www:** **Add record** → Type **CNAME**, Name `www`, Target = Vercel's value, Proxy status **DNS only** (grey
     cloud), TTL Auto → Save. If a `www` record already exists, **Edit** it to these values instead.
   - **Apex:** **Edit** the existing **A** record named `blockevidence.me` (`@`, content = this instance's IP) →
     IPv4 address = Vercel's value, Proxy status **DNS only**, TTL Auto → Save. Editing in place is the "remove the old
     apex record": there is never a moment with no apex record. The backend is unaffected; it lives on `api`.
   - No **AAAA** record for `@` or `www` (delete one if present: Vercel's instructions use IPv4 only).
   - Do not touch the `api` record; `dns-update.sh` owns it.

   (Alternative to the apex A record: a **CNAME** `@` → Vercel's CNAME target; Cloudflare flattens it at the apex.
   Use one or the other, never both.)
4. Wait until Vercel → Domains shows **Valid Configuration** for both rows (usually 1-5 minutes; TTL 60 on the old
   record). Vercel then issues their certificates itself. Check from PowerShell:

   ```powershell
   PS> nslookup blockevidence.me 1.1.1.1          # Vercel's IP, not the instance's
   PS> nslookup www.blockevidence.me 1.1.1.1      # an alias to vercel-dns
   PS> nslookup api.blockevidence.me 1.1.1.1      # still the instance
   PS> curl.exe -sI https://www.blockevidence.me | findstr /i "HTTP location"   # 308 -> https://blockevidence.me/
   ```

   Open `https://blockevidence.me`: the landing page, with a padlock.

### 5.4 Remove the legacy name from Caddy (only VMs that did 5.0)

Once `https://blockevidence.me` shows the frontend:

```bash
$ sudo sed -i '/^BLOCKEVIDENCE_LEGACY_HOSTS=/d' /opt/blockevidence/.env
$ cd ~/blockevidence && sudo deploy/update.sh --no-pull
$ sudo deploy/health-check.sh --public
```

Without this, Caddy would keep trying to renew a certificate for a name that no longer points here (harmless errors
in its log every day).

### 5.5 Post-deploy smoke test (on the live URLs)

Run this after the first deploy, after every redeploy that matters, and before the demo. Use
**`https://blockevidence.me`** in a normal browser window. Every seeded account shares one password: read it on the instance with
`sudo grep '^BLOCKEVIDENCE_DEV_SEED_PASSWORD=' /opt/blockevidence/.env`.

The accounts are `<role>@blockevidence.local`: `collector`, `forensic-analyst`, `prosecutor`, `judge`, `auditor`,
`admin`. **Log out before switching account.** One browser window holds one session (the tokens live in the tab's
sessionStorage), so a private window is the quickest way to be two users at once.

The case form and the transfer dialog ask for **user ids (UUIDs)**. A user's id is the part of the address after
`/dashboard/` while they are logged in. To get all six at once, run this on the instance (ids are not secrets):

```bash
$ sudo docker exec blockevidence-postgres-1 psql -U blockevidence -d blockevidence -tAc "select email, id from users order by email"
```

Everything below writes to the real ledger. These records are permanent; give them names you are happy to keep, or
`reset-all.sh` before the final demo (section 6).

| # | Who | Do | Pass when |
|---|---|---|---|
| V1 | anyone | Open `https://blockevidence.me` (and `https://www.blockevidence.me`, which must redirect to it) | the landing page loads with a padlock; DevTools (F12) → Console has no CORS or mixed-content errors |
| V2 | prosecutor | Log in | lands on the dashboard; DevTools → Network shows `POST https://api.blockevidence.me/api/auth/login` → 200 (not `localhost`) |
| V3 | prosecutor | Cases → new case: number e.g. `DEMO-001`, a title, *Lead officer user ID* = the collector's id → **Create** | the case is listed |
| V4 | collector | Log in → Evidence → new: *Case Number* `DEMO-001`, a type, a description, a small file (image or PDF) → **Register Evidence** | the evidence page opens with an `EV-…` id, version 1 |
| V5 | collector | On that evidence: **Verify Integrity** | `VERIFIED` (file hash = the ledger's hash) |
| V6 | collector | **Request Transfer** → *Recipient User ID* = the forensic analyst's id, a reason → confirm | the transfer shows as pending |
| V7 | forensic-analyst | Log in → Custody → the pending transfer → **Accept** | the evidence's current custodian is now the forensic analyst |
| V8 | prosecutor | Open the evidence → **Request Disposal**, with a reason | disposal shows as pending |
| V9 | judge | Open the evidence → **Approve (JUDGE only)** | "Disposal approved - status is now DISPOSED."; the record is still there (C-02: nothing is deleted) |
| V10 | any | Open the evidence → **Generate Report** | `EV-…-chain-of-custody.pdf` downloads, listing registration, the transfer and acceptance, and the disposal request and approval, in order |
| V11 | auditor | Log in → Audit log | entries for the views/downloads above. The **IP column shows your own public IP** (compare with <https://checkip.amazonaws.com> in the same browser), **not** `172.30.0.10` (Caddy) or a `172.x` Docker address |
| V12 | (laptop) | 60 MB upload, command below | HTTP **413** |
| V13 | (laptop) | ADMIN health, command below | `status` UP, and `ledger`, `wallet`, `eventSync` all `UP` |

If V11 shows `172.30.0.10` for everything, Caddy's `X-Forwarded-For` is not being trusted: check that the Caddy
container really has that address (`sudo docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}'
blockevidence-caddy-1`). If it shows a `172.17/172.18` gateway address, Docker's userland proxy is in the path.
Report it; don't change settings at random.

**V12 and V13 from PowerShell.** These commands never print the password or the token:

```powershell
PS> $base = "https://api.blockevidence.me"
PS> function Get-BeToken($email) {
    $c = Get-Credential -UserName $email -Message "BlockEvidence seed password"
    $b = @{ email = $c.UserName; password = $c.GetNetworkCredential().Password } | ConvertTo-Json
    (Invoke-RestMethod -Method Post "$base/api/auth/login" -ContentType "application/json" -Body $b).accessToken
}

# V13: ADMIN health
PS> $t = Get-BeToken "admin@blockevidence.local"
PS> (Invoke-RestMethod "$base/actuator/health" -Headers @{ Authorization = "Bearer $t" }) | ConvertTo-Json -Depth 6

# V12: a 60 MB upload as the collector must be refused with 413 before it reaches IPFS or the ledger
PS> $t = Get-BeToken "collector@blockevidence.local"
PS> $f = Join-Path $env:TEMP "be-60mb.bin"; fsutil file createnew $f 62914560 | Out-Null
PS> '{"caseId":"DEMO-001","type":"DIGITAL","description":"413 check"}' | Set-Content -Encoding ascii (Join-Path $env:TEMP "be-meta.json")
PS> curl.exe -s -o NUL -w "HTTP %{http_code}`n" -H "Authorization: Bearer $t" -H "Expect:" `
    -F "metadata=@$env:TEMP\be-meta.json;type=application/json" -F "file=@$f;type=application/octet-stream" "$base/api/evidence"
PS> Remove-Item $f, (Join-Path $env:TEMP "be-meta.json"); Remove-Variable t
```

Expected: `HTTP 413`. The limit is 50 MB per file (`UPLOAD_MAX_FILE_SIZE`). Nothing is pinned or written for a
refused upload. `HTTP 000` / connection reset instead of 413 means the connection was cut before the answer was read.
Run it once more, and report it if it repeats.

Write the results into `docs/TEST_CHECKLIST.md` → "EC2 — run on the instance" (R1-R13, V1-V13), with what you
actually saw. Each row there closes an item of `docs/KNOWN_GAPS.md` section F.

## 6. Daily use: stop, start, redeploy, back up

### Start (before a demo)

EC2 → Instances → tick **blockevidence**, checking the Name column → **Instance state → Start instance**.

On boot `blockevidence.service` runs by itself: Cloudflare's A record gets the new IP → it waits for DNS → Fabric restarts on its
existing ledger → Postgres, IPFS, backend and Caddy start → the health check runs. **Allow 3-5 minutes**, then:

- Browser: `https://api.blockevidence.me/actuator/health` shows `UP`.
- Or SSH in (`ssh blockevidence`) and run:

  ```bash
  $ systemctl status blockevidence --no-pager
  $ journalctl -u blockevidence -b --no-pager | tail -30
  $ sudo deploy/health-check.sh --public
  ```

  `systemctl status` must say `active (exited)`. `failed` means one step failed; the journal names it (section 7).

### Stop (whenever you are done)

EC2 → Instances → tick **blockevidence** → **Instance state → Stop instance**. **Never Terminate**: that deletes the
disk, and the ledger with it. The shutdown runs `deploy/stop-all.sh` (Caddy and the backend first, then the peers,
orderer and CAs, then Postgres and IPFS), so no ledger submission is cut off halfway. While the instance is stopped,
compute is not billed but the 30 GiB disk is.

The next start gets a **new public IP**. `api.blockevidence.me` follows it automatically (TTL 60); the apex and
`www` point at Vercel and never change. If you SSH by IP, take the new one
from the console.

### Redeploy after you change the code

Push from your laptop, then:

```bash
$ cd ~/blockevidence && sudo deploy/update.sh
```

This runs a fast-forward pull, rebuilds the backend image, recreates the backend and Caddy only, then runs the health
check. Postgres, IPFS and Fabric are not touched. The frontend redeploys on Vercel by itself when you push.

If `update.sh` warns that `chaincode/evidence/` changed, upgrade the chaincode on purpose:

```bash
$ sudo deploy/chaincode-upgrade.sh --version 1.4
```

It runs the chaincode tests, takes a backup, asks you to type the version, then installs, approves and commits it with
the next sequence number. A committed version can never be removed.

### Back up

- **Weekly, and before anything risky:** `sudo deploy/backup-identities.sh`. It runs hot, takes seconds and stops
  nothing. Copy it to your laptop with the `scp` line it prints.
- **Before the final demo, and before the account closes:** `sudo deploy/backup-identities.sh --full`. This also copies
  the ledger, the evidence files and the certificates. It stops the backend and Fabric for 1-2 minutes, then starts
  them again.
- Every backup holds every secret of the deployment: the master key, the Cloudflare API token and the CA keys. Keep the
  laptop copies private. Delete old ones from `~/blockevidence-backups` once they are copied.

### A clean ledger for the final demo

```bash
$ sudo deploy/reset-all.sh
```

You must type `DESTROY LEDGER` to continue. It then takes a full backup (and aborts if that fails), deletes the
ledger, the database and the evidence files, builds a fresh network, re-seeds and enrolls the users, and keeps the
`.env` and the certificate. Then run `sudo deploy/smoke-ledger-write.sh`, `sudo systemctl restart blockevidence`, and a
new backup.

---

## 7. Troubleshooting

Start with the journal of this boot. It names the failed step, and each script names its failed stage and command:

```bash
$ journalctl -u blockevidence -b --no-pager | grep -E "===|FAILED|WARNING"
```

### Fabric didn't come back after a start

```bash
$ sudo deploy/fabric-restart.sh
$ sudo docker ps -a --format 'table {{.Names}}\t{{.Status}}' | grep -E "ca_|orderer|peer"
$ sudo docker logs --tail 50 orderer.example.com
```

- **`peer0.org1 does not answer` / `the orderer does not serve`** right after a start: the orderer elects a leader in
  about 10-30 s, and the script waits up to 120 s. Run `fabric-restart.sh` once more; if it still fails, read the
  orderer's and the peer's logs (`docker logs --tail 50 ...`).
- **`there is no complete network to restart` (missing container or ledger volume):** something removed it, almost
  always a `docker system prune` / `docker container prune` while Fabric was stopped; those remove stopped containers.
  **Do not run `fabric-up.sh` or `reset-all.sh` yet.** If only containers are missing and the three `compose_*`
  volumes still exist (`sudo docker volume ls`), the ledger is intact: ask for help recreating the containers on the
  existing volumes (section 8 describes the same steps). If the volumes are gone too, the ledger is gone: restore a
  `--full` backup (section 8) or start over with `reset-all.sh`.
- **Disk full** also stops peers: see below.

### Caddy's certificate failed (browser warning, or `--public` check fails)

```bash
$ sudo docker logs --tail 80 blockevidence-caddy-1 2>&1 | grep -iE "error|challenge|acme|obtain"
$ dig +short api.blockevidence.me
$ curl -s https://checkip.amazonaws.com
```

- **The two IPs differ:** the record was not updated. Run `sudo deploy/dns-update.sh --wait-dns`; its `FAILED` line
  names the cause (token refused or expired, unknown Zone ID, duplicate A records). Then
  `sudo docker restart blockevidence-caddy-1`.
- **The token expired or was revoked:** create a new one (Zone → DNS → Edit, blockevidence.me only), then
  `sudo nano /opt/blockevidence/.env`, replace the value after `CLOUDFLARE_API_TOKEN=`, save, and rerun
  `sudo deploy/dns-update.sh --wait-dns`.
- **`dig` shows a Cloudflare address (104.x / 172.6x):** the record is proxied (orange cloud). Rerunning
  `dns-update.sh` sets it back to DNS only.
- **Timeout / connection refused in the challenge:** port 80 is not open to `0.0.0.0/0` in **blockevidence-sg**.
- **`too many certificates` / `rateLimited`:** Let's Encrypt limits repeated issuance for the same name, and failed
  validations per hour. Caddy keeps its certificates on the `blockevidence_caddy-data` volume, so normal restarts never
  ask again; **never delete that volume** (even `reset-all.sh` keeps it). Wait out the period in the message, fix the
  cause, then restart Caddy.

### The guard refused to start the backend

Symptom: `blockevidence-backend-1` keeps restarting, and `fabric-up.sh` / `health-check.sh` print `the backend
container has restarted N times; its last refusal:`. Read the full message:

```bash
$ sudo docker logs blockevidence-backend-1 2>&1 | grep -A15 "not a valid real-ledger deployment" | tail -16
```

It reads like this. Every line names the exact variable or path:

```
RealLedgerGuard : BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true, but this is not a valid real-ledger deployment (1 problem):
  - FABRIC_KEY_PATH: /fabric/service/keystore/..._sk is not readable by this process (check owner/group and mode)
```

| The line says | Fix |
|---|---|
| `FABRIC_...: ... is not readable by this process` / `... does not exist` / `is not a file` | `/fabric/...` is `/opt/blockevidence/fabric/...` on the host. Re-apply the permissions: `sudo chown -R root:10001 /opt/blockevidence/fabric && sudo find /opt/blockevidence/fabric -type d -exec chmod 0750 {} + && sudo find /opt/blockevidence/fabric -type f -exec chmod 0640 {} +` |
| `FABRIC_CERT_PATH` / `FABRIC_KEY_PATH ... must hold exactly one file, found N` | `service/signcerts` or `service/keystore` holds stray files; leave exactly one in each |
| `BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS is not set` / `contains '...'` | in `/opt/blockevidence/.env`: `https://` origins only, no path, no `*`, no trailing slash |
| `BLOCKEVIDENCE_DEV_SEED_PASSWORD is not set` / `is shorter than 16` | must be set and at least 16 characters |
| `SPRING_PROFILES_ACTIVE includes 'memory-ledger'` / `does not include 'dev'` | never set `SPRING_PROFILES_ACTIVE` in `/opt/blockevidence/.env`; the prod overlay sets it |
| `DB_PASSWORD (spring.datasource.password) is not set` | `DB_PASSWORD` is missing from `/opt/blockevidence/.env` |

After fixing it: `sudo deploy/update.sh --no-pull`.

### Disk full

```bash
$ df -h /
$ sudo docker system df
$ sudo du -xh --max-depth=1 /var/lib/docker 2>/dev/null | sort -h | tail
$ du -sh ~/blockevidence-backups
```

Safe to clean:
- `sudo docker image prune -f` (unused images)
- `sudo docker builder prune -f` (build cache)
- old backups in `~/blockevidence-backups`, after they are on your laptop
- the journal: `sudo journalctl --vacuum-size=200M`

**Never run** `docker system prune`, `docker container prune` or `docker volume prune`. With Fabric stopped they
delete its containers, and with `--volumes` the ledger itself.

To grow the disk: EC2 → Elastic Block Store → Volumes → the volume tagged `Project=BlockEvidence` → **Modify volume** →
40 GiB → Modify. Then on the instance:

```bash
$ lsblk                                   # the root disk is usually nvme0n1, partition 1
$ sudo growpart /dev/nvme0n1 1 && sudo resize2fs /dev/nvme0n1p1
$ df -h /
```

### Out of memory

```bash
$ free -h
$ sudo docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}'
$ sudo dmesg -T | grep -iE "out of memory|killed process" | tail
$ sudo docker inspect -f '{{.Name}} OOMKilled={{.State.OOMKilled}} exit={{.State.ExitCode}}' $(sudo docker ps -aq)
```

- **Exit code 137 / `OOMKilled=true`:** the kernel killed a container. `sudo systemctl restart blockevidence` brings
  everything back in order.
- **`Swap: 0B`:** run `sudo deploy/vm-setup.sh` again; it re-creates the swap file.
- **It keeps happening:** the backend is capped at 1536 MB (about 1.1 GB heap) in `docker-compose.prod.yml`. Stop the
  instance and change its type to 16 GiB (Actions → Instance settings → Change instance type → `m7i-flex.xlarge`). That
  uses credits about twice as fast.

### `health-check.sh` fails at "exposure": `EXPOSED: 0.0.0.0:7051 ...`

A port other than 22, 80 or 443 is reachable on a public address (the security group is then the only barrier).
- **Fabric's ports** (orderer 7050/7053/9443, peers 7051/9051/9444/9445, CAs 7054/8054/9054/17054/18054/19054): run
  `sudo deploy/fabric-rebind.sh` (step 3). Fabric is down for about 2 minutes and the backend restarts. It never
  touches the volumes, `organizations/` or the wallet, and it proves that with a before/after comparison.
- **Anything else:** find the owner in the `users:(("<process>"...` column of `sudo ss -tlnp`, or with `sudo docker
  ps --format '{{.Names}} {{.Ports}}'`, and bind it to 127.0.0.1. Don't open or close security-group rules for it.

### `fabric-up.sh` refuses: "a network (or part of one) already exists"

That is deliberate: `fabric-up.sh` only creates. After a start or reboot, use `sudo deploy/fabric-restart.sh`. If
the first run failed at stage 6, 7 or 8, use `sudo deploy/fabric-up.sh --resume-from <stage>` (step 3). If it failed
at stage 1-5, use `sudo deploy/reset-all.sh`.

To see how far a run got, read-only:

```bash
$ sudo grep -hE '^=== |^FAILED' /opt/blockevidence/logs/fabric-up-*.log
$ sudo docker ps -a --format 'table {{.Names}}\t{{.Status}}'
$ sudo deploy/fabric-up.sh --check 5
```

---

## 8. Restore from a backup (not rehearsed)

These steps follow from what the backup contains, but have **not been run end to end**. Do them together with
someone who can debug Fabric, on a fresh instance set up through step 3's `vm-setup.sh` (and NOT `fabric-up.sh`).

If the archive ends in `.tar.age` (encrypted, IMP-003), any one key holder unpacks it with their private key in
place of the `tar -xf` line below: `mkdir ~/restore && age -d -i key.txt <archive>.tar.age | tar -xf - -C ~/restore`.
To have backups encrypted: install `age` on the server, have two or more people each run `age-keygen -o key.txt`,
and put their **public** keys in `.env` as `BACKUP_AGE_RECIPIENTS="age1... age1..."`. Private keys never go on the server.

```bash
$ mkdir ~/restore && tar -xf ~/blockevidence-<timestamp>-full.tar -C ~/restore && cat ~/restore/MANIFEST.txt
$ sudo tar -xzf ~/restore/identities.tar.gz -C /opt/blockevidence
$ sudo tar -xzf ~/restore/fabric-crypto.tar.gz -C /opt/blockevidence/fabric-samples/test-network
$ for v in compose_orderer.example.com compose_peer0.org1.example.com compose_peer0.org2.example.com blockevidence_ipfs-data blockevidence_caddy-data; do
    sudo docker volume create "$v" >/dev/null
    sudo docker run --rm -v "$v:/v" -v ~/restore:/in:ro postgres:16-alpine tar -xzf "/in/volume-$v.tar.gz" -C /v
  done
$ cd /opt/blockevidence/fabric-samples/test-network && sudo ./network.sh up     # existing crypto + existing ledger volumes, no createChannel
$ printf 'networks:\n  test:\n    external: true\n    name: fabric_test\n' | sudo tee /opt/blockevidence/ca-external-net.yaml
$ sudo docker compose -f compose/compose-ca.yaml -f /opt/blockevidence/ca-external-net.yaml up -d
$ cd ~/blockevidence
$ sudo docker compose -p blockevidence --env-file /opt/blockevidence/.env -f docker-compose.yml -f docker-compose.prod.yml up -d postgres
$ sudo docker exec -i blockevidence-postgres-1 pg_restore -U blockevidence -d blockevidence --clean --if-exists < ~/restore/postgres.dump
$ sudo deploy/fabric-restart.sh && sudo systemctl restart blockevidence
```

The database must be restored **before** the backend's first start. Otherwise the seeder creates new users whose ids
do not match the wallet. A hot backup (without `--full`) has no ledger volumes: it restores identities and the
database, but not the ledger and not the evidence files.

---

## 9. Cost, credits and the end of the Free plan (9 June 2027)

The account is on AWS's credit-based **Free plan**. Everything below is paid from the credits, not from a card. The plan
**ends on 9 June 2027, or earlier if the credits run out**. When it ends, the account closes: AWS keeps its content for
90 days, and you can upgrade to a paid plan within those 90 days. After that, everything is gone, including the ledger.

### What draws on the credits

The prices are approximate on-demand rates for ap-south-1 from third-party price lists, December 2026. The live
figures are in the console: **Billing and Cost Management → Credits** (what is left) and **Bills** (what is used).

| Item | While running | While stopped | About |
|---|---|---|---|
| m7i-flex.large compute | **yes**, per second | no | ~$0.10 per hour, ~$2.40 per 24 h |
| Public IPv4 address (auto-assigned) | **yes** | no: the address is released on stop, which is why it changes on every start | $0.005 per hour |
| 30 GiB gp3 root volume | **yes** | **yes**, the whole time, stopped or not | ~$2.70 per month |
| Data transfer out | the first 100 GB/month are free; demo traffic and backup downloads stay far below | - | ~$0 |
| Cloudflare DNS (Free plan), Let's Encrypt, Vercel Hobby | free | free | $0 |
| `blockevidence.me` | registered free for 1 year (GitHub Student Pack): **renewal is due about Dec 2027 and is paid**; if it lapses, the name stops resolving | - | - |

Not used, and kept that way:
- **No Elastic IP:** an idle one is charged while the instance is stopped.
- **No snapshots:** the backups go to your laptop instead.
- **No load balancer or NAT gateway.**

Rough budget:
- **Stopped all month:** ~$2.70 (just the disk).
- **4 hours a day, every day:** ~$12-15 a month.
- **Left running 24/7:** ~$75-80 a month, which can **use up the credits within a couple of months and close the
  account early.**

**Stop the instance after every session** (section 6), and check Billing → Credits once a month.

### Before 9 June 2027 (set a reminder for mid-May 2027)

1. Start the instance and run `sudo deploy/backup-identities.sh --full`.
2. Download the backup with the `scp` line it prints, and check that the size on your laptop matches.
3. Also keep:
   - `blockevidence-key.pem`
   - the Cloudflare Zone ID (and know where to create a new API token)
   - the final `docs/TEST_CHECKLIST.md` with the EC2 results
   - screenshots or a recording of the demo, if the report needs them
4. Decide: upgrade the account to a paid plan, or let it close. If it closes, the instance, the disk and the ledger
   on it are deleted for good; the `--full` backup is then the only copy (section 8 describes the restore, which has
   never been rehearsed).
5. If you won't need it any more, **Terminate** the instance yourself (turn off Termination protection first) and
   delete `blockevidence-sg` and the `blockevidence-key` key pair. Check for the `Project=BlockEvidence` tag before
   every delete, and **leave everything belonging to `whymatch` alone**.

---

## Script reference

| Script | Run | Does | Destroys anything? |
|---|---|---|---|
| `vm-setup.sh` | once (safe to repeat) | packages, Docker, Go, Fabric binaries/images, swap, `/opt/blockevidence`, `.env` | no |
| `dns-update.sh [--wait-dns]` | every boot (automatic) | Cloudflare A record `api.blockevidence.me` → current public IP (DNS only, TTL 60); refuses the apex and `www` | no |
| `fabric-up.sh [--resume-from 6\|7\|8 \| --check N]` | once (resume after a stage 6-8 failure) | new network, channel, chaincode, registrar, users enrolled, backend up | no (refuses if anything exists; resume never repeats stages 1-5) |
| `smoke-ledger-write.sh` | checkpoint, after upgrades | one real write, verified, signer checked | no (adds one permanent test record) |
| `fabric-restart.sh` | every boot (automatic) | `docker start` of the existing network, then checks it | no |
| `boot.sh` / `stop-all.sh` | via `blockevidence.service` | boot sequence / ordered shutdown | no |
| `health-check.sh [--wait N] [--public]` | any time | ADMIN health, optionally the public URL and certificate; nothing but 22/80/443 exposed | no |
| `fabric-rebind.sh` | once, if Fabric's ports are exposed | backup, then recreates the Fabric containers and `fabric_test` on the same volumes, ports on 127.0.0.1 | no (containers only; volumes, crypto, CA DBs, wallet kept and compared) |
| `backup-identities.sh [--full]` | weekly / before risk | identities + `.env` + DB dump (+ ledger, files, certs) | no |
| `update.sh [--no-pull]` | after a push / `.env` edit | pull, rebuild, recreate backend + Caddy | no |
| `chaincode-upgrade.sh --version X` | after chaincode changes | tests, backup, lifecycle upgrade to the next sequence | no (irreversible upgrade) |
| `reset-all.sh` | final demo / start over | full backup, then **deletes** ledger, DB, files; fresh network | **yes**, after typed confirmation |

Every script is run with `sudo`, prints `=== [time] stage`, and on failure prints `FAILED at stage "...": <reason>`.
Only `reset-all.sh` runs `network.sh down` or deletes volumes. None of them prints a secret.
