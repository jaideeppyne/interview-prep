# Flawed to Strong — Leaderboard, Matching Engine, Distributed Locks

Use these drills after reading the mocks. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: Redis TTL lock only

**Weak answer:**

> `SET lock_key NX PX 30000` — release when done.

**Why it fails:**

A client paused past TTL (GC, VM freeze) can wake believing it holds the lock while another client legitimately acquired it — two writers, no mutual exclusion.

**Interviewer pushback:**

> Client A pauses 35s on a 30s lease, then writes. Client B already holds the lock. Now what?

**Strong repair:**

Consensus-backed lease (etcd/ZK) **plus** monotonic **fencing token** enforced by the protected resource; stale token writes are rejected regardless of what the client believes.

**One-sentence lesson:**

A lock service cannot stop a paused holder — the resource must fence stale writers.

## Drill 2: Redlock disjoint-quorum myth

**Weak answer:**

> Redlock fails because two clients can get quorum on **disjoint majorities** of five nodes.

**Why it fails:**

Any two majorities of five **must intersect** — this misstates the critique and signals you haven't read Kleppmann carefully; the real failure is **timing** (pause/clock drift past validity window).

**Interviewer pushback:**

> So what's actually wrong with Redlock for inventory decrement?

**Strong repair:**

Redis is AP; safety assumes bounded pauses and synchronized clocks; no native fencing token; fine for **efficiency** locks (dedup work), unsafe for **correctness** locks (oversell) unless you add fencing downstream yourself.

**One-sentence lesson:**

Redlock's vulnerability is timing and fencelessness, not impossible disjoint quorums.

## Drill 3: Fencing SQL rejects same holder's retry

**Weak answer:**

```sql
UPDATE inventory SET qty = qty - 1, fence = :new
 WHERE sku = :sku AND fence < :new_fence;
```

**Why it fails:**

The mock's own bug (STRICT_REVIEW_V2): same holder retrying write_id W1 when fence is already 5 fails `fence < :new` — rejects legitimate idempotent retry.

**Interviewer pushback:**

> Holder crashes after write, retries same decrement with same fence. Should it succeed?

**Strong repair:**

Reject only **stale** tokens (`stored_fence > request.fence`); allow same-fence idempotent retry via `applied_writes(sku, fence, write_id)` dedup table; or store max fence per holder session, not per row alone.

**One-sentence lesson:**

Fencing rejects stale *holders*, not the same holder's idempotent retry.

## Drill 4: One global Redis ZSET

**Weak answer:**

> `ZADD global_board score user` for all 100M players.

**Why it fails:**

Single key → single Redis shard → hot key at 50k writes/sec; O(log N) rank on 50M members blows p99; one core ceiling.

**Interviewer pushback:**

> User at rank 4,000,000 asks "what's my rank" — do you ZREVRANK 50M members?

**Strong repair:**

**Two-tier**: exact ZSET for top-N (10k–100k); score-band shards or histogram CDF for tail approximate rank; Kafka buffer + write coalescing; Redis as rebuildable derived index, Cassandra/Kafka as source of truth.

**One-sentence lesson:**

Exact rank where users look (top-N); approximate tail where nobody cares about ±100 places.

## Drill 5: Composite tiebreak bit overflow

**Weak answer:**

> Pack tiebreak as `score * 1e9 + (MAX_TS - achieved_at_ms)` in the Redis score.

**Why it fails:**

Epoch-ms delta ≈ 1.7×10¹² exceeds a 1e9 multiplier — corrupts score ordering; the leaderboard mock's flagged arithmetic error.

**Interviewer pushback:**

> Two players both score 9,999 — how do you break ties fairly?

**Strong repair:**

64-bit composite: high 32 bits = game score, low 32 bits = inverted epoch-**seconds** (`0xFFFFFFFF - ts/1000`); earlier achievement wins tie; decode with `composite >>> 32` on read.

**One-sentence lesson:**

When packing sort keys, prove the tiebreak field fits its bit budget without clobbering the primary score.

## Drill 6: Matching engine in Postgres

**Weak answer:**

> `BEGIN; match buy/sell rows; COMMIT;` in the database.

**Why it fails:**

µs-level deterministic sequencing needs single-threaded per-symbol ordering, not cross-row DB contention; recovery requires replay, not transaction logs alone.

**Interviewer pushback:**

> Why can't you shard orders by symbol into Postgres partitions?

**Strong repair:**

Per-symbol **single-threaded matcher** in memory; price-time priority; append-only command log + periodic snapshots; market-data sequence numbers; leader election with epoch as fencing token for publish path.

**One-sentence lesson:**

Exchanges are specialized sequencers — a generic RDBMS transaction is the wrong abstraction on the hot path.

## Drill 7: Longer TTL fixes GC pause

**Weak answer:**

> Just set lock TTL to 5 minutes — GC can't pause that long.

**Why it fails:**

No finite TTL bounds unbounded pauses (full GC, VM migration, stop-the-world); longer TTL only slows failover.

**Interviewer pushback:**

> So why have a TTL at all?

**Strong repair:**

TTL is a **liveness** knob (detect dead holder), not a safety guarantee; renew at TTL/3 under normal operation; **fencing token** provides safety for any pause length; short TTL + renewal + fence is the correct combo.

**One-sentence lesson:**

Never trade correctness for a longer lease — fencing makes safety pause-independent; TTL makes recovery fast.

## Drill 8: Scatter-gather rank without merge plan

**Weak answer:**

> Hash-shard users across 20 ZSETs; `getRank` sums ZCOUNT on every shard.

**Why it fails:**

Works at tens of shards but `getAround` needs global rank then cross-shard range merge; `getTopK` needs k-way merge — each query type needs a different plan.

**Interviewer pushback:**

> Show me rank-around-me for a tail player on shard 7 of 20.

**Strong repair:**

`approx_rank` = sum(higher-band counts) + `ZREVRANK` within band; for neighbors, window within band plus peek of adjacent band; top players use exact `exact_top10k` tier; cache top-100 globally.

**One-sentence lesson:**

Sharding a leaderboard is really three read paths — top-K, my-rank, around-me — each with its own merge strategy.