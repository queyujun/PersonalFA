#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

docker compose exec -T capex-api python -m app.cli backup

# Keep 14 daily backups; monthly archive is left to the operator/offsite job.
find data/backups -type f -name 'capex-*.db' -mtime +14 -delete
