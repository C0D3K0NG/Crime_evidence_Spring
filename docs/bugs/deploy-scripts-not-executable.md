# Bug: deploy/*.sh committed without the executable bit

**Found 2026-12-14**, while checking the mode of the new `deploy/dns-update.sh` (`git ls-files -s` -> 100644) before
the first EC2 run. All 13 scripts were 100644 in every commit since `0f734b2`, including what was pushed to origin/main.

**Effect (had it reached the VM):** every runbook command of the form `sudo deploy/vm-setup.sh` fails with
`sudo: deploy/vm-setup.sh: command not found`. Not affected: `blockevidence.service` and the scripts calling each other,
which all run `/bin/bash <script>` / `bash "$DEPLOY_DIR/..."` explicitly.

**Cause:** the bits were set with `git update-index --chmod=+x` while the files were staged, but the Phase A commit was
then split: `git reset` cleared the index, and re-adding took the mode from the previous index entry (none, so 644).
On this Windows checkout `core.fileMode=false`, so git never reads the mode from disk. The Phase A summary said the
bits were set; that was true of the index before the reset, not of the commit.

**Fix:** `git update-index --chmod=+x deploy/*.sh` and a commit (`bd9f574`; `9eb81d6` had fixed dns-update.sh alone).

**Verified:**
```
$ git ls-tree HEAD deploy/ | grep '\.sh' | awk '{print $1}' | sort | uniq -c
     13 100755
```
**Prevention:** TEST_CHECKLIST EC2-L.20 checks the committed modes (not the index) before any push that touches deploy/.
If the VM ever has an older checkout: `bash deploy/<script>.sh` works regardless of the mode.
