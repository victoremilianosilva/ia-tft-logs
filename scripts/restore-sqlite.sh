#!/usr/bin/env bash
set -Eeuo pipefail
umask 077

if [[ ${EUID} -ne 0 ]]; then echo "Run as root" >&2; exit 1; fi
if [[ $# -ne 1 ]]; then echo "Usage: $0 /path/to/tft-logs-backup.sqlite3" >&2; exit 2; fi

BACKUP=$1
SERVICE_NAME=${SERVICE_NAME:-ia-tft-logs.service}
SQLITE_PATH=${SQLITE_PATH:-/var/lib/tft-logs/tft-logs.db}
BACKUP_DIR=${BACKUP_DIR:-/var/backups/tft-logs}
HEALTH_URL=${HEALTH_URL:-http://127.0.0.1:8080/health/ready}
SCRIPT_DIR=$(cd -- "$(dirname -- "$0")" && pwd)

command -v sqlite3 >/dev/null 2>&1 || { echo "sqlite3 CLI is required" >&2; exit 127; }
command -v curl >/dev/null 2>&1 || { echo "curl is required" >&2; exit 127; }
[[ -f "$BACKUP" ]] || { echo "Backup not found: $BACKUP" >&2; exit 2; }
[[ "$BACKUP" != "$SQLITE_PATH" ]] || { echo "Backup and live database paths must differ" >&2; exit 2; }
check=$(sqlite3 "$BACKUP" 'PRAGMA integrity_check;')
[[ "$check" == "ok" ]] || { echo "Backup integrity_check failed: $check" >&2; exit 3; }

install -d -m 0700 "$BACKUP_DIR" "$(dirname -- "$SQLITE_PATH")"
rollback=$("$SCRIPT_DIR/backup-sqlite.sh")
systemctl stop "$SERVICE_NAME"

restore_file=$(mktemp "$(dirname -- "$SQLITE_PATH")/.tft-logs-restore.XXXXXX")
rollback_file=$(mktemp "$(dirname -- "$SQLITE_PATH")/.tft-logs-rollback.XXXXXX")
cleanup() { rm -f "$restore_file" "$rollback_file"; }
trap cleanup EXIT

cp -- "$BACKUP" "$restore_file"
chmod 0640 "$restore_file"
chown tft-logs:tft-logs "$restore_file"
rm -f "$SQLITE_PATH-wal" "$SQLITE_PATH-shm"
mv -f -- "$restore_file" "$SQLITE_PATH"

if systemctl start "$SERVICE_NAME"; then
    for _ in $(seq 1 30); do
        if curl --fail --silent --show-error "$HEALTH_URL" >/dev/null 2>&1; then
            echo "Restore completed: $BACKUP"
            exit 0
        fi
        sleep 2
    done
fi

echo "Restored database did not become healthy; rolling back to $rollback" >&2
systemctl stop "$SERVICE_NAME" || true
cp -- "$rollback" "$rollback_file"
chmod 0640 "$rollback_file"
chown tft-logs:tft-logs "$rollback_file"
rm -f "$SQLITE_PATH-wal" "$SQLITE_PATH-shm"
mv -f -- "$rollback_file" "$SQLITE_PATH"
systemctl start "$SERVICE_NAME"
exit 4
