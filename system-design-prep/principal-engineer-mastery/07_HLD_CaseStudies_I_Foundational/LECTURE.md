# Class 07 — HLD Case Studies I: Foundational Systems

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: apply the Class 01 framework to the "warm-up" classics that compose into bigger systems. Each is a building block you'll reuse: ID generation, rate limiting, URL shortening, pastebin, web crawler, notification fan-out. Drive each end-to-end; emphasize the *one interesting decision* per problem.

Each case uses the same skeleton: **Requirements → Estimation → API → Data model → High-level → Deep dive → Bottlenecks/failure → Trade-off recap.** I'll compress the boilerplate and spend the words on the interesting part.

---

## 0. Session plan

| Block | Time | System | Key idea |
|------|------|--------|----------|
| A | 30 min | Distributed unique ID generator | Snowflake vs ranges vs UUID |
| B | 45 min | Rate limiter | Token bucket, distributed, Redis+Lua |
| C | 30 min | TinyURL / URL shortener | KV + cache + ID encoding |
| D | 25 min | Pastebin | Blob store + metadata + expiry |
| E | 50 min | Web crawler | BFS frontier, politeness, dedup, scale |
| F | 40 min | Notification system | Multi-channel fan-out, dedup, prefs |
| — | 20 min | Exercises |

---

## A. Distributed Unique ID Generator

**Why:** every system needs unique ids (tweets, orders, messages) that are unique across shards, ideally **sortable by time** (for range scans / feed ordering), generated **without a central bottleneck**.

**Options:**

| Approach | Unique | Time-sortable | Coordination | Notes |
|----------|:------:|:-------------:|--------------|-------|
| Auto-increment (single DB) | ✓ | ✓ | central SPOF/bottleneck | doesn't scale/shard |
| UUIDv4 (random 128-bit) | ✓ | ✗ | none | huge, random → bad index locality |
| UUIDv7 / ULID | ✓ | ✓ | none | time-prefixed, index-friendly — modern default |
| DB ticket server / ranges | ✓ | ✓-ish | pre-allocate ranges | each node grabs a block (e.g., 1000 ids) → O(1) local, no per-id coordination |
| **Snowflake** | ✓ | ✓ | minimal (just unique worker id) | 64-bit, the classic answer |

**Snowflake (64-bit) layout:** `[1 sign | 41 timestamp ms | 10 worker id | 12 sequence]`.
- **41 bits ms** ≈ 69 years from a custom epoch. **10 bits** = 1024 workers. **12 bits** = 4096 ids/ms/worker → ~4 M ids/s/worker. **Roughly time-sortable** (timestamp is the high bits).
- **Clock skew** is the gotcha: if a worker's clock goes backward, ids could collide/decrease → block until clock catches up, or use the last-seen timestamp; assign worker ids via ZooKeeper/etcd.

> **Principal-level signal:** "I'd use Snowflake-style ids (or UUIDv7) — time-sortable for feed ranges, no central allocator, only needs unique worker ids from ZooKeeper. The subtle risk is clock skew, which I'd handle by refusing to go backward." Pre-allocated DB ranges are a fine simpler alternative when an occasional gap is acceptable.

---

## B. Rate Limiter (a principal favorite)

**Requirements:** limit a client (user/IP/API key) to N requests per window; reject (HTTP 429) or throttle excess; must be **accurate, low-latency, distributed** (works across many app servers), and fail-open or fail-closed by policy.

**Algorithms:**

| Algorithm | Idea | Pros | Cons |
|-----------|------|------|------|
| **Fixed window** | count per calendar window (e.g., per minute) | trivial, low memory | **boundary burst**: 2× at window edges |
| **Sliding window log** | store timestamp of each request, count those in last T | exact | memory = #requests (expensive) |
| **Sliding window counter** | weighted blend of current + previous fixed window | smooth, cheap, near-exact | slight approximation |
| **Token bucket** | bucket of capacity B refilled at rate R; each request takes a token | allows bursts up to B, simple, standard | two params to tune |
| **Leaky bucket** | queue drains at fixed rate R | smooths output to constant rate | no bursts; queueing latency |

**Token bucket** is the usual pick: capacity `B` (burst) and refill `R` tokens/sec. Store `(tokens, last_refill_ts)` per key; on request, refill lazily (`tokens = min(B, tokens + (now−last)·R)`), then if `tokens ≥ 1` allow & decrement.

**Distributed implementation:** keep counters in **Redis** (shared across app servers). The refill+check must be **atomic** → a **Lua script** (single-threaded Redis executes it atomically) avoids races between read and write. Key per `(client, route)`; set TTL. For extreme scale, do a **local token bucket per node with a portion of the budget + periodic reconciliation** to avoid a Redis round-trip per request (slightly less precise, far faster).

```
request → app server → Redis EVAL(luaTokenBucket, key, B, R, now)
                         atomic: refill, check, decrement → allow/deny
                       (fail-open if Redis down? policy decision)
```

> **Principal-level signal:** discuss **where** to enforce (edge/gateway vs per-service), **fail-open vs fail-closed** when the limiter store is down, **per-key cardinality** (millions of keys → memory + sharding), and the **fixed-window boundary burst** problem → why you'd choose sliding-window-counter or token bucket. (Code-level token bucket appears in Class 17.)

---

## C. TinyURL / URL Shortener

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_TINYURL.md`](GOLD_STANDARD_MOCK_TINYURL.md)

**1. Requirements.** FR: shorten long URL → short code; redirect short → long; optional custom alias + expiry. NFR: redirect **very low latency** and **highly available** (read-dominated, on the critical path of a click); generation can be slightly slower; **read:write ≈ 100:1**.

**2. Estimation.** 100 M new URLs/month → ~40 writes/s avg. Reads at 100:1 → ~4,000 reads/s avg, peak ~10 K/s. Storage: 100 M/mo × 5 yr × 500 B ≈ **3 TB** → sharded KV; *redirect latency, not storage, is the constraint* → cache + CDN.

**3. API.**
```
POST /urls            { longUrl, customAlias?, ttl? } -> { shortCode }
GET  /{shortCode}     -> 301/302 redirect to longUrl
```

**4. Key generation (the interesting bit).**
- **Hash(longUrl) → base62** — collision risk; need check-and-retry.
- **Snowflake/counter + base62** — distributed unique ID (Class 07 §G). 62^7 ≈ **3.5 trillion** codes.
- **Pre-generated key pool** — Key-Generation-Service hands out unused 7-char keys → O(1) writes, collision-free.

**5. Data model.** `shortCode (PK) → {longUrl, createdAt, ttl, ownerId}`. Point lookup by code → **KV store**; writes need uniqueness on custom alias (check-and-set).

**6. Read path.**
```
        ┌─────┐   ┌──────────────┐   ┌────────┐
client ─┤ CDN ├──▶│ LB / Gateway ├──▶│ App svc│
        └─────┘   └──────────────┘   └───┬────┘
            cache redirects at edge      │ cache-aside
                                    ┌─────▼─────┐   miss   ┌──────────┐
                                    │  Redis    │────────▶ │ KV Store │
                                    └───────────┘          │ (sharded)│
                                                           └──────────┘
```

**7. Principal depth.**
- **301 vs 302:** 301 permanent (browser/CDN cache forever, hard to change destination); 302 temporary (forces server hit → enables click analytics). Pick based on product.
- **Viral link / stampede:** CDN + Redis absorb hot codes; single-flight on cache miss so one DB query repopulates.
- **Scale/failure:** shard by `shortCode` (consistent hashing); replicate shards; ID ranges pre-allocated per app node (no serial counter bottleneck).
- **Analytics extension:** async Kafka pipeline on redirect events — never block the redirect path.

---

## D. Pastebin

Like TinyURL but the payload is **large text/blobs**, not a URL.
- **Store the blob in object storage (S3)**, metadata in a DB/KV: `pasteId → {s3Key, expiry, visibility, owner}`. Don't put large blobs in the metadata DB.
- **Read path:** metadata lookup → fetch blob from S3 (or CDN for popular pastes). Cache hot pastes.
- **Expiry:** TTL on metadata + lifecycle policy on S3 to auto-delete; a background sweeper removes expired metadata.
- **Estimation:** if 10 M pastes/day × avg 10 KB = 100 GB/day → object store scales linearly; metadata is tiny.
- **Extras:** syntax highlighting (client-side), private/unlisted (capability URL with a random unguessable id), rate limit creation (abuse).

> **Principal-level signal:** the move is **separating metadata (small, queryable, in a DB/KV) from content (large, immutable, in blob store + CDN)** — the same pattern recurs in Dropbox, photo, and video systems.

---

## E. Web Crawler (rich design)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_CRAWLER.md`](GOLD_STANDARD_MOCK_CRAWLER.md)

**Requirements:** crawl billions of pages, refresh periodically, respect **robots.txt** + **politeness** (don't hammer a host), **deduplicate** URLs and content, be extensible (images, news), and recover from failure. Tunable freshness vs coverage.

**Estimation:** 1 B pages/month → ~400 pages/s avg, peak ~1–2 K/s; avg page 100 KB → ~100 TB ingest/month (store parsed text, not raw HTML, long-term); a URL frontier of billions of entries.

**Architecture:**
```
 Seed URLs → [URL Frontier] → [Fetcher pool] → [DNS resolver(cache)]
                  ▲                  │
                  │             [Content parser]
          (new URLs)│                │
        [URL extractor] ◀── [Dedup: URL seen? content hash?]
                  │                  │
            [URL filter/        [Storage: doc store +
             robots/normalize]   index pipeline → Kafka]
```

**Key components & decisions:**
- **URL Frontier:** the heart. A queue of URLs to crawl with **two goals: politeness** (one host's pages crawled by one worker, spaced out) and **priority** (important/fresh pages first). Implemented as **prioritizer → per-host queues → a politeness layer** that maps each host to a single FIFO with a delay. (Mercator design.)
- **Politeness:** obey `robots.txt` (cache it), add per-host crawl delay, limit concurrent connections per host.
- **DNS:** resolution is a bottleneck → **cache DNS** aggressively (it's a big fraction of latency).
- **Dedup:** URL canonicalization/normalization + a **"seen URLs" set** (billions of urls → a **Bloom filter** in front of a sharded store to cheaply skip already-seen). **Content dedup:** hash/fingerprint (e.g., **SimHash** for near-duplicate detection) to skip mirror/near-dup pages.
- **Storage:** raw → blob/HDFS; extracted text → search-index pipeline via Kafka.
- **Traps & limits:** spider traps (infinite calendars), set depth limits, URL length caps, per-domain page caps.
- **Scale/fault tolerance:** sharded, stateless fetchers; frontier persisted (Kafka/DB) so crashes don't lose work; checkpoints. **Freshness:** recrawl frequency by page change rate (adaptive).
- **BFS vs DFS:** BFS (queue) preferred — DFS can get stuck deep in one site; priority queue blends BFS with importance (PageRank-ish).

> **Principal-level signal:** the differentiators are **politeness via the frontier design**, **Bloom-filter URL dedup at billions scale**, **DNS caching as a real bottleneck**, and **near-duplicate content detection (SimHash)** — not just "fetch and parse."

---

## F. Notification System (multi-channel fan-out)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_NOTIFICATION.md`](GOLD_STANDARD_MOCK_NOTIFICATION.md)

**Requirements:** send notifications across **channels** (push/APNs+FCM, SMS, email, in-app) from many internal services; support **user preferences/opt-out**, **rate limiting** (don't spam), **deduplication**, **templating/personalization**, retries with **DLQ**, and analytics (delivered/opened). Tunable: best-effort (marketing) vs reliable (OTP/transactional).

**Architecture:**
```
 services → [Notification API] → [Kafka topic] → [Processor/Workers]
                                                      │
        ┌──────────── enrich ────────────────────────┤
   [Preference svc]  [Template svc]  [Rate limiter]  [Dedup store]
                                                      │ per channel
                  ┌─────────────┬───────────────┬─────┴─────┐
              [Push worker]  [SMS worker]   [Email worker] [In-app]
                  │ APNs/FCM      │ Twilio        │ SES        │
              [3rd-party gateways, with retry + DLQ + circuit breaker]
                                                      │
                                          [Delivery/analytics tracking]
```

**Key decisions:**
- **Async + queue (Kafka)** to decouple producers from delivery and absorb spikes; per-channel worker pools scale independently.
- **Preferences & opt-out** checked before send (legal: CAN-SPAM/TCPA/GDPR); quiet hours; channel routing/fallback (push fails → SMS).
- **Deduplication:** idempotency key per logical notification so retries / duplicate triggers don't double-send (dedup store with TTL).
- **Rate limiting / throttling** per user and per provider (provider quotas) — reuse the rate limiter from §B.
- **Reliability tiers:** transactional (OTP) → at-least-once + retries + priority queue; marketing → best-effort, heavily rate-limited, batched.
- **Third-party gateways** are flaky → **retries with backoff, circuit breaker, DLQ**; track provider health and failover between providers.
- **Fan-out scale:** a "celebrity broadcast to 100 M users" is a fan-out problem → batch + parallel workers + backpressure; precompute audience; rate-shape to provider limits.
- **Templating** centralizes content + localization; personalization via user data.

> **Principal-level signal:** notifications look easy but the hard parts are **idempotent dedup**, **preference/compliance gating**, **provider failure handling (circuit breaker + DLQ + failover)**, and **fan-out rate-shaping** to respect downstream quotas. Mention exactly the reliability tiering.

---

## Common pitfalls (across these systems)

1. Central auto-increment id as a hidden bottleneck/SPOF.
2. Fixed-window rate limiter → boundary burst (2× the limit).
3. Non-atomic read-modify-write in a distributed limiter (race) — use Redis Lua.
4. Storing large blobs (pastes, pages) in the metadata DB instead of object store.
5. Crawler that ignores politeness/robots → gets you IP-banned; no URL dedup → infinite loops.
6. Notification system with no idempotency → users get 5 copies on a retry storm.
7. Forgetting preference/compliance gating (legal landmine).
8. No DLQ/circuit breaker around flaky third-party gateways.

---

## Interview drill-down Q&A

1. **"Snowflake vs UUIDv4 for tweet ids?"** Snowflake: 64-bit, time-sortable (good index locality + feed ranges), no central allocator. UUIDv4: random → poor B-tree locality, larger, not sortable. UUIDv7 closes the gap.
2. **"Token bucket vs leaky bucket?"** Token bucket allows bursts up to capacity (good for APIs); leaky bucket enforces a constant output rate (smoothing, no bursts).
3. **"How do you make a distributed rate limiter accurate?"** Shared counter in Redis with an atomic Lua refill+check; per-key TTL; for scale, local buckets + reconciliation accepting slight imprecision.
4. **"301 vs 302 for a URL shortener?"** 301 permanent (cacheable, fast, but you lose per-click server hits → no analytics); 302 temporary (every click hits server → analytics, less cacheable).
5. **"How does a crawler stay polite?"** robots.txt (cached), per-host single-queue with crawl delay, capped concurrency per host — implemented in the URL frontier.
6. **"Dedup billions of URLs cheaply?"** Bloom filter in front of a sharded seen-set; canonicalize URLs first; content near-dup via SimHash fingerprints.
7. **"Why is DNS a crawler bottleneck?"** Each new host needs resolution (can be tens of ms); aggressive DNS caching is essential at hundreds of fetches/sec.
8. **"How do you avoid double-sending a notification on retry?"** Idempotency key per logical notification + dedup store with TTL; workers check-and-set before dispatch.
9. **"Push to 100 M users for a broadcast — how?"** Precompute audience, fan out via Kafka to parallel workers, rate-shape to provider quotas, batch, apply backpressure; tiered priority so transactional isn't starved.
10. **"Handle flaky SMS/email providers?"** Retries with exponential backoff + jitter, circuit breaker, DLQ after N attempts, multi-provider failover, track provider health.
11. **"Pastebin storage layout?"** Blob in S3 (+CDN for hot), metadata (id→s3key, expiry, visibility) in DB/KV; lifecycle policy for expiry.
12. **"Where should rate limiting live?"** As early as possible (edge/API gateway) to reject cheaply, plus per-service limits for internal protection; decide fail-open (availability) vs fail-closed (protection) for limiter outages.

---

## Practice exercises

1. Design a unique ID service for a 1000-shard order system needing time-sortable ids at 500 K ids/s with no central SPOF. Handle clock skew explicitly.
2. Implement (pseudocode + Redis Lua) a sliding-window-counter rate limiter and prove it avoids the fixed-window boundary burst.
3. Design a web crawler frontier that crawls 2000 pages/s while never exceeding 1 req/s per host and prioritizing news sites. Show the queue structure.
4. Design a notification platform that must deliver OTPs in <5 s (reliable) and marketing blasts to 50 M users (best-effort) on shared infrastructure. How do you isolate them?
5. Extend TinyURL with per-link real-time click analytics without slowing redirects. (Hint: 302 + async Kafka pipeline.)

---

## Further reading

- Alex Xu, *System Design Interview Vol 1* — URL shortener, rate limiter, unique id, web crawler, notification chapters.
- Twitter Snowflake design; ULID/UUIDv7 specs.
- "Mercator: A Scalable, Extensible Web Crawler"; Google's crawler/indexing papers.
- "Scaling your API with rate limiters" (Stripe engineering blog).
- Bloom filter & SimHash references (Broder, Charikar).

---

## Graded Interview Exercise Addendum

Use this after the practice exercises. Treat it as the deliverable for a timed mock, not as extra reading.

### Timed exercise

45 minutes. Produce the smallest complete answer that preserves the core invariant of this module.

### Expected artifacts

- Scope and non-goals.
- Requirements and constraints.
- Back-of-the-envelope estimate or complexity analysis.
- API, class model, or operation contract.
- Data model and ownership boundaries.
- Architecture or object interaction diagram.
- Bottleneck table.
- Failure-mode table.
- Observability, test, or validation plan.
- Trade-off recap with one explicit alternative rejected.

### Passing criteria

- The main invariant is stated explicitly.
- The design handles the happy path and at least two realistic failures.
- The API/data model/class model is concrete enough to implement.
- The answer has one clear trade-off, not a list of technologies.
- The candidate can cut scope if interrupted.

### Strong-hire criteria

- Quantifies the design or complexity before optimizing.
- Defends a decision under pushback.
- Names migration, rollback, cost, security, or operability where relevant.
- Identifies what changes at 10x scale or stricter correctness.
- Includes a recovery plan for a wrong first answer.

### Red flags

- Starts drawing components before clarifying the invariant.
- Uses a tool, pattern, queue, cache, or consensus without explaining why.
- Ignores failure modes, testing, and observability.
- Gives a memorized answer that does not adapt to the prompt.
- Cannot explain what to cut in a shorter interview.

### Model answer outline

1. One-sentence framing.
2. Requirements and non-goals.
3. Estimate or complexity bound.
4. Core design.
5. Deep dive into the hardest mechanism.
6. Failure/operability plan.
7. Trade-off recap and alternative rejected.
