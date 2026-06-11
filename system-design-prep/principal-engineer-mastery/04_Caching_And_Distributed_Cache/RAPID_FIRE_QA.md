# Caching & Distributed Cache — Rapid-Fire Q&A
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff (L6/L7) interview flashcard bank. Dense, specific, above-standard. ~110 Q&A pairs.

---

## Caching Fundamentals & Hierarchy

**Q [must]:** Why does caching work at all — what statistical property makes it effective?
**A:** Access locality: temporal (recently accessed items are accessed again soon) and spatial (nearby items get accessed together). Real workloads are Zipfian, so a small hot set serves most requests, making a small cache hit a large fraction of traffic.

**Q [must]:** Walk the caching hierarchy from CPU to a distributed system.
**A:** CPU registers → L1/L2/L3 caches → main memory → OS page cache → application in-process cache → distributed cache (Redis/Memcached) → CDN/edge → origin database. Latency grows ~10-100x per level outward; capacity grows inversely.

**Q [must]:** What is the single most important metric for a cache and how do you reason about it?
**A:** Hit ratio. Effective latency ≈ hit_ratio × cache_latency + (1 − hit_ratio) × miss_penalty. A drop from 95% to 90% can double backend load because miss traffic = (1 − hit_ratio) × total.

**Q [must]:** Why is the "miss penalty" the number that actually sizes your backend?
**A:** Backend QPS = total_QPS × miss_ratio. A 99% hit ratio at 1M QPS still sends 10K QPS to the DB; halving the miss ratio to 0.5% halves DB load. Capacity planning is driven by misses, not hits.

**Q [must]:** What is the difference between a cold, warm, and hot cache?
**A:** Cold: empty, every request misses (e.g., after deploy/restart). Warm: partially populated, hit ratio climbing. Hot: steady-state at target hit ratio. Cold-cache thundering herd on the backend is a top operational risk.

**Q [must]:** Local (in-process) cache vs remote (distributed) cache — core tradeoff?
**A:** Local: nanosecond access, no network, but bounded by host RAM, not shared, and hard to invalidate consistently across hosts. Remote: shared, larger, consistent view, but adds network RTT and a network dependency.

**Q [must]:** When would you deliberately choose a near-cache (two-tier: local + remote)?
**A:** Ultra-hot keys where even Redis RTT dominates, or to absorb hot-key load that would melt a single shard. Tradeoff: per-host staleness window equal to local TTL, and invalidation complexity.

**Q [must]:** What is working set size and why must you measure it before sizing a cache?
**A:** The set of distinct keys accessed within a time window. If cache capacity < working set, you thrash (constant eviction churn) and the hit ratio collapses regardless of policy. Size to comfortably exceed the hot working set.

**Q [must]:** How do you decide TTL value as a principal engineer, not by guessing?
**A:** TTL trades staleness tolerance against backend load. Derive from data mutation rate, business freshness SLA, and miss cost. Short TTL = fresher + more load; long TTL = staler + less load. Add jitter to prevent synchronized expiry.

---

## Caching Patterns: Read Paths

**Q [must]:** Describe cache-aside (lazy loading) precisely.
**A:** App checks cache; on hit returns it; on miss reads DB, populates cache, returns. The application owns cache logic; the cache is a dumb store. Only requested data is ever cached.

**Q [must]:** Three drawbacks of cache-aside.
**A:** (1) Every miss pays DB latency + a populate write. (2) Cold-start herd on misses. (3) Cache and DB can drift because the app must remember to invalidate on every write path — easy to miss one.

**Q [must]:** Describe read-through caching and how it differs from cache-aside.
**A:** App always asks the cache; the cache itself loads from the DB on a miss via a provider/loader. Logic lives in the cache layer, not the app — cleaner, but couples the cache to your data model and needs a pluggable loader.

**Q [must]:** Cache-aside vs read-through — when pick which?
**A:** Cache-aside for flexibility and heterogeneous data with custom load logic per call site. Read-through when you want centralized, uniform loading and to keep app code thin (common with caching libraries/frameworks).

**Q [must]:** What is refresh-ahead caching and what problem does it solve?
**A:** The cache proactively reloads popular entries before they expire (e.g., when an entry is accessed within X% of its TTL). Eliminates the latency spike of a synchronous miss-reload for hot keys at the cost of speculative refreshes.

**Q [must]:** What is the failure mode of refresh-ahead and who should use it?
**A:** It wastes work refreshing keys that won't be re-read, and predicting "popular" is hard. Best for predictable, high-read hot keys where the latency of a reload would violate SLA. Otherwise it adds load with no benefit.

**Q [must]:** Why does cache-aside dominate in practice despite read-through being "cleaner"?
**A:** It's resilient — if the cache is down, the app falls back to the DB directly. It's explicit and debuggable, requires no special cache-side loader, and works across polyglot storage. Read-through hides failures and couples layers.

---

## Caching Patterns: Write Paths

**Q [must]:** Describe write-through caching.
**A:** Writes go to the cache and the backing store synchronously in one logical operation before acknowledging. Cache is always consistent with the DB on the write path; reads after write are fresh.

**Q [must]:** Cost of write-through?
**A:** Every write pays both cache and DB latency, and you cache data that may never be read (write amplification). Good when read-after-write freshness matters; bad for write-heavy, rarely-read data.

**Q [must]:** Describe write-back (write-behind) caching.
**A:** Writes go to the cache and are acknowledged immediately; the cache asynchronously flushes to the DB (batched/coalesced). Lowest write latency and absorbs write bursts.

**Q [must]:** The dangerous failure mode of write-back?
**A:** Data loss — if the cache node dies before flushing, unpersisted writes vanish. Requires durability (replication, AOF/WAL) and careful ordering. Also makes the DB temporarily stale vs the cache.

**Q [must]:** Where is write-back genuinely worth the risk?
**A:** High write throughput with coalescable updates (counters, metrics, last-seen timestamps, leaderboards) where occasional loss is tolerable and batching dramatically cuts DB load. Often paired with durable WAL to bound loss.

**Q [must]:** Describe write-around caching and its purpose.
**A:** Writes go straight to the DB, bypassing the cache; data is only cached later on a read miss. Prevents flooding the cache with write-once/read-never data, keeping the cache hot set relevant.

**Q [must]:** Write-around's downside?
**A:** A read immediately after a write misses (the data was never cached), paying full DB latency. Bad for read-after-write workloads; good for bulk/import writes that won't be read soon.

**Q [must]:** Combine the patterns: a write-heavy ingest pipeline whose data is read rarely — which read+write combo?
**A:** Write-around (don't pollute cache) + cache-aside on the read path (cache on demand). This keeps the cache populated only with genuinely re-read keys.

**Q [must]:** Combine: a read-after-write user profile edit that must show fresh immediately — which combo?
**A:** Write-through (or update cache + DB transactionally) so the subsequent read hits fresh data, avoiding the write-around miss. Alternatively cache-aside with explicit invalidation on write.

---

## Eviction Policies

**Q [must]:** Why do you even need an eviction policy?
**A:** Cache capacity is finite; when full, something must go to admit new entries. The policy approximates "evict what's least likely to be reused soon" — Bélády's optimal is unimplementable (needs the future), so we use heuristics.

**Q [must]:** How does LRU work and what's its weakness?
**A:** Evicts the least-recently-used entry, typically via a doubly-linked list + hash map (O(1) move-to-front/evict). Weakness: a one-time scan of many keys (sequential scan / batch job) evicts the hot set — scan pollution.

**Q [must]:** How does LFU work and its weaknesses?
**A:** Evicts the least-frequently-used by access count. Weakness: stale popularity — an item hot long ago keeps a high count and resists eviction ("cache pollution by history"). Needs aging/decay to forget old frequency.

**Q [must]:** What is LRU-K and the problem it addresses?
**A:** Tracks the time of the K-th most recent access (e.g., LRU-2) and evicts by the oldest K-th reference. It distinguishes truly hot keys from one-hit scans, mitigating LRU scan pollution.

**Q [must]:** What is segmented LRU (SLRU)?
**A:** Two segments: probationary and protected. New items enter probationary; on a second hit they're promoted to protected. Eviction drains probationary first. Resists scan pollution by requiring re-access to gain residency.

**Q [must]:** Explain W-TinyLFU and why it's state of the art.
**A:** Admission-controlled cache: a frequency sketch (Count-Min Sketch with aging) decides whether a candidate is accessed more often than the victim it would evict; a small LRU window absorbs bursts, and an SLRU main region holds the rest. Combines LFU's long-term accuracy with LRU's recency, at tiny memory cost.

**Q [must]:** Why does W-TinyLFU use a Count-Min Sketch instead of exact counters?
**A:** Exact per-key counters cost too much memory for millions of keys. CMS estimates frequency in fixed space with bounded overestimation, and periodic halving (aging) lets popularity decay so stale-hot items lose residency.

**Q [must]:** What is the admission window in W-TinyLFU and why does it matter?
**A:** A small LRU front-buffer (~1%) that admits all new items briefly, capturing short bursts and recency that a pure frequency filter would reject. Without it, brand-new hot items can't get in.

**Q [must]:** Which library popularized W-TinyLFU and what replaced what?
**A:** Caffeine (Java) — it superseded Guava Cache as the default high-performance local cache, typically delivering markedly higher hit ratios on real traces.

**Q [must]:** When is plain FIFO/random eviction acceptable?
**A:** When access is near-uniform (no strong locality) so policy barely matters, or when you need extreme simplicity/low overhead. Memcached's slab+LRU and Redis's approximated LRU/LFU exist because exact policies cost CPU/memory.

**Q [must]:** Why is Redis's LRU "approximate," and how is it tuned?
**A:** Exact LRU needs a global linked list; Redis instead samples N keys (maxmemory-samples, default 5) and evicts the best candidate among them, trading accuracy for memory/CPU. Higher samples → closer to true LRU.

**Q [must]:** What is TTL-based eviction vs capacity-based eviction and can they coexist?
**A:** TTL expires entries by age regardless of capacity (correctness/freshness); capacity eviction removes entries under memory pressure (LRU/LFU). They coexist: Redis maxmemory-policy can be volatile-lru (evict only keys with TTL) or allkeys-lru.

---

## Consistency & Invalidation

**Q [deep]:** Why is "there are only two hard things in CS: cache invalidation and naming" actually true?
**A:** A cached copy can silently diverge from the source of truth, and there's no general way to know a copy is stale without either a TTL bound or an explicit invalidation signal — both of which have race conditions and failure modes.

**Q [deep]:** Should you update the cache or invalidate (delete) it on a write? Why?
**A:** Prefer delete (invalidate). Updating the cache races with concurrent writers and can write a stale value; deletion forces the next read to repopulate from the source of truth, and is idempotent under retries.

**Q [deep]:** Walk through the classic cache-aside dual-write race that produces a stale cache forever.
**A:** Reader misses, reads old DB value V0; meanwhile writer updates DB to V1 and deletes cache; then the slow reader writes V0 into the cache. Cache now holds V0 indefinitely (until TTL). The interleave: read-DB → write-DB → invalidate → populate-stale.

**Q [deep]:** How do you mitigate the stale-populate race in cache-aside?
**A:** (1) Always set a TTL so staleness is bounded. (2) Delete-after-write plus a short delayed second delete (e.g., "delayed double delete"). (3) Versioned writes / CAS so a populate only succeeds if it carries the latest version. (4) Use a change-data-capture invalidation stream instead of app-driven deletes.

**Q [deep]:** What is "delayed double delete" and what race does it close?
**A:** After a DB write, delete the cache; then after a short delay (longer than a typical read), delete again. The second delete removes any stale value a slow concurrent reader populated between the DB write and the first delete.

**Q [deep]:** Why is write-through not automatically consistent across the system?
**A:** It keeps one cache node consistent with the DB, but with multiple cache replicas or near-caches the other copies are still stale until invalidated. Consistency is local to the write path, not global.

**Q [deep]:** How does CDC (e.g., Debezium reading the DB binlog) improve cache invalidation?
**A:** Invalidations are driven by committed DB changes, not by app code remembering to invalidate, so every write — including out-of-band ones — emits a consistent invalidation event. It decouples invalidation from the write path and eliminates "forgot to invalidate" bugs.

**Q [deep]:** What consistency model does a TTL cache actually give you?
**A:** Bounded staleness: any read is at most TTL old. It's not strong consistency and not even monotonic across nodes, but it's a simple, predictable bound that's often good enough.

**Q [deep]:** How do you invalidate across a fleet of in-process caches?
**A:** Publish invalidation events on a pub/sub bus (Redis pub/sub, Kafka, or a gossip channel) that each host subscribes to and applies to its local cache. Accept a small propagation delay and a fallback TTL for missed messages.

**Q [deep]:** Why can't you rely solely on pub/sub for cross-host invalidation?
**A:** Pub/sub is best-effort; a host that's down, partitioned, or restarting misses messages and keeps stale data forever. Always pair it with a TTL safety net so missed invalidations self-heal.

**Q [deep]:** What is read-your-own-writes consistency and how does caching break it?
**A:** A user should see their own update immediately. Caching breaks it if their write invalidates the DB but a read hits a stale cached copy (e.g., replica/cache lag). Fix: pin the writer to read fresh (skip cache or read primary) for a short window after their write.

**Q [deep]:** How do you handle cache consistency with DB read replicas (replication lag)?
**A:** A cache miss that reads a lagging replica caches stale data and pins it for the TTL. Either populate from the primary, or tag cached values with the replica's log position and validate, or bound TTL below acceptable staleness.

---

## Cache Stampede (Thundering Herd)

**Q [must]:** Define a cache stampede precisely.
**A:** When a popular key expires or is evicted, many concurrent requests miss simultaneously and all hit the backend to recompute the same value, overloading it — a self-inflicted DDoS at the moment of expiry.

**Q [must]:** What is the single most effective stampede mitigation and how does it work?
**A:** Request coalescing / single-flight: on a miss, exactly one request acquires a lock (or mutex) to recompute; others wait and reuse its result. Reduces N concurrent recomputes to 1.

**Q [must]:** Describe probabilistic early expiration (XFetch).
**A:** Each reader, as the key approaches TTL, recomputes with a probability that rises near expiry (using the recompute cost and a random factor): value re-fetched if now − delta·beta·ln(rand) ≥ expiry. One reader refreshes early; the herd never all hit at once.

**Q [must]:** How does adding jitter to TTLs prevent stampedes?
**A:** If many keys are populated at once (e.g., cache warm or daily batch) with identical TTL, they expire simultaneously → synchronized herd. Randomizing TTL (±10-20%) spreads expirations over time.

**Q [must]:** What's the lock-based stampede fix's own failure mode, and how do you guard it?
**A:** If the lock holder crashes mid-recompute, waiters block until the lock TTL expires (stall) or stampede on release. Guard with a short lock TTL, serve-stale-while-revalidate, and a timeout so waiters fall back to the old value or the DB.

**Q [must]:** Explain "stale-while-revalidate" for stampede control.
**A:** Keep two timestamps: a soft TTL (logical freshness) and a hard TTL (eviction). After soft TTL, serve the stale value immediately while one background task revalidates. Users never block on a miss; the backend sees one refresh, not a herd.

**Q [must]:** Cold-start stampede after a cache cluster restart — how do you handle it?
**A:** Pre-warm the cache from a snapshot or by replaying top keys, ramp traffic gradually (slow-start), enable request coalescing, and put a concurrency limiter / load shedder in front of the DB so misses degrade gracefully instead of melting it.

**Q [must]:** Why doesn't a longer TTL solve stampedes?
**A:** It only delays the herd; whenever that one hot key eventually expires or is evicted, the simultaneous-miss problem recurs. The fix is coalescing/early-refresh, not avoiding expiry.

---

## Hot Keys & Skew

**Q [must]:** What is a hot key and why is it dangerous in a sharded cache?
**A:** A single key (e.g., a celebrity's profile, a viral post) receiving a disproportionate share of traffic. Since a key maps to one shard, that shard's CPU/network saturates while others idle — sharding doesn't help a single key.

**Q [must]:** How do you detect hot keys in production?
**A:** Per-key request counters / heavy-hitter sketches (Count-Min/space-saving) at the proxy or client, Redis's hot-key sampling (redis-cli --hotkeys / MONITOR sampling), and skew alarms on per-shard QPS/CPU.

**Q [must]:** Primary techniques to mitigate a hot read key.
**A:** (1) Replicate the key across multiple nodes and randomize which replica a client reads. (2) Add a local near-cache so most reads never reach the shard. (3) Key-splitting: shard the value into N sub-keys read round-robin. (4) Promote to CDN/edge if cacheable.

**Q [must]:** Explain hot-key replication with key suffixing.
**A:** Store copies as key#0..key#N spread across shards; each client picks a random suffix on read. Read load divides by N+1 across shards. Tradeoff: writes must fan-out to all N copies and they can briefly diverge.

**Q [must]:** What new consistency problem does hot-key replication introduce and how is it bounded?
**A:** Replicas can diverge during a write fan-out window. Bound it with short TTLs on replicas, write-then-invalidate-all, or accept eventual consistency for read-mostly hot data (most hot keys are read-heavy, so this is usually fine).

**Q [must]:** A hot WRITE key (e.g., a global counter) — different problem, what do you do?
**A:** Replication doesn't help writes. Shard the counter into N sub-counters (each client increments a random one) and sum on read, or batch/coalesce increments in a write-back buffer and flush periodically. This is the "sharded counter" pattern.

**Q [must]:** How does consistent hashing relate to hot keys, and does it solve them?
**A:** Consistent hashing balances many keys across nodes and minimizes reshuffling when nodes change — but it cannot split the load of one key. Hot keys need replication/splitting on top of consistent hashing.

**Q [must]:** What are virtual nodes (vnodes) and which problem do they solve (and not solve)?
**A:** Each physical node owns many points on the hash ring, smoothing distribution and making rebalancing finer-grained when nodes join/leave. They fix lumpy key distribution, not single-key hot spots.

---

## Negative Caching & Edge Cases

**Q [curveball]:** What is negative caching and why is it essential?
**A:** Caching the fact that a key does NOT exist (or a query returned empty). Without it, lookups for nonexistent keys always miss the cache and hammer the DB — a vector for accidental or malicious load.

**Q [curveball]:** What is a cache penetration attack and how does negative caching plus Bloom filters defend?
**A:** An attacker requests keys that don't exist, so every request bypasses the cache to the DB. Defenses: cache the negative result with a short TTL, and front the cache with a Bloom filter that rejects definitely-absent keys before any lookup.

**Q [curveball]:** Risk of negative caching and how to bound it?
**A:** A key that later gets created stays "absent" until the negative entry expires (false-negative window). Use short negative TTLs and explicitly invalidate the negative entry on create/insert.

**Q [curveball]:** Why use a Bloom filter in front of a cache, and what's its key property?
**A:** It answers "is this key possibly present?" in O(1) tiny memory with no false negatives (only false positives). A definite "no" skips the cache+DB entirely. False positives just fall through to the normal lookup, so correctness is preserved.

**Q [curveball]:** What is cache avalanche and how is it distinct from stampede?
**A:** Avalanche = many different keys expire or the whole cache fails at once, dumping massive load on the DB (broader). Stampede = one hot key expiring. Avalanche fixes: TTL jitter, multi-tier caching, circuit breakers, and DB rate limiting.

**Q [curveball]:** How do you cache expensive aggregate queries that change constantly?
**A:** Cache with short TTL + stale-while-revalidate, or precompute via a materialized view / write-back counter updated incrementally, rather than recomputing the aggregate on every miss. Decouple read latency from recompute cost.

**Q [curveball]:** What's the danger of caching large objects (the "big key" problem)?
**A:** A single huge value (multi-MB) blocks the single-threaded Redis event loop during serialization/transfer, spikes network, and skews memory. Mitigate by splitting into smaller keys, compressing, or storing blobs in object storage with the cache holding a pointer.

**Q [curveball]:** What is the "thundering herd on a single big computed value" and the fix?
**A:** Many readers all trigger an expensive recompute of one value on expiry. Fix with single-flight recompute + serve-stale, and consider asynchronous background refresh so reads never trigger the compute synchronously.

---

## Redis vs Memcached

**Q [must]:** Core architectural difference between Redis and Memcached?
**A:** Memcached is a simple, multi-threaded, in-memory key→blob store. Redis is a (predominantly) single-threaded data-structure server with persistence, replication, pub/sub, scripting, and clustering. Redis does far more; Memcached does one thing leanly.

**Q [must]:** When would you actually pick Memcached over Redis in 2026?
**A:** Pure, simple object caching at very high throughput where multi-threaded scaling on a big box matters, you need nothing beyond get/set, and you want minimal operational surface. Its slab allocator also reduces fragmentation for uniform object sizes.

**Q [must]:** Why is Redis "single-threaded" and how does it still hit very high throughput?
**A:** The command-execution path is single-threaded to avoid locks and give atomic operations for free; it's CPU-bound on one core but in-memory ops are fast. Modern Redis offloads I/O (and some background tasks) to threads, and you scale via clustering/sharding across many instances.

**Q [must]:** What does Redis's single-threaded model mean for slow commands?
**A:** A single O(N) command (KEYS *, big SMEMBERS, large sort, huge-key delete) blocks all other clients head-of-line. Use SCAN over KEYS, UNLINK (async delete) for big keys, and avoid heavy operations on the hot path.

**Q [must]:** Compare memory efficiency: Redis vs Memcached.
**A:** Memcached's slab allocation is predictable but can waste memory across slab classes (internal fragmentation) for variable sizes. Redis uses jemalloc with specialized encodings (ziplist/listpack, intset) that are very compact for small collections but can fragment under churn.

**Q [must]:** Which Redis features make it more than a cache, relevant in a design?
**A:** Data structures (sorted sets for leaderboards/rate limiting, hashes, streams, HyperLogLog, bitmaps, geo), Lua scripting for atomic multi-step ops, pub/sub, persistence (RDB/AOF), and replication/Sentinel/Cluster for HA. These let one component serve cache + queue + rate-limit + leaderboard.

**Q [must]:** Redis persistence: RDB vs AOF tradeoffs.
**A:** RDB = periodic point-in-time snapshots: compact, fast restart, but loses writes since the last snapshot. AOF = append-only log of writes: more durable (configurable fsync), larger, slower restart. Many run both: AOF for durability, RDB for fast recovery.

**Q [must]:** Does enabling persistence make Redis a database you can trust as source of truth?
**A:** No — treat it as a cache or as a durable store only with eyes open. fsync-every-write hurts latency; default fsync-every-second can lose ~1s of writes on crash. For a true source of truth use a real database and let Redis cache it.

**Q [must]:** How does Redis Cluster shard data and what's the gotcha for multi-key ops?
**A:** 16384 hash slots distributed across masters; a key's slot = CRC16(key) mod 16384. Multi-key commands and transactions must touch keys in the same slot — use hash tags {user123} to co-locate related keys.

**Q [must]:** How does Memcached scale out, given it has no native clustering?
**A:** Client-side: the client library consistent-hashes keys across a list of independent Memcached nodes. There's no inter-node coordination, replication, or failover — a dead node simply loses its share of the cache (which repopulates).

---

## Designing a Distributed Cache (System Design)

**Q [must]:** Top-level requirements you'd nail down before designing a distributed cache.
**A:** Target QPS and read/write ratio, p99 latency SLA, dataset/working-set size, consistency/staleness tolerance, eviction policy, durability needs, availability target, and multi-region scope. These drive every later choice.

**Q [must]:** How do you partition data across cache nodes and why consistent hashing?
**A:** Hash keys onto a ring of nodes (with vnodes for balance). Consistent hashing means adding/removing a node only remaps ~1/N of keys instead of nearly all (as naive mod-N hashing would), minimizing the cold-miss storm during scaling.

**Q [must]:** Where does the sharding/routing logic live — client, proxy, or server?
**A:** Three models: smart client (lib computes the node), proxy (e.g., Twemproxy/Envoy/Redis Cluster proxy — simpler clients, extra hop), or server-side cluster gossip (Redis Cluster, clients redirected via MOVED/ASK). Tradeoff: client simplicity vs extra latency vs operational complexity.

**Q [must]:** How do you make a distributed cache highly available?
**A:** Replicate each shard (primary + replicas), use automated failover (Redis Sentinel / Cluster), spread replicas across racks/AZs, and have clients retry/failover. Accept that a cache miss after failover is survivable (fall back to DB).

**Q [must]:** Replication for a cache: synchronous or asynchronous?
**A:** Usually asynchronous — a cache prioritizes latency and can tolerate losing a few recent writes on failover (the DB is the source of truth). Sync replication adds latency for durability you typically don't need in a cache.

**Q [must]:** How do you size the cluster (number of nodes / memory)?
**A:** Memory = hot working set × (1 + overhead) × replication factor, plus headroom (keep ~25-30% free for fragmentation, COW on snapshots, and bursts). Node count = max(memory_need / per_node_RAM, throughput_need / per_node_QPS). Bound by the more constraining of memory or QPS.

**Q [must]:** How do clients find which node owns a key in your design?
**A:** They maintain a slot/ring map (fetched from the cluster and refreshed on topology change). On a stale map, the server replies with a redirect (MOVED for permanent, ASK for in-progress migration), and the client updates its map.

**Q [must]:** How do you add capacity (resharding) without a massive cold-cache storm?
**A:** Migrate slots gradually with consistent hashing/vnodes so only a fraction of keys move; use ASK redirection during migration; warm new nodes before cutover; and rate-limit the resulting backend misses. Never rehash everything at once.

**Q [must]:** How do you handle a node failure's effect on the backend?
**A:** Its keys are suddenly uncached → a miss burst on the DB. Mitigate with replicas (promote replica, no miss), request coalescing, DB concurrency limits/load shedding, and gradual traffic ramp as the replacement warms.

**Q [must]:** Multi-region caching: replicate or per-region caches?
**A:** Per-region caches close to users (low latency) with the DB as the source of truth, plus cross-region invalidation (CDC/pub-sub). Avoid synchronously replicating cache writes across regions — the latency kills it and the DB already authoritative.

**Q [must]:** How do you keep multi-region caches coherent after a write?
**A:** Emit invalidation events from the write region over a global stream (Kafka MirrorMaker / CDC) to all regions, each deleting the local entry. Accept a propagation-delay staleness window bounded by TTL.

**Q [must]:** What observability would you build into a distributed cache?
**A:** Hit/miss ratio (global and per-key-class), p50/p99/p999 latency, per-shard QPS/CPU/memory and skew, eviction and expiration rates, connection counts, replication lag, hot-key heavy-hitters, and error/timeout rates. Alarm on hit-ratio drops and shard skew.

**Q [must]:** Why is hit-ratio drop your top alarm, not latency?
**A:** A hit-ratio drop silently multiplies backend load and precedes cascading DB overload; latency often only spikes after the DB is already saturating. Hit ratio is the leading indicator.

**Q [must]:** How do you prevent the cache from being a single point of failure for the whole system?
**A:** Design the app to degrade to the DB on cache failure (cache-aside), put a circuit breaker + concurrency limiter in front of the DB so a cache outage doesn't melt it, and never make the cache the sole source of truth. Graceful degradation over hard dependency.

**Q [must]:** Should clients fail open or fail closed when the cache is unreachable?
**A:** Fail open to the DB but with a bulkhead — a strict concurrency limit and timeouts — so the fallback doesn't overload the DB. Unbounded fail-open turns a cache outage into a DB outage.

---

## Advanced / Edge Cases & Tradeoffs

**Q [curveball]:** What is cache pollution and which policies fight it?
**A:** Useful hot entries get evicted by a flood of one-time-access keys (scans, crawlers, batch jobs). Admission policies (W-TinyLFU), segmented LRU, and a separate scan-resistant pool fight it by requiring re-access before granting residency.

**Q [curveball]:** How do you cache paginated or query-result sets that share underlying rows?
**A:** Cache by query signature with short TTL, or cache individual entities and assemble pages from them so a single entity change invalidates one key, not every page. Pure result-set caching has a combinatorial invalidation problem.

**Q [curveball]:** What is the dogpile/serialization tradeoff in object caches?
**A:** Caching deserialized objects is fast to read but memory-heavy and language-coupled; caching serialized bytes is compact and portable but pays (de)serialization CPU per access. Choose based on access frequency vs object size and cross-language needs.

**Q [curveball]:** Why might you compress cache values, and the tradeoff?
**A:** Compression increases effective capacity and cuts network bytes (helps big values and bandwidth-bound shards) at the cost of CPU on read/write. Worth it for large, compressible, read-after-cache values; harmful for tiny hot keys.

**Q [curveball]:** How do you handle versioned data / schema changes in cache values?
**A:** Embed a version/schema tag in the value or in the key (e.g., v2:user:123) so a deploy that changes the format naturally misses old entries instead of deserializing them wrong. Bumping the key prefix is an instant, safe cache flush.

**Q [curveball]:** What's the safest way to flush/invalidate the whole cache on a bad-data incident?
**A:** Bump a global key-namespace version (prefix all keys with an epoch); incrementing the epoch instantly orphans all old keys (lazily evicted) without a blocking FLUSHALL that would stampede the backend. Then ramp traffic to warm gradually.

**Q [curveball]:** Why is FLUSHALL dangerous in production?
**A:** It instantly drops the entire hot set → 100% miss → full traffic hits the DB simultaneously (cold-cache avalanche). Prefer namespace versioning or gradual invalidation with backend protection.

**Q [curveball]:** What is the "cache as a queue / leaderboard / rate-limiter" anti-pattern risk?
**A:** Reusing one Redis cluster for cache + critical stateful workloads couples failure domains: a cache eviction or OOM can drop rate-limit counters or queue state. Isolate durable/critical state from evictable cache (separate instances or maxmemory-policy noeviction).

**Q [curveball]:** How does maxmemory-policy interact with non-evictable data in Redis?
**A:** Under allkeys-* it can evict keys you intended to keep (counters, sessions). Use volatile-* (evict only keys with a TTL) and set TTLs only on cache data, or noeviction for stores that must reject writes rather than lose data.

**Q [curveball]:** Explain the tradeoff between client-side near-cache TTL and freshness.
**A:** A longer local TTL cuts remote/DB load and tail latency but widens the per-host staleness window and makes invalidation slower to take effect. Choose local TTL ≪ acceptable staleness, and pair with pub-sub invalidation for hot mutable keys.

**Q [curveball]:** When is NOT caching the right architectural answer?
**A:** When data is highly volatile (every read needs fresh), access has no locality (uniform random over a huge keyspace → low hit ratio), the consistency cost outweighs latency gains, or the backend is already fast/cheap. A cache with a low hit ratio is pure added complexity and a new failure mode.

**Q [curveball]:** How do you reason about cache as a latency vs throughput optimization?
**A:** Caching primarily cuts tail latency and offloads the backend (throughput/cost). If your problem is purely throughput, scaling/replicating the DB might be simpler; if it's read latency on hot data, a cache wins decisively. Name which one you're solving.

**Q [curveball]:** What's the interaction between caching and idempotency for writes?
**A:** Write-back/coalesced writes must be idempotent or carefully ordered, since retries after a flush failure can double-apply. Use version numbers/CAS or idempotency keys so replays from the write buffer are safe.

**Q [curveball]:** How do you guarantee atomic read-modify-write on a cached value under concurrency?
**A:** Use the store's atomic primitives — Redis INCR/HINCRBY, a Lua script (atomic on the single thread), or WATCH/MULTI/EXEC optimistic locking with CAS. Never read-then-write across a round trip without optimistic concurrency control.

**Q [curveball]:** What is "write skew" between cache and DB under dual writes, and the principled fix?
**A:** Updating both stores in two steps has no atomicity: one can succeed and the other fail, leaving them inconsistent. Principled fix: make the DB the source of truth and treat the cache as derived — invalidate (not update) after the DB commit, ideally driven by CDC so the cache reflects only committed state.

**Q [curveball]:** How do you cache user-personalized content without exploding the keyspace?
**A:** Separate shared, cacheable fragments (templates, common data) from per-user data; cache the shared parts widely and assemble personalization at the edge/app. Caching the full personalized page per user gives a near-zero hit ratio.

**Q [curveball]:** What metric tells you your cache is too small vs your TTL is too short?
**A:** Compare eviction rate vs expiration rate. High eviction (entries pushed out before TTL) → undersized capacity. High expiration with low eviction → TTL may be too short for the access interval. They point to different fixes.

**Q [curveball]:** How do you A/B or canary a cache policy change safely?
**A:** Shadow/mirror traffic or run the new policy on a slice of shards/keys, compare hit ratio and backend load before/after, and have an instant rollback (config flag). Cache changes can silently shift backend load, so measure load — not just latency.

**Q [curveball]:** Final principal-level framing: how do you summarize the caching design space in one tradeoff?
**A:** Every caching decision trades freshness against load/latency, mediated by failure behavior. Pick the weakest consistency the product tolerates, bound staleness with TTL, protect the backend against miss storms, and ensure the cache can fail without taking the system down.
