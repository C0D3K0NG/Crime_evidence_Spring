#!/bin/bash
# deploy/chaincode-upgrade.sh - Fabric lifecycle upgrade of the `evidence` chaincode after its source changed.
#
#   sudo deploy/chaincode-upgrade.sh --version 1.4 [--yes]
#
# A committed chaincode definition can never be edited or removed: a change is a NEW version label with the NEXT
# sequence number (FABRIC_RUNBOOK 3). This script reads the committed definition, runs the chaincode's unit tests,
# takes a hot backup, asks you to type the version to confirm (unless --yes), then packages, installs on both peers,
# approves for both orgs and commits with chaincode/scripts/deploy_cc.sh, and checks the result. Ledger data is kept:
# the new code reads the same world state.
# If the new version changes WHO may write (authorise(), certificate attributes), enroll every user it needs FIRST
# (FABRIC_RUNBOOK 8): an upgrade cannot be undone, only superseded by yet another version.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
new=""; yes=0
while (( $# )); do
  case $1 in
    --version) new=${2:-}; shift 2 ;;
    --yes) yes=1; shift ;;
    *) die "unknown option $1 (usage: --version X [--yes])" ;;
  esac
done
[[ $new =~ ^[0-9A-Za-z._-]+$ ]] || die "usage: sudo deploy/chaincode-upgrade.sh --version <new version label, e.g. 1.4>"

stage "current committed definition"
fabric_cli
cur=$(peer lifecycle chaincode querycommitted -C "$CHANNEL" -n "$CC_NAME" -O json 2>/dev/null) ||
  die "cannot read $CC_NAME's definition on $CHANNEL - is Fabric up? (sudo deploy/fabric-restart.sh)"
cur_ver=$(jq -r .version <<<"$cur"); cur_seq=$(jq -r .sequence <<<"$cur")
next_seq=$((cur_seq + 1))
[ "$new" != "$cur_ver" ] || die "version $new is already the committed one; choose a new label"
info "committed: $cur_ver sequence $cur_seq  ->  new: $new sequence $next_seq"

stage "chaincode unit tests (go test, no network involved)"
t=$(mktemp -d); trap 'rm -rf "$t"' EXIT
cp -R "$REPO_DIR/chaincode/evidence/." "$t/"
( cd "$t" && go test ./... ) || die "chaincode tests fail - not upgrading"

stage "hot backup first"
bash "$DEPLOY_DIR/backup-identities.sh"

if (( ! yes )); then
  stage "confirm"
  read -r -p "Type the new version ($new) to package, install, approve and commit it: " answer
  [ "$answer" = "$new" ] || die "not confirmed; nothing was changed on the ledger"
fi

stage "lifecycle: package, install on both peers, approve for both orgs, commit"
VER=$new SEQ=$next_seq bash "$REPO_DIR/chaincode/scripts/deploy_cc.sh"
fabric_cli
after=$(peer lifecycle chaincode querycommitted -C "$CHANNEL" -n "$CC_NAME" -O json 2>/dev/null) || die "cannot read the definition back"
jq -e --arg v "$new" --argjson s "$next_seq" '.version == $v and .sequence == $s' <<<"$after" >/dev/null ||
  die "the upgrade did not commit (still $(jq -c '{version, sequence}' <<<"$after")); read the deploy_cc.sh output above"
info "committed: $new sequence $next_seq"

stage "health"
bash "$DEPLOY_DIR/health-check.sh" --wait 180
info "now run sudo deploy/smoke-ledger-write.sh to prove a write through the new version"
