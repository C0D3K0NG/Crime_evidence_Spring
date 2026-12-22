# Performance measurement

Measures the real backend on a throwaway Fabric network with the project's settings (two organisations, both must endorse,
one orderer, LevelDB, 2 s blocks of up to 10 transactions), real Postgres and offline IPFS. Results:
`docs/features/performance-measurement.md`.

Needs Docker, Go, Python 3 and a built backend jar (`./mvnw -DskipTests package`). Run in Git Bash or Linux. Ports used,
on 127.0.0.1 only: 7051, 5543, 5501, 18080.

```bash
export PERF_DIR=C:/some/empty/folder/outside/the/repo     # identities and random secrets are written here (C-07)
bash scripts/perf/up.sh
JAR=$(ls target/backend-*.jar) bash scripts/perf/backend.sh
python scripts/perf/bench.py latency --n 10 --out latency.json
python scripts/perf/bench.py writes --clients 10 25 50 --seconds 10 --out writes.json
python scripts/perf/bench.py reads --clients 1 10 50 --seconds 3 --out reads.json
bash scripts/perf/down.sh                                 # deletes the test network and all its data
```

Run the modes one at a time: together they distort each other. Never point this at a real deployment: it writes test
records, which a ledger cannot delete, and `backend.sh` switches off the rate limiter and the integrity sweep.
