# Principal Deep-Dive: Foundational Case Studies (L6/L7)

> ID generation, rate limiter, URL shortener, pastebin, web crawler, notification system.
> Everyone solves the happy path. This document is the hard 30 minutes *after* the happy path.

---

## The 60-Second Whiteboard Script (per system)

- **Distributed ID generator.** "I'll do Snowflake-style 64-bit IDs: 41-bit ms timestamp + 10-bit worker + 12-bit sequence. The ONE interesting decision is **worker-id assignment and clock-skew handling** — without those the scheme silently produces duplicate or non-monotonic IDs, and that's the failure that pages you at 3am."
- **Rate limiter.** "Token bucket per key. The ONE interesting decision is **where the counter lives** — a Redis round-trip per request is correct but adds 1ms+ and caps throughput; I'll push a local bucket to the edge and reconcile asynchronously, trading exactness for latency and availability."
- **URL shortener.** "Base62 over a 7-char keyspace (62^7 ≈ 3.5T). The ONE interesting decision is **key generation strategy** — a pre-allocated Key Generation Service vs hash-and-check — because collision handling under hashing degrades write latency exactly when you're hottest."
- **Pastebin.** "Same key plane as the shortener, but the ONE interesting decision is **metadata vs blob separation** — paste bodies go to object storage (S3) with metadata in a KV store, so a 10MB paste never bloats your hot index and TTL expiry is cheap."
- **Web crawler.** "BFS over a URL frontier. The ONE interesting decision is **the frontier design** — politeness (per-host rate limiting) and prioritization are *properties of the queue*, not afterthoughts; get the frontier wrong and you either DoS hosts or crawl junk."
- **Notification system.** "Fan-out pipeline: ingest → dedup → channel router → provider. The ONE interesting decision is **idempotency + reliability tiering** — OTPs must be delivered exactly-once-ish within seconds; marketing can be dropped/delayed. One pipeline, two SLAs."

---

## Killer Follow-Up Questions & Model Answers

**1. Snowflake — how do you handle clock skew / clock moving backward?**
NTP can step the wall clock backward; if `now_ms < last_ms` you'd reissue timestamps and risk duplicate IDs. Defense: store `lastTimestamp` per generator. If `now < last` by a *small* delta (≤ a few ms), **spin-wait** until `now >= last`. If the regression is large (e.g., >10s — a real correction or VM pause), **refuse to issue IDs and alarm** rather than emit unsafe IDs. Better still: drive the timestamp from a monotonic source and only sync the *offset* to wall-clock. Run NTP in slew mode (`-x`), never step, on ID hosts.

**2. Snowflake — how is the 10-bit worker ID assigned without collisions?**
10 bits = 1024 workers. Static config files don't survive autoscaling. Use a **coordination service**: on boot the node takes an ephemeral ZooKeeper/etcd lease on a worker-id from a pool; the lease auto-releases on crash so the id is reclaimable. Persist the chosen id locally so a fast restart reuses it (avoids the timestamp-rewind window). For >1024 nodes, partition by datacenter (5 bits dc + 5 bits worker) or shrink sequence bits. Twitter's original used ZK; Instagram pushed id-gen into Postgres with a per-shard logical id baked into the id instead.

**3. Distributed rate limiter — Redis round-trip kills latency. How do you keep accuracy?**
Pure central Redis = exact but +0.5–2ms/req and a throughput ceiling at the Redis shard. Use **local token buckets at each edge node** sized to `globalLimit / N` nodes, with **async reconciliation**: nodes periodically (every 100ms–1s) report consumption to a central tally and pull back a corrected allocation. Accuracy is bounded by the reconciliation interval × traffic skew. For hard limits, keep central Redis but use **atomic Lua scripts** so check-and-decrement is one round-trip, and shard keys by `userId` to spread load. The honest trade: local = available + fast + slightly leaky; central = exact + slower + a SPOF.

**4. Rate limiter — store (Redis) goes down. Fail open or fail closed?**
Depends on what the limiter *protects*. **Fail open** for limiters protecting UX/cost (general API throttling) — better to serve extra traffic than to hard-down the product. **Fail closed** for limiters protecting *safety/security* (login attempts, payment, OTP request) — an attacker who can knock over Redis must not get unlimited tries. Principal answer: make it a **per-rule policy**, default open with a **local fallback bucket** (degraded but still limiting) so an outage doesn't mean *zero* enforcement. Always emit a metric on fallback so you know you're flying blind.

**5. Fixed window lets a 2× burst across the boundary. Why sliding-window-counter, not sliding log?**
Fixed window (limit N/min) allows N at 00:59 and N at 01:00 → 2N in 2 seconds. Sliding **log** (timestamp per request) is exact but O(N) memory per key — death at scale. **Sliding-window-counter** approximates: `count = curWindowCount + prevWindowCount × (overlap fraction)`. At 30s into the current minute with prev=80, cur=20, limit=100 → `20 + 80×0.5 = 60 ≤ 100`, allowed. Two counters per key, O(1) memory, error bounded by assuming uniform distribution in the previous window (Cloudflare measured <0.003% error at scale). That's the sweet spot.

**6. URL shortener — 301 or 302 redirect?**
**301 (permanent)**: browsers and proxies cache it, so subsequent hits *never reach your server* — minimal load, but **you lose click analytics** and can't change/disable the link later (the cache is poisoned). **302 (found/temporary)**: every click hits your server → full analytics, revocability, A/B targeting — at the cost of serving every redirect. Principal call: use **302** if click tracking or link expiry is a product requirement (it usually is for a shortener business — that's the monetization), use 301 only for pure vanity redirects where infra cost dominates. You can also 302 + log async to a stream (Kafka) to keep the redirect path <5ms.

**7. URL shortener — Key Generation Service vs hash-the-URL?**
Hashing (MD5/SHA → base62, take 7 chars) has **collisions**: two URLs → same key. You must read-before-write to detect, and on collision append a salt and retry — extra DB round-trips that spike under load, and it's hard to dedupe identical URLs cleanly. **KGS**: a service pre-generates random unused keys into a table, hands them out in blocks (e.g., 1000 at a time) to app servers. No collisions ever, O(1) write, no read-before-write. Cost: KGS is a component to run/secure and you must handle the used/unused flag transactionally (or two tables) and the edge case of a server dying with an unused block (acceptable leakage of a few thousand keys from a 3.5T space).

**8. Crawler — how does the frontier enforce politeness?**
Politeness = never hammer one host; respect `robots.txt` crawl-delay. Mercator-style frontier: a **front-queue set** prioritizes by importance, a **back-queue set** maps **one queue per host**, and a **min-heap of (nextFetchTime, hostQueue)** gates when each host's next URL is eligible. A worker pulls the earliest-eligible host, fetches, then pushes `now + delay` back into the heap. This decouples *priority* (front) from *politeness* (back) so you crawl important pages first without ever exceeding per-host rate. Per-host queues also localize the effect of one slow/huge host.

**9. Crawler — dedup at billions of URLs? And near-duplicate pages?**
A hash-set of seen URLs at 10^10 URLs × ~tens of bytes won't fit in memory. Use a **Bloom filter**: ~10 bits/element for ~1% FP → ~12 GB for 10B URLs, sharded by host hash. False positives mean you *skip* a new URL (acceptable rarity); never false-negative (never recrawl). For **content near-duplicates** (same article, different URL/ads), Bloom on URL doesn't help — compute **SimHash** (64-bit fingerprint) of the page's token shingles; pages within a small **Hamming distance** (e.g., ≤3 bits) are near-dups. Google used SimHash precisely for this at web scale. Index fingerprints in bands for fast Hamming lookup.

**10. Crawler — why is DNS the surprise bottleneck and how do you fix it?**
Each new host needs a DNS resolution; synchronous resolution can take 10s–100s of ms and the OS resolver is often *single-threaded/serialized*, so at thousands of fetches/sec DNS becomes the wall. Fixes: run a **custom async DNS resolver** with a large **local cache honoring TTLs** (but cap TTL so you re-resolve), pre-warm DNS for queued hosts, and pool resolution across a **dedicated DNS thread pool / local caching resolver (e.g., unbound)**. Mercator explicitly called out DNS as a bottleneck and added caching + async resolution. Combine with per-host queueing so you resolve once per host, not once per URL.

**11. Notification system — how do you guarantee idempotency / no duplicate sends?**
At-least-once delivery (retries, redeliveries from the queue) means the same notification can be processed twice. Require a client-supplied (or derived) **idempotency key** = `hash(userId + templateId + dedupeWindow)` or an explicit event id. Before sending, **claim the key** in a fast store (Redis `SET key NX EX ttl`) — if the claim fails, it's a dup, drop it. Persist a `sent` record keyed by idempotency key for the audit window. This converts at-least-once transport into effectively-once *delivery*. For OTP specifically, also dedupe on "active OTP exists for user" so a double-tap doesn't send two codes.

**12. Notification — fan-out spikes blow past provider quotas. How do you rate-shape?**
A campaign to 10M users generated in seconds will exceed e.g. SendGrid/Twilio per-second quotas → mass rejections. Put a **per-provider, per-channel token-bucket rate limiter** *in front of the egress workers*, sized to the provider's contracted rate (e.g., 100 SMS/s). Workers pull from the queue only as fast as tokens permit → the queue absorbs the burst (back-pressure), smoothing 10M over minutes/hours. Add **priority lanes** so OTP tokens are never starved by a marketing blast sharing the same provider. Track per-provider 429s and dynamically throttle down on rejection.

**13. Notification — multi-provider failover: how do you structure it?**
Each channel has primary + secondary providers (Twilio → fallback Plivo). Wrap each provider client in a **circuit breaker**: after an error-rate threshold it trips → traffic instantly routes to the secondary, with periodic half-open probes to recover. Messages that fail all providers (or are non-retryable, e.g., invalid number) go to a **Dead Letter Queue** for inspection/manual replay, not infinite retry. Retries use **exponential backoff + jitter** and a max-attempt cap. This gives you: fast failover (breaker), bounded retries (backoff cap), and zero silent loss (DLQ).

**14. Notification — reliability tiering: OTP vs marketing in one system?**
Don't build two systems; build **one pipeline with QoS classes**. OTP = Tier-0: dedicated high-priority queue, synchronous-ish path, lowest-latency provider, fail-closed, full retry + paging on miss. Marketing = Tier-2: bulk queue, heavily rate-shaped, droppable under load, best-effort, no paging. Implement via separate queues/topics per tier with **weighted consumers** and per-tier rate limits, so a marketing surge can *never* delay an OTP. The interview signal: you recognize that "deliverability" is not one SLA but a spectrum you encode in priority + retry + failure policy.

**15. ID generator — why not just use UUIDv4?**
UUIDv4 is trivially distributed (no coordination) and collision-safe (122 random bits), but it's **128-bit** (2× storage, 2× index size) and **non-monotonic** — random UUIDs as a primary key **destroy B-tree insert locality** (page splits everywhere, terrible write throughput on InnoDB). Snowflake's time-ordered 64-bit ids keep inserts append-mostly and sort by creation time for free. If you don't need ordering and want zero coordination, **UUIDv7** (time-ordered UUID, 2024+) is the modern compromise. State the trade: coordination-free vs index-friendly vs size.

**16. Pastebin/shortener — how do you expire and reclaim keys at TTL?**
Don't scan the table for expired rows (full-table scans at scale). Options: (a) store TTL, lazily check on read and 404 if expired, plus a **background sweeper** partitioned by expiry-time bucket; (b) lean on the store's native TTL (DynamoDB TTL, Redis EXPIRE) for automatic eviction. For the shortener, **don't reclaim keys into the active pool immediately** — recycling a key can resurrect a stale/malicious link for a user who bookmarked it; keep a tombstone window. The blob (S3) and metadata (KV) must expire *together* — orphaned S3 objects are a silent cost leak; use S3 lifecycle rules keyed to the same TTL.

---

## Interviewer Pushback → Your Defense

1. **"Just use a database auto-increment for IDs."** → Single point of contention and a SPOF; cross-shard you get duplicates. A ticket-server with two MySQL set to offset 1/step 2 (Flickr) works but caps at the DB and is awkward to scale past 2 shards. Snowflake/UUIDv7 removes the coordination on the hot path.

2. **"Your local-bucket rate limiter isn't exact."** → Correct, and that's intentional. Exactness costs a synchronous central round-trip and a throughput ceiling. For 99% of API throttling, "approximately N, fast and available" beats "exactly N, slow and fragile." I gate the *security-critical* limits centrally and approximate the rest.

3. **"302 means every click hits you — that won't scale."** → A 302 redirect is a ~5ms cache-served response; at 100:1 read/write a CDN/edge KV (the mapping is immutable) absorbs it, and analytics ride an async Kafka log off the hot path. The revenue from click analytics dwarfs the marginal compute. 301 throws away the product.

4. **"Hashing URLs is simpler than running a KGS."** → Until your first collision under load, when read-before-write + salted retry adds tail latency exactly when QPS peaks. KGS makes writes O(1) and deterministic. Simplicity that fails at the tail isn't simpler.

5. **"Bloom filter false positives mean you'll skip real pages."** → Yes, ~1% of *truly new* URLs get skipped — acceptable for web coverage, and tunable (more bits → fewer FPs). The alternative, an exact in-memory set at 10B entries, doesn't fit. I'd shard the filter and, for high-value hosts, back it with an exact store.

6. **"Why not send notifications synchronously?"** → Synchronous send couples your API latency to a flaky third-party provider and gives you no buffer for rate-shaping or retries. The queue is what lets you absorb a 10M fan-out, fail over providers, and back-pressure to quota. Sync is fine only for the OTP fast-lane, and even there with a tight timeout + async fallback.

7. **"Your crawler will get banned."** → That's why politeness is *in the frontier*, not a config flag — per-host queues + crawl-delay heap mean we structurally cannot exceed a host's rate. We also honor robots.txt, set a real User-Agent with contact info, and back off on 429/503.

8. **"Just store paste bodies in the database."** → A 10MB body in your metadata KV bloats the hot index, wrecks cache hit-rate, and makes TTL deletes expensive. Blob in S3, pointer in KV: index stays small, reads are CDN-cacheable, lifecycle handles expiry. The DB should index, not warehouse.

9. **Graceful-degradation pushback: "Redis for the limiter is down — now what?"** → Per-rule fail policy (open for throttling, closed for auth), a node-local fallback bucket so enforcement degrades rather than vanishes, and a loud metric. The system gets *less accurate*, never *unprotected* on safety rules and never *hard-down* on UX rules.

---

## L5 vs L7 Answer Deltas

1. **IDs.** L5: "Use Snowflake, 64 bits." L7: names clock-rewind and worker-id reclamation as the *actual* failure modes, picks a coordination service with leases, and discusses UUIDv7 as the coordination-free alternative with index trade-offs.
2. **Rate limiter.** L5: "Token bucket in Redis." L7: locates the counter (edge vs central), quantifies the latency/accuracy trade, and sets *per-rule* fail-open/closed policy tied to what each limit protects.
3. **Shortener.** L5: "Hash the URL to base62." L7: chooses KGS to kill collision tail-latency, picks 302 to preserve the analytics business model, and pushes the immutable mapping to edge cache.
4. **Crawler.** L5: "BFS with a visited set." L7: makes politeness/priority a *property of the frontier*, calls DNS the hidden bottleneck, and adds SimHash for near-dup beyond URL Bloom dedup.
5. **Notifications.** L5: "Queue + workers + providers." L7: encodes reliability tiers as QoS classes, makes idempotency a claim-key invariant, and rate-shapes egress to provider quotas with circuit breakers + DLQ.
6. **Failure framing.** L5 designs the happy path. L7 leads with "here's what pages you: clock skew, store outage, provider quota, host banning" and designs *those* first.
7. **Cost/scale numbers.** L5 says "it scales." L7 puts numbers on it: 12 GB Bloom for 10B URLs, 3.5T keyspace lasting decades at write rate, 10M fan-out smoothed over X minutes at 100 msg/s.

---

## Numerical Drills (worked)

**1. Snowflake bit budget & throughput.**
Layout: 1 sign + 41 ts + 10 worker + 12 sequence = 64 bits.
- 41 bits of ms = 2^41 ms = 2.2×10^12 ms ≈ **69.7 years** from a custom epoch.
- 12-bit sequence = 4096 ids per ms **per worker** → 4.096M ids/sec/worker.
- 10-bit worker = 1024 workers → **4.096M × 1024 ≈ 4.19 billion ids/sec** cluster-wide. Far beyond any real need; you'd reallocate bits (more ts years, fewer workers) before hitting this.

**2. Rate-limiter key cardinality & memory.**
100M users, per-user limit, sliding-window-counter = 2 counters/key.
- Per key: ~16 B value + ~50 B key/overhead in Redis ≈ ~70–100 B. Say **100 B/key**.
- 100M keys × 100 B = **10 GB**. Fits across a small Redis cluster (3–4 shards of 4–8 GB). Add per-IP and per-API-route limiters and you're at tens of GB → confirms you *shard by key* and *expire idle keys* (TTL = window) to keep cardinality bounded to *active* users, not all 100M.

**3. Crawler fetch rate vs DNS.**
Target: 1 billion pages / month = 10^9 / (30×86400 s) ≈ **386 pages/sec** sustained (≈1000+/s at peak).
- If DNS resolution is 50 ms and serialized on one resolver thread → max **20 resolutions/sec** — a 19× shortfall. Bottleneck confirmed.
- Fix: cache hits (per-host, not per-URL) cut resolutions by the avg pages/host (say 50) → 386/50 ≈ **8 new-host resolutions/sec**, trivially served. Plus an async resolver pool (100 threads) handles cold bursts. Lesson: per-host queueing + DNS cache turns a 19× deficit into headroom.

**4. Notification fan-out to 100M.**
Marketing blast, 100M recipients, email provider quota 5000 msg/s.
- Raw drain time = 100M / 5000 = **20,000 s ≈ 5.6 hours** on one provider lane. Acceptable for marketing; queue holds the backlog.
- Add 4 providers (5000/s each) = 20,000/s → **5,000 s ≈ 1.4 hours**.
- Queue depth at ingest if produced in 60 s: ~100M enqueued, drained at 20k/s → peak depth ≈ 100M. Sizing: at ~1 KB/msg metadata, **~100 GB of queued payload** → store payload by reference (id only in queue, body in store) so the queue holds 100M × ~50 B = **5 GB**, not 100 GB. And the OTP lane stays on a *separate* provider/queue so none of this 1.4 h backlog touches it.

---

## Curveballs & "Extend the Design"

1. **Add per-link click analytics to the shortener.** Switch redirects to 302, emit a click event (linkId, ts, geo, UA, referrer) to Kafka off the hot path, aggregate in a stream processor → time-series store; serve dashboards from rollups. Hot redirect stays <5ms; analytics is async and lossy-tolerant.
2. **Global (cross-region) rate limits.** Pure local buckets can't enforce a global cap. Use a central tally with **async reconciliation** per region, or accept eventual-consistency and over-provision the global limit by the reconciliation slack. For hard global caps (e.g., spend), a single authoritative counter shard with Lua atomic decrement, accepting the cross-region latency for that one critical limit.
3. **Recrawl freshness.** Don't recrawl uniformly. Estimate per-page **change rate** (track diffs over fetches), schedule recrawl frequency ∝ change rate and page importance (PageRank), and use HTTP **conditional GET (If-Modified-Since / ETag)** so unchanged pages cost a 304, not a full fetch.
4. **Custom/vanity short URLs.** User picks the alias → must check uniqueness against both KGS-issued and reserved aliases; a separate namespace or a uniqueness index on the alias, with a profanity/abuse filter. Reject on collision rather than silently mangle.
5. **Notification user preferences / quiet hours / unsubscribe.** A preference service consulted in the router: channel opt-outs, per-category subscriptions, timezone-aware quiet hours (defer, don't drop, non-urgent), and a global suppression list checked before *every* send (legal requirement for marketing).
6. **Make the rate limiter return Retry-After.** Token bucket can compute time-to-refill: `(tokensNeeded - available) / refillRate`. Return `429 + Retry-After: <seconds>` and `X-RateLimit-Remaining/Reset` headers so well-behaved clients back off instead of hammering.
7. **Crawler must handle JS-rendered pages.** Static fetch misses SPA content. Add a separate **headless-render lane** (Puppeteer pool) — expensive, so route only pages flagged as JS-heavy (low static content ratio) to it; keep the cheap static fetcher as the default to protect throughput.

---

## Instant Red Flags

- **"Auto-increment PK across shards."** → Duplicates/contention. Use Snowflake/UUIDv7 or a ticket server with offset+step. *Fix:* name the coordination strategy.
- **"Fixed-window rate limit, done."** → Ignores the 2× boundary burst. *Fix:* sliding-window-counter, state the error bound.
- **"301 redirect"** when the product needs analytics → silently kills tracking and revocability. *Fix:* 302 + async logging.
- **"Hash the URL, ignore collisions."** → Collisions exist at 7 chars; read-before-write tail latency. *Fix:* KGS or explicit salted-retry plan.
- **"In-memory visited set"** for a web-scale crawler → won't fit. *Fix:* sharded Bloom filter + SimHash for near-dups.
- **No DNS discussion** in a crawler → you missed the real bottleneck. *Fix:* per-host queue + caching async resolver.
- **"Send notifications synchronously / fan-out in a tight loop."** → Couples to provider, blows quotas, no retries. *Fix:* queue + rate-shaping + back-pressure.
- **No idempotency key** on notifications → duplicate OTPs/charges on retry. *Fix:* claim-key dedup (`SET NX EX`).
- **"Retry forever on provider failure."** → retry storm, no recovery. *Fix:* exponential backoff + jitter + max-attempts + DLQ + circuit breaker.
- **Treating all notifications as one SLA.** → marketing surge starves OTP. *Fix:* QoS tiers / priority queues.
- **Storing paste blobs in the metadata DB.** → index bloat, expensive TTL. *Fix:* S3 blob + KV pointer, joint lifecycle.

---

## Memorize-Cold Cheat Sheet

**Snowflake 64-bit layout**
```
| 1 sign | 41 timestamp(ms) | 10 worker(5 dc + 5 node) | 12 sequence |
69.7 yrs/epoch   1024 workers   4096 ids/ms/worker → 4.19B ids/s cluster
Rules: monotonic ts (slew NTP, no step); spin-wait small rewind, alarm on big; lease worker-id via etcd/ZK.
```

**Rate-limit algorithms**
| Algorithm | Memory/key | Burst-correct? | Notes |
|---|---|---|---|
| Fixed window | O(1) (1 counter) | No (2× boundary) | simplest, leaky at edges |
| Sliding log | O(N) timestamps | Exact | precise, memory-killer |
| Sliding-window-counter | O(1) (2 counters) | ~Yes (<0.01% err) | **default** |
| Token bucket | O(1) (tokens+ts) | Allows bursts ≤ bucket | smooth, gives Retry-After |
| Leaky bucket | O(1) (queue/level) | Smooths output | constant egress rate |

**Base62 math (shortener)**
```
charset = [A-Za-z0-9] = 62 ; key length 7 → 62^7 ≈ 3.52 × 10^12 keys
62^6 ≈ 56.8B (too few) ; 62^7 ≈ 3.5T (decades at millions/day) → use 7
KGS pre-generates keys (no collisions, O(1) write) > hash-and-check
Redirect: 302 for analytics/revocation ; 301 only for pure vanity
```

**Crawler frontier (Mercator)**
```
Front queues = PRIORITY (by importance/PageRank)
Back queues  = POLITENESS (1 queue per host)
Min-heap of (nextFetchTime, hostQueue) gates per-host rate (crawl-delay)
Dedup: sharded Bloom filter (~10 bits/url, ~12GB @ 10B, ~1% FP, never false-neg)
Near-dup: SimHash 64-bit, Hamming distance ≤ 3
DNS: per-host cache (honor TTL) + async resolver pool — the hidden bottleneck
Freshness: recrawl ∝ change-rate × importance; conditional GET (ETag/304)
```

**Notification pipeline**
```
Ingest → Dedup(idempotency key: SET NX EX) → Preferences/Suppression
       → Channel Router → per-provider rate-shaper (token bucket = quota)
       → Provider client [circuit breaker → secondary] → success
                                              ↘ fail → backoff+jitter (capped) → DLQ
QoS tiers: OTP(T0: priority queue, fail-closed, paged) | Txn(T1) | Marketing(T2: droppable)
Delivery: at-least-once transport + idempotency = effectively-once
```
