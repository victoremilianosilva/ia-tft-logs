#!/usr/bin/env bash
set -Eeuo pipefail

if [[ ${EUID} -ne 0 ]]; then echo "Run as root" >&2; exit 1; fi
ROOT=$(cd -- "$(dirname -- "$0")/.." && pwd)
JAR="$ROOT/target/ia-tft-logs.jar"
[[ -f "$JAR" ]] || { echo "Build the executable jar first: mvn --batch-mode clean package" >&2; exit 2; }
command -v java >/dev/null 2>&1 || { echo "Install Java 21 runtime first" >&2; exit 127; }

if ! getent group tft-logs >/dev/null; then groupadd --system tft-logs; fi
if ! id tft-logs >/dev/null 2>&1; then
    useradd --system --gid tft-logs --home-dir /var/lib/tft-logs --shell /usr/sbin/nologin tft-logs
fi

install -d -o root -g root -m 0755 /opt/ia-tft-logs
install -d -o root -g tft-logs -m 0750 /etc/ia-tft-logs
install -d -o tft-logs -g tft-logs -m 0750 /var/lib/tft-logs
install -d -o root -g root -m 0700 /var/backups/tft-logs
install -o root -g root -m 0644 "$JAR" /opt/ia-tft-logs/ia-tft-logs.jar

if [[ ! -f /etc/ia-tft-logs/ia-tft-logs.env ]]; then
    install -o root -g tft-logs -m 0640 "$ROOT/deploy/env/ia-tft-logs.env.example" /etc/ia-tft-logs/ia-tft-logs.env
    echo "Created /etc/ia-tft-logs/ia-tft-logs.env; configure both token SHA-256 values before starting."
fi

install -o root -g root -m 0644 "$ROOT/deploy/systemd/ia-tft-logs.service" /etc/systemd/system/ia-tft-logs.service
install -o root -g root -m 0644 "$ROOT/deploy/systemd/tft-logs-backup.service" /etc/systemd/system/tft-logs-backup.service
install -o root -g root -m 0644 "$ROOT/deploy/systemd/tft-logs-backup.timer" /etc/systemd/system/tft-logs-backup.timer
install -d -o root -g root -m 0755 /opt/ia-tft-logs/scripts
install -o root -g root -m 0755 "$ROOT/scripts/backup-sqlite.sh" /opt/ia-tft-logs/scripts/backup-sqlite.sh
install -o root -g root -m 0755 "$ROOT/scripts/restore-sqlite.sh" /opt/ia-tft-logs/scripts/restore-sqlite.sh

systemctl daemon-reload
systemctl enable ia-tft-logs.service tft-logs-backup.timer

if grep -Eq '^INGEST_TOKEN_SHA256=[0-9a-fA-F]{64}$' /etc/ia-tft-logs/ia-tft-logs.env \
   && grep -Eq '^READ_TOKEN_SHA256=[0-9a-fA-F]{64}$' /etc/ia-tft-logs/ia-tft-logs.env; then
    systemctl restart ia-tft-logs.service
    systemctl enable --now tft-logs-backup.timer
    echo "Service installed. Check: systemctl status ia-tft-logs.service"
else
    echo "Service installed but not started: configure valid 64-character token digests in /etc/ia-tft-logs/ia-tft-logs.env."
fi
