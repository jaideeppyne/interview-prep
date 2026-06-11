# Gold-Standard Mock Interview — Design a URL Shortener (TinyURL)

> **Level:** FAANG Principal / Staff (L6/L7) System Design
> **Verdict modeled:** STRONG HIRE
> **Format:** Realistic transcript. **Interviewer** drives prompts and probes; **Candidate** responds in the first person as the ideal performer — structured, opinionated, trade-off-driven.
> **Focus:** Cache hierarchy, Snowflake IDs, viral-link stampede, 301 vs 302.

---

**Interviewer:** Design a URL shortener like TinyURL. Users submit long URLs, get short links, and redirects work globally. Go.

**Candidate:** Classic problem with a deceptively sharp tail — the redirect path is where scale lives, not the write path. Let me scope, size, then commit to ID generation, the read-heavy cache strategy, and the 301/302 decision, because that last one is really a product-vs-infra trade disguised as an HTTP status code.

**Interviewer:** Clarifiers?

**Candidate:** Functional:

1. **Custom aliases?** I'll assume optional vanity URLs (user picks `tiny.url/mybrand`) plus auto-generated short codes. Vanity is a separate uniqueness path.
2. **Expiration?** Default permanent; optional TTL per link for campaigns.
3. **Analytics?** Per-link click counts, referrer, geo — I'll assume yes, because that's the business model.
4. **Edit/delete?** Soft-delete with tombstone; don't recycle keys immediately.

Non-functional:

5. **Read:write ratio** — redirects dominate. I'll quantify.
6. **Latency** — redirect p99 <50ms globally.
7. **Uniqueness** — no two long URLs should get the same short code (for auto-generated). Deduping identical long URLs to one short code is a nice optimization I'll mention.

**Interviewer:** Good. Analytics required. Auto-generated codes plus optional vanity. No key recycling. Global scale. Proceed.

**Candidate:** Assumptions locked:

- Short code: **7 characters, base62** → 62^7 ≈ **3.5 trillion** keyspace. At 1B links/year, exhaustion is decades away.
- **Snowflake-style 64-bit IDs** internally, encoded to base62 for the short code — time-ordered, no coordination on the hot path, no collision handling.
- **302 redirect** (not 301) — analytics and revocability are product requirements.
- **Read-heavy cache** at CDN edge + regional Redis; DB is source of truth, not hot path.
- Redirect path is **O(1) KV lookup**; analytics is **async off the hot path**.

---

## Estimation

**Interviewer:** Back-of-the-envelope.

**Candidate:**

**Writes (shorten requests):**
- 100M DAU, 0.1 new short links/user/day → **10M new links/day**.
- 10M / 86,400 ≈ **~115 writes/sec average**, peak ~**1K/sec**.

**Reads (redirects):**
- Each created link gets ~50 redirects/day on average; viral links blow this up.
- 10M links/day × 50 = **500M redirects/day** baseline.
- 500M / 86,400 ≈ **~5,800 reads/sec average**.
- **Read:write ≈ 50:1** — and that's *before* viral skew.

**Storage:**
- Mapping record: short_code (7B) + long_url (avg 100B) + metadata (timestamps, owner, TTL) ≈ **~200 bytes/record**.
- 10M/day × 200B = **2 GB/day** → ×365 ×5 years ≈ **~3.7 TB raw**, ×3 replication ≈ **~11 TB**. Still comfortably a sharded-KV problem — but say "11 TB", not "1 TB": a silent 10× slip in the warm-up arithmetic is the fastest way to lose an estimation round.

**Cache sizing (the number that matters):**
- 20% of links drive 80% of traffic (power law). Hot set ≈ **2M active short codes**.
- 2M × (7B key + 100B URL + overhead) ≈ **~250 MB** per regional Redis. Fits one node; replicate for HA.

**Viral link stress case:**
- One link on national TV: **1M redirects in 60 seconds ≈ 17K QPS** to a *single key*. That's the stampede — one hot key, not cluster QPS. Design must handle **single-key fan-in**, not just aggregate throughput.

Takeaway: average load is easy; **viral single-key hotspots** and **read:write asymmetry** drive the architecture.

---

## Architecture

**Interviewer:** Draw it.

**Candidate:**

```
  [Client] ──POST /shorten──▶ [API Servers] ──write──▶ [Sharded SQL/KV]
                                    |                      (source of truth)
                                    | mint Snowflake ID
                                    | base62 encode
                                    |
  [Client] ──GET /{code}───▶ [CDN Edge] ──cache hit?──▶ 302 redirect
                                    |
                               cache miss
                                    v
                            [Regional Redis]
                                    |
                               cache miss
                                    v
                            [Read Replicas / KV]
                                    |
                               async log
                                    v
                            [Kafka] ──▶ [Click Analytics Pipeline]
```

**Write path (shorten):**
1. API receives long URL, validates (length, malware scan async).
2. **Dedup check (optional):** hash(long_url) → existing short_code? Return it. Saves storage; adds one read. I'd do this for non-vanity only.
3. **Mint a 41-bit Snowflake-style ID:** 7 base62 chars = 62⁷ ≈ 3.5×10¹² ≈ **2^41.7 of space** — a full 64-bit Snowflake does NOT fit (it encodes to ~11 chars; truncating it reintroduces collisions). So I use a 41-bit layout: **10-bit machine id + 31-bit per-machine counter**, with counter blocks leased from etcd on boot. Encode base62 → exactly 7 chars. **Zero collision by construction** — no read-before-write, no per-request coordination.
4. `INSERT INTO urls (short_code, long_url, created_at, ...)` — DB enforces uniqueness on `short_code`.
5. Return `https://tiny.url/{code}`.

**Read path (redirect):**
1. Request hits **CDN edge** (CloudFront/Fastly). Edge KV stores `code → long_url` for hot codes.
2. Cache hit → **302** to long_url, **<5ms**. Emit click event to edge logging (async).
3. Cache miss → **regional Redis** (`GET code`). Hit → 302, populate CDN cache.
4. Redis miss → **DB read replica**, return 302, backfill Redis + CDN.
5. Code not found or tombstoned → 404.

**Interviewer:** Why Snowflake IDs instead of a Key Generation Service or hash-of-URL?

**Candidate:** Three options, one winner for this scale:

**Hash-of-URL (MD5/SHA → base62):** Collisions exist. Must read-before-write to detect, salted retry on collision — **extra DB round trips that spike under load**, exactly when QPS is highest. Collision probability at 7 chars is low but nonzero; handling it is messy.

**Key Generation Service (pre-allocated pool):** No collisions, O(1) write. But it's a **single service to operate**, and a server dying with an unused block leaks keys (acceptable) while adding operational complexity.

**Snowflake-style local minting (my pick):** **No coordination on hot path** — each API server generates IDs locally from a leased block. One trap to call out explicitly: a *standard* 64-bit Snowflake encodes to ~11 base62 chars, and **truncating it to 7 destroys the no-collision guarantee** (you're discarding ~22 bits — pigeonhole). So either accept 11-char codes, or do what I'm doing: a **41-bit layout (10-bit machine + 31-bit counter from etcd-leased blocks)** that fits 7 chars exactly. 31 bits/machine = 2B codes per machine before re-lease; the DB's uniqueness constraint stays as a backstop.

I'd pick the leased-block scheme because it removes the collision tail, avoids a KGS on the hot path, and keeps codes at exactly 7 chars. The cost: **machine-id/block assignment** via ZooKeeper/etcd lease on boot — coordination at boot, never per-request. Standard ops.

**Interviewer:** **Pushback:** Hashing is simpler. You're adding distributed ID coordination for a problem that barely happens.

**Candidate:** At 115 writes/sec average, you're right — hashing works fine and I'd ship it in v1. But the interview scale is "global TinyURL," and the failure mode that pages you is **collision retry storms during a traffic spike** — exactly when tail latency matters. Snowflake makes writes **deterministic O(1)** with no read-before-write. The coordination is **on boot only** (claim machine ID), not per request. I'm not running ZK on the hot path. The principal move: match ID strategy to write latency requirements; for a read-heavy system with modest writes, either works, but Snowflake is the cleaner tail-latency story.

---

## 301 vs 302 — the product decision

**Interviewer:** 301 or 302? Defend it.

**Candidate:** **302 Temporary Redirect.** Here's the trade:

| | **301 Permanent** | **302 Temporary** |
|---|---|---|
| Browser behavior | Caches redirect; subsequent clicks **never hit our server** | Every click hits our server |
| Analytics | **Lose per-click data** after first hit | Full click stream |
| Revocability | **Can't disable** a cached link | Can 404 or redirect elsewhere |
| Infra load | Minimal (CDN/browser does the work) | Every click = one lookup |

**Why 302:** The prompt requires **analytics** — that's the monetization. 301 poisons the cache on first click; we never see click #2–#1M. 302 keeps the redirect path under our control.

**How 302 still scales:** A 302 response is ~200 bytes. CDN edge caches the *mapping* (code → long_url) even with 302 — we serve the redirect from edge in <5ms. The "every click hits us" cost is an edge KV lookup, not a DB round trip. Analytics events go to **Kafka async** off the hot path, not synchronous DB writes.

**Interviewer:** **Pushback 2:** 302 means every click hits you. A viral link at 17K QPS will melt your origin.

**Candidate:** That's the stampede problem — and it's why the architecture has **three cache tiers before origin**:

1. **CDN edge KV** — sub-ms, absorbs 95%+ of viral traffic. Configure per-code TTL (e.g., 60s for unknown, 24h for stable).
2. **Regional Redis** — absorbs what edge misses; **single-key read at 100K+ QPS** is trivial for Redis with read replicas.
3. **DB origin** — only on double cache miss, <1% of requests.

At 17K QPS viral: CDN handles ~16K, Redis handles ~900, DB sees ~100. Origin survives.

For the **single hot key** specifically, I'd add **request coalescing** (single-flight): if 1,000 requests miss cache simultaneously for code `xyz`, one goes to DB, 999 wait on the same future. Prevents **cache-stampede thundering herd** to origin.

---

## Viral link stampede — deep dive

**Interviewer:** Walk me through the cache stampede concretely. A celebrity tweets a link; traffic goes 0 → 50K QPS in 10 seconds.

**Candidate:** Classic **cache stampede**:

1. **T+0:** Code `abc123` is cold. CDN miss, Redis miss, DB hit. Response cached at edge (TTL=60s) and Redis.
2. **T+10s:** 50K QPS arrives. CDN has it → **50K edge hits, ~0 origin**. Done.

The failure case is **expiry during load**:

1. CDN TTL expires at T+60s while traffic is 50K QPS.
2. 50K requests miss CDN simultaneously → 50K Redis reads. Redis holds → fine.
3. But if Redis TTL *also* expired (or Redis fails): 50K concurrent DB reads for **one row** → origin meltdown.

**Defenses:**

1. **Staggered TTL:** Redis TTL = 3600s, CDN TTL = 60s. Redis is the stable backstop; CDN is the fast layer that can expire aggressively.
2. **Probabilistic early refresh:** Before TTL expires, 1% of requests trigger async refresh. Hot keys never go cold.
3. **Single-flight / request coalescing** on cache miss — one DB read serves thousands.
4. **Soft TTL + hard TTL:** Serve stale value on Redis timeout rather than erroring to DB. For a URL shortener, serving a 5-second-stale mapping is acceptable.
5. **Pre-warm:** Detect traffic spike (rate-of-change on edge misses) → proactively extend TTL and push to all CDN PoPs.

**Quantified:** Without coalescing, 50K QPS × 1 DB read each = 50K DB QPS on one row — any DB dies. With coalescing, **1 DB read per TTL window** regardless of QPS. That's the difference between outage and non-event.

---

## Vanity URLs, expiration, sharding

**Interviewer:** Quick hits — vanity URLs and DB sharding.

**Candidate:** **Vanity URLs:** Separate code path. User proposes `mybrand` → `UNIQUE` index check, profanity filter, reserved-word blocklist. Collision → 409 Conflict. No Snowflake — the user *is* the key. Stored in same table with `type=vanity` flag.

**Expiration:** `expires_at` column. On redirect: if `now > expires_at`, return 410 Gone. **Lazy check on read** + background sweeper partitioned by expiry bucket. Don't recycle keys into active pool for 90 days (tombstone window) — prevents resurrection attacks.

**Sharding:** Shard by `short_code` hash across DB nodes. Snowflake IDs are time-ordered but hash-shard for write distribution. Reads go through cache, so shard location rarely matters on hot path. Cross-shard analytics queries use the async pipeline, not OLTP.

---

## Analytics pipeline — async off the hot path

**Interviewer:** You keep saying analytics is async. Make it concrete. I don't want redirect latency to include a Kafka write.

**Candidate:** Correct — the redirect response is **fully formed before any analytics work begins**. Flow:

1. Edge serves 302 in <5ms from cached mapping.
2. **After** response bytes are flushed, edge worker emits a lightweight click event: `{short_code, ts, geo, UA, referrer}` — ~100 bytes.
3. Events land in **Kafka** (`clicks.raw` topic, partitioned by `short_code`).
4. **Flink/Spark streaming** aggregates: per-link counters (1-min, 1-hour, 1-day rollups), unique-visitor estimates via **HyperLogLog** (~12KB per link regardless of cardinality).
5. Rollups written to **time-series store** (ClickHouse/Druid) for dashboards.

**Hot-path cost:** Zero synchronous writes. Edge emit is fire-and-forget, ~50μs. If Kafka is down, we **drop click events** — analytics is lossy-tolerant, redirects are not. I'd rather miss a click count than add 5ms to a redirect.

**Real-time dashboard:** "1.2M clicks in the last hour" reads from rollup table, not raw stream. Sub-second freshness is unnecessary; minute-granularity suffices.

---

## Security and abuse

**Interviewer:** **Pushback 3:** Shorteners are malware vectors. Someone shortens a phishing URL and you redirect millions of users to it.

**Candidate:** Legitimate concern. Layered defense:

1. **Submission-time scan:** Async malware/phishing check (Google Safe Browsing API, internal blocklist) before the link goes live. For synchronous UX, allow creation immediately but mark `status=pending_scan`; redirect returns 302 only after `status=active`. Most scans complete in <2s.
2. **Report-and-disable:** User reports → auto-disable link (410 Gone), purge from CDN/Redis caches via pub/sub invalidation.
3. **Rate limit** shorten API per API key/IP — token bucket, 100/min free tier.
4. **Blocklist check on redirect** — even active links re-checked periodically; disabled links 410 from edge without DB hit.

The 302 choice helps here: we *control* every redirect, so disabling a link takes effect on the next click (modulo CDN TTL, which we purge actively on disable).

---

## Multi-region and CAP

**Interviewer:** Global service. User shortens in US; redirect in EU. Consistency?

**Candidate:** Short links are **immutable once created** — the mapping never changes (except soft-delete). This is a **CP** choice on writes, **eventual** on cache propagation:

- **Write:** Primary region DB, sync replicate to other regions (or async with conflict-free inserts — Snowflake IDs prevent write conflicts).
- **Read:** Each region has CDN + Redis with the mapping. New link created in US → propagates to EU Redis within seconds via replication. First EU click might cache-miss to EU read replica — acceptable one-time latency.

No cross-region coordination on reads. The viral stampede defenses (CDN, single-flight) apply per-region independently.

---

## Closing recap

**Interviewer:** Wrap it up.

**Candidate:** **One breath:** URL shortener with **Snowflake-generated base62 codes** (collision-free, O(1) writes), **three-tier read cache** (CDN edge → regional Redis → DB) with **single-flight coalescing** for viral stampede, **302 redirects** preserving analytics and revocability with async Kafka click logging off the hot path, and **vanity URLs** on a separate uniqueness path.

**Three trade-offs:**
1. **302 vs 301:** I pay edge compute on every click to keep analytics and control. Revenue from click data > marginal CDN cost.
2. **Snowflake vs hash:** I accept boot-time machine-ID coordination to eliminate collision tail latency on writes.
3. **Cache staleness vs origin protection:** I serve slightly stale mappings under load rather than hammer DB — correct for a redirect, wrong for a bank balance.

**Interviewer:** Solid. Thanks.

**Candidate:** Thank you. With more time: **malware scanning pipeline** for submitted URLs, **geo-routing** for CDN, and the **analytics aggregation schema** (rollups vs. raw click stream).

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
