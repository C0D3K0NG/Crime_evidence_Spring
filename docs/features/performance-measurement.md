# Performance measurement

**Scope:** close the "no figures of our own" gap (KNOWN_GAPS A, RELATED_WORK). No application code changed. Scripts and
instructions: `scripts/perf/`. Raw results: `docs/assets/performance/`.

## Setup (2026-12-22)

- One laptop: Intel i5-13420H, 16 GB RAM, Windows 11, Docker Desktop (12 threads, 8 GB). Client, backend and all peers share it.
- Fabric 2.5.12: two organisations with one peer each, both must endorse, one orderer, LevelDB, blocks cut after 2 s or 10
  transactions. Chaincode `evidence` 1.3. Postgres 16, offline Kubo 0.43.1, backend jar on Java 25 with a 1 GB heap.
- Requests go through the public REST API, so each figure includes login token check, encryption, IPFS, Fabric and database.

## One user, one request at a time

Milliseconds. Writes: 10 samples; reads: 40. A warm-up ran first and is not counted.

| Operation | Median | 95% within | Slowest |
|---|---|---|---|
| Register (no file) | 2,068 | 2,116 | 2,116 |
| Register (1 MB file) | 2,111 | 2,131 | 2,131 |
| Register (10 MB file) | 2,260 | 2,314 | 2,314 |
| Start transfer | 2,050 | 2,065 | 2,065 |
| Accept transfer | 2,047 | 2,064 | 2,064 |
| Change status | 2,044 | 2,052 | 2,052 |
| View evidence | 19 | 28 | 35 |
| Ledger history (4 versions) | 11 | 14 | 16 |
| Verify (1 MB file) | 27 | 37 | 43 |
| Verify (10 MB file) | 91 | 129 | 175 |
| Download (1 MB file) | 35 | 45 | 139 |
| Download (10 MB file) | 178 | 226 | 243 |
| Custody report PDF | 24 | 61 | 66 |
| Search | 26 | 49 | 95 |

**Reading it:** a lone write takes about 2 s because the orderer waits 2 s for more transactions before cutting a block. The
rest of a write is roughly 50 ms, or 260 ms with a 10 MB file.

## Many clients at once

Each client sends its next request as soon as the last is answered. Median of 3 runs, range in brackets.

| Operation | Clients | Per second | Median time (ms) |
|---|---|---|---|
| Register (no file) | 10 | 39.8 (35.3–42.9) | 233 |
| | 25 | 47.3 (41.0–48.6) | 426 |
| | 50 | 50.3 (42.3–50.5) | 824 |
| View evidence | 1 | 64.4 (54.9–64.6) | 15 |
| | 10 | 260 (248–285) | 37 |
| | 50 | 242 (219–254) | 189 |
| Verify (1 MB file) | 1 | 35.5 (33.9–38.0) | 27 |
| | 10 | 71.8 (57.9–76.9) | 135 |
| | 50 | 76.3 (74.1–81.5) | 632 |

**Reading it:** under load a write is faster than for a lone user, because 10 waiting transactions fill a block at once (9.9 to
10.0 per block measured). Registration levels off at about 50 per second: 50 clients gain little over 25 but wait twice as
long. No request failed in any run.

## Checks

- Any unexpected HTTP status counts as an error and is left out of the timings: 0 errors, 0 backend WARN or ERROR lines.
- After the runs both peers were at height 764 with the same block hash, and every case had as many distinct evidence items
  in Postgres as rows (for example 1,883: 1,622 timed plus warm-up).
- A 10 MB item verified as `VERIFIED`; a timed item's ledger history was `CREATED, TRANSFER_INITIATED, TRANSFER_ACCEPTED,
  STATUS_CHANGED`.

## Limits: say these with the numbers

- **One laptop, no network distance.** Real organisations on separate sites would be slower per request.
- **The rate limiter and the scheduled sweep were off.** By default one user is limited to 120 requests a minute.
- **Short runs** (10 s for writes, 3 s for reads), one signing user, and other programs and containers running. No long soak, no
  concurrent large uploads, no peer failure.
- **Not directly comparable with the papers.** Forensic-Chain's 15 transactions/s was on different software and hardware, so
  do not claim to be "three times faster".
- **Differences from the deployment:** Java 25 instead of 21, and the chaincode compiled with Go 1.23 (source unchanged).

## What didn't work

The runbook's network is on another machine, so a new one was built from its settings. Port 8090 was taken by another
program, hence 18080.
