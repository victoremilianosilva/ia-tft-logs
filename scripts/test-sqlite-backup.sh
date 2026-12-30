#!/usr/bin/env bash
set -Eeuo pipefail

command -v sqlite3 >/dev/null 2>&1 || { echo "sqlite3 CLI is required for this test" >&2; exit 127; }
ROOT=$(cd -- "$(dirname -- "$0")/.." && pwd)
WORK=$(mktemp -d)
trap 'if [[ -n ${writer_pid:-} ]]; then kill "$writer_pid" 2>/dev/null || true; wait "$writer_pid" 2>/dev/null || true; fi; rm -rf "$WORK"' EXIT

export SQLITE_PATH="$WORK/live.sqlite3"
export BACKUP_DIR="$WORK/backups"
export RETENTION_DAYS=14
sqlite3 "$SQLITE_PATH" 'PRAGMA journal_mode=WAL; CREATE TABLE samples(id INTEGER PRIMARY KEY, value TEXT NOT NULL); INSERT INTO samples(value) VALUES ("before-backup");'

# Keep writing while the online backup API snapshots the WAL database.
(
    n=0
    while true; do
        n=$((n + 1))
        sqlite3 "$SQLITE_PATH" "INSERT INTO samples(value) VALUES ('writer-$n');" >/dev/null
        sleep 0.02
    done
) &
writer_pid=$!
sleep 0.15

backup=$("$ROOT/scripts/backup-sqlite.sh")
[[ $(sqlite3 "$backup" 'PRAGMA integrity_check;') == "ok" ]]
[[ $(sqlite3 "$backup" "SELECT count(*) FROM samples WHERE value='before-backup';") == "1" ]]

kill "$writer_pid"
wait "$writer_pid" 2>/dev/null || true
writer_pid=

# Restore the snapshot into a fresh file and validate the restored database.
restored="$WORK/restored.sqlite3"
sqlite3 "$restored" ".restore '$backup'"
[[ $(sqlite3 "$restored" 'PRAGMA integrity_check;') == "ok" ]]
[[ $(sqlite3 "$restored" "SELECT count(*) FROM samples WHERE value='before-backup';") == "1" ]]
[[ $(sqlite3 "$restored" 'SELECT count(*) FROM samples;') -gt 1 ]]
echo "Online backup and restore smoke test passed"
