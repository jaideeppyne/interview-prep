# Flawed to Strong — Foundational HLD Case Studies

Use these drills after reading the mock. Each weak answer is a quote interviewers actually hear; the pushback is what they say next.

---

## Drill 1: TinyURL storage math — silent 10× slip

**Weak answer:**

> 10M links/day × 200 bytes ≈ 2 GB/day, so 5 years is about 1 TB total.

**Why it fails:**

2 GB/day × 365 × 5 ≈ **3.7 TB raw**, ×3 replication ≈ **11 TB** — not 1 TB. A one-line arithmetic error in the warm-up signals weak estimation discipline and undersizes DB/shard planning.

**Interviewer pushback:**

> You said 1 TB. I count 2 GB/day over five years with replication. Which number do you trust for shard count?

**Strong repair:**

Show each step: 10M × 200B = 2 GB/day → ×365 × 5 = 3.65 TB → ×3 repl ≈ **11 TB**. Add index overhead (~20–30%). State "comfortably sharded KV" with explicit node count at 2TB/disk.

**One-sentence lesson:**

Storage estimates must survive replication and retention multiplication on the whiteboard.

---

## Drill 2: Snowflake truncated to 7 chars

**Weak answer:**

> We'll use a standard 64-bit Snowflake ID and base62-encode it to 7 characters.

**Why it fails:**

A full 64-bit Snowflake encodes to **~11 base62 chars**. Truncating to 7 **discards ~22 bits** — pigeonhole principle reintroduces **collisions** and destroys the no-collision guarantee you wanted.

**Interviewer pushback:**

> 7 chars is 62⁷ ≈ 2⁴¹.7 of space. Your Snowflake is 64 bits. Where do the other 22 bits go?

**Strong repair:**

Either accept **11-char codes**, or design a **41-bit layout** (e.g., 10-bit machine + 31-bit counter from etcd-leased blocks) that fits 7 chars exactly. DB uniqueness constraint remains backstop. Call out truncation as an explicit trap.

**One-sentence lesson:**

Code length is a bit-budget constraint — truncating a Snowflake is how you accidentally re-buy collisions.

---

## Drill 3: Hash-of-URL ignoring collision tail latency

**Weak answer:**

> Hash the long URL to MD5, take 7 base62 chars — simple, no coordination.

**Why it fails:**

Collisions exist at 7 chars (low but nonzero). You need **read-before-write** to detect, salted retry on collision — **extra DB round trips that spike under load**, exactly when QPS is highest. Deduping identical URLs adds complexity.

**Interviewer pushback:**

> Traffic spikes to 10K writes/sec. Two URLs collide. Walk me through the write path latency.

**Strong repair:**

Compare three strategies: hash-and-check (collision tail), KGS pre-allocated pool (ops overhead, O(1) write), Snowflake/leased-block (coordination at boot only). Pick leased-block for deterministic O(1) writes at global scale.

**One-sentence lesson:**

Hash-and-check is simple until the collision retry storm hits at peak — that's when tail latency pages you.

---

## Drill 4: "Just store short code → long URL in a DB"

**Weak answer:**

> TinyURL is a KV lookup — short code to long URL in a database.

**Why it fails:**

Misses **read:write asymmetry** (~50:1+), **viral single-key stampede** (1M redirects/min to one code), **302 vs 301** (analytics/revocability), **cache hierarchy** (CDN → Redis → DB), abuse, and async analytics off hot path.

**Interviewer pushback:**

> One link goes viral on TV — 17K QPS to a single short code. Your DB has 5K read IOPS. Now what?

**Strong repair:**

Three-tier read path: CDN edge → regional Redis with **single-flight coalescing** → DB. 302 redirect (preserve analytics). Async Kafka click pipeline. Vanity URLs on separate uniqueness path.

**One-sentence lesson:**

TinyURL is a read-path and hot-key problem disguised as a simple KV write.

---

## Drill 5: ID collision "won't happen"

**Weak answer:**

> With 3.5 trillion codes, collision probability is basically zero — we don't need a uniqueness check.

**Why it fails:**

Probability is low at steady state but **handling collisions is mandatory** for hash-based schemes. For counter/Snowflake schemes, **clock skew** and **machine-id collision** are the real 3am failures, not birthday-paradox math.

**Interviewer pushback:**

> Two API servers boot with the same machine ID after a network partition. What happens to your "collision-free" IDs?

**Strong repair:**

Snowflake failure modes: **clock backward jump** (refuse to generate until caught up), **worker-id lease** from ZooKeeper/etcd with fencing. Uniqueness constraint in DB as backstop. Monitor duplicate-key rate.

**One-sentence lesson:**

Collision math is table stakes — clock skew and worker-id assignment are the Snowflake failures that actually page.

---

## Drill 6: 301 redirect for analytics product

**Weak answer:**

> Use 301 Moved Permanently — it's faster because browsers cache the redirect.

**Why it fails:**

301 lets browsers/CDNs **cache the redirect target permanently** — you lose click analytics on repeat visits and can't revoke/update the mapping. For a product whose business model is analytics, 301 is the wrong default.

**Interviewer pushback:**

> Marketing needs per-click referrer and geo. User visits the same short link 50 times. How many analytics events with 301?

**Strong repair:**

**302 Found** (or 307) — every visit hits your edge, enabling logging. Async Kafka pipeline off hot path (<1ms). Trade: slightly more edge load vs full observability and revocability.

**One-sentence lesson:**

301 vs 302 is a product contract — analytics and revocability favor 302 even at higher edge QPS.

---

## Drill 7: Rate limiter — Redis counter with expiry

**Weak answer:**

> Rate limiting is a Redis counter with TTL — done.

**Why it fails:**

Fixed windows create **boundary bursts** (2× allowed at window edge). Single Redis is SPOF; fail-open vs fail-closed undefined. Distributed race without atomicity overcounts.

**Interviewer pushback:**

> User sends 100 requests at 0:59 and 100 at 1:00. Limit is 100/minute. Allowed?

**Strong repair:**

Compare fixed / sliding / token bucket. Atomic **Lua script** or Redis Cell. Local token cache + central sync for scale. **Fail-closed** on auth/payment; **fail-open** on analytics — per-endpoint policy.

**One-sentence lesson:**

Rate limiting is an algorithm and a failure-mode choice — a naked counter leaks double the limit at window edges.

---

## Drill 8: Crawler — "queue URLs and fetch"

**Weak answer:**

> Put seeds in a queue, workers fetch pages, extract links, repeat.

**Why it fails:**

Misses **politeness** (per-host rate), **robots.txt**, URL **canonicalization** (duplicates), **DNS bottleneck**, **crawler traps** (infinite calendars), **content dedupe** (SimHash), freshness/priority.

**Interviewer pushback:**

> One site has a calendar with infinite `?day=+1` links. Your queue grows 1M URLs/hour. Politeness?

**Strong repair:**

Frontier partitioned by **host/domain** with per-host politeness queues. Canonicalize URLs. Bloom filter for seen URLs; SimHash for near-duplicate content. DNS cache. Recrawl priority by PageRank/freshness. Trap detection (max depth per pattern).

**One-sentence lesson:**

A crawler is a distributed scheduler with ethics constraints — unbounded queues without politeness is a DDoS tool.