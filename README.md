# URL Shortener

A URL shortener built with **Java 21, Spring Boot 4, PostgreSQL and Redis**, packaged with **Docker Compose**.
It uses Snowflake IDs for short codes, a Redis cache-aside layer for redirects, a distributed token-bucket rate
limiter, custom aliases, link expiry, and a choice of 301 or 302 redirects. It ships with a web UI and a REST API.

![Web UI: shorten form with options, the created short link, and a list of recent links](docs/screenshot.png)

```
POST /api/v1/urls  {"longUrl": "https://example.com/a/very/long/path"}
  -> 201 {"shortUrl": "http://localhost:8080/8CKnK2f2X6", ...}

GET /8CKnK2f2X6
  -> 302 Location: https://example.com/a/very/long/path
```

## Contents

- [Quick start](#quick-start)
- [Web UI](#web-ui)
- [API](#api)
- [Architecture](#architecture)
- [Design decisions](#design-decisions)
- [Testing](#testing)
- [Configuration](#configuration)
- [Project layout](#project-layout)
- [Roadmap](#roadmap)

## Quick start

Requires Docker. Nothing else needs to be installed.

```bash
docker compose up --build
```

| Service    | Address                                  |
|------------|------------------------------------------|
| Web UI     | http://localhost:8080                    |
| REST API   | http://localhost:8080/api/v1/urls        |
| Health     | http://localhost:8080/actuator/health    |
| PostgreSQL | `localhost:5433` (user/pass `shortener`) |
| Redis      | `localhost:6380`                         |

PostgreSQL and Redis are published on 5433 and 6380 so they don't clash with local installs.

**Run the app from your IDE instead:** start only the dependencies with `docker compose up -d postgres redis`,
then run `./mvnw spring-boot:run`. Alternatively, `./mvnw spring-boot:test-run` starts throwaway containers
through Testcontainers.

### Try it

```bash
# Shorten a URL
curl -s -X POST localhost:8080/api/v1/urls -H 'Content-Type: application/json' \
  -d '{"longUrl": "https://github.com/spring-projects/spring-boot"}'

# Follow it twice: X-Cache shows MISS (PostgreSQL), then HIT (Redis)
curl -sI localhost:8080/<shortCode>
curl -sI localhost:8080/<shortCode>

# Custom alias with a permanent (301) redirect
curl -s -X POST localhost:8080/api/v1/urls -H 'Content-Type: application/json' \
  -d '{"longUrl": "https://example.com/docs", "customAlias": "my-docs", "redirectType": "PERMANENT"}'

# A link that expires (answers 410 Gone afterwards)
curl -s -X POST localhost:8080/api/v1/urls -H 'Content-Type: application/json' \
  -d '{"longUrl": "https://example.com/sale", "customAlias": "flash-sale", "expiresAt": "2030-01-01T00:00:00Z"}'

# Inspect the cache
docker compose exec redis redis-cli --scan --pattern 'url:*'
```

## API

| Method | Path                   | Description                    | Success | Errors                    |
|--------|------------------------|--------------------------------|---------|---------------------------|
| POST   | `/api/v1/urls`         | Create a short URL             | 201     | 400, 409, 429             |
| GET    | `/api/v1/urls/{code}`  | Link details                   | 200     | 404                       |
| GET    | `/{code}`              | Redirect to the long URL       | 301/302 | 404, 410, 429             |

**Create request**

| Field          | Required | Notes                                                             |
|----------------|----------|-------------------------------------------------------------------|
| `longUrl`      | yes      | Absolute `http`/`https` URL, at most 2048 characters               |
| `customAlias`  | no       | 3-32 characters from `A-Z a-z 0-9 - _`. Case-sensitive             |
| `expiresAt`    | no       | ISO-8601 instant in the future                                     |
| `redirectType` | no       | `TEMPORARY` (302, default) or `PERMANENT` (301). A permanent link cannot expire |

Errors use [RFC 9457 Problem Details](https://www.rfc-editor.org/rfc/rfc9457):

```json
{"status": 409, "title": "Alias unavailable", "detail": "Alias 'my-docs' is not available: already taken", "instance": "/api/v1/urls"}
```

Rate-limited endpoints return `X-RateLimit-Limit` and `X-RateLimit-Remaining`, plus `Retry-After` on a 429.

## Web UI

Open http://localhost:8080 to:

- Shorten a link. A missing `https://` is added for you.
- Set a custom alias, an expiry (presets or a date picker), and the redirect type. Choosing **301 Permanent**
  turns off expiry, matching the server's rule.
- Copy the short link with one click.
- See errors next to the field they belong to: a taken alias (409), an invalid URL (400), or field validation
  messages.
- See the rate limit as it changes: remaining creations come from the `X-RateLimit-*` headers, and on a 429 the
  Shorten button stays disabled while a `Retry-After` countdown runs.
- Find recent links again. They're kept in `localStorage` and show expiry badges.
- Use it on a phone, in light or dark mode, with a keyboard or a screen reader.

People who open a dead short link in a browser see a proper page ("Link not found", "This link has expired",
"Slow down") with the correct 404, 410 or 429 status, instead of raw JSON. API clients still get JSON problem
details. The choice depends on the `Accept: text/html` header, and paths under `/api` always return JSON.

**How it's built.** Plain HTML, CSS and JavaScript in
[src/main/resources/static](src/main/resources/static), served by Spring Boot. There is no build step and no
npm, so the UI ships in the same jar and Docker image as the API.

- The redirect route is `/{code:[A-Za-z0-9_-]+}`. Short codes never contain a dot, so `/index.html` and
  `/assets/app.js` fall through to the static file handler and never touch Redis or PostgreSQL.
- Server data is only ever written with `textContent`, never `innerHTML`. Links are rendered only if they are
  `http(s)`, and a Content Security Policy allows scripts from the same origin only. Together these block
  script injection through a malicious long URL.

## Architecture

```mermaid
flowchart LR
    B[Browser UI] -->|POST /api/v1/urls| A[Spring Boot app]
    C[Clicks / API clients] -->|GET /code| A
    A -->|token bucket, Lua| R[(Redis)]
    A -->|cache-aside reads| R
    A -->|source of truth| P[(PostgreSQL)]
    F[Flyway] -->|migrations| P
```

Each instance is stateless. Redis holds shared cache and rate-limit state, so any number of instances can run
behind a load balancer as long as each one has a unique Snowflake machine ID.

## Design decisions

### Short codes: Snowflake IDs + Base62

```
| 1 bit unused | 41 bits: ms since 2026-01-01 | 10 bits: machine ID | 12 bits: sequence |
```

- **Unique without coordination.** Each instance gets a machine ID (0-1023) and can issue 4096 IDs per
  millisecond with no database round-trip and no locking across instances.
- **Collision-free.** Hashing the long URL (MD5 or SHA, then truncating) can collide. Random codes need a
  check-then-retry loop. A Snowflake ID never repeats.
- **Time-ordered.** Primary keys arrive roughly in order, which keeps PostgreSQL B-tree inserts append-only.
- **Short.** Base62 (`0-9a-zA-Z`) is URL-safe without escaping. With a recent custom epoch, today's IDs encode
  to 10 characters, and they never exceed 11.
- **Clock safety.** If the clock steps backwards by up to 5 ms (for example an NTP correction), the generator
  waits it out. A larger jump makes it fail fast instead of risking duplicate IDs.

The trade-off: codes are sequential and therefore guessable. Use a custom alias if that matters, or see the
roadmap.

### Cache-aside for redirects

```mermaid
sequenceDiagram
    participant C as Client
    participant A as App
    participant R as Redis
    participant P as PostgreSQL
    C->>A: GET /8CKnK2f2X6
    A->>R: GET url:8CKnK2f2X6
    alt cache hit
        R-->>A: T|-|https://...
    else cache miss
        R-->>A: nil
        A->>P: SELECT ... WHERE short_code = ?
        P-->>A: row
        A->>R: SET url:8CKnK2f2X6 ... EX ttl
    end
    A-->>C: 302 Location: https://...  (X-Cache: HIT/MISS)
```

- **Negative caching.** Unknown codes are cached as `!` for 60 s, so scanners hammering random codes don't
  reach PostgreSQL. Creating an alias evicts any negative entry for it.
- **TTL never outlives the link.** The cache TTL is `min(24h, time until expiry)`, so Redis can't serve an
  expired link.
- **TTL jitter (±10%).** Entries cached at the same moment don't all expire together and cause a burst of
  database reads.
- **Redis is optional at runtime.** Every Redis error is logged and treated as a cache miss, so if Redis goes
  down, redirects are served from PostgreSQL, just more slowly.
- **Malformed codes are rejected first.** Requests such as `/favicon.ico` return 404 before touching Redis or
  PostgreSQL.

### Redis usage

| Key pattern           | Type   | TTL                                    | Purpose                    |
|-----------------------|--------|----------------------------------------|----------------------------|
| `url:{code}`          | String | 24h ±10%, capped at the link's expiry  | Redirect target            |
| `url:{code}` = `!`    | String | 60 s                                   | Negative cache (not found) |
| `rate:{bucket}:{ip}`  | Hash   | Time for the bucket to refill to full  | Token bucket state         |

Redis runs as a pure cache with `maxmemory 128mb` and the `allkeys-lru` eviction policy, and with persistence
turned off. Losing it costs only a few extra database reads. `allkeys-lfu` is a reasonable alternative if a
small set of viral links should survive bursts of one-off lookups. `noeviction`, the Redis default, would make
writes fail once memory is full, which is the wrong behaviour for a cache.

### Rate limiting: a token bucket in Redis

Each `@RateLimited("bucket")` endpoint gets a bucket per client IP:

| Bucket     | Endpoint             | Burst | Sustained rate |
|------------|----------------------|-------|----------------|
| `create`   | `POST /api/v1/urls`  | 20    | 12/min         |
| `redirect` | `GET /{code}`        | 200   | 50/s           |

- **Atomic.** The refill, check and consume steps run in a single Lua script
  ([token_bucket.lua](src/main/resources/scripts/token_bucket.lua)). Separate `GET` and `SET` calls would let
  two instances spend the same token.
- **One clock.** The script uses Redis `TIME`, so clock skew between app instances can't mint extra tokens.
- **Bounded memory.** Each bucket key expires once it would be full again, so only active clients occupy
  memory.
- **Fails open.** If Redis is unreachable, requests are allowed rather than taking the service down.
- **Trustworthy client IPs.** With `server.forward-headers-strategy=native`, `X-Forwarded-For` is honoured only
  from private-network proxies such as an AWS ALB, so clients can't spoof their IP to reset their bucket.

A token bucket was chosen over a fixed window because it allows short bursts while enforcing an average rate,
and because it has no boundary spike where a client gets twice the limit around a window edge.

### Custom aliases

- 3-32 characters from `[A-Za-z0-9_-]`, case-sensitive.
- Reserved words such as `api` and `actuator` are rejected so aliases can't shadow the service's own endpoints.
- A taken alias returns `409 Conflict`. The check is backed by a unique constraint, so two concurrent requests
  for the same alias can't both succeed.

### 301 vs 302

|                    | 301 `PERMANENT`                       | 302 `TEMPORARY` (default)               |
|--------------------|---------------------------------------|-----------------------------------------|
| Browser caching    | Cached (`max-age` = 1 year)           | `Cache-Control: no-store`               |
| Repeat clicks      | Never reach the server                | Every click hits the server             |
| Click analytics    | Lost after the first visit            | Accurate                                |
| Can expire or change | No: browsers keep the old redirect  | Yes                                     |
| Server load        | Lower                                 | Higher, which Redis absorbs             |

Because of this, `PERMANENT` combined with `expiresAt` is rejected with a 400. The database enforces the same
rule with a `CHECK` constraint.

### Link expiry

- **Lazy enforcement.** Every redirect checks `expiresAt`. An expired link returns `410 Gone` (not 404),
  which tells clients the link existed.
- **Scheduled purge.** An hourly job deletes links that have been expired for more than 30 days. A partial
  index on `expires_at` keeps the query cheap.

## Testing

```bash
./mvnw verify
```

There are 91 tests. Integration tests run against **real PostgreSQL 17 and Redis 7.4 containers** through
Testcontainers, so Docker must be running. Without Docker, the integration tests are skipped and the unit
tests still run.

| Area                | What is covered                                                                       |
|---------------------|---------------------------------------------------------------------------------------|
| Snowflake           | Bit layout, sequence overflow, clock drift tolerance and failure, 200k IDs across 8 threads |
| Base62              | Known values, round-trips, `Long.MAX_VALUE`, invalid input and overflow                 |
| Cache-aside         | MISS then HIT, served from Redis after the row is deleted, negative caching, TTL capped by expiry, Redis outage |
| Rate limiting       | 429 with `Retry-After`, per-client buckets, refill over time, key TTL, fail-open        |
| Aliases, 301/302, expiry | Conflicts, reserved words, validation, redirect status and headers, 410 Gone       |
| Web UI              | Static files served, never mistaken for short codes, HTML error pages for browsers, JSON for API clients, HTML escaping |

## Configuration

Every setting can be overridden with an environment variable.

| Variable                          | Default                 | Notes                                    |
|-----------------------------------|-------------------------|------------------------------------------|
| `SPRING_DATASOURCE_URL`           | `jdbc:postgresql://localhost:5433/urlshortener` |                  |
| `SPRING_DATA_REDIS_HOST` / `_PORT`| `localhost` / `6380`    |                                          |
| `APP_BASE_URL`                    | `http://localhost:8080` | Used to build `shortUrl`                 |
| `APP_SNOWFLAKE_MACHINE_ID`        | `0`                     | **Must be unique per instance** (0-1023) |
| `APP_CACHE_TTL`                   | `24h`                   |                                          |
| `APP_RATE_LIMIT_ENABLED`          | `true`                  |                                          |

See [application.yml](src/main/resources/application.yml) for the full list.

## Project layout

```
src/main/java/com/urlshortener/
├── id/          SnowflakeIdGenerator, Base62
├── url/         ShortUrl entity, repository, UrlService (cache-aside), UrlCache, validation, cleanup job
├── ratelimit/   @RateLimited, interceptor, Redis token bucket
├── web/         REST controllers, DTOs, error handling (JSON problem details or HTML pages)
└── config/      Typed properties, beans, MVC config
src/main/resources/
├── static/                  Web UI: index.html, assets/app.css, assets/app.js
├── pages/link-error.html    Browser error page (404 / 410 / 429)
├── db/migration/            Flyway SQL
└── scripts/token_bucket.lua
```

## Roadmap

- [x] Snowflake IDs, Base62 codes, cache-aside with Redis, token-bucket rate limiting
- [x] Custom aliases, expiry, 301 vs 302, Docker Compose, Testcontainers
- [x] Web UI served by the same app, with browser-friendly error pages
- [ ] Click analytics: publish click events to **Kafka** and aggregate them asynchronously, off the redirect path
- [ ] Deploy to **AWS**: ECS Fargate, RDS PostgreSQL, ElastiCache Redis, ALB
- [ ] Machine ID leasing through Redis, so instances can autoscale without manually assigned IDs
- [ ] Authentication and link ownership (edit and delete), plus a single-flight lock against cache stampedes
