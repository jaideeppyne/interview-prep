# Class 17 — Rate Limiter, LRU Cache, Logger, Pub/Sub (runnable)

Run:
```bash
cd 17_LLD_CaseStudies_III_RateLimiter_LRUCache_Logger_PubSub/code
javac Main.java
java Main
```

Four library-style LLD designs, each runnable:

- **LRU Cache** — HashMap + doubly-linked list with sentinels → O(1) `get`/`put`; thread-safe via a lock.
- **Token-bucket rate limiter** — atomic per-key refill-check-consume; capacity-3 / 1-token-per-second bucket allows a burst of 3, denies, then refills 2 tokens after 2 seconds. `rateLimiterStressTest()` runs 8 threads against capacity 3 and proves only 3 are allowed.
- **Logger** — level threshold filtering + pluggable appenders (console + collecting/"file" appender).
- **AsyncLogger** — hot path enqueues to `ArrayBlockingQueue`; a drainer thread writes to appenders (I/O off the request path).
- **Pub/Sub** — `Broker` with per-subscriber `Subscription` (bounded queue + worker thread); publish fan-out enqueues and returns immediately. Slow/throwing subscribers are isolated.

These mirror their distributed counterparts: the rate limiter → Class 07's Redis+Lua version; the cache eviction → Class 04; the pub/sub → Class 06's Kafka.