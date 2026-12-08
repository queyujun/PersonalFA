# PFA Capex Service

Daily AI-capex snapshot service for the PersonalFA Android app.

**Phase 1 (this batch):** deterministic sources only — FRED, Tencent US quotes, OpenRouter pricing. Tavily/DeepSeek extraction is Phase 2. The service exposes a read-only HTTPS API; the app pulls snapshots. Manual values stay on the phone and are never uploaded.

## What it serves

- `GET /api/capex/v1/snapshots/latest` — latest snapshot (Bearer).
- `GET /api/capex/v1/snapshots` — history summaries.
- `GET /api/capex/v1/snapshots/{id}` — full snapshot.
- `GET /api/capex/v1/status` — last run + quota.
- `POST /api/capex/v1/admin/refresh` — admin only, `X-Confirm: yes`.
- `GET /healthz` / `GET /readyz` — liveness/readiness.

## Prerequisites (Aliyun, existing domain + certificate, no Docker yet)

- A DNS record, e.g. `capex.example.com` → server IP.
- Existing Nginx (or Apache/Caddy) owning 80/443 and the certificate.
- ICP filing if the host is in mainland China and serves a public 80/443 domain.
- Docker Engine + Compose plugin. Installing Docker changes iptables; verify the existing site after installation.

## Install Docker (Ubuntu/Debian)

```bash
curl -fsSL https://get.docker.com | sh
sudo systemctl enable --now docker
docker compose version
```

## Configure

```bash
cd server
cp .env.example .env
chmod 600 .env
```

Generate the app token and its hash:

```bash
python3 - <<'PY'
import hashlib, secrets
t = secrets.token_urlsafe(32)
print("plaintext (store in password manager / app):", t)
print("CAPEX_APP_TOKEN_SHA256=", hashlib.sha256(t.encode()).hexdigest())
PY
```

Same for `CAPEX_ADMIN_TOKEN_SHA256`. Put **only the hashes** in `.env`; never commit `.env`.

## Run

```bash
mkdir -p data
sudo chown -R 10001:10001 data     # container user
docker compose up -d --build --wait
curl -fsS http://127.0.0.1:8010/healthz
docker compose exec capex-api python -m app.cli doctor
docker compose exec capex-api python -m app.cli run --now --dry-run
docker compose exec capex-api python -m app.cli run --now
```

The first real run creates `data/capex.db`. The scheduler runs daily at 07:00 Asia/Shanghai and catches up if the last snapshot is older than 36 hours.

## Nginx + TLS

1. Copy `deploy/nginx/capex.conf` into the existing Nginx config; replace `capex.example.com` and certificate paths.
2. Add `limit_req_zone $binary_remote_addr zone=capex_api:10m rate=60r/m;` once in `http {}`.
3. `sudo nginx -t && sudo systemctl reload nginx`.
4. If the subdomain has no certificate yet: `sudo certbot --nginx -d capex.example.com`.
5. Verify:

```bash
curl -fsS https://capex.example.com/healthz
curl -fsS -H "Authorization: Bearer <APP_TOKEN>" \
  https://capex.example.com/api/capex/v1/snapshots/latest
```

If Apache/Caddy owns 443, use the equivalent reverse proxy to `127.0.0.1:8010`; `deploy/Caddyfile` is a fallback only when ports 80/443 are free.

## Backups

```bash
./deploy/backup.sh
```

Install a host cron:

```cron
15 3 * * * /opt/pfa-capex/server/deploy/backup.sh >> /var/log/pfa-capex-backup.log 2>&1
```

Copy backups off the host weekly (rclone/scp). A local `VACUUM INTO` does not survive disk loss.

## Security

- Keep `CAPEX_APP_TOKEN_SHA256` / `CAPEX_ADMIN_TOKEN_SHA256` as hashes; plaintext only in the app/password manager.
- Do not log Authorization headers, API keys, prompts, or full response bodies.
- The API is GET-only for the app; only `/admin/refresh` writes, and only with the admin token.
- Keep `server/.env`, `server/data/`, and `server/*.db*` out of git.
- No CORS, no docs endpoints in production.

## Phase 2 (not yet)

Tavily search + DeepSeek extraction will add `coreweave_ytm`, `cloud_operating_margin`, `ex_frontier_order_growth`, `pjm_capacity_price`, `gev_backlog`, `eia_monthly_additions`; keep-last-good and stale flags are already in the schema. See the approved plan at `../docs/`/plan file for details.
