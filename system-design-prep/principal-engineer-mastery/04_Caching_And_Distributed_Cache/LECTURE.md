# Class 04 — Caching Strategies & Designing a Distributed Cache

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: caching is the highest-leverage tool in system design and the source of the most subtle bugs (staleness, stampede, hot keys). You must reason about *which* pattern, *what* consistency you give up, and be able to **design a distributed cache end-to-end** — a classic principal question.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 20 min | Why & where caches live (the hierarchy) |
| B | 40 min | Caching patterns (cache-aside, read/write-through, write-back, write-around, refresh-ahead) |
| C | 30 min | Eviction policies |
| D | 35 min | Consistency: invalidation, stampede, hot keys |
| E | 30 min | Redis vs Memcached |
| F | 50 min | **Design a distributed cache** (full walkthrough) |
| G | 15 min | Operability: warming, tiers, metrics, anti-patterns |
| — | 20 min | Exercises |

---

## A. The caching hierarchy

A cache trades **memory + staleness risk** for **latency + backend offload**. Recall the latency numbers (Class 01): RAM ~100 ns, same-DC RTT ~0.5 ms, cross-region ~150 ms, DB query ~1–10 ms. Each cache layer intercepts before the slower one.

```
Browser cache (0 RTT)
  └▶ CDN / edge cache (~10 ms, near user)
       └▶ API gateway / reverse-proxy cache
            └▶ App-local in-process cache (~100 ns–µs, e.g. Caffeine/Guava)
                 └▶ Distributed cache cluster (~0.5 ms, Redis/Memcached)
                      └▶ Database buffer pool (in-DB)
                           └▶ Disk / source of truth (~ms)
```

- **Client/browser:** HTTP caching headers (Class 02). Zero network for hits.
- **CDN/edge:** static + cacheable dynamic, near the user.
- **In-process (L1):** fastest (no network), but per-instance → duplicated, small, and **inconsistent across nodes** (each has its own copy).
- **Distributed (L2):** shared across all app nodes, larger, one source of cached truth, costs a network hop.
- **DB buffer pool:** the DB's own page cache.

**L1+L2 tiering** is common: tiny per-node L1 for ultra-hot keys (cuts network + protects L2 from hot-key storms) backed by a shared L2.

---

## B. Caching patterns

### Cache-aside (lazy loading) — the default

App is responsible for the cache. On read: check cache → **hit** returns; **miss** → load from DB, **populate cache**, return. On write: write DB, then **invalidate** (or update) the cache key.

```
read:  get(k) → miss → db.read(k) → cache.set(k,v,ttl) → return v
write: db.write(k,v) → cache.delete(k)
```
- ✅ Only requested data is cached (memory-efficient); cache failure ≠ outage (just slower); resilient.
- ❌ First request per key is a miss (cold); **stale window** if DB updated and invalidation races; the classic **race**: reader loads old value and writes it to cache *after* a concurrent writer invalidated → stale entry. Mitigate with short TTL, versioned keys, or write-through.

### Read-through

App talks **only to the cache**; the cache library/provider loads from the DB on a miss (loader function). Cleaner app code; cache owns the read path. Same cold-miss and staleness characteristics as cache-aside; logic is centralized.

### Write-through

Write goes to the cache **and** synchronously to the DB before acking. Cache always consistent with DB; reads after write are warm. ❌ Higher write latency (two writes); caches data that may never be read (memory waste) unless combined with TTL/write-around.

### Write-back / write-behind

Write to cache, ack immediately, **flush to DB asynchronously** (batched). ✅ Very fast writes, absorbs spikes, batches DB I/O. ❌ **Data loss risk** if cache node dies before flush → needs replication/durability; complexity. Used where write throughput dominates and small loss windows are tolerable (counters, metrics) — *not* for money.

### Write-around

Writes go **straight to the DB**, bypassing the cache; cache populated only on read (cache-aside read). ✅ Avoids caching write-once-read-never data (good for bulk imports/logs). ❌ Recently written data is a cache miss on first read.

### Refresh-ahead

Proactively refresh **soon-to-expire, frequently-accessed** keys *before* they expire, so hot keys never incur a user-facing miss. ✅ Hides latency for predictable hot data. ❌ Wasted refreshes for keys that won't be re-read; needs access prediction.

| Pattern | Read latency | Write latency | Consistency | Loss risk | Use |
|---------|-------------|---------------|-------------|-----------|-----|
| Cache-aside | miss penalty | low | eventual (invalidate) | none | general default |
| Read-through | miss penalty | n/a | eventual | none | centralized read logic |
| Write-through | warm | high (2 writes) | strong-ish | none | read-after-write heavy |
| Write-back | warm | very low | weak | **yes** | write-heavy, tolerant |
| Write-around | miss on new | low | eventual | none | write-once-read-rarely |
| Refresh-ahead | low (hot) | n/a | eventual | none | predictable hot keys |

> **Principal-level signal:** pick the pattern from the **read/write ratio and consistency tolerance**, and *always* state the failure mode. "Read-heavy with rare updates → cache-aside + TTL + invalidate-on-write. Write-heavy counters where small loss is OK → write-back with replication." Never say "add a cache" without the pattern and its staleness story.

---

## C. Eviction policies

When the cache is full, what to evict?

| Policy | Evicts | Pro / Con |
|--------|--------|-----------|
| **LRU** | Least Recently Used | Great for temporal locality; classic; fooled by a big scan flushing the working set |
| **LFU** | Least Frequently Used | Keeps long-term-popular keys; needs aging or it ossifies on old-popular keys |
| **FIFO** | Oldest inserted | Simple; ignores access — usually worse than LRU |
| **MRU** | Most Recently Used | Niche (when most-recent won't be reused soon) |
| **Random** | Random key | O(1), surprisingly OK; Redis `allkeys-random` |
| **TTL/expiry** | Past time-to-live | Bounds staleness; combine with the above |
| **ARC** | Adaptive (recency+frequency) | Self-tuning balance of LRU/LFU; patented (less common) |
| **W-TinyLFU** | Admission + frequency sketch | State-of-the-art (Caffeine): a frequency *sketch* + small admission window beats LRU on hit ratio at low memory |

- **Admission vs eviction:** W-TinyLFU asks "is this new key *worth* admitting over the victim?" using a frequency estimate — prevents one-hit scans from polluting the cache. (Implementation of LRU/LFU is built in Class 17.)
- **Redis policies:** `noeviction`, `allkeys-lru`, `volatile-lru`, `allkeys-lfu`, `volatile-ttl`, etc. (volatile-* only consider keys with a TTL).

---

## D. Consistency — the hard part

### Invalidation strategies

- **TTL (time-based):** simplest; bounds staleness to the TTL. Pick TTL from how stale you can tolerate vs hit-ratio (shorter TTL = fresher but more misses). Add **jitter** so keys don't all expire together.
- **Explicit invalidation on write:** delete (preferred) or update the key when the source changes. **Delete-don't-update** avoids caching a value the writer computed wrong/racily; next read repopulates.
- **Versioned keys:** include a version/etag in the key (`user:42:v7`); a write bumps the version → old entries become unreachable and age out. No coordinated delete needed; great across many nodes/regions.
- **Write-invalidate vs write-update:** invalidate (cheap, next read repopulates) vs update (warm but risks racing/stale writes).

> "There are only two hard things in CS: cache invalidation and naming things." Treat invalidation as a first-class design concern, not an afterthought.

### The dual-write / stale-cache race

Cache-aside read and a concurrent write can interleave so a **stale value gets written into the cache after the invalidation**. Mitigations: short TTL as a backstop; **delete (not set) on write**; versioned keys; or **write-through**; or read-through with single-flight loading. For strong needs, invalidate via the **CDC/outbox** stream so the source-of-truth change deterministically purges the cache.

### Cache stampede / thundering herd

A hot key expires (or a cold start) → thousands of concurrent misses hammer the DB simultaneously → DB melts. Mitigations:
1. **Request coalescing / single-flight:** only **one** request recomputes; others wait for the result (per-key lock/promise). The single most important fix.
2. **Probabilistic early expiration (XFetch):** each reader randomly refreshes *slightly before* expiry with probability rising as TTL nears → recompute happens once, ahead of the cliff, by one lucky request.
3. **TTL jitter:** randomize expiry so keys don't expire in lockstep.
4. **Stale-while-revalidate:** serve the stale value while one async task refreshes it.
5. **Lock + backfill:** acquire a short distributed lock to repopulate; others read stale or wait briefly.

### Hot-key problem

One key (a celebrity, a viral item) gets a disproportionate share of traffic → its single shard/node saturates even though the cluster is fine on average.
- **Mitigations:** **L1 local cache** for ultra-hot keys (absorbs reads without hitting L2); **replicate hot keys** across multiple cache nodes and read from a random replica; **key splitting** (`item:123#0..N` shards a counter, sum on read); detect hot keys via sampling and promote them. **Hot *partition*** in writes is the dual problem (Class 03).

---

## E. Redis vs Memcached

| | Redis | Memcached |
|--|-------|-----------|
| Data types | Strings, hashes, lists, sets, sorted sets, bitmaps, HLL, streams, geo | Strings/blobs only |
| Threading | Mostly single-threaded core (predictable, no lock contention); I/O threads in 6+ | Multi-threaded (scales on multicore for simple GET/SET) |
| Persistence | RDB snapshots + AOF log (durable-ish) | None (pure cache) |
| Replication/HA | Replicas + **Sentinel** (failover) + **Cluster** (sharding, 16384 hash slots) | Client-side sharding only |
| Extras | Pub/Sub, **Lua scripting** (atomic), transactions (MULTI/EXEC), TTL, pipelines, streams, **distributed locks** (Redlock — controversial) | Simple, fast, lean |
| Best for | Rich structures, leaderboards (sorted sets), rate limiters, queues, when you need persistence/HA | Pure, simple, multi-threaded object cache at max simplicity |

- **Redis single-threaded** means one slow command (e.g., `KEYS *`, big `SUNION`) blocks everything → avoid O(N) commands on big collections; use `SCAN`.
- **Redis Cluster** shards keys across 16384 slots over nodes (clients redirected via `MOVED`/`ASK`); replicas per shard for HA. **Sentinel** handles failover for non-clustered setups.
- **Pipelining** batches commands to cut RTTs; **Lua** gives atomic read-modify-write (used for token-bucket rate limiters, Class 07/17).

> **Principal-level signal:** "Memcached if I want a dumb, multi-threaded, horizontally-sharded object cache and nothing else. Redis when I need data structures (sorted sets for leaderboards/rate limits), persistence, replication/HA, or atomic Lua ops — accepting the single-threaded hot-command caveat."

---

## F. Design a Distributed Cache (full walkthrough)

A canonical principal-level prompt. Build a Redis/Memcached-class system.

**1. Requirements.**
- FR: `GET(key)`, `PUT(key, value, ttl)`, `DELETE(key)`. Optional: atomic incr, TTL, eviction.
- NFR: **sub-millisecond p99**, **high availability**, **horizontal scalability** to TBs and millions of ops/s, tunable consistency (cache → eventual is usually fine), fault-tolerant to node loss.

**2. Estimation.** Target 1 M ops/s, 1 TB hot set, avg value 1 KB. One node holds ~64–256 GB RAM and ~100–200 K ops/s → need **~10–16 nodes** for capacity + replicas, across ≥3 AZs. Network: 1 M × 1 KB = **1 GB/s ≈ 8 Gbps** — fits with multiple nodes.

**3. API & client.** Thin smart client (like the memcached/Redis client) that knows the topology and routes each key to the right node. Or a proxy tier (Twemproxy/Envoy) for dumb clients.

**4. Partitioning.** **Consistent hashing with virtual nodes** (Class 02): `node = ring.lookup(hash(key))`. Adding/removing a node moves only ~1/N of keys → minimal miss storm. Vnodes smooth load and support heterogeneous nodes.

**5. Replication & HA.** Each shard = **1 primary + R replicas** (e.g., R=1 or 2) on **different AZs**. Writes to primary, async-replicate to replicas. On primary failure, a replica is **promoted** (via a coordination service / gossip-elected). Reads can hit replicas (eventual) or primary (fresher).

**6. Consistency.** Cache → favor **AP**: serve possibly-stale on partition, converge later. For stricter needs, route reads to primary. TTL bounds staleness. No cross-shard transactions (keep it simple).

**7. Eviction.** Per-node **LRU/LFU/W-TinyLFU** + TTL when memory is full (Class 17 implements LRU/LFU). Track memory pressure and evict before OOM.

**8. Membership & failure detection.** **Gossip protocol** (SWIM-style) so nodes learn the cluster view + detect dead peers via heartbeats/phi-accrual (Class 05). On membership change, the ring updates and ~1/N keys remap; **hinted handoff** can temporarily hold writes for a down node.

**9. Hot keys.** Detect via sampling; **replicate hot keys to extra nodes** and/or push to a client **L1** cache; **split** hot counters.

**10. Observability.** Hit ratio, eviction rate, p99 latency, memory usage, ops/s per node, replication lag, hot-key list. (Hit ratio is *the* number — a falling hit ratio silently shifts load to the DB.)

```
        smart client (knows ring)
              │ hash(key) → vnode → shard
   ┌──────────┼───────────────┐
 Shard A     Shard B         Shard C        ... consistent-hash ring (vnodes)
 P  R1 R2    P  R1 R2        P  R1 R2        (primary + replicas across AZs)
   │ gossip ⇄  gossip ⇄  gossip   (membership + failure detection)
```

**Trade-off recap (the wrap):** "Consistent hashing for minimal-movement scaling; primary+replica per shard across AZs for HA; gossip for membership; AP/eventual because it's a cache; LRU+TTL eviction; and explicit hot-key handling because average load hides the tail. With more time: persistence (AOF) for warm restarts and a proxy tier for thin clients."

---

## G. Operability

- **Cache warming:** pre-load hot keys after a deploy/restart (cold cache = DB stampede). Replay recent keys or use persistence (Redis RDB/AOF) to restart warm.
- **Multi-tier (L1+L2):** discussed above — protects L2 and the DB from hot keys.
- **Negative caching:** cache "not found" results (short TTL) to stop repeated misses for non-existent keys from hammering the DB (a common DoS vector / penetration). Use a **Bloom filter** in front to reject keys that definitely don't exist.
- **Anti-pattern — cache as a database:** relying on the cache as the source of truth (no backing store) → data loss on eviction/restart. The cache must be reconstructable from the DB.
- **Metrics to alert on:** hit ratio drop, eviction-rate spike, memory near limit, replication lag, p99 latency.

---

## Common pitfalls

1. "Add a cache" with no pattern, TTL, or invalidation story.
2. No stampede protection → a hot key expiry takes down the DB.
3. Ignoring hot keys because *average* load looks fine.
4. Updating (not deleting) on write → stale races.
5. Treating the cache as durable storage.
6. `hash % N` routing → mass miss on scaling (use consistent hashing).
7. Running O(N) commands on a single-threaded Redis → blocks the world.
8. No negative caching / Bloom filter → cache-penetration misses flood the DB.
9. **Redlock for distributed mutual exclusion** without fencing tokens — TTL locks don't survive GC pauses or clock skew; use consensus (etcd/ZK) + fencing tokens on the protected resource (see PRINCIPAL_DEEPDIVE Q10).

---

## Interview drill-down Q&A

1. **"Cache-aside vs write-through — when each?"** Cache-aside for read-heavy with tolerable staleness (memory-efficient, resilient). Write-through when you need read-after-write freshness and can pay the double-write latency.
2. **"A hot key just expired and the DB is melting. Why and fix?"** Cache stampede — thousands of simultaneous misses. Fix: single-flight/request coalescing, probabilistic early expiration, TTL jitter, stale-while-revalidate.
3. **"One celebrity key saturates a shard. Mitigate?"** Replicate the hot key across nodes + read random replica; add an L1 local cache; split the key; detect via sampling.
4. **"How do you invalidate caches across many app servers consistently?"** Versioned keys or a CDC/pub-sub invalidation stream from the source of truth; delete-don't-update; TTL backstop.
5. **"Why delete instead of update the cache on a write?"** Updating risks writing a stale/racy value; deleting lets the next read repopulate from the source of truth.
6. **"Redis vs Memcached for a leaderboard?"** Redis — sorted sets (`ZADD`/`ZRANGE`) give O(log n) ranked queries; Memcached can't.
7. **"Eviction policy for a scan-heavy workload that pollutes LRU?"** LFU or W-TinyLFU (admission control) so a one-time scan doesn't evict the long-term working set.
8. **"How does adding a cache node not cause a full miss storm?"** Consistent hashing + vnodes move only ~1/N keys; warm gradually; some misses are unavoidable but bounded.
9. **"Where would you cache for a global read-heavy API?"** Multi-layer: CDN/edge for cacheable responses, distributed Redis for computed/DB-backed data, optional per-node L1 for ultra-hot keys.
10. **"What's negative caching and why?"** Cache misses/not-founds (short TTL) + a Bloom filter to stop repeated lookups for non-existent keys from hammering the DB (cache penetration).
11. **"Write-back cache — main risk and mitigation?"** Data loss if the node dies before async flush; mitigate with replication, a WAL, bounded flush windows; never for money.
12. **"How do you measure cache effectiveness?"** Hit ratio (primary), eviction rate, p99 latency, memory utilization; a falling hit ratio silently overloads the backend.

---

## Practice exercises

1. Design caching for a product-detail page (price, inventory, reviews) where price must be near-fresh, reviews can be minutes stale, and inventory must be accurate at checkout. Pick a pattern + TTL + invalidation per field.
2. Your hit ratio dropped from 95% to 70% after a deploy and DB load tripled. List five plausible causes and how you'd confirm each.
3. Implement (pseudocode) request coalescing + probabilistic early expiration for a hot key. Show the timeline that proves no stampede.
4. Extend the distributed-cache design to support **atomic counters** (likes) that can be hot. How do you shard, replicate, and read them?
5. Compare serving a 99%-cacheable feed via (a) CDN-only, (b) Redis-only, (c) L1+L2+CDN. Give hit-ratio, latency, and cost reasoning.

---

## Further reading

- DDIA, Kleppmann — caching/consistency threads (Ch. 5, 9, 11).
- Redis docs: Cluster, Sentinel, eviction policies, Lua; Memcached internals.
- Caffeine (W-TinyLFU) design notes; "TinyLFU: A Highly Efficient Cache Admission Policy" paper.
- Facebook "Scaling Memcache at Facebook" (NSDI 2013) — the canonical large-scale caching paper (leases, regions, stampede control).
- "XFetch / Optimal Probabilistic Cache Stampede Prevention" (Vattani et al.).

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
