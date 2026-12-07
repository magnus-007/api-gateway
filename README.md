# API Gateway

The public front door for the [URL shortener](https://github.com/magnus-007/url-shortener). It does three jobs so the shortener doesn't have to:

1. **Authentication.** Users register and log in here and receive a JWT. The gateway checks that token on every API call.
2. **Rate limiting.** Each user or IP gets a token bucket stored in Redis. When it runs out, the caller gets `429 Too Many Requests`.
3. **Routing.** Allowed requests are forwarded to the shortener, with the caller's identity added in headers.

Built with Java 21, Spring Boot 4.2, Spring Cloud Gateway (reactive, on Netty), Spring Security, PostgreSQL (R2DBC), and Redis.

## Quick start

```bash
docker compose up --build
```

This starts the whole system in six containers: the gateway, the shortener (built straight from its GitHub repo), and a Postgres and a Redis for each. Only the gateway is reachable, on **http://localhost:8080**.

### Try it

```bash
# 1. Create an account
curl -s -X POST localhost:8080/auth/register -H 'Content-Type: application/json' \
  -d '{"email":"me@example.com","password":"password123"}'

# 2. Log in and keep the token
TOKEN=$(curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"me@example.com","password":"password123"}' | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')

# 3. Without a token the API refuses: 401
curl -i -X POST localhost:8080/api/urls -H 'Content-Type: application/json' -d '{"url":"https://example.com"}'

# 4. With the token it works: 201
curl -s -X POST localhost:8080/api/urls -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"url":"https://example.com","customAlias":"hello"}'

# 5. Redirects are public, no token needed: 302
curl -i localhost:8080/hello

# 6. Who am I? (read from the token)
curl -s localhost:8080/auth/me -H "Authorization: Bearer $TOKEN"

# 7. Watch the rate limiter: logins are limited to 5 per minute per IP (step 2 used one)
for i in 1 2 3 4 5 6; do
  curl -s -o /dev/null -w "%{http_code} " -X POST localhost:8080/auth/login \
    -H 'Content-Type: application/json' -d '{"email":"me@example.com","password":"wrong-password"}'
done; echo
# -> 401 401 401 401 429 429
```

## How a request flows

```mermaid
flowchart LR
    C[Client] --> SEC
    subgraph GW[API Gateway :8080]
        SEC[1. Spring Security<br/>check JWT, apply access rules] --> RL[2. Rate limit filter<br/>token bucket per user or IP]
        RL --> AUTH[3a. Local controller<br/>/auth/register, /auth/login, /auth/me]
        RL --> ROUTE[3b. Gateway route<br/>add X-User-Id, remove Authorization]
    end
    AUTH --> GDB[(gateway-db<br/>users)]
    RL <--> GR[(gateway-redis<br/>buckets)]
    ROUTE --> S[URL shortener<br/>not publicly reachable]
    S --> SDB[(shortener-db)]
    S --> SR[(shortener-redis)]
```

Each step can stop the request early. Every early stop uses the same JSON error format:

| Step | Stops with | When |
|---|---|---|
| Security | `401 UNAUTHORIZED` | No token, or the token is invalid or expired, on a protected path |
| Rate limit | `429 RATE_LIMITED` | The bucket is empty |
| Controller | `400`, `401 INVALID_CREDENTIALS`, `409 EMAIL_TAKEN` | Bad input, wrong password, email already registered |
| Route | `404 NOT_FOUND`, `502 UPSTREAM_UNAVAILABLE`, `504 UPSTREAM_TIMEOUT` | No route for the path, shortener down, shortener too slow |

## Who can call what

| Path | Access | Rate limit (default) |
|---|---|---|
| `POST /auth/register` | anyone | 5 per hour per IP |
| `POST /auth/login` | anyone | 5 per minute per IP (brute-force protection) |
| `GET /auth/me` | token | none |
| `POST /api/urls` | token | 20 per minute per user |
| `/api/**` (read, stats, delete) | token | 60 per minute per user |
| `GET /{code}` (redirect) | anyone | burst of 100, then 10 per second per IP |
| `/swagger-ui.html`, `/v3/api-docs` | anyone | none |
| `/actuator/health` | anyone | none |
| anything else | denied | n/a |

Access rules are in `security/SecurityConfig.java`. The limits are in `application.yml` and can be changed without touching code.

## The three parts, explained

### 1. Authentication with JWT

**What a JWT is.** A JWT is a string of the form `header.payload.signature`. The payload is JSON:

```json
{ "iss": "url-shortener-gateway", "sub": "6f1c...-user-id", "email": "me@example.com",
  "iat": 1765100000, "exp": 1765103600 }
```

The payload is only base64-encoded, not encrypted. Anyone can read it (paste one into jwt.io), so it never holds secrets. The **signature** is an HMAC-SHA256 of the header and payload, computed with a secret key only the gateway knows. Change one character of the payload and the signature no longer matches, so the gateway rejects it.

**Why tokens instead of sessions.** The gateway never has to look anything up to know who you are. It checks the signature and the expiry, and that's it: no database or session-store call per request. That keeps every gateway instance stateless and easy to scale.

**Login sequence:**

```mermaid
sequenceDiagram
    participant C as Client
    participant G as Gateway
    participant DB as gateway-db
    C->>G: POST /auth/login {email, password}
    G->>DB: SELECT user WHERE email = ?
    G->>G: BCrypt.matches(password, hash)  (~100 ms, off the event loop)
    alt correct
        G->>G: sign JWT {sub: userId, email, exp: now+1h}
        G-->>C: 200 {accessToken, tokenType: "Bearer", expiresIn: 3600}
    else wrong password or unknown email
        G-->>C: 401 INVALID_CREDENTIALS (same answer for both)
    end
    Note over C,G: Every later call sends<br/>Authorization: Bearer <accessToken>
```

**Security details worth knowing:**
- **Passwords are hashed with BCrypt.** Only the hash is stored. BCrypt is slow on purpose, which makes cracking a stolen database expensive. Passwords are limited to 72 characters because BCrypt ignores anything longer.
- **No user enumeration.** "No such email" and "wrong password" return the same message. They also take the same time: for an unknown email, the gateway still runs BCrypt against a dummy hash.
- **BCrypt runs off the event loop.** The gateway is reactive: a few Netty threads serve all requests. 100 ms of hashing on one of them would stall every request sharing that thread, so hashing runs on a separate worker pool (`Schedulers.boundedElastic()`).
- **The secret must be at least 32 bytes**, or the app refuses to start. Set `JWT_SECRET` in any real environment (`openssl rand -base64 48`).

### 2. Rate limiting with a token bucket

**The algorithm.** Picture a bucket holding up to `capacity` tokens, refilled at a steady rate. Each request takes one token. When the bucket is empty, requests are refused until tokens drip back in. This allows short bursts (a user opening several tabs) while capping the average rate.

Take the login rule as an example: capacity 5, refilled with 5 tokens per minute.

```
t=0s    bucket 5  → 5 quick attempts allowed → bucket 0
t=1s    6th attempt → 429, Retry-After: 12   (one token every 60s/5 = 12s)
t=12s   1 token back → 1 attempt allowed
```

**How it's implemented.** Nothing ticks in the background. Each bucket is a Redis hash `{tokens, ts}`. On each request, a Lua script (`src/main/resources/scripts/token_bucket.lua`, commented line by line) does four things:
1. Adds the tokens that would have dripped in since `ts`.
2. Takes one if it can.
3. Saves the new count.
4. Sets a TTL so idle buckets delete themselves.

**Why Redis, and why Lua:**
- **Redis** is shared by every gateway instance. With limits held in each instance's memory, 3 instances would allow 3× the limit.
- **Lua** runs atomically inside Redis. Doing "read the count, then write the count" from Java would let two simultaneous requests both take the last token.
- The script uses Redis' clock, so gateway instances with slightly different clocks still agree.

**Whose bucket.** Rules keyed by `IP` use the client's address. Rules keyed by `USER` use the user id from the token, so one user can't escape their limit by switching networks, and users behind the same office IP don't share a limit. Bucket keys look like `rl:login:ip:203.0.113.7` or `rl:api:user:6f1c...`.

**Response headers.** Every limited path returns `X-RateLimit-Limit` and `X-RateLimit-Remaining`. A 429 response also carries `Retry-After` (in seconds).

**When Redis is down, requests are allowed (fail open).** A Redis outage shouldn't take the whole API down. The trade-off is that limits are off during the outage. To fail closed instead, change one line in `RedisTokenBucketRateLimiter`.

**Why not Spring Cloud Gateway's built-in `RequestRateLimiter`?** It only runs on proxied routes. The most important limit here is on `/auth/login`, which is the gateway's own endpoint. A plain `WebFilter` sees every request.

### 3. Routing and identity forwarding

The gateway forwards three groups of paths to the shortener without changing them: `/api/**`, `GET /{code}`, and the Swagger docs (`routing/RouteConfig.java`). Before forwarding, `UserHeadersFilter` changes the request headers:

```
Client sends:                         Shortener receives:
  Authorization: Bearer eyJ...    →     (removed: the token stops at the gateway)
  X-User-Id: someone-else         →     X-User-Id: 6f1c...   (from the verified token)
  (nothing)                       →     X-User-Email: me@example.com
```

Stripping client-sent `X-User-*` headers is essential. Without it, anyone could send `X-User-Id: <victim>` and be treated as that user. The shortener can trust these headers only because it is unreachable except through the gateway: in `docker-compose.yml` it publishes no port.

## Error format

Errors use the same shape as the shortener, an [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem detail with an `errorCode`. That holds whether the gateway or the shortener produced the error:

```json
{
  "type": "about:blank",
  "title": "Too Many Requests",
  "status": 429,
  "detail": "Too many requests; try again in 12 s",
  "instance": "/auth/login",
  "errorCode": "RATE_LIMITED",
  "timestamp": "2026-12-07T10:15:30Z"
}
```

Gateway error codes: `VALIDATION_FAILED` (with an `errors` list), `MALFORMED_REQUEST`, `UNAUTHORIZED`, `FORBIDDEN`, `INVALID_CREDENTIALS`, `EMAIL_TAKEN`, `RATE_LIMITED`, `NOT_FOUND`, `METHOD_NOT_ALLOWED`, `UPSTREAM_UNAVAILABLE`, `UPSTREAM_TIMEOUT`, `INTERNAL_ERROR`. Errors from the shortener (`LINK_NOT_FOUND`, `ALIAS_TAKEN`, ...) are passed through unchanged.

## Code map

```
src/main/java/com/example/gateway
├── GatewayApplication.java      entry point; the class comment summarizes the request flow
├── config/
│   ├── GatewayProperties.java   every gateway.* setting, documented
│   └── ClockConfig.java
├── security/
│   ├── SecurityConfig.java      who can call what (start here)
│   └── JwtConfig.java           token signing and verification keys
├── auth/
│   ├── AuthController.java      /auth/register, /auth/login, /auth/me
│   ├── AuthService.java         password checks, BCrypt off the event loop
│   ├── TokenService.java        builds and signs the JWT
│   └── UserStore.java, User.java  users table via R2DBC
├── ratelimit/
│   ├── RateLimitFilter.java     matches rules, picks the bucket, writes 429s
│   ├── RedisTokenBucketRateLimiter.java  runs the Lua script
│   └── RateLimitRule.java       one rule from application.yml
├── routing/
│   ├── RouteConfig.java         which paths go to the shortener
│   └── UserHeadersFilter.java   strips spoofed headers, adds X-User-Id
└── error/
    ├── GlobalErrorHandler.java  turns any exception into the error format
    └── ProblemWriter.java       writes the JSON
src/main/resources
├── application.yml              config, including the rate limit rules
├── schema.sql                   users table
└── scripts/token_bucket.lua     the rate limit algorithm
```

## Configuration

| Env variable | Default | Purpose |
|---|---|---|
| `JWT_SECRET` | dev value | HMAC signing key, at least 32 bytes. **Always set it outside local dev.** |
| `SHORTENER_URI` | `http://localhost:8081` | Where the shortener is |
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | `r2dbc:postgresql://localhost:5433/gateway`, `gateway`, `gateway` | Users database |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6380` | Rate limit Redis |

The rate limit rules, token lifetime (`gateway.jwt.ttl`, default 1h), and upstream timeouts are in `application.yml`.

### Running the gateway outside Docker

```bash
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d gateway-db gateway-redis shortener
mvn spring-boot:run
```

## Tests

```bash
mvn test
```

| Test | Covers | Needs Docker |
|---|---|---|
| `TokenServiceTest` | Token round trip; rejects expired, tampered, wrong-key and wrong-issuer tokens; short secret fails at startup | No |
| `RateLimitRuleTest` | Refill math, rule validation | No |
| `GatewayWebTest` | The real gateway on a real port with a fake shortener: register, login, `/auth/me`, 401s, default deny, header forwarding and anti-spoofing, redirect pass-through, 429 headers, per-user buckets, error format | No |
| `UpstreamDownTest` | Shortener unreachable returns `502 UPSTREAM_UNAVAILABLE` | No |
| `GatewayIntegrationTest` | Real Postgres and Redis (Testcontainers): full register, login and API flow; the 6th login within a minute returns 429 | **Yes** (skipped without it) |

## Known limits and next steps

- **Link ownership isn't enforced yet.** Any logged-in user can delete or read stats for any link. The gateway already sends `X-User-Id`. The next step is in the shortener: store the owner on create, and return 403 on delete and stats for anyone else.
- **No refresh tokens or logout.** A token stays valid until it expires (1 hour). Revoking tokens early needs either short-lived access tokens plus refresh tokens, or a Redis denylist of token ids.
- **HS256 shared secret.** That's fine while only the gateway verifies tokens. If other services need to verify them too, switch to RS256 so they only hold the public key.
- **Client IP behind a load balancer.** IP rules use the TCP peer address. Behind a proxy, set `server.forward-headers-strategy=native`, but only if the proxy overwrites `X-Forwarded-For`; otherwise clients could fake their IP.
- **Swagger "Try it out" for `/api/**`** returns 401, because the shortener's OpenAPI document has no auth button. Use curl or Postman with the `Authorization` header.
