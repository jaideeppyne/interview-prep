# CLASS 21 — HLD Case Studies V: Real-time Leaderboard, Stock Exchange / Matching Engine & Distributed Locking

> FAANG Principal/Staff (L6/L7) prep. ~4 hours. 100% interview-focused.
> Three systems chosen because each has ONE signature problem that separates senior from staff/principal candidates:
> 1. Leaderboard → **ranking at scale with high write rate** (ordered statistics).
> 2. Matching engine → **deterministic, ultra-low-latency, correct sequencing**.
> 3. Distributed lock → **provable mutual exclusion across faulty nodes** (it's a consensus + safety problem in disguise).
>
> The thread connecting all three: *ordering*. A leaderboard orders by score, an exchange orders by price-time, a lock orders critical-section entry. Principal candidates name this and reason about ordering guarantees explicitly.

---

## Scenario Card (state assumptions when sizing)

| Scenario | Population | Write pattern | Steady write QPS | Use when |
|----------|------------|---------------|------------------|----------|
| **A — Casual game** | 10M DAU, 50 updates/user/day | Match-end spikes | ~5.8k avg, ~50k peak | Default interview framing (§1.2) |
| **B — Hyper-engaged esports** | 100M MAU, 1 update/min active | Continuous during events | ~1.67M ZADD/sec | Stress-test sharding math (see PRINCIPAL_DEEPDIVE Drill 1) |

Always name which scenario before quoting QPS or shard counts — mixing A and B produces contradictory answers.

---

# PART 1 — REAL-TIME LEADERBOARD (Gaming)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_LEADERBOARD.md`](GOLD_STANDARD_MOCK_LEADERBOARD.md)

## 1.1 Requirements

**Functional**
- `submitScore(userId, gameId, score)` — frequent, can be absolute or delta.
- `getRank(userId, gameId)` — 1-based rank of a user (signature query).
- `getTopK(gameId, k)` — top-K players.
- `getAround(userId, window)` — players ranked [rank-w, rank+w] (the "see me and my neighbors" view).
- Time-windowed boards: daily / weekly / monthly / all-time / per-tournament.
- Optional: percentile ("you're in the top 3%"), regional/friends leaderboards.

**Non-functional**
- Read-heavy on `getAround`/`getTopK`; write-heavy during peak (boss kill, match end).
- p99 read < 50 ms; updates visible within ~1 s (near-real-time is fine — *not* a financial ledger).
- 100M+ players, 10M DAU, multi-region.
- **Approximation is acceptable** for deep ranks ("rank 4,235,118" vs "4,235,090" — nobody cares). This is the key relaxation that makes scale tractable.

**Principal-level signal:** State the consistency relaxation up front. Exact rank for top-N (say top 10k) where users actually care; approximate rank in the long tail. Most candidates over-engineer exactness for rank #4 million.

## 1.2 Estimation

- 10M DAU, avg 50 score updates/user/day → 500M updates/day ≈ **5.8k writes/s avg, ~50k/s peak** (10x spike at match-end waves).
- Reads: each user opens leaderboard ~20x/day → 200M reads/day ≈ 2.3k/s avg, **~25k/s peak**.
- Storage per entry: userId(8) + score(8) + skiplist overhead (~64B in Redis ZSET) ≈ 80B. 100M entries ≈ **8 GB per board** in RAM. With daily+weekly+monthly+alltime = 4 boards → ~32 GB hot set. Fits in a small Redis cluster; the problem is *throughput and hot keys*, not capacity.

## 1.3 API

```
POST /v1/scores            {userId, gameId, board, score, mode:absolute|delta}
GET  /v1/rank?user&board                 -> {rank, score, percentile}
GET  /v1/top?board&k                      -> [{user,score,rank}...]
GET  /v1/around?user&board&window         -> [...]
```

## 1.4 Data model — why a plain DB fails

`getRank` = "count how many users have score > X". On a SQL table indexed by score:
`SELECT COUNT(*) FROM scores WHERE game=? AND score > ?` — that's an **O(N) scan** per query (or O(rank) with index range count), and you'd run it thousands of times/sec. B-tree gives you range *scan* but not O(log n) *rank*. You need an **order-statistics structure**: a balanced BST / skip list augmented with subtree counts, giving `rank(x)` in O(log n). Redis sorted sets are exactly this.

## 1.5 High-level architecture

```
            (writes)                         (reads)
  Client --> Score Ingest API --> Kafka --> Aggregator --> Redis ZSET (sharded)
                                    |                          ^   ^
                                    v                          |   |
                              Cold store (Cassandra:           |   Read API ---> Client
                              durable score history,        rebuild/         (top, rank, around)
                              source of truth)              recovery
```

- **Redis = serving/index layer, NOT source of truth.** Durable scores live in Kafka log + Cassandra. Redis can be rebuilt by replaying. This separation is the principal move: Redis is an in-memory derived index you can lose and recompute.
- Kafka gives durability + replay + decoupling of spiky writes from Redis.

## 1.6 Redis sorted sets — the core

| Op | Command | Cost |
|---|---|---|
| Upsert score | `ZADD board score user` | O(log n) |
| Increment | `ZINCRBY board delta user` | O(log n) |
| Rank (desc) | `ZREVRANK board user` | O(log n) |
| Score | `ZSCORE board user` | O(1) |
| Top-K | `ZREVRANGE board 0 k-1 WITHSCORES` | O(log n + k) |
| Around | `ZREVRANGE board rank-w rank+w` | O(log n + window) |
| Count in range | `ZCOUNT board min max` | O(log n) |

Implemented as a **skip list** (ordered, for range/rank) + **hash** (member→score, for O(1) score lookup). The skip list nodes carry span counts so `ZRANK` is O(log n), not O(n).

`getAround` = `ZREVRANK` to get rank, then `ZREVRANGE rank-w rank+w`. Two O(log n) ops.

## 1.7 SIGNATURE DEEP DIVE — ranking at scale

### Problem A: Sharding / partitioning the board
A single Redis ZSET is one key → lives on one shard → one CPU. At 50k writes/s on a hot board, one core is the ceiling (Redis is single-threaded per shard; ~100k simple ops/s but ZADD is heavier + network). You cannot trivially shard ONE board by key, because rank is a *global* ordering across all members.

**Option 1 — Score-range sharding.** Partition by score bands: shard0 = [0,1000), shard1=[1000,2000)... Global rank of user = (sum of sizes of all higher-score shards) + local rank within shard.
- Pro: writes spread; rank is computable.
- Con: **skewed distribution** (most players cluster low) → hot shards. Score bands must be adaptive/dynamic. Rebalancing bands online is painful.

**Option 2 — Hash/user sharding + merge.** Each shard holds a random subset of users as a full ZSET. 
- `getRank(user)`: find user's score, then `ZCOUNT(>score)` on **every** shard and sum → scatter-gather, O(shards · log n). Fine for tens of shards.
- `getTopK`: `ZREVRANGE 0 k` on each shard, merge k·shards entries → top-k. Cheap.
- `getAround`: hard — needs global rank first, then a global range query (k-way merge by score across shards). Bounded merge, doable.
- This is the common production pattern: **N independent ZSETs + a scatter-gather coordinator**.

**Option 3 — Two-tier (the principal answer).**
- **Hot tier:** one exact ZSET for top-N (e.g. top 10k–100k) where users demand precise ranks and leaderboard-watching happens. Single key, but small → fits one shard, cache it hard.
- **Cold tier:** approximate rank for everyone else.

### Problem B: Approximate ranking at huge scale
For 100M users you don't need exact rank #4,000,000. Use a **score histogram / bucketed CDF**:
- Maintain `count[bucket]` = number of users in each score bucket (e.g. 10k buckets). A score update is `DECR count[old]`, `INCR count[new]` — O(1), trivially shardable, no ordering structure needed.
- `approxRank(score)` = sum of counts in all higher buckets (prefix sum over a small fixed array, O(buckets) or O(log buckets) with a Fenwick/segment tree).
- **Cost: O(1) writes, O(log B) rank reads, tiny memory.** This is how you serve "top 3.2%" for hundreds of millions cheaply.
- Combine: exact ZSET for top-N, histogram CDF for the tail. `getRank`: if user in hot ZSET → exact; else → bucket-estimated.

A **Count-Min Sketch / t-digest / q-digest** gives percentile estimates with bounded error in sublinear space — name-drop t-digest for streaming quantiles.

### Problem C: Write amplification & hot keys
- One mega-player gets hammered (boss with millions of attackers) → hot member. Or a single board is globally hot.
- **Write batching/coalescing:** if a user's score updates 100x/s, you don't need 100 ZADDs — coalesce to the latest absolute score in a short window (e.g. 200 ms) in the aggregator before writing Redis. Cuts write QPS dramatically. Works because the board is eventually-consistent.
- **Delta aggregation in Kafka consumer:** keyed by user, fold deltas, flush periodically.
- **Hot-key mitigation:** for a hot *read* key (top-K of a popular board), cache the top-K result in a local/CDN cache with 1s TTL — top-K changes slowly and thousands read it. Don't hit Redis 25k/s for the same answer.

### Problem D: Time-windowed boards
- Daily/weekly: key the ZSET by window, e.g. `lb:game42:2026-06-09`. Set a TTL so old daily boards auto-expire. Weekly = separate keys, or roll up.
- "Sliding 1-hour" boards are expensive (need to *expire* old contributions). Approaches: bucket per minute + sum 60 buckets (TTL-based decay), or store (timestamp, delta) events and recompute. Avoid true sliding windows if you can; **tumbling windows are far cheaper** and usually acceptable product-wise.

## 1.8 Bottlenecks & failure

| Bottleneck | Symptom | Mitigation |
|---|---|---|
| Single hot ZSET | one core saturated | shard / two-tier / read cache |
| Write spikes at match-end | Redis CPU spike | Kafka buffer + coalescing |
| Redis loss | board gone | rebuild from Kafka/Cassandra; ZSET is derived |
| getAround across shards | latency | hot tier exact, k-way merge bounded |
| Skew in score-range shards | hot shard | adaptive bands / hash shard instead |

**Failure:** Redis node dies → replica promotes (async repl → may lose last few ms of updates, *acceptable*). Whole cluster lost → replay Kafka from last snapshot into fresh ZSETs; takes minutes; serve approximate-only meanwhile.

## 1.9 Trade-off recap
- ZSET (skip list) buys O(log n) rank vs O(n) in a DB — that's the whole ballgame.
- Exactness is traded for scale: exact top-N, approximate tail via histogram CDF.
- Redis as derived index (rebuildable) vs source of truth (Kafka/Cassandra) — never make Redis authoritative for scores.
- Tumbling vs sliding windows: pick tumbling unless product forces sliding.

---

# PART 2 — STOCK EXCHANGE / MATCHING ENGINE

> **Full mock transcript:** [`GOLD_STANDARD_MOCK.md`](GOLD_STANDARD_MOCK.md)

## 2.1 Requirements

**Functional**
- Accept orders: limit, market, IOC (immediate-or-cancel), FOK (fill-or-kill), cancel, modify.
- Match by **price-time priority**: best price first; within a price level, earliest order first (FIFO).
- Maintain the **limit order book** (LOB) per symbol: bids (buy) descending, asks (sell) ascending.
- Emit: execution reports (fills) to participants; market data (book updates, trades) to the world.
- Pre-trade risk checks; post-trade clearing handoff.

**Non-functional — this is the whole interview**
- **Correctness is absolute.** A wrong/lost/reordered match = financial and regulatory disaster. No "eventually consistent."
- **Deterministic.** Same input sequence → identical output. Required for replay, audit, and regulatory reproducibility.
- **Ultra-low latency:** wire-to-wire **single-digit microseconds** in the core; tens of µs end-to-end. (HFT cares about *tail* latency and *jitter*, not just mean.)
- **Fairness:** orders processed strictly in arrival sequence; no participant jumps the queue.
- **No data loss / durable:** every accepted order survives a crash.
- **High throughput:** 1M+ orders/s per symbol-group at peak (e.g. open/close auctions, news events).

**Principal-level signal:** Immediately separate the **hot path (matching, must be µs and deterministic)** from the **cold path (durability, market-data fan-out, clearing, which can be async)**. Candidates who try to make matching "scalable/distributed" with a database in the loop fail. The matching core is a **single thread**, on purpose.

## 2.2 Estimation / latency budget

```
Wire-to-wire budget (target ~20 µs end-to-end):
  NIC + kernel bypass (DPDK/Solarflare) in    : ~1-2 µs
  Gateway decode + risk check                 : ~2-5 µs
  Sequencer (assign global seq)               : ~1 µs
  Matching engine (book update + match)       : ~0.5-1 µs  <-- single thread, in-RAM
  Journal write (to replicas, async ack)      : off hot path
  Outbound encode + NIC out                   : ~2 µs
```
- A single thread doing in-memory book updates can sustain **millions of orders/s** if there's no I/O, no locks, no GC in the loop. The constraints are cache misses and branch mispredicts, not CPU GHz.
- Throughput math: matching is ~hundreds of ns/order in-cache → 1 order / 300 ns ≈ **3.3M orders/s** theoretical on one core. Real engines do 1–10M msg/s per instance.

## 2.3 API (FIX-like)

```
NewOrderSingle  {clOrdId, symbol, side, qty, price, type, tif}
OrderCancelRequest {clOrdId, origClOrdId}
OrderCancelReplace {...}
-> ExecutionReport {orderId, status:New|PartiallyFilled|Filled|Canceled|Rejected,
                    lastPx, lastQty, leavesQty, seqNum}
MarketData feeds: L1 (top of book), L2 (full depth), Trade ticks
```
Protocols: **FIX** (session layer), binary **SBE / ITCH / OUCH** (Nasdaq) for low latency. Kernel-bypass UDP multicast for market data.

## 2.4 Data model — the Limit Order Book

```
ASKS (sell, ascending)            BIDS (buy, descending)
 price 101.0 -> [o7, o9]          price 100.5 -> [o3, o5, o8]   <- best bid
 price 101.5 -> [o2]              price 100.0 -> [o1, o4]
 price 102.0 -> [o6]              price  99.5 -> [o10]
        ^ best ask
 spread = best_ask - best_bid = 101.0 - 100.5 = 0.5
```

Structure:
- **Per price level:** a FIFO queue (doubly linked list) of orders → time priority, O(1) add to tail, O(1) cancel by node pointer.
- **Price levels:** an array/map indexed by price (prices are discrete *ticks* → use a flat array indexed by `price/tick`, NOT a tree). Array indexing = O(1), cache-friendly, no pointer chasing. Best bid/ask tracked as pointers, advanced on level exhaustion.
- Order id → node pointer hash map for O(1) cancel.

This array-of-levels design (vs a balanced tree) is a **key low-latency insight**: ticks are bounded and dense, so direct indexing beats O(log n) tree traversal and avoids cache-unfriendly pointer chasing.

Matching: incoming buy at price P → walk asks from best upward while `ask_price <= P`, fill FIFO at each level, generate trades, decrement quantities, remove filled orders. Residual qty rests in the book.

## 2.5 High-level architecture

```
 Participants
    | FIX/binary, kernel bypass
    v
 +----------+   +-----------+   +------------------+   +-------------+
 | Gateways |-->| Risk/Pre- |-->|   SEQUENCER      |-->| Matching    |
 | (decode, |   | trade chk |   | (single global   |   | Engine      |
 |  N of    |   | (margin,  |   |  order, assigns  |   | (single     |
 |  them)   |   |  fat-fin) |   |  seq numbers)    |   |  thread/    |
 +----------+   +-----------+   +--------+---------+   |  symbol grp)|
                                         |             +------+------+
                                         v                    | (sequenced
                                  +------+------+             |  event stream)
                                  |  Journal /  |<------------+
                                  |  Replicas   |  deterministic replay
                                  +------+------+
                                         |
                          +--------------+--------------+
                          v                             v
                   Market Data Pub                Clearing /
                   (UDP multicast,                Settlement (async)
                    L1/L2/trades)
```

## 2.6 SIGNATURE DEEP DIVE — deterministic, single-threaded, low-latency, durable matching

### (a) Why single-threaded?
- Matching is inherently sequential: the result of order N depends on the book state after order N-1. Concurrency = locks = nondeterminism + latency.
- A **lock-free single writer** has no contention, no lock latency, perfect cache locality, fully deterministic. This is the **LMAX Disruptor** insight: a single business-logic thread fed by a lock-free ring buffer can do 6M+ TPS because it never blocks, never allocates, stays in L1/L2 cache.
- **Partition by symbol** for horizontal scale: AAPL on engine 1, MSFT on engine 2. Each symbol's book is independent (no cross-symbol matching for simple equities), so this is embarrassingly parallel *across* symbols while each symbol stays single-threaded. Symbol groups assigned to cores/instances.

### (b) The Disruptor pattern (mechanical sympathy)
```
 Producers (gateways) --> [ Ring Buffer (pre-allocated, power-of-2) ] --> Consumers
       publish seq                      |                          (journal, replicate,
                                        |                           match, marketdata)
                                 sequence barriers
```
- Pre-allocated ring buffer → **zero garbage** in steady state (no GC pauses — critical; a 10ms GC pause is 10,000 µs, catastrophic). Java engines use off-heap / object pools; many use C++/Rust.
- Single sequence number is the ordering authority. Consumers (journaller, replicator, matcher, publisher) run as a dependency graph reading from the same ring — journal & replicate happen *before* the match is published, but in parallel pipelined stages.
- Busy-spin, thread pinning to cores, NUMA awareness, cache-line padding to avoid false sharing.

### (c) Sequencing for fairness
- The **sequencer** is the single point that imposes a total order on all incoming orders → assigns monotonic seq numbers. This *is* the fairness guarantee: matching consumes strictly in seq order. 
- Fairness debates: pure FIFO favors whoever's physically closest (co-location). Some venues add **speed bumps** (IEX 350µs delay) or randomized batch auctions to neutralize the latency race. Mention this — it's a principal-level nuance about *fairness vs raw speed*.

### (d) Deterministic replay / event sourcing for recovery
- The journal is the **ordered, durable log of input events** (accepted orders), NOT of book state. 
- Recovery = replay the journal through the *same deterministic matching code* from the last snapshot → reconstructs the exact book and all fills. Because matching is deterministic (no wall-clock, no randomness, no concurrency), replay is bit-identical.
- **Rules for determinism:** no `System.currentTimeMillis()` in logic (timestamps come *in* the event), no hash-map iteration order dependence, no floating-point nondeterminism, no random. Time is an input, not a side effect.
- **Snapshots** periodically to bound replay time: snapshot book state + last seq; on restart, load snapshot, replay journal tail.

### (e) No-data-loss durability without killing latency
- Order is **journaled to N replicas before** an execution report is released to the participant (so a confirmed fill always survives). But this is pipelined, not blocking the matcher's next order.
- Pattern: **replicate-then-process** or quorum-ack. LMAX: 3 replicas, order acknowledged only after replicated; failover promotes a hot replica that has the same journal → it's already in the same state (it replayed the same inputs). 
- **Active-passive hot-hot:** secondary engine consumes the same sequenced stream and stays in lock-step; on primary failure it's already warm at the same seq. Failover in ms, no state loss.

### (f) Risk / gateway checks (pre-trade)
- Done at the gateway/risk stage *before* sequencing: credit/margin limits, max order size (fat-finger), price collars, self-trade prevention, rate limits. Kept off the matching hot path. Reject early and cheap.

### (g) Market data fan-out
- After a match, emit book deltas + trades. **UDP multicast** to thousands of subscribers (one send, network fans out) — TCP unicast to thousands would be O(N) sends and head-of-line blocking.
- Sequence-numbered packets + a **retransmit/recovery channel** (TCP or request-rewind) for gap fill, since UDP can drop. L1 (top) vs L2 (full depth) vs L3 (per-order) feeds at different rates/prices.
- Conflation for slow consumers (send latest book snapshot, drop intermediate deltas) — but never for the canonical feed.

## 2.7 Bottlenecks & failure

| Concern | Issue | Handling |
|---|---|---|
| GC pause | 10ms = death | zero-alloc, off-heap, C++/Rust, object pools |
| Single-thread ceiling | one core/symbol | partition by symbol across engines |
| Journal I/O | sync write slow | batch + replicate in pipeline, NVMe, async ack |
| Network jitter | tail latency | kernel bypass, busy-spin, co-lo, core pinning |
| Engine crash | state loss? | replicas in lock-step + replayable journal |
| Multicast drop | missed updates | seq numbers + retransmit channel |
| Hot symbol | event-day spike | dedicate a whole engine/core to it |

**Failure model:** primary engine dies → passive replica (same seq, same state) promotes; gateways reconnect; participants reconcile via seq numbers. Because everything is sequenced and journaled, there is a single authoritative ordering to recover to — **no split-brain on the book** because there is exactly one active matcher per symbol (enforced by leader election — see Part 3!).

## 2.8 Trade-off recap
- Single-thread determinism over multi-thread parallelism — bought correctness + replayability + µs latency, paid with per-symbol scaling only.
- Array-of-price-levels over tree — bought cache-friendly O(1), paid with bounded/dense tick assumption.
- In-memory book over DB-backed — bought speed, paid with needing journal+replay for durability.
- UDP multicast over TCP — bought fan-out scale, paid with manual gap recovery.

---

# PART 3 — DISTRIBUTED LOCKING / COORDINATION SERVICE

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_DIST_LOCK.md`](GOLD_STANDARD_MOCK_DIST_LOCK.md)

## 3.1 Requirements & the core problem

**Functional**
- `acquire(lockName)` / `release(lockName)` across many independent nodes.
- Leader election (exactly one active node — note: the matching engine above needs this!).
- Read locks vs write locks (shared vs exclusive).
- Membership / config coordination, watches/notifications.

**Non-functional — the entire interview is one word: SAFETY**
- **Mutual exclusion must hold even under:** node crashes, network partitions, GC pauses, clock skew, process freezes. 
- **Liveness:** a crashed lock-holder must not block the lock forever.
- These two are in tension and you **cannot have perfect both** under asynchrony (FLP). You bias toward safety and use timeouts for liveness.

**Principal-level signal:** State immediately that there are two failure realms — (1) the lock *service* can fail (solve with consensus/replication), and (2) the lock *client* can fail or pause (solve with TTL/lease + **fencing tokens**). Most candidates only solve #1 and ship an *unsafe* lock. The fencing token discussion is the senior-vs-staff filter.

## 3.2 The naive (broken) Redis lock

```
SET lock_key my_uuid NX PX 30000     # acquire: set if not exists, 30s TTL
# ... do work ...
# release: delete only if still mine (Lua: if GET==uuid then DEL)
```
TTL provides liveness (auto-release if holder dies). But this is **unsafe**:
- **The GC-pause problem:** Client A acquires (TTL 30s) → A stalls (GC/STW pause/VM freeze) for 35s → lock TTL expires → Client B acquires → A wakes up, *believes it still holds the lock*, writes to storage → **two writers**. Mutual exclusion violated.
- TTLs depend on time, and **distributed time is unreliable** (clock skew, pauses). You cannot make exclusion safe with timeouts alone.

## 3.3 SIGNATURE DEEP DIVE — making it actually correct

### (a) Fencing tokens — the fix for the GC-pause problem
- Every lock grant returns a **monotonically increasing token** (33, 34, 35, ...).
- The **protected resource** (DB, storage service) must check the token and **reject any write with a token lower than the highest it has seen.**
```
 A acquires (token=33) --STALL-->            (TTL expires)
 B acquires (token=34) --> writes, storage records max=34
 A wakes, writes with token=33 --> storage sees 33 < 34 --> REJECT
```
- This makes correctness independent of clocks and pauses. **The lock alone is never sufficient; the resource must participate in fencing.** This is *the* principal-level point: locks don't prevent the harm, fenced resources do.
- Requires monotonic token generation (a consensus log index, ZooKeeper zxid, or etcd revision is naturally monotonic — free fencing token).

### (b) Lock service via consensus (the correct service-side design)
- Use **ZooKeeper (ZAB)** or **etcd (Raft)** — a replicated state machine over a majority quorum. The lock state is committed only when a **majority** agrees → survives minority failures, no split-brain (a partition's minority side can't make progress, so it can't grant a conflicting lock).
- This solves failure realm #1 (service durability/consistency). The lock decision is linearizable.
- etcd/ZK give you the monotonic revision/zxid → use it as the fencing token. Beautiful synergy.

### (c) ZooKeeper ephemeral znodes + watches → leader election / locks
```
/lock/  
   guid-0000000017   (created by client A, EPHEMERAL+SEQUENTIAL)
   guid-0000000018   (client B)
   guid-0000000019   (client C)
```
- Each contender creates an **ephemeral sequential** znode. Lowest sequence number = lock holder / leader.
- **Ephemeral** = znode auto-deleted when that client's session expires (heartbeat lost) → automatic, *consistent* release on crash (the ensemble decides session death by majority, not a unilateral TTL guess).
- **Lease:** the ZK session itself is the lease (heartbeated). Session timeout → ephemeral nodes vanish → next-lowest becomes leader.
- Sequential number = fencing token.

### (d) Herd effect & how to avoid it
- **Naive:** all waiters `watch` the lock node. When it's released, ZK notifies **all** of them → they all wake and stampede the server → "**herd effect**".
- **Fix:** each client watches **only the znode immediately before it** in sequence order. Release of node N wakes *only* N+1. This converts an O(N) stampede into O(1) wakeups → a clean queue. Same trick for leader election (each watches its predecessor; predecessor death promotes exactly the next one).

### (e) Read vs write locks (shared/exclusive)
- Write lock: must wait for ALL lower-sequence read AND write nodes.
- Read lock: must wait only for lower-sequence **write** nodes (multiple readers coexist).
- Implement by encoding `read-`/`write-` prefixes in znode names and watching the appropriate predecessor. Watch the nearest lower **write** node (for a reader) or nearest lower node of any type (for a writer).

### (f) The Redlock controversy (must-know)
- **Redlock** (Redis) acquires the lock on a **majority of N independent Redis masters** to tolerate node failure without a single point.
- **Martin Kleppmann's critique:** Redlock relies on **bounded clocks and bounded pauses** for correctness. A GC pause or clock jump can break mutual exclusion. It's a "**timing-dependent**" lock — safe enough for *efficiency* (avoid duplicate work) but **not safe for correctness** (must not have two holders).
- **Antirez's rebuttal:** with NTP-bounded drift and fencing it's acceptable; the assumptions are reasonable in practice.
- **Principal verdict:** For correctness-critical mutual exclusion, use a **consensus-based** service (ZK/etcd) **with fencing tokens**. Redlock is acceptable only for the *efficiency* use case (idempotent/duplicate-suppression) where a rare double-acquire is merely wasteful, not harmful. Know which use case you're in. This framing — **lock-for-efficiency vs lock-for-correctness** — is exactly what staff/principal interviewers probe.

## 3.4 Comparison table

| | ZooKeeper | etcd | Redis (single) | Redlock | Chubby (Google) |
|---|---|---|---|---|---|
| Consensus | ZAB | Raft | none | quorum of masters | Paxos |
| Safe under pause/clock-skew? | yes (+fencing) | yes (+fencing) | no | **no** | yes |
| Fencing token | zxid | mod-revision | none built-in | none | sequencer |
| Auto-release | ephemeral+session | lease+TTL | TTL | TTL | session |
| Watches | yes | yes (watch) | pub/sub | no | event |
| Best for | coordination/election | k8s, config | cache-grade locks | efficiency locks | infra leases |
| Latency | ms | ms | sub-ms | sub-ms | ms |

## 3.5 Failure modes

| Failure | Effect | Mitigation |
|---|---|---|
| Lock holder crashes | lock stuck | TTL/lease/ephemeral → auto-release |
| Holder GC-pauses past TTL | two holders | **fencing tokens** (the real fix) |
| Network partition | minority can't grant | majority quorum (consensus) prevents split-brain |
| Clock skew | TTL miscomputed | don't trust clocks for safety; use monotonic tokens |
| ZK ensemble loses quorum | unavailable (CP) | sacrifice availability over safety (correct trade-off) |
| Watch herd | server overload | watch predecessor only |
| Client doesn't renew lease | premature release mid-work | size TTL > max work; renew heartbeat; fence anyway |

CP vs AP: a correctness lock MUST be **CP** (ZK/etcd are CP — they become *unavailable* in a partition rather than risk two holders). An AP store (Redis/Dynamo) cannot give safe mutual exclusion. Naming this is a strong signal.

---

# CROSS-CUTTING: PRINCIPAL-LEVEL SIGNALS (the meta)
- **Leaderboard:** "Redis is a derived, rebuildable index — not source of truth — and exactness is a product decision (exact top-N, approximate tail via CDF/histogram)."
- **Exchange:** "Matching is single-threaded *on purpose* for determinism and µs latency; scale across symbols, never within a symbol; durability via replayable journal + lock-step replicas; GC is the enemy."
- **Locks:** "There are two failure realms — service failure (consensus) and client pause (fencing tokens). A lock without fencing is unsafe. Distinguish lock-for-efficiency from lock-for-correctness; for correctness use CP + fencing, never Redlock."
- All three are **ordering problems**; articulate the ordering guarantee and where it's enforced.
- All three separate a **fast/derived plane** from a **durable/authoritative plane**.

---

# 12 INTERVIEW DRILL-DOWN Q&A

**Q1. Why can't you just use a SQL `ORDER BY score LIMIT k OFFSET r` for leaderboard rank?**
A: `OFFSET r` scans and discards r rows → O(r) per query; `COUNT(*) WHERE score>x` is O(rank). At 100M users and thousands of rank queries/s it collapses. You need an order-statistics structure (augmented skip list / Fenwick tree) for O(log n) rank. Redis ZSET is exactly that.

**Q2. 200M-player board, one Redis key — how do you serve rank?**
A: Don't keep one global exact ZSET. Two-tier: exact ZSET for top-N (single small key, cached), and a bucketed score histogram (Fenwick tree) for approximate rank/percentile of the tail — O(1) writes, O(log B) reads, trivially shardable. If exactness for everyone is mandated, hash-shard into N ZSETs and scatter-gather `ZCOUNT(>score)` summed across shards.

**Q3. Why is a stock matching engine single-threaded? Isn't that a scalability anti-pattern?**
A: Matching is inherently sequential (order N's outcome depends on the book after N-1). Single-thread eliminates locks → zero contention, deterministic output (needed for replay/audit), and L1-cache-resident µs latency (LMAX Disruptor does 6M+ TPS this way). You scale *across* symbols (independent books), not within one. Per-symbol single-thread is a feature, not a limit.

**Q4. How does the exchange recover after a crash without losing orders or producing different fills?**
A: Event-source the *input* order stream to a durable, replicated journal (committed before acks). Recovery = load last snapshot + replay journal tail through the *same deterministic* matching code → bit-identical book and fills. Determinism requires: time-as-input (no wall-clock in logic), no concurrency, no hash-iteration-order or FP nondeterminism. Hot-standby replicas consume the same sequenced stream and stay in lock-step for ms failover.

**Q5. Why fencing tokens? Doesn't a TTL already free a dead lock?**
A: TTL handles a *dead* holder but not a *paused* one. A GC/STW pause longer than the TTL lets the lock expire and be re-granted while the original holder still believes it holds it → two writers. Fencing tokens (monotonic, checked by the resource which rejects stale tokens) make safety independent of clocks/pauses. The lock alone can't prevent the harmful write; the fenced resource does.

**Q6. Walk the GC-pause double-acquire scenario and where each defense fails/works.**
A: A acquires(t=33, TTL 30s) → A pauses 35s → TTL expires → B acquires(t=34), writes (resource records max=34) → A resumes, writes with t=33 → resource sees 33<34 → rejects. TTL alone: fails (both held). Consensus service: still fails (it correctly granted to B; A doesn't know). Fencing: works (stale write rejected). Conclusion: combine consensus (service safety) + fencing (client-pause safety).

**Q7. Why is Redlock controversial; when is it acceptable?**
A: Redlock's correctness assumes bounded clock drift and bounded pauses; violate those and mutual exclusion breaks (Kleppmann). It's fine for **efficiency** locks (suppress duplicate idempotent work — a rare double-run just wastes CPU) but **not** for **correctness** locks (must never have two holders). For correctness use CP consensus (ZK/etcd) + fencing.

**Q8. How do you avoid the thundering herd in a ZooKeeper lock?**
A: Don't let all waiters watch the lock node (release wakes all → O(N) stampede). Use ephemeral-sequential znodes and have each client watch **only its immediate predecessor**. Releasing node N wakes exactly N+1 → an O(1) hand-off queue. Same pattern for leader election.

**Q9. Leaderboard write spikes 10x at match-end. Protect Redis.**
A: Buffer writes through Kafka to decouple spike from Redis. Coalesce per-user updates in a short window (keep latest absolute score, or fold deltas) before writing — turns N ZADDs into 1. Cache hot read results (top-K) with ~1s TTL behind the API. Board is eventually-consistent so coalescing is safe.

**Q10. Why array-of-price-levels instead of a balanced tree for the order book?**
A: Prices are discrete, bounded ticks → dense. A flat array indexed by `price/tick` gives O(1) level access, contiguous cache-friendly memory, and no pointer-chasing/rebalancing. A tree gives O(log n) plus cache-hostile traversal. With per-level FIFO linked lists you get O(1) add/cancel and exact price-time priority. Best bid/ask are cached pointers advanced on exhaustion.

**Q11. How does an exchange fan market data to thousands of subscribers at low latency?**
A: UDP multicast — one send, the network replicates to all subscribers (TCP unicast would be O(N) sends + head-of-line blocking). Sequence-number every packet; provide a retransmit/recovery channel for gap fill since UDP drops. Tiered feeds (L1 top-of-book / L2 depth / L3 per-order). Conflation for slow consumers, never on the canonical feed.

**Q12. Your matching engine needs exactly-one active instance per symbol. How?**
A: Leader election via a CP coordination service (ZK ephemeral-sequential / etcd lease). The leader is the active matcher; its lease/session heartbeats. On failure the ephemeral node vanishes and the next-in-line (already a lock-step hot replica) promotes. The monotonic election epoch doubles as a fencing token so a zombie old-leader's late writes/publishes are rejected — preventing split-brain on the book. (This is why Part 2 depends on Part 3.)

---

# COMMON PITFALLS
- **Leaderboard:** making Redis the source of truth; computing exact rank for the long tail; true sliding windows when tumbling suffices; one global hot ZSET with no sharding/cache; ignoring write coalescing.
- **Exchange:** putting a database in the matching hot path; multi-threading the matcher; nondeterministic logic (wall-clock, random, hash order) that breaks replay; ignoring GC pauses; TCP unicast for market data; forgetting durability-before-ack.
- **Locks:** shipping a TTL-only lock with no fencing; using an AP store (Redis/Dynamo) for a correctness lock; thundering-herd watches; assuming clocks are reliable; conflating efficiency vs correctness locks; ignoring the partition (CP) trade-off.

---

# 5 EXERCISES
1. **Design the bucketed-CDF approximate ranker.** Specify bucket granularity, the Fenwick tree update/query, error bounds, and how you reconcile it with the exact top-N ZSET. Compute memory for 200M users at 10k buckets and the p99 of `getRank`.
2. **Prove your matching engine is deterministic.** List every source of nondeterminism in a typical Java service and how you neutralize each; then design the snapshot+journal-replay recovery and estimate recovery time given 5M orders/s and snapshots every 10M orders.
3. **Build a fenced lock end-to-end.** Use etcd: acquire with lease, return mod-revision as fencing token, and modify a downstream key-value resource to reject stale tokens. Then script the GC-pause race and show the stale write is rejected.
4. **Eliminate the ZooKeeper herd.** Implement ephemeral-sequential lock with predecessor-watch, extend to read/write (shared/exclusive) locks, and argue O(1) wakeups under contention of 10k waiters.
5. **Latency-budget a co-located exchange.** Allocate a 15 µs wire-to-wire budget across NIC/kernel-bypass, decode, risk, sequence, match, journal-replicate, encode, NIC-out. Identify which stages are on vs off the hot path and where a 10 ms GC pause would land you on the latency distribution.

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
