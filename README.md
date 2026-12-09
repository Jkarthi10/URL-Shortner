# URL Shortener

A URL shortener built with **Java 21, Spring Boot 4, PostgreSQL, Redis and Kafka**, packaged with
**Docker Compose**.

- Unguessable short codes, made from Snowflake IDs that are scrambled with a secret key.
- Redirects cached in Redis (cache-aside).
- Click analytics through **Kafka**: redirects publish click events without waiting, and a consumer counts
  them into PostgreSQL exactly once.
- A distributed token-bucket rate limiter.
- Accounts with Redis-backed sessions, personal API keys, and link ownership.
- Abuse protection: Google Safe Browsing checks, a blocklist of other shorteners, visitor reports, and an
  admin kill switch.
- Custom aliases, expiring links, and a choice of 301 or 302 redirects.
- A web UI and a REST API, served by the same app.

![Web UI: shorten form with options, the created short link, and a list of recent links](docs/screenshot.png)

```
POST /api/v1/urls  {"longUrl": "https://example.com/a/very/long/path"}
  -> 201 {"shortUrl": "http://localhost:8080/1m0G7qURoij", ...}

GET /1m0G7qURoij
  -> 302 Location: https://example.com/a/very/long/path
```

## Contents

- [Quick start](#quick-start)
- [Web UI](#web-ui)
- [API](#api)
- [Architecture](#architecture)
- [Design decisions](#design-decisions)
- [Security](#security)
- [Deployment](#deployment)
- [Testing](#testing)
- [Configuration](#configuration)
- [Project layout](#project-layout)
- [Roadmap](#roadmap)

## Quick start

Requires Docker. Nothing else needs to be installed.

```bash
ADMIN_EMAILS=you@example.com docker compose up --build
```

| Service    | Address                                  |
|------------|------------------------------------------|
| Web UI     | http://localhost:8080                    |
| REST API   | http://localhost:8080/api/v1/urls        |
| Health     | http://localhost:8080/actuator/health    |
| PostgreSQL | `localhost:5433` (user/pass `shortener`) |
| Redis      | `localhost:6380`                         |
| Kafka      | `localhost:9094`                         |

Sign up with the email you put in `ADMIN_EMAILS` to get the admin role. PostgreSQL, Redis and Kafka are
published on 5433, 6380 and 9094 so they don't clash with local installs.

**Run the app from your IDE instead:** start only the dependencies with `docker compose up -d postgres redis kafka`,
then run `./mvnw spring-boot:run`. Alternatively, `./mvnw spring-boot:test-run` starts throwaway containers
through Testcontainers.

### Try it

```bash
# Shorten a URL anonymously (no account needed)
curl -s -X POST localhost:8080/api/v1/urls -H 'Content-Type: application/json' \
  -d '{"longUrl": "https://github.com/spring-projects/spring-boot"}'

# Follow it twice: X-Cache shows MISS (PostgreSQL), then HIT (Redis)
curl -sI localhost:8080/<shortCode>
curl -sI localhost:8080/<shortCode>

# With an API key (create one under "My links" in the UI), the link belongs to you
curl -s -X POST localhost:8080/api/v1/urls -H "Authorization: Bearer usk_..." \
  -H 'Content-Type: application/json' \
  -d '{"longUrl": "https://example.com/sale", "customAlias": "flash-sale", "expiresAt": "2030-01-01T00:00:00Z"}'
curl -s localhost:8080/api/v1/me/urls -H "Authorization: Bearer usk_..."
```

## Web UI

| Page | What it does |
|------|--------------|
| `/` | Shorten a link: custom alias, expiry presets or a date picker, 301 or 302. Shows the rate limit as it changes and a `Retry-After` countdown on 429. Recent links are kept in `localStorage`. |
| `/login.html` | Log in or sign up. |
| `/account.html` | **My links**: list with click counts, a 30-day click chart per link, copy, change destination or expiry, delete. **API keys**: create (shown once), revoke. **Moderation** (admins only): open reports, disable or enable any link. |
| `/report.html` | Anyone can report a phishing, malware or spam link. |

People who open a dead link in a browser see a readable page ("Link not found", "This link has expired",
"This link has been disabled") with the correct 404 or 410 status. API clients get JSON for the same request.
The choice depends on `Accept: text/html`, and paths under `/api` always return JSON.

**How it's built.** Plain HTML, CSS and ES-module JavaScript in
[src/main/resources/static](src/main/resources/static), served by Spring Boot. There is no build step and no
npm, so the UI ships in the same jar and Docker image as the API. Server data is only ever written with
`textContent`, never `innerHTML`, and only `http(s)` URLs are turned into links. The redirect route is
`/{code:[A-Za-z0-9_-]+}`; codes never contain a dot, so `/index.html` and `/assets/app.js` go to the static
file handler and never touch Redis or PostgreSQL.

![My links page: a link with Copy, Edit and Delete, and a newly created API key shown once](docs/screenshot-account.png)

## API

| Method | Path | Who | Description |
|--------|------|-----|-------------|
| POST   | `/api/v1/urls` | anyone | Create a short URL. Signed-in callers own the link |
| GET    | `/api/v1/urls/{code}` | anyone | Link details, including `status`: `ACTIVE`, `EXPIRED` or `DISABLED` |
| PATCH  | `/api/v1/urls/{code}` | owner, admin | Change `longUrl` (302 links only), `expiresAt`, or `removeExpiry` |
| DELETE | `/api/v1/urls/{code}` | owner, admin | Delete a link |
| GET    | `/{code}` | anyone | Redirect (301/302); 404, 410 (expired or disabled), 429 |
| POST   | `/api/v1/auth/signup` · `/login` · `/logout` | anyone | Session-based auth for the web UI. Returns a CSRF token |
| GET    | `/api/v1/auth/session` | anyone | Am I signed in? Always 200 |
| GET    | `/api/v1/me/urls?page=&size=` | signed in | My links, newest first, each with its all-time `clicks` |
| GET    | `/api/v1/me/urls/{code}/stats?days=30` | owner, admin | Clicks per UTC day (zeros included, up to 90 days) and the all-time total |
| GET/POST/DELETE | `/api/v1/me/api-keys[/{id}]` | signed in, browser session only | List, create or revoke API keys |
| POST   | `/api/v1/reports` | anyone | Report a link: `{link, reason: PHISHING/MALWARE/SPAM/OTHER, details}` |
| GET    | `/api/v1/admin/reports` | admin | Open reports, with each link's current state |
| POST   | `/api/v1/admin/reports/{id}/dismiss` | admin | Close a report without acting on it |
| POST   | `/api/v1/admin/urls/{code}/disable` · `/enable` | admin | Kill switch |

**Create request:** `longUrl` (required, absolute http/https, at most 2048 characters); `customAlias` (3-32 of
`A-Z a-z 0-9 - _`); `expiresAt` (ISO-8601, in the future); `redirectType` (`TEMPORARY` = 302, the default, or
`PERMANENT` = 301, which cannot expire).

Errors use [RFC 9457 Problem Details](https://www.rfc-editor.org/rfc/rfc9457):

```json
{"status": 409, "title": "Alias unavailable", "detail": "Alias 'my-docs' is not available: already taken", "instance": "/api/v1/urls"}
```

IDs in JSON (users, keys, reports) are strings, because 64-bit Snowflake IDs lose digits as JavaScript numbers.
Rate-limited endpoints return `X-RateLimit-Limit` and `X-RateLimit-Remaining`, plus `Retry-After` on a 429.

## Architecture

```mermaid
flowchart LR
    B[Browser UI] -->|session cookie + CSRF token| A[Spring Boot app]
    S[Scripts] -->|Bearer API key| A
    C[Clicks] -->|GET /code| A
    A -->|cache, rate limits, sessions, locks| R[(Redis)]
    A -->|source of truth| P[(PostgreSQL)]
    A -.->|click events, fire and forget| K[[Kafka topic: clicks]]
    K -->|batches| AG[Click consumer]
    AG -->|daily counts + offsets, one transaction| P
    A -.->|URL reputation| G[Google Safe Browsing]
    F[Flyway] -->|migrations| P
```

Each instance is stateless. Redis holds the shared cache, rate-limit buckets, sessions and job locks, so any
number of instances can run behind a load balancer as long as each one has a unique Snowflake machine ID.
Kafka decouples analytics from redirects: a slow or unavailable Kafka never slows a redirect down.

## Design decisions

### Short codes: Snowflake IDs, scrambled, then Base62

```
id   = | 1 bit unused | 41 bits: ms since 2026-01-01 | 10 bits: machine ID | 12 bits: sequence |
code = Base62( FeistelCipher_secret(id) ), padded to 11 characters
```

- **Unique without coordination.** Each instance gets a machine ID (0-1023) and can issue 4096 IDs per
  millisecond, with no database round-trip and no locking across instances.
- **Collision-free.** Hashing the long URL (MD5 or SHA, then truncating) can collide, and random codes need a
  check-then-retry loop. A Snowflake ID never repeats.
- **Unguessable.** Raw Snowflake IDs count upwards, so publishing them lets anyone walk to the links created
  just before and after theirs (private documents, invite links). Each ID is therefore put through a 4-round
  Feistel cipher keyed with HMAC-SHA256 ([IdObfuscator](src/main/java/com/urlshortener/id/IdObfuscator.java)).
  Because the cipher is a *bijection*, codes stay unique with no extra checks, but consecutive IDs give
  unrelated codes (`9TAECWVGSd5`, then `2XoNtDh7Fhq`). *Cycle walking* keeps the output within 63 bits.
- **Database-friendly.** PostgreSQL still stores the time-ordered ID as the primary key, so B-tree inserts stay
  append-only. Only the public code is scrambled.
- **Fixed length.** Every generated code is exactly 11 Base62 characters, which are URL-safe without escaping.
- **Clock safety.** A backwards clock step of up to 5 ms (for example an NTP correction) is waited out. A
  larger jump fails fast instead of risking duplicate IDs.

### Cache-aside for redirects

```mermaid
sequenceDiagram
    participant C as Client
    participant A as App
    participant R as Redis
    participant P as PostgreSQL
    C->>A: GET /1m0G7qURoij
    A->>R: GET url:1m0G7qURoij
    alt cache hit
        R-->>A: T|-|https://...
    else cache miss
        R-->>A: nil
        A->>P: SELECT ... WHERE short_code = ?
        P-->>A: row
        A->>R: SET url:1m0G7qURoij ... EX ttl
    end
    A-->>C: 302 Location: https://...  (X-Cache: HIT/MISS)
```

- **Negative caching.** Unknown codes are cached as `!` for 60 s, so scanners don't reach PostgreSQL.
- **TTL never outlives the link.** The cache TTL is `min(24h ±10% jitter, time until expiry)`.
- **Delayed double delete.** When a link is edited, deleted or disabled, its cache entry is evicted
  immediately and again 2 s later. This closes the classic cache-aside race where a read that started before
  the change writes the stale value back into Redis. For a link just disabled as phishing, that stale copy
  could otherwise keep redirecting for 24 hours.
- **Disabled and expired links are never cached.**
- **Redis is optional at runtime.** Every Redis error is treated as a cache miss, so redirects keep working
  from PostgreSQL, just more slowly.

### Redis usage

| Key pattern | Type | TTL | Purpose |
|-------------|------|-----|---------|
| `url:{code}` | String | 24h ±10%, capped at the link's expiry | Redirect target |
| `url:{code}` = `!` | String | 60 s | Negative cache |
| `rate:{bucket}:{ip}` / `rate:{bucket}:user:{id}` | Hash | Time for the bucket to refill to full | Token bucket |
| `url-shortener:session:*` | Hash | 7 days, sliding | Browser sessions (Spring Session) |
| `lock:{job}` | String | Job-specific | "Only one instance runs this" for scheduled jobs |

Redis runs with `maxmemory 128mb`, the `allkeys-lru` eviction policy, and no persistence. Every key has a TTL.
A restart costs some extra database reads and signs users out. A large deployment would give sessions their
own Redis instance, so that cache pressure can never evict them.

### Rate limiting: a token bucket in Redis

| Bucket | Endpoint | Keyed by | Burst | Sustained |
|--------|----------|----------|-------|-----------|
| `create` | `POST /api/v1/urls`, anonymous | IP | 10 | 3/min |
| `create-user` | `POST /api/v1/urls`, signed in | account | 100 | 60/min |
| `redirect` | `GET /{code}` | IP | 200 | 50/s |
| `login` | `POST /api/v1/auth/login` | IP | 10 | 6/min |
| `login-account` | `POST /api/v1/auth/login` | email, from any IP | 5 | 1/min |
| `signup` / `report` | sign-up / reports | IP | 5 | 1 per 5 min / 1/min |

- **Atomic.** Refill, check and consume run in one Lua script
  ([token_bucket.lua](src/main/resources/scripts/token_bucket.lua)), timed by Redis `TIME`, so instances
  can't double-spend tokens and clock skew between instances can't mint new ones.
- **Accounts are limited per account, not per IP.** That gives them a bigger allowance, and they can't escape
  the limit by switching IPs. The per-email login bucket stops slow password guessing spread across many IPs.
- **Fails open.** If Redis is down, requests are allowed rather than taking the service down.
- **Trustworthy client IPs.** `X-Forwarded-For` is only honoured from private-network proxies (an AWS ALB, or
  Caddy), so clients can't fake their IP.

### 301 vs 302

|                    | 301 `PERMANENT`                       | 302 `TEMPORARY` (default)               |
|--------------------|---------------------------------------|-----------------------------------------|
| Browser caching    | Cached (`max-age` = 1 year)           | `Cache-Control: no-store`               |
| Repeat clicks      | Never reach the server                | Every click hits the server             |
| Click analytics    | Lost after the first visit            | Accurate                                |
| Can expire, change or be disabled | No: browsers keep the old redirect | Yes                    |

So a `PERMANENT` link can't have an expiry date (the database also enforces this with a `CHECK` constraint),
and its destination can't be edited.

### Click analytics with Kafka

```
GET /abc ──▶ app ──▶ 302 redirect               (the visitor never waits for Kafka)
               │
               └─▶ in-memory queue ──▶ sender thread ──▶ Kafka topic "clicks" (3 partitions, keyed by code)
                                                               │  batches of up to 500
                                          ClickConsumer ◀──────┘
                                               │  one PostgreSQL transaction:
                                               ├─ add counts to link_clicks_daily (per link, per UTC day)
                                               └─ store the next offset per partition
```

- **Redirects never wait.** The request thread only drops a tiny event (`{"code","at"}`) into a bounded
  in-memory queue. One background thread sends to Kafka. If Kafka is slow or down, the queue fills and clicks
  are dropped and counted in the logs, but redirects carry on: analytics are best-effort, redirects are not.
- **What counts as a click.** `GET` only (not `HEAD`), and not bots or link-preview fetchers (Slack, WhatsApp,
  crawlers), which would otherwise inflate a link's numbers every time it's pasted into a chat. No IP address
  or user agent is stored.
- **Ordering and scale.** Events are keyed by short code, so one link's clicks stay in order on one partition,
  and up to three consumers could share the work.
- **Exactly-once counting.** Kafka delivers *at least* once: after a crash or rebalance, a batch can arrive
  again. The consumer stores, per partition, the next offset it hasn't counted, **in the same database
  transaction** as the counts, and skips anything below it. Either both are saved or neither is. If the topic
  is ever recreated, offsets restart at 0; a stored offset past the partition's end can only mean that, so the
  bookkeeping resets instead of ignoring every new click.
- **Few writes.** Each batch becomes one upsert per link per day
  (`INSERT … ON CONFLICT DO UPDATE SET clicks = clicks + …`), not one row per click.
- **Clean deletes.** Counts are keyed by the link's id with `ON DELETE CASCADE`, so deleting a link deletes its
  stats, and a freed custom alias that is claimed again starts from zero.
- **Private.** Click counts appear only to the link's owner (and admins): in "My links" and
  `/api/v1/me/urls/{code}/stats`, never in the public link details.

### Link expiry and cleanup

- **Lazy enforcement.** Every redirect checks `expiresAt`. An expired link answers `410 Gone`.
- **Batched purge.** An hourly job deletes links that have been expired for more than 30 days, 1000 rows per
  transaction, so a large backlog never becomes one huge, lock-heavy `DELETE`.
- **One instance at a time.** Scheduled jobs take a Redis lock (`SET NX PX` + a token-checked Lua release),
  so with N instances the job runs once, not N times. If the holder crashes, the lock expires.

## Security

| Threat | Defence |
|--------|---------|
| Enumerating other people's links | Codes are Snowflake IDs scrambled with a secret key, so neighbouring codes are unrelated |
| Stolen database | Passwords hashed with BCrypt (`{bcrypt}` prefix, so the algorithm can be upgraded later). API keys stored only as SHA-256 hashes and shown once. Fine for 256-bit random keys, unlike passwords |
| Password guessing | Login is rate-limited per IP and per account. The error is always "Invalid email or password", and unknown emails take as long as wrong passwords |
| Session theft or fixation | Session cookie is `HttpOnly; SameSite=Lax` (and `Secure` in production). The session id and CSRF token are rotated at login. Sessions live in Redis and can be revoked server-side |
| CSRF | A token is required on state-changing requests that carry a session cookie. Requests without a session (anonymous) or with an API key (browsers never attach one by themselves) are exempt, so `curl` keeps working. JSON-only endpoints add a second layer |
| A leaked API key | Revocable at any time, and it can't mint new keys (key management needs a browser session). An invalid key gets 401 rather than silently falling back to anonymous |
| XSS / clickjacking | `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'`, `X-Frame-Options: DENY`, `nosniff`, and HSTS over HTTPS. The UI never uses `innerHTML` with server data |
| Phishing and malware links | Google Safe Browsing check at creation and on edit, plus an hourly re-scan, because a safe site can turn malicious later. Other shorteners are blocked, since chaining them hides the real destination. Visitors can report links. Admins disable a link everywhere at once, and the cache entry is evicted twice |
| Bait-and-switch | Changing a link's destination runs the same safety checks. Disabled links can't be edited by their owner |
| Running with development secrets | The `prod` profile has no default secrets, so a missing value stops startup |

Safe Browsing is optional: without `APP_SAFETY_GOOGLE_API_KEY` the blocklist still applies, and a warning is
logged at startup. If the API is unreachable, new links are accepted but left unchecked, and the re-scan job
checks them first (fail open, like the cache and rate limiter). The free Safe Browsing API is for
non-commercial use; a commercial service would use Google's Web Risk API.

## Deployment

### One server (for example a single EC2 instance), with HTTPS

[docker-compose.prod.yml](docker-compose.prod.yml) layers production settings on top of the dev Compose file:

- Caddy in front, which gets a free Let's Encrypt certificate for your domain and redirects HTTP to HTTPS.
- The `prod` profile.
- PostgreSQL, Redis and Kafka no longer published to the internet.
- Memory limits for the app (768 MB) and Kafka (640 MB, 256 MB heap), and restart policies on every service.
  The whole stack uses about 0.8-1 GB, so a 2 GB server with 2 GB of swap is enough.

```bash
cp .env.example .env            # fill in: SITE_ADDRESS, APP_BASE_URL, POSTGRES_PASSWORD, APP_SHORT_CODE_SECRET, ...
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

Point your domain's DNS A record at the server before the first start, so Caddy can get the certificate.
`POSTGRES_PASSWORD` is applied only when the database volume is first created. To change it later, run
`ALTER USER` in PostgreSQL as well.

### AWS (ECS Fargate + RDS + ElastiCache + ALB)

Run the same image with `SPRING_PROFILES_ACTIVE=prod`.

- **Secrets:** inject `SPRING_DATASOURCE_PASSWORD` and `APP_SHORT_CODE_SECRET` from AWS Secrets Manager through
  the task definition's `secrets`.
- **Health check:** point the ALB target group at `/actuator/health/readiness`. It covers the database, but
  not Redis, because the app keeps working without Redis.
- **Scaling:** keep one task per Snowflake machine ID until machine-ID leasing is added (see the roadmap).

## Testing

```bash
./mvnw verify
```

There are 189 tests. Integration tests run against **real PostgreSQL 17, Redis 7.4 and Kafka 4.2 containers**
through Testcontainers, so Docker must be running. Without Docker, the integration tests are skipped and the
unit tests still run.

| Area | What is covered |
|------|-----------------|
| IDs and codes | Snowflake bit layout, sequence overflow, clock drift, 200k IDs across 8 threads. Cipher is reversible, never collides on 100k consecutive IDs, shows the avalanche effect, and gives different output per secret. Base62 |
| Cache-aside | MISS then HIT, served from Redis after the row is deleted, negative caching, TTL capped by expiry, Redis outage, eviction on edit, delete and disable |
| Auth | Sign-up and log-in, email normalisation, BCrypt storage, identical errors for wrong password and unknown email, per-account login limiting, logout, session id rotation, sessions in Redis, cookie flags |
| CSRF and API keys | Forged request without token → 403, wrong token → 403, anonymous needs none. Keys stored hashed, authenticate as their owner, stateless, revocable, can't manage keys |
| Ownership | My links (only mine, paginated), edit destination or expiry, delete, someone else's link → 403, admin override, 301 can't change |
| Abuse | Malicious URL refused, shorteners blocked (including subdomains, not look-alikes), provider down → accepted unchecked, re-scan disables and stops the redirect, reports, admin disable/enable, admin-only access |
| Jobs | Batched purge (25 rows in batches of 10), skipped while another instance holds the lock, lock release and expiry, never deleting someone else's lock |
| Click analytics | End to end through a real broker (redirect → Kafka → consumer → stats API), HEAD and bots not counted, a redelivered batch not counted twice, partitions tracked separately, recovery after the topic is recreated, malformed events and deleted links skipped, stats deleted with their link, owner-only access, a full queue drops clicks without blocking |
| Web | Security headers, HSTS only over HTTPS, readiness includes the database, HTML vs JSON errors, static files never treated as codes, Safe Browsing client (request format, key in header, errors) |

## Configuration

Every setting can be overridden with an environment variable.

| Variable | Default | Notes |
|----------|---------|-------|
| `SPRING_PROFILES_ACTIVE` | (none) | `prod`: no default secrets, secure cookies |
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | local Docker values | |
| `SPRING_DATA_REDIS_HOST` / `_PORT` | `localhost` / `6380` | |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9094` | Compose sets `kafka:29092` |
| `APP_ANALYTICS_ENABLED` | `true` | Publish click events and run the consumer |
| `APP_BASE_URL` | `http://localhost:8080` | Goes in front of every short code |
| `APP_SHORT_CODE_SECRET` | dev-only value | **Required in production**, 32+ characters, keep secret |
| `APP_SNOWFLAKE_MACHINE_ID` | `0` | **Unique per instance** (0-1023) |
| `APP_AUTH_ADMIN_EMAILS` (Compose: `ADMIN_EMAILS`) | empty | Comma-separated. These accounts get the admin role |
| `APP_SAFETY_GOOGLE_API_KEY` (Compose: `GOOGLE_SAFE_BROWSING_API_KEY`) | empty | Turns on Safe Browsing |
| `APP_RATE_LIMIT_ENABLED` | `true` | |

See [application.yml](src/main/resources/application.yml) and
[application-prod.yml](src/main/resources/application-prod.yml) for everything else.

## Project layout

```
src/main/java/com/urlshortener/
├── id/          SnowflakeIdGenerator, IdObfuscator (Feistel cipher), ShortCodeGenerator, Base62
├── url/         ShortUrl entity, UrlService (create, cache-aside redirect, edit, delete), UrlCache,
│                LinkCacheInvalidator (delayed double delete), validation, cleanup job
├── security/    SecurityConfig, accounts, sessions, API keys, password policy, login limits
├── safety/      Safe Browsing client, blocklist, re-scan job
├── moderation/  Reports, admin disable/enable
├── analytics/   Kafka click publisher, exactly-once click aggregator and consumer, click stats
├── ratelimit/   @RateLimited, interceptor, Redis token bucket
├── lock/        Redis distributed lock for scheduled jobs
├── web/         REST controllers, error handling (JSON problem details or HTML pages)
└── config/      Typed properties, beans
src/main/resources/
├── static/                  Web UI: index, login, account, report pages + assets/*.js|css
├── pages/link-error.html    Browser error page (404 / 410 / 429)
├── db/migration/            Flyway SQL (V1 links, V2 accounts, ownership, moderation, V3 click analytics)
└── scripts/token_bucket.lua
deploy/Caddyfile             HTTPS reverse proxy for docker-compose.prod.yml
```

## Roadmap

- [x] Snowflake IDs, Base62 codes, cache-aside with Redis, token-bucket rate limiting
- [x] Custom aliases, expiry, 301 vs 302, Docker Compose, Testcontainers, web UI
- [x] **Production hardening, phase 1:** unguessable codes, accounts and API keys, link ownership, abuse
      protection (Safe Browsing, blocklist, reports, kill switch), security headers, production profile with
      HTTPS, readiness on the database, batched and locked cleanup
- [x] **Click analytics with Kafka:** non-blocking click events, exactly-once counting into PostgreSQL,
      per-link stats and a 30-day chart
- [ ] **Phase 2, operate it:** metrics and dashboards (cache hit ratio, p99 latency, consumer lag), structured
      logs and tracing, Terraform, a CD pipeline, load tests
- [ ] **Phase 3, scale it:** machine-ID leasing for autoscaling, a circuit breaker and single-flight cache
      loading, read replicas, more Kafka consumers (top referrers, countries)
