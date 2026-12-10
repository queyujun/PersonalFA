# PFA Capex Service

Daily AI-capex snapshot service for the PersonalFA Android app.

**Phase 1:** deterministic sources — FRED, Tencent US quotes, OpenRouter pricing.
**Phase 2:** DuckDuckGo search + DeepSeek extraction fills the six semi-automatic metrics; a second DeepSeek call writes the four-layer read.

The service exposes a read-only HTTPS API; the app pulls snapshots. Manual values stay on the phone and are never uploaded.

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

## Phase 2 — search + extraction

Six metrics have no free, stable API: `coreweave_ytm`, `cloud_operating_margin`,
`ex_frontier_order_growth`, `pjm_capacity_price`, `gev_backlog`, `eia_monthly_additions`.
Each run tries to fill the ones that are missing or stale, subject to a per-code minimum
interval (3-45 days). Per-run cap is 8 on DDG (free) and 5 on Tavily (credit-budgeted),
so with DDG all six can be attempted in one run.

`cloud_operating_margin` is defined as **AWS segment operating margin only**
(operating income / net sales from Amazon's segment report). The original
revenue-weighted AWS+Azure+GCP average is not a number any single page states,
so search can never find it; splitting it into three codes would change the app contract.

**Search backend** is chosen with `CAPEX_SEARCH_BACKEND`:

| Value | Signup | Card | Notes |
|---|---|---|---|
| `ddg` (default) | none | none | DuckDuckGo lite. Free. Queries must stay short — DDG answers HTTP 202 to long ones; a full Chrome UA is also rejected, keep the short one. |
| `tavily` | required | required | Better snippets; needs `CAPEX_TAVILY_API_KEY`. Hard cap 15 credits/day, 450/month. |
| `disabled` | — | — | Skip search entirely; the six metrics stay manual. |

**Anti-hallucination rules** (all covered by tests):

- The evidence text is passed to the model as data, never as instructions.
- `quote` must appear verbatim in the evidence **whose URL the model declared** — a quote
  copied from one result while citing another is rejected.
- Identity is resolved from quote **plus** the declared URL, title and page text: a bond
  page's quotable line is often just `Yield: 15.58%`, with the CUSIP living in the URL.
  Reject terms stay strict — they are matched against quote and URL only, so a page that
  lists two bonds does not veto the correct one.
- Values must fall inside the registry range; NaN/inf, non-https URLs, future dates and
  dates older than two years are rejected.
- Identity terms are enforced per metric: `coreweave_ytm` must mention `9.0%`/`2031`/CUSIP
  and is rejected if it mentions `9.75%` (a different bond); `pjm_capacity_price` rejects
  simulated/uncaught prices; `ex_frontier_order_growth` requires explicit "excluding" wording.
- Confidence from search is capped at 0.8. Anything rejected keeps the previous value and
  raises a warning — a metric is never invented, and never becomes null.

Dates from the model are parsed leniently (`2026-11-28`, `2026-09`, `Q3 2026`,
`September 2026`, `2026` → period end), because earnings releases rarely give a single day.

When a snippet looks useless the fetcher pulls the top three pages and, for each, keeps
only the text windows around the metric's `anchor_terms` (navigation boilerplate otherwise
buries the number several thousand characters in).

PDF pages are parsed too: the PJM BRA report is a 1.2 MB PDF and carries the line
`all prices cleared at the cap ($329.17)`. Only the first 20 pages are read, and the
result goes through the same anchor windowing as HTML.

`eia_monthly_additions` is a **deterministic** source rather than a search one
(`app/sources/eia.py`): it scrapes the EIA-860M index page, picks the newest *published*
month — the page keeps future months as commented-out rows, which is why naive parsing
picks a 404 — downloads the ~14 MB workbook and computes
`sum(Nameplate Capacity where Operating Month/Year == latest) − sum(where Retirement
Month/Year == same month)`, in GW. Retirements net out, so a month with more retirements
than additions is floored at 0 with the real figure kept in `note`.

The workbook is only re-downloaded when the stored value is older than 20 days (EIA
publishes monthly with a ~2 month lag), and the scheduler container is given 512 MB
because openpyxl needs headroom on a 14 MB file.

Inspect what today would search without spending anything:

```bash
docker compose exec -T capex-api python -m app.cli plan
```

### Degradation is visible, not silent

Two things make a broken upstream obvious instead of quietly serving stale numbers:

- **Snapshot `status` reflects freshness, not mere presence.** `ok` means no warnings and
  every source healthy; `partial` means some metrics are missing/stale or a source failed;
  `failed` means the run fetched nothing new and every value is carried over. (Earlier the
  status only checked whether a metric existed, so a day where every source died still
  reported `ok`.)
- **Staleness uses the source's cadence, not a fixed age.** Each metric carries
  `cadence_days` (how often the source updates) and `publication_lag_days` (how long the
  publisher takes), and is stale only past their sum. A fixed day count made an annual
  auction look stale for ten months of the year and a monthly series with a two-month
  publication lag look stale half the cycle. Current maxima: 3-4 days for quotes,
  9 for weekly spreads, 30 for the CoreWeave bond, 91 for EIA (31 + 60 lag),
  137 for quarterly filings, 410 for the PJM auction.
- **Per-source error codes** name the failure mode: `fred_parse_empty:DGS10`,
  `fred_http_error:...`, `tencent_parse_empty:usCRWV.AM`, `openrouter_no_pricing`,
  `eia_schema_drift:Nameplate Capacity (MW)`, `eia_no_published_file`, and so on.
  A schema change at the source is distinguishable from a network blip.

The app renders `warnings` and the snapshot status as a banner, and marks each stale metric,
so a source format change surfaces on the next sync rather than waiting to be noticed.
