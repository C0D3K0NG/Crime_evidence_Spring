# Encrypted identity backups (IMP-003)

**Scope:** the backup holds every secret of the deployment, and was a plain `.tar`. Taken from the patch
`blockevidence-imp-001-002-003.patch`; only its IMP-003 part was applied. Not a FEATURE_LIST.md item.

**How it works:** with `BACKUP_AGE_RECIPIENTS="age1... age1..."` in `.env`, `backup-identities.sh` checks the keys before it
stops anything, then pipes the archive into `age` and writes `<name>.tar.age`. Unset: plain `.tar`, as before. Setup and
restore: `deploy/README.md`.

## Verified (2026-12-22)
The real script and real `env_get`, run in Git Bash with stand-ins for `age`, Docker and `install`/`chown`:

| Case | Result |
|---|---|
| unset | exit 0, `.tar` with `MANIFEST.txt` and `identities.tar.gz` |
| two keys | exit 0, `.tar.age` only, same contents inside, staging folder removed |
| the same key twice | exit 1, `BACKUP_AGE_RECIPIENTS needs at least two different keys` |
| a mistyped key | exit 1, `BACKUP_AGE_RECIPIENTS holds an invalid key` |
| `age` not installed | exit 1, `age is not installed (sudo apt-get install -y age)` |
| `age` fails while packing | exit 1, staging folder removed |

**What didn't work:** the first runs failed in the test setup (a `C:/` path in `PATH`/`tar`, and Windows refusing mode 0700).

**Not verified:** real `age` encryption and decryption, the 0600 file mode, and `--full`. See TEST_CHECKLIST section BK.
