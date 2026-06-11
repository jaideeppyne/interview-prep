# Mechanism Internals — Rate Limiter, LRU/LFU Cache, Logger, Pub/Sub

## Why This Matters In The Room

Library-style LLD interviews probe invariants and edge cases. It is not enough to draw classes; you must state correctness, concurrency, and failure behavior.

## Token Bucket Internals

State:

```text
capacity
refill_rate_per_second
available_tokens
last_refill_time
```

Refill:

```text
elapsed = now - last_refill_time
new_tokens = elapsed * refill_rate
available_tokens = min(capacity, available_tokens + new_tokens)
last_refill_time = now
```

Thread-safety options:

- `synchronized` on one bucket: simple, enough for interview/local limiter.
- CAS loop on immutable bucket state: higher throughput but more complex.
- Redis Lua script: atomic distributed bucket.

Clock warning:
- Use monotonic time for local limiter.
- For distributed Redis limiter, use Redis server time or accept skew explicitly.

## LRU Cache Internals

Invariant:

- Hash map points to nodes in a doubly linked list.
- Head is most recently used.
- Tail is least recently used.
- Every key appears exactly once in map and list.
- Size never exceeds capacity after a public operation returns.

Operations:

| Operation | Work |
|-----------|------|
| `get(k)` hit | map lookup + move node to head |
| `get(k)` miss | map lookup only |
| `put(k,v)` existing | update value + move to head |
| `put(k,v)` new with space | insert at head + map put |
| `put(k,v)` new full | remove tail + map remove + insert head |

Concurrency:
- Coarse lock is acceptable if latency is low and operations are tiny.
- Segmented LRU improves throughput but changes eviction semantics.
- `LinkedHashMap` is a valid Java shortcut if interviewer allows library use; implement manually if asked for internals.

## Async Logger Internals

Design choices:

- bounded queue vs unbounded queue,
- drop policy vs block caller,
- sync fallback for high-severity logs,
- appender failure policy,
- flush on shutdown,
- ordering guarantee per logger/thread/global.

Queue overflow policies:

| Policy | Behavior | Use when |
|--------|----------|----------|
| Block caller | preserves logs, hurts latency | audit/security logs |
| Drop debug/info | preserves service health | high-volume app logs |
| Sync fallback | avoids drop for critical logs | error/fatal logs |
| Sample | controls volume | noisy events |

Principal signal: logging must not take down the service unless logs are legally/audit-critical.

## Pub/Sub Internals

In-process pub/sub decisions:

- synchronous vs asynchronous delivery,
- per-topic ordering,
- slow subscriber isolation,
- unsubscribe during delivery,
- exception handling,
- replay/no replay.

Safe default:

- immutable event object,
- copy subscriber list before delivery,
- isolate subscriber exceptions,
- optional executor per topic or shared executor,
- bounded queues for slow subscribers.

Delivery semantics:

| Semantics | Meaning |
|-----------|---------|
| At-most-once | may drop, never retries |
| At-least-once | retries, subscriber must dedupe |
| Ordered per topic | preserve publish order for one topic |
| Ordered per key | preserve order per key, scale across keys |

## Memorize-Cold Cheat Sheet

- Token bucket allows bursts up to capacity and average rate equal to refill.
- LRU invariant is map/list consistency.
- Coarse lock is often the right interview choice before optimizing.
- Async logger needs explicit backpressure and shutdown behavior.
- Pub/sub must isolate slow or failing subscribers.
- Always state delivery and ordering semantics.
