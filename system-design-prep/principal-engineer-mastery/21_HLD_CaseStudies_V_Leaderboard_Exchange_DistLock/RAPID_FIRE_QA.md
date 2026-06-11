# RAPID-FIRE Q&A — Leaderboard, Matching Engine, Distributed Locking

> **Canonical numbers (matching engine):** wire-to-wire **~20 µs**; matching step **~0.5–1 µs** (sub-microsecond match decision) — see `LECTURE.md` §2.2 / `GOLD_STANDARD_MOCK.md`.

## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff HLD flashcard bank. Each answer 1–3 tight sentences. Above standard interview level. Test yourself: read **Q**, answer aloud, then check **A**.

---

## Leaderboard

**Q [must]:** Why is a Redis Sorted Set (ZSET) the canonical primitive for a leaderboard?
**A:** It maintains a score→member ordering with O(log n) inserts/updates and O(log n + m) range reads, giving you rank, top-N, and "around me" queries from a single structure. The score doubles as the ranking key and the member as the user id.

**Q [deep]:** What is the internal data structure of a Redis ZSET and why two structures?
**A:** A skiplist for ordered range/rank operations plus a hash map (dict) from member→score for O(1) score lookups. The dual structure trades memory for making both "rank of X" and "score of X" fast.

**Q [deep]:** Why a skiplist instead of a balanced BST (red-black/AVL) for the ZSET?
**A:** Skiplists give the same O(log n) bounds with far simpler, lock-friendly, range-traversal-friendly code, and probabilistic balancing avoids rotation complexity. Antirez chose it explicitly for implementation simplicity and good cache/range behavior.

**Q [deep]:** How does a skiplist achieve O(log n) search?
**A:** Each node is promoted to higher express lanes with probability p (typically 0.25–0.5), so expected level count is O(log n) and you skip ~1/p nodes per level. Search descends levels, moving forward until the next node overshoots.

**Q [deep]:** How does Redis compute ZRANK in O(log n) given a skiplist is a linked structure?
**A:** Each forward pointer stores a `span` (number of nodes it skips); summing spans along the search path yields the rank without a linear walk. This is the key augmentation that makes rank queries logarithmic.

**Q [must]:** Commands for "increment score" and "get my rank"?
**A:** `ZINCRBY key delta member` to bump score atomically, `ZREVRANK key member` for 0-based rank from the top (or `ZRANK` for ascending). `ZSCORE` returns the raw score.

**Q [must]:** How do you fetch the top-10 plus the slice around a given user?
**A:** `ZREVRANGE key 0 9 WITHSCORES` for the leaderboard head, then `ZREVRANK` to find the user's rank r and `ZREVRANGE key r-2 r+2 WITHSCORES` for the neighborhood. Two round trips, both O(log n + m).

**Q [must]:** What breaks when a single ZSET holds 100M+ members?
**A:** Memory (one Redis node), single-key hot-shard write contention, and slow `O(n)`-ish full scans for analytics. You shard, and a single global key becomes a write bottleneck under high update rates.

**Q [must]:** How do you shard a global leaderboard while still answering global rank?
**A:** Partition members across N shards (by user-id hash), each holding a local ZSET; global rank of X = its local rank plus the count of members with higher scores in every other shard. The cross-shard count is the expensive part you must engineer around.

**Q [deep]:** How do you compute exact global rank across shards efficiently?
**A:** Scatter the user's score s to all shards, each returns `ZCOUNT (s +inf)` (members above s), and you sum the counts +1. This is O(shards · log n) and parallelizable, but cost grows with shard count.

**Q [must]:** Why is exact global rank often abandoned in favor of approximate rank?
**A:** Exact cross-shard rank requires fan-out on every read and tight consistency, which doesn't scale to millions of QPS; users rarely need the precise integer rank beyond the top, so approximation is acceptable. "You are ~#12,438" is good enough below the leaderboard head.

**Q [must]:** Describe a histogram/bucket approach to approximate rank.
**A:** Maintain a count of users per score-bucket (e.g., via a coarse ZSET or count-min-style histogram); rank ≈ sum of counts of all higher buckets, refined by interpolation within the user's bucket. O(buckets) read, no fan-out, eventually consistent.

**Q [must]:** When do you keep the top-K exact but everyone else approximate?
**A:** Almost always: the top board (top 100/1000) is small, hot, and demands exactness for prizes; deep ranks are tolerant of error. Keep an exact small ZSET for the head and a histogram for the long tail.

**Q [must]:** How do you handle ties in a leaderboard?
**A:** Redis breaks score ties lexicographically by member, which is deterministic but arbitrary; for fairness encode a tiebreaker (e.g., earlier timestamp wins) into the score using a composite float or a packed integer. Define tie semantics explicitly with the interviewer.

**Q [must]:** How do you pack a timestamp tiebreaker into a single ZSET score?
**A:** Use a 64-bit composite: high bits = points, low bits = (maxTimestamp − achievedAt) so earlier achievers sort higher; store as a double only if precision (53-bit mantissa) suffices, else use lexicographic members. Watch the double-precision limit.

**Q [deep]:** Why is the IEEE-754 double mantissa (53 bits) a real constraint here?
**A:** Redis scores are doubles, so integer scores beyond 2^53 lose precision and ranking corrupts silently. For large composite keys use `ZADD` with lexicographic ordering (equal scores + ordered members) instead of overflowing the score.

**Q [must]:** Time-windowed leaderboards (daily/weekly/all-time) — how?
**A:** Keep separate ZSETs keyed by window (`lb:2026-06-09`), write to the relevant ones on each event, and TTL-expire old windows. For "weekly" you can `ZUNIONSTORE` seven daily sets or maintain a rolling set.

**Q [must]:** How do you build "all-time" without storing every event forever?
**A:** Maintain a persistent all-time ZSET updated incrementally on each score event; you never replay history, you just `ZINCRBY`. Periodically snapshot for durability.

**Q [must]:** How do you make leaderboard updates durable beyond Redis memory?
**A:** Treat Redis as a read/rank cache and persist the source of truth (score events) in an append-only store (Kafka + DB); rebuild the ZSET from the log on cold start. Redis AOF/RDB gives intra-Redis durability but the event log is authoritative.

**Q [must]:** Read-heavy leaderboard at massive scale — how do you scale reads?
**A:** Redis replicas serve `ZRANGE`/`ZRANK` reads, and you cache the (slowly changing) top-N board in a CDN/edge with short TTL. Most traffic is "show me the top board," which is highly cacheable.

**Q [must]:** How do you prevent a hot key when millions watch the same top-N board?
**A:** Cache the rendered top-N at the app/edge layer and refresh it every few hundred ms rather than serving each request from Redis. The top board changes slowly relative to read QPS.

**Q [must]:** A user's score updates 10k/sec (hot member) — problem and fix?
**A:** Every `ZINCRBY` re-positions the member in the skiplist, and replication amplifies writes. Coalesce updates in a write-back buffer (aggregate deltas over a window, flush periodically) to collapse N updates into one.

**Q [must]:** How do you guarantee atomic "increment score and read new rank"?
**A:** A Lua script run by Redis executes `ZINCRBY` then `ZREVRANK` atomically in one round trip with no interleaving. Lua scripts are the transaction primitive of choice in Redis.

**Q [deep]:** Why prefer Lua over MULTI/EXEC for leaderboard ops?
**A:** Lua lets logic depend on intermediate values (compute then branch) within atomic execution, which MULTI/EXEC can't since it queues blindly. Lua also avoids extra round trips.

**Q [must]:** How would you support 100k score-updates/sec ingestion reliably?
**A:** Put updates on a partitioned Kafka topic (partition by user id), consumers apply them to the right ZSET shard idempotently, decoupling spikes from Redis. Backpressure and replay come for free.

**Q [must]:** How do you make score-update processing idempotent against retries?
**A:** Carry an event id / monotonic sequence per user and store the last-applied seq; reject or no-op out-of-order or duplicate events. For absolute scores use `ZADD` with the authoritative value rather than `ZINCRBY` deltas.

**Q [must]:** Absolute `ZADD` vs delta `ZINCRBY` for at-least-once delivery — which is safer?
**A:** `ZADD` with the recomputed absolute score is naturally idempotent (replaying sets the same value), while `ZINCRBY` double-counts on redelivery. Prefer absolute writes when the source of truth holds the running total.

**Q [must]:** How do you handle "percentile rank" (top 5%) cheaply?
**A:** `ZCARD` gives total N, `ZREVRANK` gives position r; percentile = r/N, all O(log n). For sharded setups use the histogram counts to estimate N and position.

**Q [must]:** Leaderboard consistency model you'd commit to?
**A:** Eventually consistent for global/approximate ranks (a few hundred ms lag), strongly consistent only for the small exact top-K used in payouts. State this tradeoff explicitly; users tolerate rank lag.

**Q [must]:** How do you detect/counter cheating in score submissions?
**A:** Validate scores server-side against game-physics bounds and rate limits, sign client events, and flag statistical outliers for the exact top-K before awarding prizes. Never trust client-reported scores directly.

**Q [must]:** Memory cost of a 50M-member ZSET, and how to shrink it?
**A:** Roughly tens of bytes per member (skiplist node + dict entry + sds member string), so 50M ≈ multiple GB. Shorten member ids (use integer ids), shard across nodes, and drop inactive members to a cold store.

**Q [must]:** When would you NOT use Redis ZSET for a leaderboard?
**A:** When you need exact global rank over billions of entries with strong consistency and rich analytical queries — then a columnar/OLAP store or a purpose-built ranking service over sorted partitions fits better. ZSET shines for hot, top-N, real-time boards.

---

## Matching Engine

**Q [must]:** Why is the core matching engine single-threaded?
**A:** A single thread processing one order at a time gives deterministic ordering, no locks, no race conditions, and trivially correct price-time priority. Determinism is worth more than parallelism here because correctness and replayability are paramount.

**Q [must]:** Doesn't single-threaded cap throughput — how does it still hit millions of orders/sec?
**A:** The hot path does only in-memory book mutations (no I/O, no syscalls, no allocation), so a single core executes millions of ops/sec; I/O, persistence, and networking are handled by other threads. LMAX Disruptor demonstrated 6M+ ops/sec single-threaded.

**Q [deep]:** What is the LMAX Disruptor and why does it matter?
**A:** A lock-free ring buffer that hands events between threads via memory barriers and sequence counters instead of locks/queues, eliminating contention and garbage. It feeds the single-threaded business logic at sub-microsecond latency.

**Q [deep]:** Why is a lock-free ring buffer faster than a `BlockingQueue`?
**A:** No lock contention, no condition-variable wakeups, preallocated slots (zero GC), and cache-friendly sequential access; producers/consumers coordinate via CAS on sequence numbers. Queues thrash cache and serialize on locks.

**Q [must]:** Explain price-time priority.
**A:** Orders match best price first; among equal prices, the earliest-arriving order fills first (FIFO at each price level). It's the fairness rule that makes matching deterministic and front-running-resistant.

**Q [must]:** Data structure for the order book?
**A:** A price-indexed map of price levels (e.g., a sorted structure / array of buckets), each level a FIFO queue of resting orders; bids descending, asks ascending. Best bid/ask are the extremes, accessed in O(1) with a cached pointer.

**Q [must]:** Why not a single balanced tree of all orders?
**A:** Matching needs best-price in O(1) and time-FIFO within a price, so a price→queue map (with O(1) best-price access) beats a global tree that mixes the two priorities. Price levels are sparse and clustered, favoring per-level queues.

**Q [must]:** How are limit orders matched against the book?
**A:** A new buy limit crosses while its price ≥ best ask, consuming resting asks FIFO at each level until filled or no longer crossing; the remainder rests as a new bid level. Symmetric for sells.

**Q [must]:** Market order vs limit order in the engine?
**A:** A market order matches against the best available prices immediately regardless of price (subject to protections), while a limit order has a worst price and rests if unmatched. Market orders never rest.

**Q [must]:** What is a marketable limit order?
**A:** A limit order whose price already crosses the opposite side, so it executes immediately like a market order up to its limit price, then rests any remainder. It blurs the market/limit distinction at submission.

**Q [must]:** How do IOC and FOK order types affect matching?
**A:** IOC (Immediate-Or-Cancel) fills whatever it can now and cancels the rest; FOK (Fill-Or-Kill) fills entirely immediately or cancels completely. Both never rest in the book.

**Q [must]:** Why must the matching engine be deterministic across replays?
**A:** Given the same ordered input stream, it must produce identical trades so you can rebuild state by replay, audit/regulatory reconstruction is exact, and hot/cold replicas converge. Determinism = no clock reads, no randomness, no thread interleaving in business logic.

**Q [must]:** How does event sourcing fit the matching engine?
**A:** The engine consumes an immutable, ordered command log (place/cancel/amend) and emits an event log (trades, book deltas); state = fold over events, so any point-in-time state is reconstructible by replay. The log is the source of truth, not the in-memory book.

**Q [must]:** Snapshots vs pure replay for recovery — why both?
**A:** Pure replay from genesis is too slow after billions of events, so you periodically snapshot the book and replay only events after the snapshot's sequence. Snapshot + tail-replay bounds recovery time.

**Q [must]:** How do you make recovery deterministic with snapshots?
**A:** Snapshot at a precise sequence number, and on restart load snapshot N then replay events N+1.. exactly; never mix in live input until caught up. The sequence number is the synchronization anchor.

**Q [must]:** How does a hot-standby replica stay in sync?
**A:** Both primary and replica consume the same ordered input log and apply identical deterministic logic, so the replica's book matches; on failover it's already warm at the same sequence. This is state-machine replication.

**Q [must]:** What is the input sequencer's role?
**A:** A single component assigns a total order (monotonic sequence numbers) to all incoming commands before they hit the engine, defining the canonical order everyone replays. Total ordering is what makes determinism possible.

**Q [must]:** How do you achieve microsecond latency end-to-end?
**A:** Keep the hot path in-memory and lock-free, pin threads to cores, avoid GC (object pools/off-heap), use busy-spin instead of blocking, batch I/O off the critical path, and kernel-bypass networking (DPDK/Solarflare). Every syscall and cache miss is the enemy.

**Q [must]:** Why busy-spin instead of blocking waits in the engine?
**A:** Blocking incurs context-switch and wakeup latency (microseconds–milliseconds); a busy-spinning core polling the ring buffer reacts in nanoseconds at the cost of burning a CPU. Latency-critical systems trade a core for predictability.

**Q [must]:** What is the GC strategy for a JVM-based engine?
**A:** Eliminate allocation on the hot path via preallocated ring slots, object pools, and primitive/off-heap data, so the collector rarely runs; or use a low-pause collector and oversize the heap. Zero-garbage design (LMAX) avoids pauses entirely.

**Q [must]:** Why does mechanical sympathy / cache-line awareness matter here?
**A:** At microsecond budgets, an L1 miss (~100ns to RAM) dominates; laying out hot data contiguously, padding to avoid false sharing, and sequential access keep the CPU pipeline full. The Disruptor's design is built around this.

**Q [must]:** What is false sharing and how do you avoid it?
**A:** Two threads writing independent variables that share a cache line force constant cache-coherency invalidation; pad each hot variable to its own 64-byte line. The Disruptor pads its sequence counters for this reason.

**Q [must]:** How are multiple symbols/instruments parallelized despite single-threaded matching?
**A:** Shard by instrument: each symbol (or group) gets its own single-threaded engine on its own core/process, since orders for different symbols never interact. You scale horizontally across symbols, not within one.

**Q [must]:** Can you parallelize matching within a single hot symbol?
**A:** Generally no — price-time priority requires serialized processing of that book; you instead optimize the single thread and offload everything non-matching. The book is inherently a serial bottleneck.

**Q [must]:** How are trades persisted without slowing matching?
**A:** The engine emits trade events to an output ring; separate journaller threads write them to durable storage (and replicate) asynchronously, ack'ing the client only after journaling. Matching never waits on disk.

**Q [must]:** When is the client acknowledged — before or after persistence?
**A:** After the command is durably journaled and replicated to a quorum, never on the unstable in-memory result alone; otherwise a crash loses acknowledged orders. Durability-before-ack is non-negotiable for an exchange.

**Q [must]:** How do you guarantee no order is lost on primary crash?
**A:** Journal+replicate the input before the engine processes it; on failover the standby replays from the durable log, so any acknowledged order survives. The log, not the engine memory, is the durability boundary.

**Q [must]:** How do you handle order cancellation correctly?
**A:** Cancel is a sequenced command that removes the resting order by id (O(1) via an order-id→node index) from its price-level queue; if it already filled, the cancel is a no-op/reject. Cancels must obey the same total order as matches.

**Q [must]:** Why keep an order-id → book-node index?
**A:** Cancels and amends reference an order id, not a price/position, so you need O(1) lookup into the book to splice it out without scanning the level. It's essential for cancel-heavy (HFT) workloads.

**Q [must]:** How do amends/modifies preserve fairness?
**A:** Price or size-increase amends lose time priority (treated as cancel+new); a size-decrease typically keeps priority. The rule must match exchange policy and be deterministic.

**Q [must]:** What are self-trade prevention and circuit breakers?
**A:** Self-trade prevention stops a participant's order matching its own resting order (cancel one side); circuit breakers halt matching when price moves beyond bands to curb volatility. Both are deterministic checks inside or just before the engine.

**Q [must]:** How do you do risk checks (margin, position limits) without adding latency?
**A:** Pre-trade risk runs in the gateway/sequencer stage before the order enters the matching ring, often on a parallel pipeline; only validated orders reach the engine. Keep the matching hot path free of external lookups.

**Q [must]:** What clock/timestamping discipline does an exchange need?
**A:** High-precision, monotonic, synchronized timestamps (PTP, not NTP) for sequencing, audit, and latency measurement; the canonical ordering is the sequence number, not wall-clock. Regulators (e.g., MiFID II) mandate microsecond clock sync.

**Q [must]:** How would you load-test/validate the engine for correctness?
**A:** Replay recorded production input logs through the engine and assert the output trade stream is bit-identical (determinism), plus property tests on price-time invariants and conservation of quantity. Replay equivalence is the gold standard.

**Q [must]:** What's the throughput-vs-latency tradeoff knob?
**A:** Batching events through the ring raises throughput but adds queuing latency; small/empty batches minimize latency at lower peak throughput. The Disruptor lets you batch on the consumer side adaptively.

---

## Distributed Locking

**Q [must]:** What problem does a distributed lock solve, and what's the catch?
**A:** It serializes access to a shared resource across processes/nodes when there's no shared memory; the catch is that networks, clocks, and processes fail independently, so "I hold the lock" can become false without the holder noticing. Safety under partition/GC pause is the hard part.

**Q [must]:** Why does a naive `SETNX key` lock need a TTL?
**A:** If the holder crashes before releasing, the lock is held forever (deadlock); a TTL auto-expires it. Use `SET key val NX PX ttl` to set-if-absent with expiry atomically.

**Q [must]:** Why must the lock value be a unique token, and why does release need Lua?
**A:** A unique token (random/uuid) lets only the true owner release; release must atomically check-token-then-delete via Lua, else you can delete a lock another client acquired after your TTL expired. `DEL` without the check is a classic race.

**Q [must]:** Walk through the GC-pause / expired-lock danger.
**A:** Client A acquires the lock, then a long GC pause (or VM stall) exceeds the TTL; the lock expires, client B acquires it, then A wakes up believing it still holds the lock — now two clients act on the resource. TTL alone cannot prevent this.

**Q [deep]:** What is a fencing token and how does it fix the GC-pause problem?
**A:** The lock service issues a monotonically increasing token with each grant; the protected resource rejects any write carrying a token lower than the highest it has seen. So a stale A (old token) is fenced out even if it thinks it holds the lock.

**Q [must]:** Where does the fencing check have to live?
**A:** At the resource/storage layer being protected (it must compare and remember the max token), not only in the client — otherwise nothing enforces the ordering. The lock service issues tokens; the resource enforces them.

**Q [must]:** Why is mutual exclusion alone insufficient without fencing?
**A:** Because a lock service can never guarantee that a paused/partitioned client has actually stopped acting; only the resource rejecting stale tokens makes correctness robust. Fencing turns "trust the lock" into "verify at the resource."

**Q [deep]:** Summarize Martin Kleppmann's critique of Redlock.
**A:** For correctness (e.g., guarding storage), Redlock relies on timing assumptions (bounded clock drift and pauses) that distributed systems can't guarantee, and it lacks fencing tokens; thus it's unsafe for correctness-critical use. It's acceptable only for efficiency (avoiding duplicate work), where occasional double-acquire is harmless.

**Q [must]:** What is Antirez's counter-argument to Kleppmann?
**A:** That Redlock's assumptions are about bounded relative timing of operations rather than synchronized clocks, and unbounded pauses break essentially every lock system, not just Redlock. The debate clarified: use fencing if you need true safety.

**Q [must]:** How does the Redlock algorithm work across N Redis masters?
**A:** The client acquires the same lock (`SET NX PX`) on a majority (N/2+1) of independent masters within a small time bound, computes elapsed time, and holds the lock only if it got the majority and remaining TTL is positive. Release unlocks all instances.

**Q [must]:** Why does Redlock use independent masters instead of replication?
**A:** Async Redis replication can lose a just-acquired lock on primary failover (the replica hadn't seen the `SET`), allowing two holders; independent masters with majority quorum avoid relying on replication safety. It trades a single point of failure for a quorum.

**Q [must]:** The "efficiency vs correctness" framing for distributed locks — explain.
**A:** Efficiency locks just reduce duplicate work and tolerate rare double-execution (use a simple Redis lock); correctness locks must never allow two holders to mutate shared state (require fencing + a consensus-backed store). Pick the lock strength to match the consequence of failure.

**Q [must]:** For a correctness-critical lock, what store would you actually choose?
**A:** A consensus-backed coordinator — ZooKeeper, etcd, or Consul (Raft/ZAB) — combined with fencing tokens, because they provide linearizable, durable state with proper leader election. Don't roll correctness on a single Redis node.

**Q [must]:** How do you build a lock with ZooKeeper ephemeral sequential znodes?
**A:** Each client creates an ephemeral+sequential child under a lock node; the lowest sequence number holds the lock, others watch only their immediate predecessor. On predecessor deletion the next-lowest acquires it.

**Q [must]:** Why "watch only the predecessor" instead of all children?
**A:** Watching all children means every release wakes every waiter (the herd effect / thundering herd); watching just your predecessor wakes exactly one client per release. This makes ZooKeeper locks scale.

**Q [must]:** What is the herd effect and how does ZooKeeper avoid it?
**A:** When one event notifies many waiters simultaneously, they all stampede the coordinator; ZK's predecessor-watch chain converts a broadcast into a single targeted notification. O(1) wakeups instead of O(N).

**Q [must]:** Why ephemeral znodes for locks?
**A:** An ephemeral node auto-deletes when the owning client's session ends (crash/disconnect), releasing the lock without a TTL guess. Session-tied lifetime is cleaner than a fixed expiry.

**Q [must]:** What is ZooKeeper's session timeout role in locking safety?
**A:** If a client's heartbeats lapse beyond the session timeout, ZK declares the session dead and deletes its ephemeral nodes; but a partitioned-yet-alive client might still think it holds the lock until it learns its session expired. Hence fencing tokens are still recommended.

**Q [must]:** Can the ZK zxid serve as a fencing token?
**A:** Yes — the monotonically increasing transaction id (or the znode's creation czxid/sequence) provides a strictly increasing number you can pass to the resource for fencing. ZK gives you a natural fencing source.

**Q [must]:** Describe ZooKeeper leader election with znodes.
**A:** Candidates create ephemeral sequential znodes; the smallest sequence number is the leader, the rest watch their predecessor (same pattern as locking). On leader crash its ephemeral node vanishes and the next candidate is promoted.

**Q [must]:** What consensus protocol underpins ZooKeeper and what does it guarantee?
**A:** ZAB (ZooKeeper Atomic Broadcast), which gives linearizable writes through a leader and totally-ordered, durable state replicated to a quorum. Reads can be served locally (and may be stale unless you `sync`).

**Q [must]:** etcd/Raft vs ZooKeeper/ZAB for coordination — practical difference?
**A:** Both give linearizable, quorum-durable coordination with leader election and lease/TTL primitives; etcd exposes leases and a gRPC/HTTP API popular in cloud-native (Kubernetes) stacks, ZK uses the znode/watch model. Choose by ecosystem fit; correctness guarantees are comparable.

**Q [must]:** How do etcd leases provide locking?
**A:** A client attaches a key to a lease with a TTL and keeps it alive via heartbeats; on client death the lease expires and the key is deleted, releasing the lock. etcd's lock API layers fencing/revision numbers on top.

**Q [must]:** Why is a single coordinator a SPOF, and how is that mitigated?
**A:** A lone coordinator failing freezes all locking; consensus clusters (3/5 nodes) tolerate minority failures via quorum and re-elect a leader. Odd-sized clusters maximize fault tolerance per node.

**Q [must]:** Why are coordination clusters sized 3 or 5 (odd)?
**A:** Quorum is majority (N/2+1), so 3 tolerates 1 failure and 5 tolerates 2; adding an even node raises the quorum requirement without improving fault tolerance. Odd sizing is most cost-efficient.

**Q [must]:** What happens to lock holders during a network partition in a quorum system?
**A:** The minority side can't reach quorum and loses the ability to hold/renew locks; only the majority side makes progress, preserving safety (at most one holder) at the cost of availability for the minority. This is the CP choice in CAP.

**Q [must]:** Distributed locks and the CAP theorem — where do they land?
**A:** Correctness-critical locks must be CP (sacrifice availability under partition to preserve at-most-one-holder); an AP "lock" can grant two holders during partition and is therefore not a real mutex. Safety demands CP.

**Q [must]:** How do you choose lock TTL / lease duration?
**A:** Long enough to cover the longest legitimate critical section plus clock skew, short enough that a crashed holder doesn't block others too long; pair with heartbeat renewal for long tasks. Always assume the holder can pause, and fence regardless.

**Q [must]:** How does lease renewal/heartbeating extend a lock safely?
**A:** A background thread periodically extends the TTL while work proceeds; if renewal fails (partition/GC), the lock will expire and the worker must stop and re-validate. Renewal reduces but never eliminates the need for fencing.

**Q [must]:** Reentrancy in distributed locks — do you support it?
**A:** Only if explicitly needed: track owner+hold-count in the lock value and allow the same owner to re-acquire, decrementing on release. Most distributed-lock recipes (Redisson, Curator) offer reentrant variants.

**Q [must]:** Curator/Redisson — what do they add over hand-rolling?
**A:** Battle-tested recipes for locks, leader election, barriers with correct watch handling, session/retry logic, and reentrancy — eliminating subtle race bugs. Reuse libraries; locking is easy to get subtly wrong.

---

## Cross-cutting

**Q [curveball]:** What single theme connects leaderboards, matching engines, and locks?
**A:** Managing ordered, contended access to shared state at scale — sorted ordering for ranks, total ordering for matches, mutual-exclusion ordering for locks. Each picks a different consistency/performance tradeoff for "who's first."

**Q [curveball]:** Where does "total ordering" appear in each system?
**A:** The leaderboard orders by score, the matching engine orders by a sequencer (price-time within it), and distributed locks order acquisition (sequence znodes / fencing tokens). Total order is the recurring backbone.

**Q [curveball]:** Single-threaded determinism (engine) vs single-key Redis (leaderboard) — same idea?
**A:** Both serialize mutations to one logical owner to avoid coordination: Redis is single-threaded per shard giving atomic ops, the engine is single-threaded for deterministic matching. Serialization buys correctness; sharding buys scale.

**Q [curveball]:** How does sharding tension with correctness in all three?
**A:** Sharding scales throughput but breaks global invariants — exact global rank, cross-symbol atomicity, and a single global lock all require cross-shard coordination you'd rather avoid. The art is keeping invariants shard-local.

**Q [curveball]:** When do you accept approximation/eventual consistency vs demand exactness?
**A:** Approximate when the consequence is cosmetic (deep leaderboard rank, efficiency lock) and exact when it's money/safety (top-K payouts, trade matching, correctness lock). Match consistency strength to the cost of being wrong.

**Q [curveball]:** Idempotency's role across these systems?
**A:** Score updates (absolute ZADD), order commands (sequence-deduped), and lock acquisitions (token-checked) must all tolerate at-least-once delivery without corrupting state. Idempotency is the antidote to retries in distributed systems.

**Q [curveball]:** Event sourcing — leaderboard vs matching engine?
**A:** The engine is event-sourced for deterministic replay/audit/recovery (log is truth); a leaderboard can be event-sourced to rebuild ZSETs from a score-event log. Both treat the in-memory structure as a derived view.

**Q [curveball]:** Why are fencing tokens conceptually like sequence numbers in the engine?
**A:** Both impose a monotonic order so stale/out-of-order actors are rejected: the engine ignores out-of-sequence replay, the resource ignores low fencing tokens. Monotonic counters are the universal staleness guard.

**Q [curveball]:** How do GC pauses threaten both the matching engine and distributed locks?
**A:** A pause can blow a lock's TTL (two holders) and can stall the engine past latency SLAs / cause a failover mid-process; both motivate zero-GC design and fencing/replay safety. Pauses are an under-appreciated correctness hazard.

**Q [curveball]:** Latency budgets: how do leaderboard and matching engine differ?
**A:** A leaderboard targets milliseconds and tolerates caching/staleness; a matching engine targets microseconds with strict determinism and no staleness. The engine's budget forbids the caching tricks the leaderboard relies on.

**Q [curveball]:** How does each system handle a primary failover?
**A:** Leaderboard: replicas + rebuild from event log (some staleness OK); engine: warm hot-standby replaying the same input log at the same sequence; lock service: quorum re-elects a leader, minority loses locks. All hinge on a durable ordered log/consensus.

**Q [curveball]:** What's your one-line interview framing for "Redis lock vs ZooKeeper lock"?
**A:** Redis lock = fast, simple, good for efficiency/best-effort but unsafe for correctness without fencing; ZooKeeper/etcd lock = consensus-backed, ephemeral-node based, safe for correctness and the right default when double-execution is unacceptable. Always add fencing for true safety.

**Q [curveball]:** What metrics would you monitor across these systems?
**A:** Leaderboard: update lag, hot-key QPS, rank-query p99; engine: order-to-ack latency p99/p999, queue depth, journal lag; locks: acquisition latency, contention/wait time, lease-expiry/failover rate. Tail latency and lag are the universal health signals.

**Q [curveball]:** Biggest mistake candidates make on these problems?
**A:** Reaching for a single Redis lock for correctness, computing exact global rank on every read, or threading the matching engine for throughput — each ignores the determinism/consistency cost. Lead with the consistency requirement, then pick the mechanism.
