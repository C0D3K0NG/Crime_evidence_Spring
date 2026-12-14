# Bug: backend image build fails on EC2: `./mvnw: Permission denied` (exit 126)

**Found 2026-12-14 by the owner on EC2**, during the first `sudo deploy/fabric-up.sh` (after the preflight fix,
docs/bugs/fabric-up-preflight-false-positive.md). Stages 1-5 completed; stage 6/8 (`dc build backend`) failed at
`Dockerfile:11  RUN ./mvnw -q -B dependency:go-offline` with `/bin/sh: 1: ./mvnw: Permission denied`, exit 126.

## Cause
`mvnw` was committed from Windows, where `core.fileMode=false`, so git recorded it as 100644. A Linux clone
(`~/blockevidence` on the VM) checks it out non-executable, `COPY` keeps that mode in the image, and `RUN ./mvnw`
cannot execute it. Every build so far ran from a Windows checkout through Docker Desktop, where files on that
filesystem look executable, so the bug never showed. It is the same root cause as
docs/bugs/deploy-scripts-not-executable.md, which fixed `deploy/*.sh` but did not sweep the rest of the repo.

**Sweep:** every tracked file with a shebang or a `.sh`/`mvnw` name was 100644. That is `mvnw`,
`chaincode/scripts/*.sh` (7), `scripts/fabric/*.sh` (2) and `scripts/live/*.sh` (3). The deploy scripts call the
helper scripts through `bash <file>`, which is why stages 3, 4 and 7 were unaffected; run directly, they would
fail the same way. All index line endings were already LF (`git ls-files --eol`), so the mode was the only problem.
The frontend has no tracked scripts.

## Fix: two independent layers
1. Git: `git update-index --chmod=+x` on `mvnw` and the 12 helper scripts. A mode-only change: `git show --stat`
   shows 0 changed lines for each of them.
2. Dockerfile (build stage only): `RUN chmod +x mvnw` right after `COPY mvnw pom.xml ./`. The image build no longer
   depends on the checkout's mode at all. The runtime image is unchanged.

## Resuming the half-finished VM run
Stages 1-5 had created the network, channel, chaincode, registrar and service material, so a plain re-run is
refused, and `reset-all.sh` would destroy all of that for an image-build problem. `fabric-up.sh` gained:
- `--resume-from 6|7|8` first proves, read-only, that stages 1..N-1 completed, using two kinds of evidence. An
  earlier `fabric-up-*.log` must have reached stage N (the script stops at the first failing stage, so reaching N
  means 1..N-1 passed). And the live state each stage leaves must be present now: network and containers running,
  both peers joined, `evidence 1.3` sequence 1 committed, the registrar secret file at root 0600, `tls/ca.crt` and
  the service certificate and key byte-identical to this network's, at root:10001 0640. Only after that does it run
  stages N..8, with their code unchanged.
- `--check N` runs only that proof. It writes no log and changes nothing.

Stages 1-5 can never be resumed into; their only path is `reset-all.sh`.

## Verified (2026-12-14), actual output
```
# 1. reproduction: ext4 clone (as on the VM) of origin/main 6be5421
mvnw on disk: -rw-rw-r--   in git: 100644
#9 [build 5/7] RUN ./mvnw -q -B dependency:go-offline
#9 0.744 /bin/sh: 1: ./mvnw: Permission denied
ERROR: ... did not complete successfully: exit code: 126
# 2. fix commit 436f650, same kind of clone
### A: mvnw 100755 from git            -> docker build --target build exit=0, jar built: /build/target/backend-0.0.1-SNAPSHOT.jar
### B: same, mvnw forced back to 644   -> docker build --target build exit=0 ([build 5/8] RUN chmod +x mvnw), jar built
# 3. fabric-up.sh resume/check on the local network (WSL root; test .env from the DR.8 prod.env, VM permissions,
#    an earlier log that reached 6/8)
N1 --resume-from 5        exit=1  --resume-from takes 6, 7 or 8 (stages 1-5 create the network and are never repeated ...)
N2 no arguments           exit=1  13 x "found: ..." then "... If an earlier run failed at stage 6, 7 or 8: ... --resume-from <that stage>"
N3 --check 5, ca.crt 0644 exit=1  1-4 ok, then "stage 5: files under .../fabric are not all root:10001 0640"
N4 --check 7, log at 6/8  exit=1  "no earlier fabric-up log ... reached stage 8/8"
N5 --resume-from 6, no log exit=1 "no earlier fabric-up log ... reached stage 6/8"
P1 --check 5              exit=0  log evidence 6/8; 1: ... 5: tls/ca.crt and the User1@org1 service identity match this network;
                                  CHECK PASSED; log files before/after: 2/2
P2 --resume-from 6        exit=0  verify 1-5 ok -> 6/8 -> 7/8 (6 users "skipped ... already enrolled") -> 8/8 -> FABRIC UP, height 10
   untouched: Fabric containers' StartedAt (same hash), wallet (same hash), ledger height 10 -> 10
   changed:   organizations/fabric-ca/org1/fabric-ca-server.db ONLY, by stage 7 (enroll_users.sh enrolls be-registrar
              on every run; the CA records the issued certificate). --check changes 0 files.
P3 --check 7              exit=0  1-7 ok ("7: 6 of 6 enabled users enrolled"), CHECK PASSED
shellcheck -x -S style deploy/*.sh + test: exit 0
```
**Note on "CA material":** resume never touches the network, the ledger, the crypto/MSP files, or the wallet entries
that already exist. Stage 7 does write to the org1 CA's database, as in every normal run: it enrolls the registrar,
and on the VM, where the wallet is still empty, it registers and enrolls the six users. That is the stage's purpose.
