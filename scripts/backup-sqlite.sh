#!/usr/bin/env bash
set -Eeuo pipefail
umask 077

SQLITE_PATH=${SQLITE_PATH:-/var/lib/tft-logs/tft-logs.db}
BACKUP_DIR=${BACKUP_DIR:-/var/backups/tft-logs}
RETENTION_DAYS=${RETENTION_DAYS:-14}

command -v sqlite3 >/dev/null 2>&1 || { echo "sqlite3 CLI is required" >&2; exit 127; }
[[ -f "$SQLITE_PATH" ]] || { echo "SQLite database not found: $SQLITE_PATH" >&2; exit 2; }
[[ "$BACKUP_DIR" != *"'"* ]] || { echo "Backup path cannot contain a single quote" >&2; exit 2; }
[[ "$RETENTION_DAYS" =~ ^[0-9]+$ ]] || { echo "RETENTION_DAYS must be a non-negative integer" >&2; exit 2; }

install -d -m 0700 "$BACKUP_DIR"
db_bytes=$(stat -c '%s' "$SQLITE_PATH")
free_kb=$(df -Pk "$BACKUP_DIR" | awk 'NR==2 {print $4}')
required_kb=$(( (db_bytes * 12 / 10 + 1023) / 1024 ))
(( free_kb >= required_kb )) || { echo "Insufficient free space for a safe SQLite backup" >&2; exit 3; }

stamp=$(date -u +%Y%m%dT%H%M%SZ)
destination="$BACKUP_DIR/tft-logs-$stamp.sqlite3"
temporary=$(mktemp "$BACKUP_DIR/.tft-logs-backup.XXXXXX")
trap 'rm -f "$temporary"' EXIT
rm -f "$temporary"

# sqlite3 .backup uses SQLite's online backup API and includes committed WAL content.
sqlite3 "$SQLITE_PATH" ".timeout 10000" ".backup '$temporary'"
check=$(sqlite3 "$temporary" 'PRAGMA integrity_check;')
[[ "$check" == "ok" ]] || { echo "Backup integrity_check failed: $check" >&2; exit 4; }
chmod 0600 "$temporary"
mv -- "$temporary" "$destination"
trap - EXIT

find "$BACKUP_DIR" -maxdepth 1 -type f -name 'tft-logs-*.sqlite3' -mtime "+$RETENTION_DAYS" -delete
echo "$destination"
