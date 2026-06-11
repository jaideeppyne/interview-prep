# Mechanism Internals — Leaderboard, Matching Engine, Distributed Locking

## Why This Matters In The Room

These systems expose whether a candidate understands ordering, determinism, hot keys, and coordination. A principal answer must name the invariant that cannot be violated.

## Leaderboard Internals

### Redis sorted set mechanics

A Redis sorted set acts like:

- hash table: member -> score,
- skip list: ordered by score for rank/range queries.

Operations:

| Operation | Complexity |
|-----------|------------|
| `ZADD` | O(log N) |
| `ZRANK` / `ZREVRANK` | O(log N) |
| `ZRANGE` by rank | O(log N + M) |
| `ZREM` | O(log N) |

Principal caveat: one giant global sorted set becomes a hot key. Shard by leaderboard type, season, region, or score bands depending on query pattern.

### Approximate rank

For huge boards:

- exact top-K stays in sorted sets,
- approximate percentile/rank can use histograms or sketches,
- user-nearby rank can be exact around the user's score band.

Say the product trade-off: exact rank for top players; approximate rank is acceptable for "you are top 12%" views.

### Anti-cheat and abuse

Leaderboard correctness is not just ranking:

- signed score submissions,
- server-side validation,
- anomaly detection,
- delayed finalization for tournaments,
- audit trail for score changes,
- replay/idempotency key for duplicate score updates.

## Matching Engine Internals

### Limit order book data structure

Typical in-memory shape:

```text
symbol -> OrderBook
OrderBook:
  bids: price -> FIFO queue of buy orders, sorted descending
  asks: price -> FIFO queue of sell orders, sorted ascending
  orderId index -> order pointer for cancel/replace
```

Price-time priority:
- better price wins,
- same price uses arrival sequence,
- partial fills retain remaining quantity at original priority unless modified.

### Single-threaded matching rationale

One symbol/partition is often matched by one deterministic event loop:

- no locks in hot path,
- total order is explicit,
- replay is deterministic,
- easier fairness and audit.

Scale by partitioning symbols, not by multithreading one book, unless the instrument itself is too hot.

### Event log and replay

Append all accepted commands:

```text
sequence, timestamp, symbol, command_type, order_id, side, price, quantity, account, risk_result
```

Recovery:

1. Load last snapshot.
2. Replay command log after snapshot.
3. Re-emit or reconcile execution reports and market data by sequence.

Invariant: given the same sequenced input log, recovered book state must be byte-equivalent.

### Market data sequence gaps

Consumers need sequence numbers.

If a consumer sees:

```text
last_seq = 105
next_update_seq = 108
```

It must request a snapshot or replay gap 106-107. Silent gaps create false market state.

## Distributed Locking Internals

### Lease is not enough

Broken sequence:

1. Client A acquires lock with TTL 10s.
2. A pauses for GC for 30s.
3. TTL expires; Client B acquires lock.
4. A resumes and writes stale data.

Fix: fencing token checked by the protected resource.

```text
A gets token 41.
B gets token 42.
Storage accepts writes only if token >= last_seen_token.
A resumes with token 41; storage rejects it.
```

### Correct lock service shape

Use consensus-backed monotonically increasing tokens:

- lock name,
- owner id,
- lease expiry,
- fencing token,
- session heartbeat,
- compare-and-set acquire/release.

Protected resource must enforce the token. If it does not, the lock service cannot prevent stale writes.

### ZooKeeper-style lock

Pattern:

1. Create ephemeral sequential znode under lock path.
2. If your znode is the lowest sequence, you hold lock.
3. Otherwise watch the predecessor znode, not the parent.
4. When predecessor disappears, re-check.

Watching predecessor avoids herd wakeups.

### Redlock controversy

Safe answer:
- Redis `SET NX PX` can be acceptable for efficiency locks where occasional duplicate work is tolerable.
- It is not sufficient for correctness-critical mutual exclusion unless paired with fencing and a protected resource that checks tokens.
- For correctness, prefer a consensus-backed service such as ZooKeeper/etcd/Consul session locks with fencing.

## Memorize-Cold Cheat Sheet

- Leaderboard exact global rank can become a hot-key problem.
- Sorted sets are good for exact top-K/rank, not all abuse/fairness concerns.
- Matching engine correctness is price-time priority + deterministic replay.
- Scale matching by symbol/partition first.
- Market data needs sequence numbers and gap recovery.
- Lease-only locks fail under pauses.
- Fencing token must be checked by the protected resource.
- Watch predecessor znode to avoid herd effect.
