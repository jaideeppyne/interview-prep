# Principal Deep-Dive: Leaderboard · Matching Engine · Distributed Locking

Elite, interview-only material. Assumes you already know the textbook design. This is the layer above: the internals, the failure math, the L7 framing.

---

## The 60-Second Whiteboard Script (per system)

**Real-time Leaderboard.**
"Leaderboards are a *rank query* problem, not a storage problem. The naive `ORDER BY score DESC LIMIT 100` is fine at 10K users and falls over at 100M because rank is O(n) to compute and changes on every write. The right primitive is a Redis sorted set: writes and rank lookups are O(log n) via skiplist. A single-key global ZSET is the naive baseline; at scale I shard by user-hash or use two-tier exact+approximate tail. `ZADD` on score change, `ZREVRANK` for a player's rank, `ZREVRANGE 0 99 WITHSCORES` for the top-N. At one ZSET's ceiling (~hundreds of millions of members, single-threaded), I shard and compute global rank by scatter-gather over shard counts, or I switch to *approximate* rank for the long tail and exact rank only for the top board. I keep the source of truth in a durable store and treat Redis as a rebuildable materialized view. The hard parts are global rank across shards, hot keys on viral players, and rank consistency under concurrent updates — that's where I'd spend the hour."

**Stock Exchange / Matching Engine.**
"A matching engine is a *deterministic state machine* over an order book, and the entire design flows from one decision: the matching core is single-threaded per symbol. Determinism is the product — same input sequence, same output, replayable. I sequence all inbound orders into a totally-ordered log (a sequencer), feed them to a single-threaded matcher per symbol that maintains bids and asks with strict price-time priority, and emit fills to a separate publication ring. State lives in memory; durability comes from event-sourcing the input log, not from a database on the hot path. LMAX proved 6M orders/sec on one thread with the Disruptor because it respects mechanical sympathy — no locks, no garbage on the hot path, cache-friendly ring buffers. Recovery is replay of the sequenced log from the last snapshot. I partition by symbol for horizontal scale. The hard parts are wire-to-wire latency in microseconds, crash recovery with zero order loss, and fairness — I'll dig into all three."

**Distributed Locking.**
"Distributed locks are a *correctness-under-failure* problem, and the trap is treating them like in-process mutexes. The core truth: a lock with a TTL does not guarantee mutual exclusion, because the holder can be paused — GC, VM pause, network partition — past its TTL while believing it still holds the lock. So I never rely on the lock alone for correctness; I require a *fencing token* — a monotonically increasing number issued with the lock — and the protected resource rejects any write with a stale token. For the lock service itself I use a consensus-backed system: ZooKeeper or etcd, not Redlock. ZK gives me ephemeral znodes for automatic release on session death and sequential znodes for fair, herd-free leader election. The conversation I want is: why TTLs are unsafe alone, why Redlock's timing assumptions are fragile, and how fencing makes the whole thing correct regardless."

---

## Scenario Card

| Scenario | Population | Steady write QPS | See |
|----------|------------|------------------|-----|
| **A — Casual game** | 10M DAU, 50 updates/user/day | ~5.8k avg, ~50k peak | LECTURE §1.2 |
| **B — Hyper-engaged esports** | 100M MAU, 1 update/min active | ~1.67M ZADD/sec | Numerical Drill 1 below |

Always name which scenario before quoting QPS or shard counts.

---

## Killer Follow-Up Questions & Model Answers

**1. How does a Redis sorted set actually achieve O(log n) rank, and what's the structure?**
A ZSET is a *dual* structure: a hash map (member → score) for O(1) score lookup, plus a **skiplist** ordered by (score, member) for range and rank queries. A skiplist is a probabilistic balanced structure: each node has a random tower of forward pointers (level k with probability p^k, p=0.25 in Redis, max 32 levels). Search descends levels, halving the remaining span each time — expected O(log n). The trick for **rank** is that Redis stores a `span` on each forward pointer (how many nodes it skips). To compute `ZRANK`, you accumulate spans as you traverse down-and-right; the sum is the rank. That's why rank is O(log n) and not O(n). Small ZSETs (< `zset-max-ziplist-entries`, default 128) use a flat listpack instead — O(n) but cache-friendly at tiny sizes.

**2. Sharding a global leaderboard — how do you compute a player's global rank across shards?**
Partition members across N Redis shards by `hash(userId) % N`. A player's rank within their own shard is cheap (`ZREVRANK`). Global rank = (sum over all *other* shards of "how many members have score > mine") + local rank. Implement with `ZCOUNT shard_i (myScore +inf` scattered to all shards, gathered and summed. Cost is N parallel O(log n) `ZCOUNT`s — fine for N in the dozens, painful at thousands. To bound it: keep a separate **bucketed histogram** (score-range → count) per shard, refreshed periodically; global rank is then a histogram lookup plus interpolation within the player's bucket — approximate but O(1)-ish and survives at scale.

**3. At billions of players, exact rank is infeasible. How do you do approximate rank?**
Two-tier. **Exact tier:** only the top board (say top 10K) is maintained exactly in a single ZSET — that's what users actually look at. **Approximate tier:** for everyone else, maintain a **score histogram** — fixed buckets across the score domain, each a counter (incremented/decremented on score change, e.g. a Redis hash or a count-min-style sketch). A player's approximate rank = sum of counts in all higher buckets + their position estimate within their bucket. Error is bounded by bucket granularity; use finer buckets near the top, coarser in the tail (log-scaled buckets) since users care about "you're rank 3" but tolerate "you're roughly top 5%". This turns a global sort into O(#buckets) and makes billions tractable.

**4. A streamer goes viral and their score updates 50K times/sec — hot key. Fix it?**
The hot key is a single ZSET member getting hammered with `ZADD`, serializing on one Redis shard's single thread. Fixes, layered: (a) **Coalesce writes** — the score is monotonic-ish; batch updates in the app and flush the latest value every 100ms (`ZADD` is idempotent for "set to X"), turning 50K writes into 10/sec. (b) **Write-behind** — accept updates into a local aggregator (per app node), periodically reconcile. (c) Don't fan out reads from the same key — cache the player's *displayed* rank with a short TTL; thousands of viewers reading "their rank" hit a cache, not the ZSET. The key insight: rank doesn't need to be fresh to the millisecond for a viral player; 100ms staleness is invisible and removes the hot spot.

**5. Why is the matching engine single-threaded, and how is that fast?**
Determinism and throughput, counterintuitively at once. A single thread processing a totally-ordered input stream is a deterministic state machine: replay the input, get identical output — essential for audit, recovery, and dispute resolution. Multi-threaded matching introduces nondeterministic ordering, which in a price-time-priority venue is *incorrect*, not just slow. Speed comes from **mechanical sympathy**: the LMAX Disruptor is a pre-allocated ring buffer; producers and consumers coordinate via a sequence counter and memory barriers, not locks. No lock contention, no per-event allocation (so no GC pauses on the hot path), and sequential memory access that the CPU prefetcher loves — L1/L2 cache hit rates stay high. LMAX hit ~6M ops/sec on a single thread this way. A lock-based queue caps out near 100K/sec from cache-line ping-pong and context switches.

**6. Define price-time priority and how the order book enforces it correctly.**
Price-time priority: better-priced orders match first; among equal prices, earlier-arriving orders match first (FIFO). Structure: bids and asks as price levels, each level a FIFO queue of orders. Bids sorted descending, asks ascending — best bid and best ask are the heads. A market buy matches against the best ask price level, consuming its FIFO front-to-back, then walks to the next level. Correctness requires the *time* component be the **sequencer's assigned sequence number**, not wall-clock arrival (clocks are unreliable and gameable). Two orders at the same price are ordered strictly by their sequence number. This makes priority a total order with no ties, which is exactly what's needed for fairness and auditability.

**7. Crash recovery with zero order loss — how?**
Event sourcing. The sequencer writes every inbound order to a **durable, replicated input log** *before* the matcher sees it (think a replicated journal — LMAX journals to disk and replicates to a secondary in parallel via the Disruptor's multicast consumers). The matcher's state is a pure function of the log. Recovery = load last snapshot + replay the log tail. Because the order is durably sequenced before matching, a crash mid-match loses nothing: replay reconstructs the identical book and identical fills (deterministic). The acknowledgement to the client is sent only *after* the order is durably journaled and replicated, so an acked order is guaranteed to survive. The matcher itself never touches disk on the hot path — durability is the journaller's job, in parallel.

**8. Why does sequencing matter for fairness, and where does it sit?**
Fairness in a venue means a well-defined, non-gameable order of events. The **sequencer** is a single component that assigns a strictly monotonic sequence number to every inbound message, establishing *the* canonical order before any matching. It sits in front of the matcher(s). This (a) defines time-priority unambiguously, (b) makes the system deterministic and replayable, and (c) is the single point where you enforce policies like throttling or fair queueing across participants. Co-location and microwave links mean some participants are physically closer; the sequencer is where the venue decides what "first" means (e.g., some venues add a randomized **speed bump** of a few hundred microseconds at ingress to neutralize pure speed advantages — IEX's famous 350µs coil).

**9. Walk me through the microsecond latency budget and kernel bypass.**
Wire-to-wire target for a top venue is **~20 µs end-to-end** (LECTURE §2.2). Budget: NIC + kernel network stack is the killer — a normal `recv()` syscall through the kernel is 5–15µs of pure overhead. So you **bypass the kernel**: Solarflare/Onload, DPDK, or RDMA poll the NIC ring directly from userspace — packet to userspace in ~1–2µs. Then: gateway decode + risk (~2–5µs, upstream of matcher), sequence (~1µs), **match (~0.5–1µs**, single-thread, in-RAM, zero allocation), journal replicate (~2µs, parallel/off critical path), publish via Disruptor (~0.5µs), NIC out (~2µs). You pin threads to isolated cores (`isolcpus`), disable hyperthreading on those cores, busy-spin instead of blocking (no scheduler involvement), pre-fault and lock memory (no page faults), and disable C-states so the CPU never sleeps. GC is the enemy — either off-heap/zero-allocation Java or C++. Jitter (p99.9 tail) matters more than mean.

**10. How do you partition for horizontal scale, and what's the constraint?**
Partition **by symbol**. Each symbol's order book is independent — AAPL never matches against MSFT — so each symbol (or a static group of symbols) gets its own single-threaded matcher, and matchers scale horizontally across cores/hosts. The constraint: anything *cross-symbol* (basket orders, a portfolio margin check, an index) breaks the clean partition and needs a coordinator or must be decomposed into per-symbol legs with a higher-level state machine. You also can't rebalance symbols across partitions casually — it requires draining and replaying. Within a symbol you cannot parallelize the match without losing determinism, so a single hot symbol is bounded by one core's throughput; that's why per-core match speed (the Disruptor story) matters so much.

**11. Why is a TTL-based distributed lock unsafe without fencing tokens?**
Classic scenario: Client A acquires the lock with a 10s TTL, then suffers a **stop-the-world GC pause (or VM migration) of 15s**. The lock expires at 10s; Client B legitimately acquires it. Now both A (which resumes thinking it holds the lock) and B believe they hold it — mutual exclusion is violated, and A may corrupt the resource with a stale write. No tuning of the TTL fixes this, because you cannot bound pause duration. **Fix: fencing tokens.** The lock service issues a monotonically increasing token with each grant (A gets 33, B gets 34). Every write to the protected resource carries the token; the resource remembers the highest token it has seen and **rejects any write with a lower token**. A's resumed write carries token 33, the resource has already seen 34, so A's write is rejected. Correctness now holds regardless of pauses.

**12. Critique Redlock specifically.**
Redlock (acquire majority of N independent Redis masters) tries to provide a distributed lock without consensus. Martin Kleppmann's critique: (a) It depends on **bounded clocks and bounded pauses** for safety — if a node's clock jumps (NTP step, VM pause) a lock can expire early or be held by two clients, and these assumptions don't hold in real systems. (b) It still provides **no fencing token** — so even when it "works," it can't protect a resource against a paused client. (c) It conflates efficiency (avoid duplicate work — Redlock is fine) with correctness (mutual exclusion must hold — Redlock is not sufficient). Antirez's rebuttal argued the timing model is reasonable for many deployments. Principal stance: use Redlock only for *efficiency* locks where occasional double-execution is harmless; for *correctness* use a consensus system (ZK/etcd) **plus** fencing tokens.

**13. ZooKeeper ephemeral-znode leader election and the thundering herd — full recipe.**
Each candidate creates an **ephemeral sequential** znode under `/election/` → it gets `n_0000000037` etc. The candidate with the **lowest sequence number is the leader**. Ephemeral means if a candidate's session dies, ZK auto-deletes its znode — automatic failover, no TTL guessing. The naive approach (everyone watches the leader's znode) causes a **thundering herd**: when the leader dies, all N candidates wake, all re-read, all re-contend — O(N) load spike. The fix: each candidate watches **only its immediate predecessor** (the znode with the next-lower sequence number). When the leader dies, only its *direct successor* is notified; it checks whether it's now the lowest, and if so becomes leader. Failover is O(1) notifications, not O(N). This is the canonical ZK leader-election / lock recipe.

**14. Lease TTL vs GC pause — how do you actually size the lease?**
You can't size a TTL to be safe against pauses — that's the whole point of fencing. But for *liveness* (how fast you detect a dead holder and recover) you tune it. Lease TTL must exceed the worst-case *expected* pause you want to tolerate without false failover, but every TTL is a bet you can lose. Realistic numbers: JVM stop-the-world pauses are typically 10–100ms but tail to multiple seconds (full GC, large heap); VM live-migration stuns can be 100ms–1s. A 10s lease tolerates normal pauses but means 10s of downtime on a real crash. So you **decouple**: short lease (fast failover) for liveness + fencing tokens for safety. The holder also **renews** the lease at TTL/3 so it almost never expires under normal operation; expiry then signals genuine death, not slowness. Never let correctness depend on the TTL.

**15. What's the consistency model of a player's rank under concurrent updates?**
A single ZSET on one Redis thread serializes all `ZADD`/`ZREVRANK`, so each individual operation is linearizable on that shard. But a *read-then-display* of rank is a snapshot — by the time the user sees "rank 5", someone may have passed them. That's acceptable: leaderboards are inherently eventually-consistent displays. The trap is doing "read score, compute new score, write" non-atomically across players — use atomic `ZINCRBY` for score deltas instead of read-modify-write. Across shards there is no global linearization point, so global rank is always approximate-in-time. State this explicitly: "rank is monotone-readable per shard, eventually consistent globally, and that's the correct model for the product."

**16. How do you bootstrap/rebuild the Redis leaderboard if it's lost?**
Redis is a materialized view, never the source of truth. The source is the durable event log of score changes (or the primary DB of player scores). Rebuild = stream all current scores and `ZADD` them — for 100M players at ~1M `ZADD`/sec via pipelining, that's ~100s per shard, parallelizable. For incremental correctness, the score-change events carry monotonic versions so replay is idempotent. Keep a periodic ZSET snapshot (RDB) to shorten rebuild to "snapshot load + replay tail." This is the same event-sourcing discipline as the matching engine: in-memory hot structure, durable log behind it, deterministic rebuild.

---

## Interviewer Pushback → Your Defense

1. **"Just use `ORDER BY score`."** → Works to ~tens of thousands. Rank is O(n), every score write invalidates cached ranks, and top-N + per-user rank become full scans under load. ZSET gives O(log n) for both. I'll use the DB as source of truth, not the rank engine.

2. **"Why not a single big Redis ZSET forever?"** → One ZSET is one shard, one CPU thread. It handles a lot (hundreds of millions of members) but a single viral key or 100K writes/sec saturates that one thread. I shard for write throughput and accept approximate global rank, which the product tolerates.

3. **"Make the matching engine multi-threaded for throughput."** → Within a symbol, multi-threading destroys determinism and price-time correctness, and lock contention actually *lowers* throughput. The scaling axis is *across symbols* (partition by symbol), not within one. One thread per symbol at 6M ops/sec is more than any single symbol needs.

4. **"Just put the order book in Postgres with transactions."** → A DB on the hot path adds milliseconds; venues need microseconds. ACID per order at exchange rates is impossible. I keep the book in memory and get durability from an async replicated journal — same safety, 1000x faster.

5. **"Redlock is fine, Redis is everywhere."** → Redlock is fine for *efficiency* locks. For correctness it has no fencing token and assumes bounded clocks/pauses that don't hold. If double-execution corrupts data, I need consensus + fencing. I'll match the tool to whether the lock is for efficiency or correctness.

6. **"Why not just use a longer lock TTL to avoid the GC-pause problem?"** → No finite TTL is safe — you cannot bound a pause. A longer TTL only trades safety risk for slower failover. Fencing tokens solve it for *any* pause length; TTL is only a liveness knob.

7. **"ZooKeeper is heavy; just use a database row lock."** → A DB advisory lock ties lock lifetime to a connection and gives no automatic ephemeral release, no herd-free election, no fencing semantics. ZK/etcd give session-bound ephemeral state and sequential znodes purpose-built for this. For a simple single-DB app a row lock is fine; for cross-service coordination it isn't.

8. **"Your leaderboard rank is stale — that's a bug."** → It's a deliberate consistency choice. Global rank across shards has no single linearization point; sub-second staleness is invisible to users and removes hot-spotting. I make the top board exact and the tail approximate — staleness is bounded and intentional.

9. **"How do you change matching rules / add a new order type without downtime?"** → The matcher is a versioned, event-sourced state machine. I deploy the new logic alongside, replay the journal through it to verify identical-then-divergent behavior at the cutover sequence number, and switch at a clean sequence boundary. Graceful change = new code, same input log, deterministic validation before cutover — no big-bang.

---

## L5 vs L7 Answer Deltas

1. **Leaderboard scale.** L5: "Redis sorted set, `ZADD`/`ZREVRANK`, done." L7: "ZSET is the right primitive *because* skiplist span-counting gives O(log n) rank; here's where one ZSET ends (single-thread, hot keys), how I shard, and why global rank becomes approximate at that boundary."

2. **Matching engine.** L5: "Queue of orders, match buys to sells." L7: "Single-threaded deterministic state machine; determinism *is* the product for audit and recovery; throughput from Disruptor + mechanical sympathy, not from parallelism."

3. **Durability.** L5: "Write each order to the database." L7: "DB on the hot path violates the latency budget; durability is async-replicated journaling before ack, and recovery is deterministic replay from snapshot — the matcher never touches disk hot."

4. **Distributed lock.** L5: "Redis `SET NX PX`, release on done." L7: "A TTL lock cannot provide mutual exclusion under unbounded pauses; correctness requires fencing tokens at the resource, and the lock service should be consensus-backed. Redlock is efficiency-only."

5. **Leader election.** L5: "Use ZooKeeper." L7: "Ephemeral *sequential* znodes; watch only your predecessor to avoid the thundering herd; ephemeral gives auto-release on session death — here's the exact recipe and the herd math."

6. **Failure framing.** L5: discusses happy path, mentions "add retries." L7: leads with the failure mode (GC pause, partition, clock skew), quantifies it (pauses tail to seconds), and designs the safety property to hold *regardless* of the failure.

7. **Tradeoff articulation.** L5: picks an option. L7: names the axis (efficiency vs correctness; exact vs approximate; latency vs durability), states what's being traded, and ties the choice to the product's actual tolerance — then names the cutover/rollback path.

---

## Numerical Drills (worked)

**Drill 1 — Leaderboard update QPS & memory.**
100M players, average 1 score update per player per minute, plus spikes.
- Steady write QPS = 100M / 60 ≈ **1.67M `ZADD`/sec**.
- One Redis instance does ~100K–200K ops/sec at low latency single-threaded. So ~1.67M/sec ÷ ~150K ≈ **~12 shards** minimum, round to 16 for headroom.
- Memory per ZSET member: skiplist node + hash entry + member string. Rough Redis cost ≈ ~64–100 bytes/member for a small member key. 100M × ~80B ≈ **8 GB** for the index, /16 shards ≈ 0.5 GB/shard — trivial; **CPU/throughput, not memory, is the binding constraint**, which is why we shard for writes.
- Top-N read (`ZREVRANGE 0 99`) is O(log n + 100) — negligible; cache it with 1s TTL and it costs nothing regardless of viewer count.

**Drill 2 — Matching-engine latency budget.**
Canonical from LECTURE §2.2 / `GOLD_STANDARD_MOCK.md`: wire-to-wire target **~20 µs**; **matching step ~0.5–1 µs** (sub-microsecond match decision).
- NIC + kernel bypass in: ~1–2µs (vs 6–10µs through kernel stack — that alone blows the budget, hence bypass).
- Gateway decode + risk check: ~2–5µs (upstream, off matcher hot path).
- Sequencer (assign global seq): ~1µs.
- **Matching engine (book update + match): ~0.5–1µs** — single thread, in-RAM, zero allocation.
- Journal replicate: ~2µs (parallel consumer, off matcher critical path).
- Outbound encode + NIC out: ~2µs.
- Sum ≈ **~10–15µs** on the hot path; **~20µs wire-to-wire** with margin. The whole budget is destroyed by a single page fault (~µs–ms) or GC pause (ms), so you pre-fault memory, lock pages, pin/isolate cores, and run zero-allocation. **Tail (p99.9) is the real engineering target**, dominated by jitter, not the mean.

**Drill 3 — Lock lease vs pause window.**
Lease TTL = 10s, renew at TTL/3 ≈ 3.3s.
- Normal JVM pause = 10–100ms ≪ 10s → no false failover. Good.
- Tail full-GC pause on a 32GB heap can reach **2–4s** → still < 10s, survives, but eats most of the safety margin.
- Pathological pause (4s GC + 7s VM migration stun = 11s) **> 10s** → lease expires, peer acquires. Two holders briefly believe they hold the lock.
- Without fencing: data corruption is possible. With fencing: old holder resumes with token T, resource has advanced to T+1, **old write rejected** — corruption impossible.
- Failover-time math: detection ≈ lease TTL on hard crash = up to 10s downtime. Want 2s failover? Use a 2s lease + 0.7s renew — but now a 2.5s GC pause *false-fails* a healthy holder. **The lease alone can never be both fast and safe; fencing decouples safety from the TTL so you can tune TTL purely for failover speed.**

---

## Curveballs & "Extend the Design"

1. **"Add a 'friends leaderboard' (rank among my 200 friends)."** → Don't shard-scatter for this. Pull the 200 friends' scores (already cheap point lookups), sort in-app — 200 elements, microseconds. The global ZSET is for global rank; subset ranks are client/app-side sorts.

2. **"Add time-windowed leaderboards (daily/weekly/all-time)."** → Separate ZSET per window with a key like `lb:2026-06-09`. Writes fan out to active windows. Expire daily keys with Redis TTL. All-time is the durable one; windowed ones are cheap and disposable.

3. **"Now the leaderboard must be exactly consistent and auditable (it's for prize money)."** → Then Redis is a cache, not the authority. The authority becomes the event-sourced score log with deterministic rank computation at settlement time; you freeze the window, replay the log, compute exact ranks once, sign the result. Real-time display stays approximate; *settlement* is exact and reproducible — same discipline as the matching engine.

4. **"Add iceberg/hidden orders to the matching engine."** → The book stores the full order but exposes only the displayed quantity; on fill, replenish the displayed slice and **re-assign time priority** for the refreshed slice (it goes to the back of its price level) — that rule must be deterministic and in the sequenced state machine so replay reproduces it exactly.

5. **"Support a market-wide circuit breaker / halt."** → It's a control message in the *same sequenced stream* as orders, so the halt takes effect at a deterministic sequence point across all participants — replayable and auditable. Halting out-of-band would break determinism.

6. **"Your lock service (ZK ensemble) is partitioned — minority side."** → Consensus requires a quorum; the minority partition cannot grant or renew locks — it loses liveness but preserves safety (no split-brain grants). Clients on the minority side fail to renew, their ephemeral nodes expire on the majority side, and leadership moves to the majority. This is the correct CP behavior; never "make it AP" for a correctness lock.

7. **"Two services need to acquire two locks (A then B) — deadlock?"** → Yes, classic. Enforce a **global lock ordering** (always acquire in a canonical order, e.g. by resource ID), or use lock acquisition with timeouts + fencing so a stuck holder is eventually fenced out. Better: redesign to need a single lock (coarser granularity) or no lock (idempotent + fencing on the resource).

---

## Instant Red Flags (and the fix)

- **"Redis ZSET is the source of truth."** → No — it's a rebuildable materialized view over a durable log/DB. Fix: state the source of truth and the rebuild path.
- **"`ORDER BY score` scales fine."** → O(n) rank, cache thrash on every write. Fix: ZSET / skiplist for O(log n).
- **"Multi-thread the matcher for speed."** → Kills determinism and price-time correctness; lock contention lowers throughput. Fix: single thread per symbol, partition by symbol.
- **"Persist each order to the DB synchronously."** → Blows the µs latency budget. Fix: async replicated journal, ack after durable, deterministic replay.
- **"Ack the client before journaling."** → Loses acked orders on crash. Fix: durably journal + replicate *before* acking.
- **"`SET NX PX` is a safe distributed lock."** → Unsafe under GC/VM pauses; no mutual-exclusion guarantee. Fix: fencing tokens + consensus store for correctness locks.
- **"Just increase the TTL to avoid premature expiry."** → No finite TTL is safe against unbounded pauses. Fix: fencing for safety, short TTL + renew for liveness.
- **"Redlock gives correctness."** → No fencing, fragile timing assumptions. Fix: Redlock for efficiency only; ZK/etcd + fencing for correctness.
- **"Everyone watches the leader znode for election."** → Thundering herd, O(N) on failover. Fix: ephemeral *sequential* znodes, watch only predecessor.
- **"Use wall-clock arrival time for price-time priority."** → Clocks are unreliable and gameable. Fix: priority is the sequencer's monotonic sequence number.
- **"GC pauses are too rare to matter."** → They tail to seconds; that's exactly the failure window. Fix: design safety to hold regardless of pause length.

---

## Memorize-Cold Cheat Sheet

**Redis sorted-set ops**
- `ZADD key score member` — upsert, O(log n).
- `ZINCRBY key delta member` — atomic score delta (avoid read-modify-write), O(log n).
- `ZREVRANK key member` — 0-based rank, highest score = rank 0, O(log n).
- `ZREVRANGE key 0 99 WITHSCORES` — top 100, O(log n + 100).
- `ZCOUNT key (myScore +inf` — count of members above me (cross-shard global rank), O(log n).
- Internals: hashmap (member→score) + skiplist (ordered, with per-pointer **span** for O(log n) rank). p=0.25, max 32 levels. Small sets → listpack.

**Order book / price-time priority**
- Bids: price levels sorted **descending**; Asks: **ascending**. Best bid / best ask = the spread.
- Each price level = **FIFO queue** of orders.
- Match: incoming order sweeps best opposing level front-to-back, then next level.
- Priority key = (price, **sequence number**) — sequence number, not wall clock.
- Single thread per symbol → deterministic. Durability = event-sourced journal + replay. Partition by symbol.
- LMAX Disruptor: pre-allocated ring buffer, sequence-counter coordination, no locks, zero allocation, ~6M ops/s/thread.

**Fencing tokens**
- Lock service issues monotonically increasing token with each grant.
- Every write to the protected resource carries the token.
- Resource stores highest-seen token; **rejects any write with a lower token**.
- Makes mutual exclusion correct regardless of pauses/partitions. TTL becomes a liveness knob only.

**ZooKeeper leader-election / lock recipe**
1. Create **ephemeral sequential** znode under `/election/` → get `n_000000XX`.
2. List children; **lowest sequence = leader** (or lock holder).
3. If not lowest: set a watch on **only your immediate predecessor** (next-lower seq) — avoids thundering herd.
4. On predecessor deletion: re-check; if now lowest, you're leader.
5. Ephemeral → session death auto-deletes your znode → automatic, herd-free failover.
6. etcd equivalent: leases + revisions + `Txn` compare-and-swap; same CP guarantees, quorum required for grants.
