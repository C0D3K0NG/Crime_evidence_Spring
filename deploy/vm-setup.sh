#!/bin/bash
# deploy/vm-setup.sh - prepares a fresh Ubuntu 22.04 x86_64 EC2 instance for BlockEvidence (deploy/README.md step 3).
#
#   sudo deploy/vm-setup.sh
#
# Installs Docker Engine + the Compose plugin, Go (for chaincode packaging), the pinned Fabric 2.5.15 / CA 1.5.17
# binaries and images, a swap file, and creates /opt/blockevidence with its production .env (secrets generated HERE,
# never copied from a laptop). Idempotent: re-running it skips whatever is already in place and never overwrites a
# value already in the .env. It does not start Fabric or the application (that is deploy/fabric-up.sh).
#
# Asks for the Cloudflare Zone ID and API token the first time (the token is read without echo and never printed);
# BLOCKEVIDENCE_PUBLIC_HOST defaults to api.blockevidence.me (D-099, D-102: the apex is the frontend on Vercel). For a non-interactive run, export CLOUDFLARE_ZONE_ID
# and CLOUDFLARE_API_TOKEN instead. Keys already in the .env (for example written by hand with nano) are kept.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root

stage "platform"
[ "$(uname -m)" = x86_64 ] || die "this kit targets x86_64 (got $(uname -m)); launch an x86_64 instance type"
# shellcheck source=/dev/null
. /etc/os-release
[ "${ID:-}" = ubuntu ] || die "Ubuntu expected, got ${ID:-unknown}"
[ "${VERSION_ID:-}" = 22.04 ] || warn "the tested target is Ubuntu 22.04 LTS; this is ${VERSION_ID:-unknown}"
id "$BE_ADMIN_USER" >/dev/null 2>&1 || die "login user '$BE_ADMIN_USER' does not exist (set BE_ADMIN_USER)"
in_container=0
if [ -f /.dockerenv ]; then in_container=1; fi
info "Ubuntu ${VERSION_ID:-?} x86_64, admin user $BE_ADMIN_USER, repo $REPO_DIR"

stage "base packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
# jq: JSON in these scripts and network.sh's anchor-peer step; dnsutils: dig for the DNS wait; python3 decodes the
# signer certificate in smoke-ledger-write.sh (present on the Ubuntu server image already).
apt-get install -y -q ca-certificates curl gnupg jq git dnsutils openssl tar gzip python3 >/dev/null
info "ok"

stage "Docker Engine + Compose plugin (Docker's own apt repository)"
if docker compose version >/dev/null 2>&1; then
  info "already installed"
else
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu ${VERSION_CODENAME} stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -q
  apt-get install -y -q docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin >/dev/null
fi
if [ -d /run/systemd/system ]; then systemctl enable --now docker >/dev/null 2>&1; fi
info "$(docker --version); $(docker compose version)"

stage "Docker daemon defaults"
# Every published port WITHOUT an explicit address must bind to 127.0.0.1. test-network's compose files publish
# 7050/7051/7054/9051/... without one, and Docker's iptables rules bypass any host firewall, so otherwise the security
# group is the ONLY thing keeping the orderer, peers and CAs (CA admin password: adminpw) off the internet. "ip" alone
# does not do it for user-defined networks such as fabric_test; "default-network-opts" does
# (lib.sh DOCKER_DAEMON_JSON, docs/bugs/fabric-ports-on-all-interfaces.md). Caddy's explicit 0.0.0.0:80/443 stay public.
# log-opts: rotation for every container, including Fabric's, which the prod overlay's per-service setting can't reach.
if daemon_json_current; then
  info "already set"
else
  running=$(docker ps -q | wc -l)
  if (( running > 0 )); then
    # Restarting Docker under a running network would stop Fabric (no restart policy) mid-whatever; and a network
    # created before the change keeps its old binding anyway. fabric-rebind.sh does both safely, in order.
    warn "/etc/docker/daemon.json is out of date, but $running container(s) are running: NOT changing it now. Run sudo deploy/fabric-rebind.sh, which stops everything cleanly, updates it, restarts Docker and recreates fabric_test with the same ledger"
  else
    write_daemon_json
    if [ -d /run/systemd/system ]; then
      systemctl restart docker
      info "written; Docker restarted"
      if ! daemon_binds_loopback; then
        die "daemon.json was written but the running daemon does not apply default-network-opts (docker version: $(docker version --format '{{.Server.Version}}'))"
      fi
      info "verified: new networks bind published ports to 127.0.0.1"
    else
      warn "written, but there is no systemd here: restart dockerd yourself for it to apply"
    fi
  fi
fi

stage "swap"
# 8 GB RAM with Fabric (6 containers + 2 chaincode), the JVM (capped at 1.5 GB), Postgres, IPFS and Caddy leaves
# little slack, and the backend image build and chaincode builds spike above that. 4 GiB of swap turns a spike into
# slowness instead of the kernel's OOM killer picking a peer. swappiness 10: use it only under pressure.
if [ "$in_container" = 1 ]; then
  info "inside a container: skipped"
elif [ -n "$(swapon --show=NAME --noheadings)" ]; then
  info "already active: $(swapon --show=NAME,SIZE --noheadings | tr -s ' ' | tr '\n' ' ')"
else
  [ -f /swapfile ] || fallocate -l 4G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile >/dev/null
  swapon /swapfile
  grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
  info "4 GiB /swapfile active and in /etc/fstab"
fi
if [ "$in_container" = 0 ]; then
  printf 'vm.swappiness=10\n' > /etc/sysctl.d/99-blockevidence.conf
  sysctl -q -p /etc/sysctl.d/99-blockevidence.conf
fi

# Downloads a file and refuses it unless its SHA-256 matches the pinned value (lib.sh).
fetch_verified() {
  local url=$1 sha=$2 out=$3
  curl -fsSL --retry 3 -o "$out" "$url"
  echo "$sha  $out" | sha256sum -c --quiet - || die "checksum mismatch for $url - refusing to install it"
}

stage "Go $GO_VERSION (deploy_cc.sh runs 'go mod vendor'; chaincode/evidence/go.mod needs >= 1.25)"
if [ "$(/usr/local/go/bin/go version 2>/dev/null | awk '{print $3}')" = "go$GO_VERSION" ]; then
  info "already installed"
else
  tmp=$(mktemp -d)
  fetch_verified "https://go.dev/dl/go$GO_VERSION.linux-amd64.tar.gz" "$GO_TGZ_SHA256" "$tmp/go.tgz"
  rm -rf /usr/local/go
  tar -C /usr/local -xzf "$tmp/go.tgz"
  rm -rf "$tmp"
fi
ln -sf /usr/local/go/bin/go /usr/local/bin/go
info "$(go version)"

stage "directories under $BE_ROOT"
install -d -m 0700 -o root -g root "$BE_ROOT" "$BE_SECRETS_DIR" "$BE_LOG_DIR"
install -d -m 0750 -o root -g 10001 "$BE_FABRIC_DIR" "$BE_FABRIC_DIR/tls" "$BE_FABRIC_DIR/service" \
  "$BE_FABRIC_DIR/service/signcerts" "$BE_FABRIC_DIR/service/keystore" "$BE_FABRIC_DIR/wallet"
install -d -m 0700 -o "$BE_ADMIN_USER" -g "$BE_ADMIN_USER" "$BE_BACKUP_DIR"
ln -sfn "$REPO_DIR" "$BE_ROOT/repo"
info "$BE_ROOT (0700 root), fabric/ (0750 root:10001), secrets/ logs/ (0700), backups in $BE_BACKUP_DIR, repo -> $REPO_DIR"

stage "fabric-samples @ ${FABRIC_SAMPLES_COMMIT:0:8} (the exact commit FABRIC_RUNBOOK 2b ran)"
if [ ! -d "$FSAMPLES/.git" ]; then
  git init -q "$FSAMPLES"
  git -C "$FSAMPLES" remote add origin https://github.com/hyperledger/fabric-samples.git
fi
if [ "$(git -C "$FSAMPLES" rev-parse -q --verify HEAD 2>/dev/null || true)" = "$FABRIC_SAMPLES_COMMIT" ]; then
  info "already checked out"
else
  # Never switch the commit under an existing network's crypto: network.sh and the CA databases live in this tree.
  if [ -d "$TEST_NETWORK/organizations/peerOrganizations" ]; then
    die "fabric-samples is at a different commit but already holds a network's crypto - not switching it. See deploy/README.md troubleshooting."
  fi
  git -C "$FSAMPLES" fetch -q --depth 1 origin "$FABRIC_SAMPLES_COMMIT"
  git -C "$FSAMPLES" checkout -q FETCH_HEAD
  info "checked out"
fi

stage "Fabric $FABRIC_VERSION and Fabric CA $FABRIC_CA_VERSION binaries (bin/, config/)"
tmp=$(mktemp -d)
if [ "$("$FSAMPLES/bin/peer" version 2>/dev/null | awk '/Version:/{print $2; exit}')" = "v$FABRIC_VERSION" ]; then
  info "peer v$FABRIC_VERSION already installed"
else
  fetch_verified "https://github.com/hyperledger/fabric/releases/download/v$FABRIC_VERSION/hyperledger-fabric-linux-amd64-$FABRIC_VERSION.tar.gz" \
    "$FABRIC_TGZ_SHA256" "$tmp/fabric.tgz"
  tar -C "$FSAMPLES" -xzf "$tmp/fabric.tgz"
fi
if [ "$("$FSAMPLES/bin/fabric-ca-client" version 2>/dev/null | awk '/Version:/{print $2; exit}')" = "v$FABRIC_CA_VERSION" ]; then
  info "fabric-ca-client v$FABRIC_CA_VERSION already installed"
else
  fetch_verified "https://github.com/hyperledger/fabric-ca/releases/download/v$FABRIC_CA_VERSION/hyperledger-fabric-ca-linux-amd64-$FABRIC_CA_VERSION.tar.gz" \
    "$FABRIC_CA_TGZ_SHA256" "$tmp/fabric-ca.tgz"
  tar -C "$FSAMPLES" -xzf "$tmp/fabric-ca.tgz"
fi
rm -rf "$tmp"
info "$("$FSAMPLES/bin/peer" version | awk '/Version:/{print "peer " $2; exit}'), $("$FSAMPLES/bin/fabric-ca-client" version | awk '/Version:/{print "fabric-ca-client " $2; exit}')"

stage "Fabric images (pinned, re-tagged :latest because test-network's compose files ask for :latest)"
for img in "fabric-peer:$FABRIC_VERSION" "fabric-orderer:$FABRIC_VERSION" "fabric-ca:$FABRIC_CA_VERSION" \
           "fabric-ccenv:$FABRIC_CCENV_TAG" "fabric-baseos:$FABRIC_CCENV_TAG"; do
  docker pull -q "hyperledger/$img" >/dev/null
  info "hyperledger/$img"
done
docker tag "hyperledger/fabric-peer:$FABRIC_VERSION" hyperledger/fabric-peer:latest
docker tag "hyperledger/fabric-orderer:$FABRIC_VERSION" hyperledger/fabric-orderer:latest
docker tag "hyperledger/fabric-ca:$FABRIC_CA_VERSION" hyperledger/fabric-ca:latest
info ":latest -> peer/orderer $FABRIC_VERSION, ca $FABRIC_CA_VERSION (never a 3.x pulled by accident)"

stage "production environment file $BE_ENV_FILE"
umask 077
[ -f "$BE_ENV_FILE" ] || printf '# BlockEvidence production environment - created by deploy/vm-setup.sh. root:root 0600.\n# Every secret here was generated on this VM. Never commit, paste or email this file; back it up with\n# deploy/backup-identities.sh. Variables are documented in .env.example.\n' > "$BE_ENV_FILE"
chown root:root "$BE_ENV_FILE"; chmod 600 "$BE_ENV_FILE"

env_has() { grep -qE "^$1=." "$BE_ENV_FILE"; }
# Appends KEY=VALUE unless KEY already has a value; an empty `KEY=` line is replaced. Values are never printed.
env_add() {
  local key=$1 value=$2 comment=$3
  if env_has "$key"; then info "$key: kept"; return; fi
  sed -i "/^$key=/d" "$BE_ENV_FILE"
  printf '\n# %s\n%s=%s\n' "$comment" "$key" "$value" >> "$BE_ENV_FILE"
  info "$key: set"
}

env_add DB_PASSWORD "$(openssl rand -hex 24)" "Postgres password (takes effect when the postgres-data volume is first created)"
env_add BLOCKEVIDENCE_JWT_SECRET "$(openssl rand -hex 40)" "HS256 signing key for access tokens; rotating it logs everyone out"
env_add BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY "$(openssl rand -base64 32)" \
  "F2/F3 master key (C-10). LOSING IT MAKES EVERY ENCRYPTED EVIDENCE FILE UNREADABLE - it is in every backup"
env_add BLOCKEVIDENCE_DEV_SEED_PASSWORD "$(openssl rand -base64 18)" \
  "Shared password of the six seeded users (demo-only login model, DEPLOYMENT_READINESS ops notes). Read it with: sudo grep SEED $BE_ENV_FILE"
env_add FABRIC_HOST_DIR "$BE_FABRIC_DIR" "Fabric material mounted read-only into the backend (tls/, service/, wallet/)"

if ! env_has BLOCKEVIDENCE_PUBLIC_HOST; then
  # The domain is fixed for this project (D-099, D-102); the variable only exists so a test or a future domain needs no edit.
  pub=${BLOCKEVIDENCE_PUBLIC_HOST:-api.blockevidence.me}
  problem=$(backend_host_problem "$pub"); [ -z "$problem" ] || die "BLOCKEVIDENCE_PUBLIC_HOST='$pub' $problem"
  env_add BLOCKEVIDENCE_PUBLIC_HOST "$pub" "Public name of the backend on this VM; Caddy gets its Let's Encrypt certificate for it, dns-update.sh keeps its Cloudflare A record pointed here (never the apex/www: Vercel's)"
fi
host=$(env_get BLOCKEVIDENCE_PUBLIC_HOST)
problem=$(backend_host_problem "$host")
[ -z "$problem" ] || die "BLOCKEVIDENCE_PUBLIC_HOST='$host' in $BE_ENV_FILE $problem (deploy/README.md, \"Switching the backend to api.\")"
apex=${host#*.}
if ! env_has CLOUDFLARE_ZONE_ID; then
  zid=${CLOUDFLARE_ZONE_ID:-}
  if [ -z "$zid" ] && [ -t 0 ]; then read -r -p "Cloudflare Zone ID of $host (32 hex characters, dashboard -> Overview -> API): " zid; fi
  zid=$(tr -d '[:space:]' <<<"$zid")
  [[ $zid =~ ^[0-9a-f]{32}$ ]] || die "that is not a Cloudflare Zone ID (32 hex characters); export CLOUDFLARE_ZONE_ID for a non-interactive run"
  env_add CLOUDFLARE_ZONE_ID "$zid" "Cloudflare zone of $host (not a secret by itself, but keep it private)"
  unset zid
fi
if ! env_has CLOUDFLARE_API_TOKEN; then
  tok=${CLOUDFLARE_API_TOKEN:-}
  # read -s: the token is not echoed and does not end up in the shell history (an exported variable would).
  if [ -z "$tok" ] && [ -t 0 ]; then read -r -s -p "Cloudflare API token, scoped to Zone DNS Edit (input hidden): " tok; echo; fi
  tok=$(tr -d '[:space:]' <<<"$tok")
  [[ $tok =~ ^[A-Za-z0-9_-]{30,}$ ]] ||
    die "that does not look like a Cloudflare API token (value not shown); export CLOUDFLARE_API_TOKEN for a non-interactive run"
  env_add CLOUDFLARE_API_TOKEN "$tok" "Cloudflare API token (Zone -> DNS -> Edit, $host only) - a SECRET: it can repoint the domain"
  unset tok
fi
# The frontend's origins (D-102): the apex and www, both served by Vercel. Runbook step 5 appends the project's
# https://<project>.vercel.app as a fallback. Exact origins only; everything else is refused.
env_add BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS "https://$apex,https://www.$apex" \
  "Exact https origins of the Vercel frontend, comma-separated: apex, www, and (step 5) https://<project>.vercel.app"

stage "done"
info "Docker:   $(docker --version | cut -d, -f1)  / compose $(docker compose version --short)"
info "Go:       $(go version | awk '{print $3}')"
info "Fabric:   peer $("$FSAMPLES/bin/peer" version | awk '/Version:/{print $2; exit}'), CA client $("$FSAMPLES/bin/fabric-ca-client" version | awk '/Version:/{print $2; exit}')"
info "Swap:     $(swapon --show=NAME,SIZE --noheadings 2>/dev/null | tr -s ' ' | tr '\n' ' ' || true)"
info "Public:   https://$host"
info "Next:     sudo deploy/dns-update.sh --wait-dns   then   sudo deploy/fabric-up.sh   (deploy/README.md step 3)"
