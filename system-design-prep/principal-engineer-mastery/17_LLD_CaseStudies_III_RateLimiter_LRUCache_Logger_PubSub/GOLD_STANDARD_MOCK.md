# Gold-Standard Mock Interview — Distributed Rate Limiter (45 min)

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** Token bucket, Redis Lua, local lease, fail-open/fail-closed.

---

## 0. Framing & Clarification (minutes 0–5)

**Interviewer:** Design a distributed rate limiter for our API gateway. 500 services, 200K RPS aggregate, limits per `client_id` and per `api_key`. You have 45 minutes. Go.

**Candidate:** I'll spend the first few minutes on scope, then API, algorithm, single-node design, distributed design with Redis, and the fail-open/fail-closed decision — that's the principal-level fork.

Clarifiers:

1. **Limit dimensions?** Per `api_key` primarily; burst per `client_id` as a secondary cap. I'll assume **token bucket** semantics: 1000 req/min sustained, burst up to 200.
2. **Deployment?** **Sidecar or embedded library** in each of ~500 service instances (not a centralized rate-limiter service — that would be a bottleneck and SPoF).
3. **Accuracy?** **~99% accurate** globally; slight over-admission during partition is acceptable for most APIs. I'll call out exceptions.
4. **Storage?** **Redis Cluster** available; must survive Redis node failure.
5. **Latency budget?** Rate-limit check adds **< 2 ms p99** to the request path.

**Interviewer:** Token bucket, sidecar, Redis, 2 ms budget. Proceed.

**Candidate:** Assumptions locked. Let me define the API, then build single-node → distributed.

---

## 1. API (minutes 5–8)

**Candidate:**

```java
interface RateLimiter {
    /**
     * @return ALLOW | DENY | THROTTLE(with Retry-After seconds)
     * Thread-safe. Must be called per incoming request.
     */
    RateLimitResult check(String key, int cost /* usually 1 */);
}

// Configuration per api_key:
//   capacity: 200        (max burst tokens)
//   refillRate: 16.67/s   (1000/min)
//   window: sliding via token bucket (no fixed-window boundary burst)
```

**HTTP integration (out of band but I'll mention):**
- `429 Too Many Requests` with `Retry-After: <seconds>` and `X-RateLimit-Remaining: N`.
- Deny is **fast** — no body generation, no downstream call.

---

## 2. Single-Node Token Bucket (minutes 8–15)

**Candidate:** The per-node version first — the distributed version mirrors this logic.

```java
class TokenBucket {
    final double capacity;      // 200
    final double refillPerMs;   // 16.67 / 1000 = 0.01667 tokens/ms
    double tokens;
    long lastRefillMs;

    synchronized boolean allow(int cost) {
        refill();
        if (tokens >= cost) {
            tokens -= cost;
            return true;
        }
        return false;
    }

    private void refill() {
        long now = System.currentTimeMillis();
        double elapsed = now - lastRefillMs;
        tokens = Math.min(capacity, tokens + elapsed * refillPerMs);
        lastRefillMs = now;
    }
}
```

**Why token bucket over fixed window:**
- Fixed window (count requests in current minute) has a **boundary burst**: 1000 req in second 59 + 1000 in second 0 = 2000 in 2 seconds. Token bucket **smooths** with `capacity=200` burst cap.
- Sliding window log is exact but **O(n) memory per key** (one timestamp per request in the window) — 10M API keys × hundreds of entries each = GBs. A sorted-set gives O(log n) *per operation*, not O(log n) total memory.

**Concurrency bug everyone misses:**
- `refill(); if (tokens >= cost) tokens -= cost` must be **atomic**. Two threads both see 1 token, both pass → 2 requests, 1 token. `synchronized` fixes it. In high-perf: **CAS loop** on a packed `(tokens, lastRefill)` state.

**Memory:** one `TokenBucket` per active `api_key`. 10M keys × 32 bytes ≈ **320 MB** — need **idle key eviction** (LRU, TTL 1 hour of inactivity).

**Interviewer:** Good. 500 service instances, each with its own bucket. User gets 500× the limit. Fix it.

---

## 3. Distributed Design — Redis + Lua (minutes 15–28)

**Candidate:** Naive approach: every request does `GET` tokens, compute refill client-side, `SET` tokens back. **Race condition** — same as single-node but across instances. Fix: **atomic server-side script**.

**Redis Lua script (token bucket):**

```lua
-- KEYS[1] = rate_limit:{api_key}
-- ARGV[1] = capacity (200), ARGV[2] = refill_per_ms (0.01667)
-- ARGV[3] = now_ms, ARGV[4] = cost (1)

local data = redis.call('HMGET', KEYS[1], 'tokens', 'last_refill')
local tokens = tonumber(data[1]) or tonumber(ARGV[1])  -- start full
local last = tonumber(data[2]) or tonumber(ARGV[3])
local elapsed = tonumber(ARGV[3]) - last
local refill = tonumber(ARGV[2])

tokens = math.min(tonumber(ARGV[1]), tokens + elapsed * refill)

local allowed = 0
if tokens >= tonumber(ARGV[4]) then
    tokens = tokens - tonumber(ARGV[4])
    allowed = 1
end

redis.call('HMSET', KEYS[1], 'tokens', tokens, 'last_refill', ARGV[3])
redis.call('PEXPIRE', KEYS[1], 3600000)  -- 1h idle TTL
return {allowed, math.floor(tokens)}
```

**Why Lua, not `MULTI/EXEC` or `WATCH`:**
- Lua executes **atomically** on the Redis server — no other command interleaves. `WATCH` optimistic locking retries under contention → latency spikes at 200K RPS.
- Single round trip: `EVALSHA` → `{allowed, remaining}`.

**Latency budget:**
- Redis local (same AZ): **~0.5–1 ms** p99 for `EVALSHA`.
- Cross-AZ Redis: **~2–5 ms** — too slow. **Redis Cluster per region**, rate limit is region-local. Global limits are a separate, async story.

**Interviewer:** 200K RPS × Redis call = Redis melts. How do you hit 2 ms without 200K Redis ops/sec?

---

## 4. Local Lease (minutes 28–35)

**Candidate:** This is the principal-level optimization: **local lease / local token budget**.

**Idea:** Redis is the **source of truth**, but each sidecar **pre-fetches a batch of tokens** and spends them locally without a Redis call per request.

```
1. Sidecar holds LocalBudget { tokens: 50, lease_id: uuid }
2. On check():
   a. If local tokens >= cost → deduct locally, ALLOW (0 Redis calls)
   b. If local tokens < cost → request new lease from Redis:
      Lua script atomically deducts LEASE_SIZE (e.g., 50) from global bucket
      → sidecar gets 50 tokens to spend locally
3. Refill lease when local budget exhausted
```

**Redis calls reduced:**
- 200K RPS / 50 tokens per lease = **~4K Redis ops/sec**. Trivial for a 6-node Redis Cluster.

**Accuracy trade-off (state the bound correctly):**
- Worst-case **instantaneous** over-admission: each of 500 instances may hold up to 50 unspent local tokens → **500 × 50 = 25,000 extra requests** above a strict centralized counter at one instant.
- Compare to the **burst cap** (200), not sustained rate: 25,000 / 200 = **125× burst** — unacceptable at `LEASE_SIZE=50`; this is why lease size must be tuned.
- Per-instance RPS ≈ 200K / 500 = **400 RPS**. A lease of 50 lasts **50 / 400 ≈ 125 ms** before refill — instances spend leases continuously, so steady-state local inventory is tiny.
- Coherent bound: keep `LEASE_SIZE ≤ burst_capacity / N_instances` → **200 / 500 = 0.4** (fractional) or accept **LEASE_SIZE = 1–5** for strict APIs. With `LEASE_SIZE = 5`: max over-admission = 500 × 5 = **2,500** ≈ **12.5× burst** for a brief window, not 25 minutes of sustained excess.
- **Tunable:** `LEASE_SIZE = 5` for write/auth endpoints, `20` for loose read APIs. Per-api_key configurable.

**Lease staleness on instance crash:**
- Crashed instance held 50 unspent tokens → those tokens are "lost" from the client's budget → **under-admission**, not over. Safe.

**Interviewer:** Redis partition. Gateway can't reach Redis. Fail-open or fail-closed?

---

## 5. Fail-Open vs Fail-Closed (minutes 35–40)

**Candidate:** This is a **policy decision per API tier**, not a global default. I'd implement **configurable behavior per route**:

| API tier | On Redis failure | Behavior | Rationale |
|----------|------------------|----------|-----------|
| **Public read APIs** (search, catalog) | **Fail-open** | Allow traffic, log metric | Availability > strict limiting; DDoS risk mitigated by CDN/WAF |
| **Authenticated write APIs** (create order) | **Fail-closed** | Reject with `503` | Protect downstream from overload; cost of abuse > cost of brief outage |
| **Auth/login endpoints** | **Fail-closed** (tight local fallback) | Max 10 req/sec/instance regardless | Brute-force protection is safety-critical |
| **Internal service-to-service** | **Fail-open** with local budget | Spend remaining local tokens, then allow | East-west traffic is trusted |

**Local fallback budget on partition:**
- Sidecar keeps **last known lease** + a **hard local cap** (e.g., 2× lease size). During partition: serve from local budget, then fail-closed (or open per policy).
- **Never** "fail-open unlimited" — that's how a Redis blip becomes a downstream DDoS.

**Implementation:**

```java
RateLimitResult check(String key, int cost) {
    try {
        if (localBudget.spend(cost)) return ALLOW;
        return refillLeaseFromRedis(key, cost);  // Lua script
    } catch (RedisConnectionException e) {
        metrics.redisUnavailable.increment();
        return policy.onRedisFailure(key, localBudget);
        // FAIL_OPEN: return ALLOW (public API)
        // FAIL_CLOSED: return DENY or THROTTLE
    }
}
```

**Circuit breaker on Redis:**
- 3 consecutive timeouts → open circuit for 5 s → skip Redis, use local policy. Half-open: one probe. Prevents cascading latency when Redis is degraded.

**Interviewer:** Pushback. Local lease means a malicious client picks one gateway instance and exhausts only that instance's lease.

---

## 6. Pushback & Edge Cases (minutes 40–43)

### Pushback 1 — "Attackers game the local lease."

**Candidate:** A sophisticated attacker could sticky-route to one instance. Mitigations:
1. **Small lease size (10)** for sensitive endpoints — gaming buys 10 extra requests, not 50.
2. **Anomaly detection:** if one instance reports disproportionate lease consumption for a key, **force Redis-only mode** for that key (bypass local lease).
3. **API gateway (L7 LB) already round-robins** — attacker must fight connection pooling to stay sticky. Not trivial.
4. For login/auth: **no local lease at all** — every check hits Redis (4K ops/sec is fine for auth volume).

### Pushback 2 — "Why not a centralized rate-limiter service?"

**Candidate:** At 200K RPS, a centralized service is **200K RPCs/sec to one tier** — it *becomes* the API gateway. You'd replicate it 50×, at which point you've reinvented sidecars with extra hop. Sidecar = **0 extra network hops**, local lease = **0.01 Redis hops amortized**.

### Pushback 3 — "Sliding window counter is simpler. Why token bucket?"

**Candidate:** Sliding window counter (Class 07) is great and **fixes the fixed-window boundary burst** — it blends current + previous window counts: `est = curr + prev × (1 − elapsed/window)`. That removes the 2× spike at window rollovers. I pick token bucket here for a different reason: **independent burst shaping**.

| Algorithm | Boundary burst | Burst cap independent of window? |
|-----------|----------------|----------------------------------|
| Fixed window | **2× at rollover** | No |
| Sliding window counter | **Smoothed** (weighted blend) | No — burst tied to window math |
| Sliding window log | Exact, no boundary burst | No — memory O(n) per key |
| **Token bucket** | Smooth refill | **Yes** — `capacity=200` hard-caps burst regardless of alignment |

- Token bucket: `capacity=200` enforces "never more than 200 instant requests" even if the 60-second accounting window would allow more.
- I'd use sliding window counter for **per-minute dashboards** ("you've used 800/1000 this minute") and token bucket for **enforcement** when burst cap is a first-class requirement.

---

## 7. Wrap-Up (minutes 43–45)

**Interviewer:** 30-second recap.

**Candidate:** **Token bucket** for smooth rate + bounded burst. **Redis Lua** for atomic cross-instance state — no WATCH/retry races. **Local lease** amortizes Redis to ~4K ops/sec from 200K RPS; tune `LEASE_SIZE` against `burst / N_instances` so over-admission stays bounded (e.g., 5 × 500 = 2,500, not 25,000). **Fail-open for reads, fail-closed for writes and auth** — configurable per route, with a hard local cap during partition, never unlimited. Single-node: `synchronized` or CAS on refill-check-consume. Production extras: idle key TTL, circuit breaker, per-key forced-Redis mode for anomalies.

**Interviewer:** Strong hire. Clean design.

---

### Why this reads as STRONG HIRE
- **Token bucket** with the fixed-window boundary-burst pitfall named.
- **Redis Lua** atomicity — and why not WATCH/MULTI.
- **Local lease** math: 200K → 4K Redis ops; over-admission bounded via `LEASE_SIZE ≤ burst/N`.
- **Fail-open/closed per API tier** — not a single answer.
- Concurrency bug on refill-check-consume called out unprompted.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
