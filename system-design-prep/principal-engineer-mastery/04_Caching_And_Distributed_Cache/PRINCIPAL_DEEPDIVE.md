# Caching & Distributed Cache — Principal/Staff Deep Dive (L6/L7)

> Elite, interview-only material. Assumes you already know cache-aside, TTL, LRU, Redis vs Memcached basics. This is the layer above: consistency under failure, stampede math, hot keys, cross-region coherence, and the economics.

## The 60-Second Whiteboard Script

"Before I add a cache I state the consistency contract, because a cache is a second copy of truth and every bug in this space is a coherence bug. So: my source of truth is Postgres; the cache is a **best-effort, eventually-consistent read replica** with a bounded staleness window equal to TTL. Reads are cache-aside. On writes I **commit to the DB first, then delete the cache key** — I never write the new value into the cache from the write path, because the dual-write interleaving (slow reader writes a stale value after a fast writer's delete) silently poisons the key until TTL. Delete is idempotent and safe to lose-and-retry; update is not.

I'll size for the hot set, not the whole dataset — caches earn their keep on skew. At my read volume the failure modes that actually page someone are (1) **stampede** when a hot key expires, (2) a single **hot key** saturating one shard's CPU/NIC, and (3) **coherence** across regions. So my design has three named defenses up front: single-flight + probabilistic early expiration for stampede, L1-local + replicated hot tier for hot keys, and CDC-driven invalidation for cross-region. Everything else — eviction policy, Redis vs Memcached — is a tuning decision I'll justify with the access pattern, not a default."

That paragraph signals: you lead with the consistency model, you know the three production failure modes by name, and you treat the cache as derived data with a contract — not a magic speed box.

## Killer Follow-Up Questions & Model Answers

**1. A hot key expires and 50k concurrent readers hit the DB. Walk me through mitigation.**
Three layers, applied together. (a) **Single-flight / request coalescing**: per-key in-process lock (Go `singleflight`, or Redis `SETNX` lock with short TTL) so exactly one caller recomputes; the rest block on the result or serve stale. Caps DB fan-out to ~1 per process, not per request. (b) **Probabilistic early expiration (XFetch)**: each reader recomputes early with probability rising as TTL approaches, using `now - delta*beta*ln(rand()) >= expiry`. `delta` = recompute cost, `beta`≈1. This spreads recomputes over time so the herd never forms. (c) **Stale-while-revalidate**: keep the value past logical expiry, serve stale, refresh in background. SWR is the safety net when single-flight's one recompute is slow. I'd run all three: SWR bounds latency, single-flight bounds DB load, XFetch prevents synchronized expiry across the fleet.

**2. One key gets 40% of all traffic and pins one Redis shard at 100% CPU. Consistent hashing doesn't help — why, and what do you do?**
Consistent hashing distributes *keys*, not *load per key*; a single hot key lives on one shard by definition. Fixes in order of reach: (a) **L1 client-local cache** (Caffeine/Guava) with a short TTL (1–5s) — absorbs the bulk of reads before they leave the box, turns 40% of cluster traffic into near-zero. This is the single biggest lever. (b) **Read-replica / hot-key replication**: write the key to N shards (`hotkey#0..#N`), client picks a random replica on read — turns one shard's load into N shards. (c) **Detection**: Redis `--hotkeys` (LFU sampling) or proxy-side counters (Twitter's `pelikan`, Envoy) to find them automatically and auto-replicate. L1 first because it also cuts network and serialization cost, not just shard CPU.

**3. Write-through vs write-back — what breaks under a cache node failure?**
Write-through writes cache+DB synchronously: on cache node loss you lose nothing (DB has it) but you ate latency on every write for a benefit you only get on re-read. Write-back writes cache now, DB later (async batch): great for write-heavy (counters, metrics) but **a node death loses all un-flushed writes** — unbounded data loss equal to the flush window. At principal level: write-back is acceptable only when the data is reconstructible or loss-tolerant (view counts), and only with replication + a bounded, monitored flush lag. For anything authoritative I write-through or, better, write to DB and invalidate. Never put write-back in front of money.

**4. Why is "update the cache on write" an anti-pattern? Show me the race.**
Two clients. Reader R reads DB (gets old value v0, e.g. a cache miss path), gets descheduled. Writer W writes v1 to DB, then sets cache=v1. Reader R wakes, sets cache=v0. Now cache holds v0 forever (until TTL) while DB holds v1 — a silent, durable inconsistency. **Delete-don't-update** breaks this: W deletes the key; even if R writes a stale value, the next read repopulates from DB. Delete is idempotent and the window collapses to "next read." For the residual delete-vs-populate race, use **delayed double-delete** (delete, write DB, sleep ~ replication lag, delete again) or bind the cache write to a version/CAS so a lower version can't overwrite a higher one.

**5. How do you keep caches coherent across 3 regions?**
Don't try to make them strongly coherent — make invalidation reliable and bound staleness. The DB write in region A emits a change via **CDC (Debezium → Kafka)**; a consumer in every region issues local DELETEs. This decouples invalidation from the write path (no synchronous cross-region call on the hot path) and gives you a replayable, ordered log — critical for recovery. Staleness window = CDC propagation lag (typically <1s) plus consumer lag, which you SLO and alarm on. For keys that must not serve stale cross-region, route those reads to the primary region or skip cache. Pub/sub fan-out (Redis keyspace notifications) is the cheaper alternative but lossy — a dropped message = a poisoned key with no replay, so I prefer the log.

**6. Cache penetration: queries for keys that don't exist (often an attack) bypass cache and hammer the DB. Fix?**
The cache never populates because the DB returns nothing, so every request misses. Two defenses: (a) **Negative caching** — cache the "not found" result with a short TTL (seconds) so repeated misses for the same key are absorbed. (b) **Bloom filter** in front: if the filter says "definitely not present," short-circuit before touching cache or DB. Bloom is space-cheap (~1.2 bytes/key at 1% FP) and has no false negatives, so it never rejects a real key. Combine them: bloom kills the long tail of random non-existent keys; negative cache kills repeated hits on a specific missing key. Cap negative-cache memory so an attacker can't blow your heap by enumerating misses.

**7. Your cache hit ratio tanked after a batch job ran. Why, and which eviction policy?**
A scan (analytics batch, backup) touched millions of cold keys once, and **LRU treated each one-time access as "recently used,"** evicting your genuinely hot working set — *scan pollution / cache pollution*. LRU has no notion of frequency. **W-TinyLFU** (Caffeine's default) fixes this: a frequency sketch (Count-Min) admits a new key only if it's been seen more often than the eviction victim, so a one-time scan key can't displace a frequently-hit key. It also uses a small LRU window for recency + an SLRU main region. Result: near-Belady hit ratios on real traces (Caffeine benchmarks show large gains over LRU on Zipfian + scan workloads). Plain LFU alone is wrong too — it can't age out keys that were hot yesterday; TinyLFU's aging/reset handles that.

**8. Why does Redis being single-threaded matter, and when does it bite?**
Redis serves commands on one thread (data plane; I/O threading and async free are separate). One slow O(N) command **head-of-line-blocks every other client**. `KEYS *`, `SMEMBERS` on a million-element set, `HGETALL` on a huge hash, `FLUSHALL`, a big `LRANGE`, or Lua running long — each freezes the instance and spikes p99 for everyone. Mitigations: `SCAN`/`HSCAN`/`SSCAN` (cursor, O(1) per call) instead of `KEYS`/`SMEMBERS`; cap collection sizes; ban Lua loops over large keys; watch the `SLOWLOG`. This is also why a single hot *large* key is doubly dangerous: it's one shard AND it serializes the whole shard. Memcached, being multi-threaded, doesn't have this specific failure but gives you less data-structure power.

**9. How do you scale the cache cluster without re-mapping every key?**
**Consistent hashing with virtual nodes.** Naive `hash(key) % N` re-maps ~all keys when N changes → a stampede against the DB as the whole cache effectively cold-starts. Consistent hashing remaps only ~1/N of keys on a node add/remove. Virtual nodes (100–200 per physical) smooth load imbalance from random placement. Memcached clients (ketama) do this client-side; Redis Cluster uses 16384 fixed hash slots you migrate explicitly (slot-based, so rebalancing is deterministic and observable). At principal level call out the **cold-start risk during scale-up**: even with consistent hashing, the 1/N of moved keys all miss at once — pre-warm or rate-limit the resulting DB load.

**10. Someone proposes using Redis as the system of record to "skip the DB." React.**
Hard no for authoritative data, and explain why precisely. Redis durability is async by default: RDB snapshots lose everything since the last snapshot; AOF with `everysec` loses up to 1s on crash; `appendfsync always` is durable but kills throughput. Failover can lose acknowledged writes (the famous async-replication + partition data-loss scenario; even with WAIT you don't get true consensus unless you run Redis Raft / a CP store). So as a source of truth you're trading a real ACID database for a fast store with a lossy durability story. Cache-as-SoT is fine only for genuinely ephemeral data (sessions you can re-auth, rate-limit counters). For anything you can't reconstruct, Redis is a cache, full stop.

**11. Quantify the economics — why does hit ratio matter so much?**
Caching converts DB load into cache load, and the conversion is nonlinear near 100%. Backend QPS = total_QPS × (1 − hit_ratio). Going 90%→99% isn't "9% better," it's **10× fewer DB queries** (miss rate 10%→1%). 99%→99.9% is another 10×. That's why the last fraction of a percent justifies real engineering (W-TinyLFU, larger working set, SWR). Conversely a hit ratio drop from 99%→95% is a **5× DB load spike** — enough to topple a DB provisioned for the cached world. This is why cache outages cause DB outages: the DB was never sized for the un-cached load. Always know your "thundering herd to DB" number.

**12. Cache stampede vs cache penetration vs cache avalanche — distinguish.**
**Stampede (a.k.a. dog-piling)**: one hot key expires, herd recomputes the *same* key → fix with single-flight/XFetch/SWR. **Penetration**: keys that don't exist bypass cache to DB → fix with negative cache + bloom. **Avalanche**: a *large set* of keys expire at the *same instant* (e.g., all set with identical TTL at deploy) → fix with **TTL jitter** (`TTL ± rand(10%)`) so expirations spread out, plus circuit breakers to the DB. Naming all three precisely is an L6/L7 tell; juniors lump them as "thundering herd."

**13. How do you invalidate a key that's computed from 50 source rows?**
This is the dependency-tracking problem. Options: (a) **Version/generation key** — store a `version:entity` counter; bump it on any source change; the cache key includes the version, so old versions are simply unreferenced and age out (no explicit delete needed). (b) **Tag-based invalidation** — maintain reverse indexes (source_row → dependent cache keys) and delete the set on change; powerful but the index itself is state to maintain and can grow unbounded. (c) **Short TTL + SWR** when precise invalidation isn't worth the complexity. I default to version keys: invalidation becomes a single atomic increment, no fan-out delete, and it's race-free under CAS.

**14. Multi-get to a sharded cache: 1 of 200 shards is slow. What happens to p99?**
A batched multi-get is as slow as its slowest shard — **fan-out amplifies tail latency**. With 200 shards and a per-shard p99 of 10ms, the *request* p99 approaches the shard's p99.9+ because you're waiting on the max of 200 draws. Mitigations: hedged/backup requests (send a duplicate to a replica after a delay, take first response — Dean & Barroso "The Tail at Scale"), per-shard timeouts with partial results + fill-on-miss, and replication so any shard's data is reachable from a second node. The principal point: in fan-out systems you engineer the *tail*, not the mean, and you measure max-of-N, not the average shard.

## Interviewer Pushback → Your Defense

**"Just add a cache, it'll be fine."**
A cache is a second source of truth with its own failure and consistency semantics. Adding it without a coherence contract and a stampede story trades a latency problem for a correctness-and-availability problem. I'll add it with delete-on-write, TTL jitter, and a defined staleness SLO.

**"Why delete instead of update? Update saves a DB read."**
Update introduces a durable stale-value race (slow reader overwrites after a writer's delete) that persists until TTL — silent data corruption. Delete is idempotent and self-healing; the next read repopulates correctly. The one saved DB read isn't worth an unbounded consistency window.

**"TTL solves staleness; why all the invalidation machinery?"**
TTL only bounds staleness to the TTL length, and there's tension: short TTL = high miss rate + DB load; long TTL = stale data. Invalidation lets me run long TTLs (low DB load) while still reflecting writes quickly. TTL is the backstop, not the mechanism.

**"Write-back is faster, use it everywhere."**
Write-back loses all un-flushed writes on node death — unbounded loss equal to the flush window. Fine for reconstructible counters with replication and monitored flush lag; unacceptable for authoritative data. I scope it to loss-tolerant data only.

**"Redis Cluster gives you strong consistency."**
It doesn't. Replication is async; a failover during a partition can drop acknowledged writes. It's AP-leaning. If I need consensus I run a CP store or Redis with Raft and accept the throughput cost — I won't claim consistency Redis doesn't provide.

**"One big Redis is simpler than a cluster."**
Until one O(N) command or one hot large key freezes the single thread and takes down every client at once. A single instance also caps you at one core's command throughput and one machine's memory/NIC. I'll shard for blast-radius isolation and headroom, accepting the consistent-hashing complexity.

**"Graceful change: we now need read-your-writes for the user's own data."**
I don't make the whole cache strongly consistent — I route *that user's* reads to the DB (or to a per-user write-through entry keyed by a monotonic write token) for a short window after their write, while everyone else keeps serving from cache. Scope the strong-consistency cost to the sessions that need it.

**"Graceful change: hit ratio must survive a daily analytics scan."**
Switch eviction from LRU to W-TinyLFU so one-time scan keys can't evict the hot set (admission by frequency), and/or give the scan its own cache namespace / bypass flag so it never touches the OLTP working set. Two independent fixes; I'd ship the bypass first (cheap) and TinyLFU for robustness.

## L5 vs L7 Answer Deltas

**Stampede.** L5: "set a lock so one thread refreshes." L7: "single-flight bounds per-process fan-out, XFetch desynchronizes expiry across the *fleet* (one host's lock doesn't help 500 hosts), SWR bounds latency during the one slow recompute — and I'll show the XFetch probability formula and tune beta to recompute cost."

**Eviction.** L5: "use LRU." L7: "LRU dies under scan pollution; W-TinyLFU admits by frequency via a Count-Min sketch with periodic aging, hits near-Belady on Zipfian-plus-scan traces — and the policy choice follows from the measured access distribution."

**Consistency.** L5: "update the cache when you update the DB." L7: "delete-don't-update because the dual-write race poisons the key until TTL; for the residual delete/populate race, delayed double-delete or version/CAS. State the staleness SLO explicitly."

**Hot keys.** L5: "consistent hashing spreads load." L7: "consistent hashing spreads *keys*, not per-key load; a single hot key is one shard by definition. L1-local cache first (kills network+CPU), then replicate the key across N shards. Detect with LFU sampling at the proxy."

**Redis internals.** L5: "Redis is fast and in-memory." L7: "single command thread means one O(N) op head-of-line-blocks every client; ban KEYS/SMEMBERS/big-Lua, use SCAN, watch SLOWLOG. This compounds the hot-large-key problem."

**Cross-region.** L5: "replicate Redis to each region." L7: "invalidate via CDC log (Debezium→Kafka) for replayability and ordering; staleness SLO = propagation + consumer lag; route must-be-fresh reads to primary. Pub/sub is lossy — a dropped message poisons a key with no replay."

**Economics.** L5: "caching reduces DB load." L7: "DB QPS = QPS×(1−hit); 99→99.9 is 10× fewer queries, 99→95 is a 5× DB spike that topples a DB sized for the cached world — which is exactly why cache outages cascade into DB outages. I always know the herd-to-DB number."

## Numerical Drills (worked)

**Drill 1 — Cache sizing for a hot set.**
100M items, 1KB each = 100GB cold. Access is Zipfian; the top 20% of items serve ~80% of reads (and within that, a steeper tail). To hit ~95%+ hit ratio you don't cache 100GB — you cache the working set. Suppose the 95th-percentile working set is ~5M items: 5M × 1KB = 5GB of values, plus ~60–100 bytes/key Redis overhead → ~5.3–5.5GB usable, target ~8GB instance for headroom + fragmentation (jemalloc ~1.2–1.5× under churn). **Lesson: size to the hot set + overhead + fragmentation factor, not the dataset.** One r6g.large-ish node, not a 100GB monster.

**Drill 2 — Hit ratio → backend QPS reduction.**
Total read QPS = 1,000,000. DB QPS = QPS×(1−hit).
- 90% → 100,000 QPS to DB.
- 95% → 50,000 (2× better than 90).
- 99% → 10,000 (10× better than 90).
- 99.9% → 1,000 (100× better than 90).
If your DB caps at ~20k QPS, you *must* run ≥99% (10k) with headroom. A regression to 95% (50k) is 5× over capacity → DB falls over. **The last 0.9% (99→99.9) is worth chasing: it's another 10×.**

**Drill 3 — Stampede blast radius.**
Hot key at 50,000 RPS, TTL 60s, recompute takes 200ms. With no protection, every request during the 200ms recompute window misses: 50,000 × 0.2s = **10,000 concurrent DB queries** for one key, every 60s — a periodic 10k-query spike that can saturate the DB connection pool (often only a few hundred connections) and cascade. With single-flight: **1** recompute, 49,999 either block on it or serve stale. Blast radius drops from 10,000 → 1. That ratio (recompute_latency × RPS) is the number to quote.

**Drill 4 — Probabilistic early expiration timing.**
XFetch: recompute when `now − delta·beta·ln(rand()) ≥ expiry`, delta = recompute time, beta≈1. With delta=200ms, beta=1, and a 60s TTL, the expected early-recompute starts well before expiry and is randomized per reader, so across 50k readers exactly one (statistically) recomputes *before* expiry and repopulates — the key never actually expires under load. Tuning: raise beta to recompute *more* aggressively early (favor freshness/lower stampede risk at cost of extra recomputes); lower beta toward 0 to behave like plain TTL. Pick beta so expected recomputes/TTL ≈ 1–2.

## Curveballs & "Extend the Design"

**1. "Now the cached object is 5MB and reads are bursty."**
Large values blow NIC and serialization (and freeze Redis's thread on the O(N) read). Compress (zstd), chunk + assemble client-side, or cache a *pointer* to object storage (S3/CDN) and only cache metadata. Move large blobs out of Redis entirely; Redis caches the index.

**2. "Add a second cache tier."**
L1 in-process (Caffeine, ns latency, per-host, tiny) + L2 distributed (Redis, shared, larger). L1 absorbs hot keys and cuts network; L2 catches L1 misses and gives cross-host sharing. Coherence problem: L1 invalidation needs a broadcast (pub/sub or short L1 TTL of 1–5s). Bound L1 staleness with a tiny TTL rather than chasing perfect invalidation.

**3. "Make it work during a Redis cluster outage."**
Fail open, not closed: on cache error, go to DB but **shed load** (concurrency limiter / load shedder) so the herd doesn't kill the DB. Serve stale from L1 if available. Circuit-breaker the cache calls so you don't add cache-timeout latency to every request during the outage. Critically: pre-plan the DB capacity for "cache cold" or accept degraded mode.

**4. "Two services share a cache and disagree on schema."**
Versioned keys/namespaces (`v2:user:123`), schema-tagged serialization (protobuf with field evolution), and a deprecation window where both versions coexist. Never reuse a key across incompatible encodings — a deserialize mismatch is a silent corruption.

**5. "We need exactly-once cache invalidation across regions."**
You don't get exactly-once; you get idempotent + at-least-once. DELETE is idempotent, so at-least-once delivery from the CDC log is sufficient — duplicate deletes are harmless. Engineer for replay (offset commits) and ordering per key (Kafka partition by key), not for exactly-once.

**6. "Counter increments are hot and must be roughly right."**
Don't cache-aside a counter — do atomic `INCR` in Redis and async flush to DB (write-back, loss-tolerant). For extreme hot counters, shard the counter (`counter:{id}:{0..N}`) and sum on read to avoid single-key contention; accept eventual exactness.

**7. "Add read-your-writes for one tenant without slowing others."**
Per-tenant write token: on write, stamp a monotonic version in a cheap store; that tenant's reads carry the token and bypass/validate cache until the cached version ≥ token. Cost is scoped to the writing tenant for a short window; everyone else stays on the fast path.

## Instant Red Flags

- **"Update the cache on write."** → dual-write race; use delete-don't-update (+ delayed double-delete / CAS).
- **"Use Redis as the database to skip Postgres."** → async durability + failover loss; cache ≠ SoT for authoritative data.
- **"`hash(key) % N` for sharding."** → re-maps ~all keys on resize → DB stampede; use consistent hashing / hash slots.
- **"All keys get the same TTL."** → avalanche (synchronized expiry); add TTL jitter.
- **"LRU is always fine."** → scan pollution evicts the hot set; W-TinyLFU admits by frequency.
- **"Consistent hashing fixes the hot key."** → it spreads keys, not per-key load; need L1 + key replication.
- **"`KEYS pattern` to find keys."** → O(N) single-threaded block; use SCAN.
- **"Hit ratio is 95%, good enough."** → know the *backend QPS* that implies and your DB cap; 95→99 is 5× DB relief.
- **"Cache outage just means slower."** → no, it means full un-cached load hits a DB never sized for it → cascade. Need load shedding + capacity plan.
- **"Write-back everywhere, it's faster."** → unbounded loss on node death; scope to reconstructible data only.
- **No staleness SLO stated.** → undefined consistency contract; name the window.
- **Negative results never cached.** → penetration hammers DB; negative cache + bloom filter.

## Memorize-Cold Cheat Sheet

**Pattern → consistency / loss profile**
| Pattern | Consistency | On node loss | Use when |
|---|---|---|---|
| Cache-aside + delete-on-write | Eventual, bounded by TTL | No loss (DB authoritative) | Default read-heavy |
| Read-through | Eventual | No loss | Library-managed loads |
| Write-through | Strong-ish on write path | No loss | Read-after-write, write-light |
| Write-back | Lossy window | **Loses un-flushed writes** | Counters, loss-tolerant only |
| Refresh-ahead / SWR | Eventual, low miss | No loss | Hot, predictable keys |

**Eviction policies**
LRU (recency; dies on scans) · LFU (frequency; can't age) · **W-TinyLFU** (Caffeine; Count-Min admission + aging + SLRU; near-Belady on Zipfian+scan) · FIFO/CLOCK (cheap) · Random (Redis option; cheap under memory pressure). Redis: `allkeys-lru`, `allkeys-lfu`, `volatile-ttl`, `noeviction`.

**Redis vs Memcached**
Redis: single command thread (O(N) ops block), rich types, persistence (RDB/AOF), replication+cluster, pub/sub, Lua. Memcached: multi-threaded (scales cores), slab allocator, values-only KV, no persistence, client-side ketama hashing, simpler/leaner for pure string caching. Pick Memcached for dead-simple high-throughput string cache on many cores; Redis when you need data structures, persistence, or atomic ops.

**Stampede toolkit**
Single-flight (coalesce, fan-out→1) · XFetch probabilistic early expiry (`now−delta·beta·ln(rand)≥expiry`, desync the fleet) · Stale-while-revalidate (bound latency) · TTL jitter (kill avalanche) · Negative cache + bloom (kill penetration) · Lock + short TTL (SETNX).

**Hot-key toolkit**
L1 client-local cache (biggest lever) · key replication across N shards (random read) · proxy LFU detection (`--hotkeys`) · split hot counters into N sub-keys.

**Cross-region**
CDC (Debezium→Kafka) → per-region DELETE consumers; idempotent at-least-once; partition by key for ordering; SLO = propagation + consumer lag.

**Metrics to alert on**
Hit ratio (and derived backend QPS) · p99/p99.9 GET latency · evictions/sec · memory used vs maxmemory + fragmentation ratio · SLOWLOG count · hot-key skew (top-key share) · CDC/invalidation consumer lag · connection pool saturation · per-shard CPU imbalance.

**Numbers to quote cold**
Backend QPS = QPS×(1−hit). 99→99.9 = 10× DB relief; 99→95 = 5× DB spike. Stampede blast = recompute_latency × RPS. Consistent hashing remaps ~1/N on resize. Bloom ~1.2 B/key @ 1% FP. AOF everysec loses ≤1s; RDB loses to last snapshot. Tail at scale: request p99 ≈ max-of-N shard latencies → hedge requests.
