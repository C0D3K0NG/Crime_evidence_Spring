# BlockEvidence on AWS EC2: deployment runbook

Real Hyperledger Fabric, the Spring Boot backend, Postgres, IPFS (`--offline`) and Caddy on one EC2 instance in
**ap-south-1 (Mumbai)**, with the Next.js frontend on Vercel. The deployment never runs `memory-ledger`: the backend
refuses to start if it does (`BLOCKEVIDENCE_REQUIRE_REAL_LEDGER`, RealLedgerGuard).

Every command is meant to be copied and pasted as is. `PS>` marks a command for **Windows PowerShell on your laptop**.
`$` marks a command for **the EC2 instance**, run over SSH as `ubuntu`. Replace `<name>` with your DuckDNS subdomain
everywhere, for example `blockevidence`.

| Step | What | Time |
|---|---|---|
| 0 | Before you start | 2 min |
| [1](#1-aws-console-key-pair-security-group-instance-ssh) | AWS console: key pair, security group, instance, SSH from Windows | 15 min |
| [2](#2-duckdns) | DuckDNS subdomain and token | 5 min |
| [3](#3-vm-setup-and-the-fabric-checkpoint) | `vm-setup.sh`, then the **FABRIC CHECKPOINT** (Fabric, one real write, backup on your laptop) | 30-40 min |
| [4](#4-backend-postgres-ipfs-and-caddy-public-https) | Public HTTPS (Caddy), the boot service, ADMIN health check | 10 min |
| [5](#5-vercel-frontend-and-cors) | Vercel frontend and CORS | 15 min |
| [6](#6-daily-use-stop-start-redeploy-back-up) | Daily use: stop, start, redeploy, back up | - |
| [7](#7-troubleshooting) | Troubleshooting | - |
| [8](#8-restore-from-a-backup-not-rehearsed) | Restore from a backup (not rehearsed) | - |

**Never touch the other project in this account.** The EC2 instance named `whymatch` and everything that belongs to it
(its security group, key pair, volumes and network interface) must not be selected, reused, modified, stopped or
deleted. Everything created here gets the tag **`Project=BlockEvidence`** and a name starting with `blockevidence`.
Before every action in the console, check that the selected row says `blockevidence`.

---

## 0. Before you start

- **The deploy kit must be on GitHub.** The instance clones the repo from GitHub, so push your local commits first.
  Pushing them is the force-push you are holding back for the history rewrite (TEST_CHECKLIST DR.9).
- **Instance type and the Free plan.** You chose **t3.large** (2 vCPU, 8 GiB). It is not on AWS's
  "free tier eligible" list for accounts created after 15 July 2025, so the Free plan may refuse to launch it.
  **m7i-flex.large** has the same 2 vCPU and 8 GiB, is on that list, and works with every script here. If t3.large is
  refused at launch, pick m7i-flex.large and change nothing else. Under the Free plan, both draw on your credits.
- You need: an SSH client (built into Windows 10/11 PowerShell), a GitHub account for Vercel, and a DuckDNS account
  (step 2).

### What lives where on the instance

| Path | What | Owner / mode |
|---|---|---|
| `~/blockevidence` | the git clone (scripts, compose files, Caddyfile, source) | ubuntu |
| `/opt/blockevidence/.env` | the production environment: **every secret** (DB, JWT, F2/F3 master key, seed password, DuckDNS token) | root, 0600 |
| `/opt/blockevidence/fabric/` | what the backend mounts read-only: `tls/ca.crt`, `service/` (reads, health, events), `wallet/` (one identity per user, A2) | root:10001, files 0640 |
| `/opt/blockevidence/secrets/be-registrar-secret` | the A2 registrar's secret (enrollment only; the app never sees it) | root, 0600 |
| `/opt/blockevidence/fabric-samples/` | pinned fabric-samples, Fabric 2.5.15 / CA 1.5.17 binaries, the network's crypto and CA databases | root |
| `/opt/blockevidence/logs/` | full output of `fabric-up.sh` and `reset-all.sh` runs | root, 0700 |
| `/opt/blockevidence/repo` | symlink to the clone (the systemd unit uses this path) | root |
| `~/blockevidence-backups/` | backups, ready for `scp` | ubuntu, 0700 / files 0600 |
| Docker volumes | `compose_orderer.example.com`, `compose_peer0.org{1,2}.example.com` (the ledger), `blockevidence_postgres-data`, `blockevidence_ipfs-data` (evidence files), `blockevidence_caddy-data` (certificates) | Docker |

What is reachable from the internet: **only 80 and 443 (Caddy)**, and SSH from your IP. Everything else is
published on 127.0.0.1 only. The Docker daemon's default bind address is set to 127.0.0.1 by `vm-setup.sh`, and the
security group blocks the other ports a second time.

---

## 1. AWS console: key pair, security group, instance, SSH

Sign in to the AWS console. **Top right, set the region to Asia Pacific (Mumbai) `ap-south-1`.**

### 1.1 Key pair (a new one, only for this project)

EC2 → Network & Security → **Key Pairs** → **Create key pair**:

- Name: `blockevidence-ec2`
- Key pair type: `ED25519`
- Private key file format: `.pem`
- Tags → Add new tag: Key `Project`, Value `BlockEvidence`

The browser downloads `blockevidence-ec2.pem`, once only. Move it into your `.ssh` folder and make it readable by
you alone; Windows OpenSSH refuses a key that other accounts can read:

```powershell
PS> New-Item -ItemType Directory -Force "$HOME\.ssh" | Out-Null
PS> Move-Item "$HOME\Downloads\blockevidence-ec2.pem" "$HOME\.ssh\blockevidence-ec2.pem"
PS> icacls "$HOME\.ssh\blockevidence-ec2.pem" /inheritance:r
PS> icacls "$HOME\.ssh\blockevidence-ec2.pem" /grant:r "$($env:USERNAME):(R)"
PS> icacls "$HOME\.ssh\blockevidence-ec2.pem"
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
| Instance type | **t3.large**. If the Free plan refuses it: **m7i-flex.large** (see step 0) |
| Key pair | **blockevidence-ec2**, not the whymatch one |
| Network settings → Edit | VPC: default. Subnet: No preference. **Auto-assign public IP: Enable**. Firewall: **Select existing security group** → **blockevidence-sg only** (remove any other group that is pre-selected) |
| Configure storage | **30 GiB, gp3** (3000 IOPS / 125 MB/s are included in gp3's price), Delete on termination: Yes, Encrypted: Yes (default AWS key) |
| Advanced details → Credit specification | **Standard** (t3 only). "Unlimited", the t3 default, bills extra when the CPU stays busy for long, which a Maven build and chaincode builds can cause. On Standard the CPU slows down instead |
| Advanced details → Metadata version | **V2 only (token required)**. `duckdns-update.sh` uses IMDSv2 |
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
PS> ssh -i "$HOME\.ssh\blockevidence-ec2.pem" ubuntu@<Public IPv4 DNS>
```

Answer `yes` to the host-key question. From step 2 on, use the stable name instead:
`ssh -i "$HOME\.ssh\blockevidence-ec2.pem" ubuntu@<name>.duckdns.org`.

Optional, so you can type `ssh blockevidence`: add this to `$HOME\.ssh\config`:

```
Host blockevidence
    HostName <name>.duckdns.org
    User ubuntu
    IdentityFile ~/.ssh/blockevidence-ec2.pem
```

**If SSH stops connecting later,** your home IP has probably changed. Fix it in EC2 → Security Groups →
**blockevidence-sg** → Inbound rules → Edit → the SSH rule → Source **My IP** → Save.

---

## 2. DuckDNS

1. Open <https://www.duckdns.org> and sign in with GitHub or Google.
2. Under **domains**, type your subdomain (for example `blockevidence`) and click **add domain**. If it is taken,
   pick another. Leave the IP as DuckDNS fills it in: the instance overwrites it on every boot.
3. Copy the **token** shown at the top of the page. **It is a secret:** whoever has it can point every subdomain of
   your account anywhere. You paste it once into `vm-setup.sh`, which stores it in `/opt/blockevidence/.env`
   (root, 0600) and never prints it. Don't put it in the repo, a chat or a screenshot.

---

## 3. VM setup and the FABRIC CHECKPOINT

SSH into the instance (step 1.4), then:

```bash
$ sudo apt-get update && sudo apt-get install -y git
$ git clone https://github.com/debopamghosh12/Crime_evidence_Spring.git ~/blockevidence
$ cd ~/blockevidence
$ sudo deploy/vm-setup.sh
```

`vm-setup.sh` takes about 3-5 minutes. It asks for the DuckDNS subdomain (`<name>`, without `.duckdns.org`) and the
token (hidden as you type). It installs Docker and the Compose plugin, Go 1.25.0, the Fabric 2.5.15 / CA 1.5.17
binaries and images (checksum-verified, same bytes as the local proven setup), a 4 GiB swap file, and writes
`/opt/blockevidence/.env` with freshly generated secrets. It is safe to run again: it skips what is done and never
changes a value already in the `.env`.

```bash
$ sudo deploy/duckdns-update.sh --wait-dns
```

Expected: `DuckDNS answered OK`, then `<name>.duckdns.org resolves to <the instance's IP>`.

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
PS> scp -i "$HOME\.ssh\blockevidence-ec2.pem" ubuntu@<name>.duckdns.org:/home/ubuntu/blockevidence-backups/blockevidence-<timestamp>.tar .
```

### FABRIC CHECKPOINT: do not continue until all of these are true

- [ ] `fabric-up.sh` ended with `=== FABRIC UP` and `8/8` printed ledger, wallet and eventSync as `UP`
- [ ] `smoke-ledger-write.sh` ended with `CHECKPOINT WRITE PASSED`
- [ ] the backup `.tar` is on your laptop, and its size matches the one `backup-identities.sh` printed
- [ ] `free -h` shows `Swap: 4.0Gi`

If one fails, read section 7 first; don't re-run things at random. `fabric-up.sh` refuses to run twice by design.
After a failed first run, `sudo deploy/reset-all.sh` cleans up and starts over.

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

1. DuckDNS update.
2. `fabric-restart.sh`, which finds Fabric already up and only checks it.
3. `docker compose up -d`, which adds Caddy.
4. The health check: ADMIN health plus `https://<name>.duckdns.org`.

Caddy gets its Let's Encrypt certificate on the first request; that takes a few seconds to a minute. The journal ends
with `everything is up: https://<name>.duckdns.org`.

Check it yourself:

```bash
$ sudo deploy/health-check.sh --public
$ sudo docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}\t{{.CPUPerc}}'
$ free -h
```

`health-check.sh` signs in as the seeded ADMIN and prints every component. **ledger, wallet and eventSync must be UP**,
and the last block prints the certificate (`issuer=... Let's Encrypt ...`, `notAfter=...`). Note the memory figures
from `docker stats` / `free -h`; nobody has measured them on 8 GB yet.

From your laptop, open `https://<name>.duckdns.org/actuator/health` in a browser. It must show `{"status":"UP",...}`
with a valid padlock. Swagger UI is at `https://<name>.duckdns.org/swagger-ui.html`.

The seeded users' shared password, which you need for the frontend:

```bash
$ sudo grep '^BLOCKEVIDENCE_DEV_SEED_PASSWORD=' /opt/blockevidence/.env
```

This is the demo-only login model (DEPLOYMENT_READINESS ops notes): all six roles share one password.

---

## 5. Vercel frontend and CORS

The exact steps and the smoke test on the live URLs are added in the next part of this runbook (Phase B). In short:
deploy `frontend/` to Vercel with `NEXT_PUBLIC_API_URL=https://<name>.duckdns.org`, then put the Vercel production
origin into the server's CORS list and apply it:

```bash
$ sudo sed -i 's|^BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS=.*|BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS=https://<project>.vercel.app|' /opt/blockevidence/.env
$ sudo deploy/update.sh --no-pull
```

Until then, the CORS list holds `https://<name>.duckdns.org`, a placeholder that is valid for the startup guard and
lets no other site in.

---

## 6. Daily use: stop, start, redeploy, back up

### Start (before a demo)

EC2 → Instances → tick **blockevidence**, checking the Name column → **Instance state → Start instance**.

On boot `blockevidence.service` runs by itself: DuckDNS gets the new IP → it waits for DNS → Fabric restarts on its
existing ledger → Postgres, IPFS, backend and Caddy start → the health check runs. **Allow 3-5 minutes**, then:

- Browser: `https://<name>.duckdns.org/actuator/health` shows `UP`.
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

The next start gets a **new public IP**. The DuckDNS name follows it automatically. If you SSH by IP, take the new one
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
- Every backup holds every secret of the deployment: the master key, the DuckDNS token and the CA keys. Keep the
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
$ dig +short <name>.duckdns.org
$ curl -s https://checkip.amazonaws.com
```

- **The two IPs differ:** DuckDNS was not updated. Run `sudo deploy/duckdns-update.sh --wait-dns` (a `KO` answer
  means the token or subdomain in `/opt/blockevidence/.env` is wrong), then `sudo docker restart blockevidence-caddy-1`.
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
  instance and change its type to 16 GiB (Actions → Instance settings → Change instance type → `t3.xlarge` or
  `m7i-flex.xlarge`). That uses credits about twice as fast.

### `fabric-up.sh` refuses: "a network (or part of one) already exists"

That is deliberate: `fabric-up.sh` only creates. After a start or reboot, use `sudo deploy/fabric-restart.sh`. After a
failed first run, use `sudo deploy/reset-all.sh`.

---

## 8. Restore from a backup (not rehearsed)

These steps follow from what the backup contains, but have **not been run end to end**. Do them together with
someone who can debug Fabric, on a fresh instance set up through step 3's `vm-setup.sh` (and NOT `fabric-up.sh`).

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

## Script reference

| Script | Run | Does | Destroys anything? |
|---|---|---|---|
| `vm-setup.sh` | once (safe to repeat) | packages, Docker, Go, Fabric binaries/images, swap, `/opt/blockevidence`, `.env` | no |
| `duckdns-update.sh [--wait-dns]` | every boot (automatic) | points `<name>.duckdns.org` at the current public IP | no |
| `fabric-up.sh` | once | new network, channel, chaincode, registrar, users enrolled, backend up | no (refuses if anything exists) |
| `smoke-ledger-write.sh` | checkpoint, after upgrades | one real write, verified, signer checked | no (adds one permanent test record) |
| `fabric-restart.sh` | every boot (automatic) | `docker start` of the existing network, then checks it | no |
| `boot.sh` / `stop-all.sh` | via `blockevidence.service` | boot sequence / ordered shutdown | no |
| `health-check.sh [--wait N] [--public]` | any time | ADMIN health, optionally the public URL and certificate | no |
| `backup-identities.sh [--full]` | weekly / before risk | identities + `.env` + DB dump (+ ledger, files, certs) | no |
| `update.sh [--no-pull]` | after a push / `.env` edit | pull, rebuild, recreate backend + Caddy | no |
| `chaincode-upgrade.sh --version X` | after chaincode changes | tests, backup, lifecycle upgrade to the next sequence | no (irreversible upgrade) |
| `reset-all.sh` | final demo / start over | full backup, then **deletes** ledger, DB, files; fresh network | **yes**, after typed confirmation |

Every script is run with `sudo`, prints `=== [time] stage`, and on failure prints `FAILED at stage "...": <reason>`.
Only `reset-all.sh` runs `network.sh down` or deletes volumes. None of them prints a secret.
