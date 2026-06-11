# RAPID-FIRE Q&A — LLD Case Studies III
## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> Flashcard bank for FAANG Principal/Staff LLD interviews. Library-style (in-process) designs for Rate Limiter, LRU/LFU Cache, Logging framework, and Pub/Sub. Each answer is 1-3 tight sentences. Read the **Q**, answer aloud, then check the **A**.

---

## Rate Limiter

**Q [must]:** What is the core contract of a rate limiter API?
**A:** A single `boolean allow(clientId)` (or `tryAcquire(clientId, n)`) method that returns whether the request is permitted now, without blocking. It must be thread-safe and O(1) per call.

**Q [must]:** Name the four classic algorithms and their one-line tradeoff.
**A:** Fixed window (cheap, boundary bursts), sliding window log (exact, memory-heavy), sliding window counter (approximate, cheap), token bucket / leaky bucket (smooth, allows controlled bursts). Token bucket is the usual default.

**Q [must]:** How does token bucket work?
**A:** A bucket holds up to `capacity` tokens, refilled at `refillRate` tokens/sec; each request consumes one token, and is rejected when the bucket is empty. Capacity controls burst size, rate controls steady-state throughput.

**Q [must]:** How do you refill tokens without a background thread?
**A:** Lazy refill: on each `allow()`, compute `elapsed = now - lastRefillTime`, add `elapsed * refillRate` tokens (capped at capacity), update `lastRefillTime`. This avoids a timer thread per bucket and scales to millions of keys.

**Q [must]:** Why is lazy refill preferred over a scheduled refill thread?
**A:** A thread-per-bucket doesn't scale and a single sweeper thread touches idle buckets needlessly; lazy refill does work only when a key is accessed and is naturally correct under bursty traffic.

**Q [must]:** How do you make token bucket thread-safe at the single-bucket level?
**A:** Either `synchronized` on the bucket, or a CAS loop on an `AtomicLong`-packed state (tokens + timestamp), or hold a per-bucket `ReentrantLock`. Lock granularity is the bucket, never the whole limiter.

**Q [deep]:** How do you pack tokens and timestamp into one atomic for lock-free refill?
**A:** Encode both into a 64-bit long (e.g. high bits = tokens, low bits = millis), read with `get()`, compute the new state, and `compareAndSet()`; retry on failure. This gives lock-free refill+consume in one CAS.

**Q [must]:** Fixed window counter — why does it allow 2x bursts?
**A:** Counts reset at window boundaries, so a client can send `limit` requests at the end of window N and another `limit` at the start of N+1 — 2×limit within a span shorter than one window.

**Q [deep]:** How does sliding window counter fix the boundary burst cheaply?
**A:** It blends the current window count with a weighted fraction of the previous window's count based on how far into the current window we are, approximating a true sliding window with O(1) memory.

**Q [must]:** Sliding window log — how does it work and what's the cost?
**A:** Store a timestamp per request in a sorted structure (e.g. deque), evict entries older than the window, and allow if the count is below the limit. Exact, but O(N) memory per key where N = limit.

**Q [must]:** How would you bound memory in the sliding window log?
**A:** Trim expired timestamps on every access (amortized O(1) with a deque), and cap the deque at `limit` so it can never grow unbounded. Evict idle keys via an LRU/TTL map.

**Q [must]:** How do you support per-client limits keyed by clientId?
**A:** A `ConcurrentHashMap<ClientId, Bucket>` with `computeIfAbsent` to lazily create buckets. The map handles concurrent key creation; each bucket handles its own internal concurrency.

**Q [must]:** Why `computeIfAbsent` instead of get-then-put?
**A:** `computeIfAbsent` is atomic, so two threads racing on a new clientId get the same bucket instance; get-then-put has a check-then-act race that can create two buckets and lose tokens.

**Q [must]:** How do you prevent unbounded growth of the per-client bucket map?
**A:** Wrap it in a size-bounded LRU (e.g. an eviction map) or attach a TTL/last-access timestamp and sweep idle buckets, so abandoned client keys don't leak memory forever.

**Q [must]:** How do you let different clients have different limits (tiers)?
**A:** Inject a `RuleProvider`/`LimitResolver` that maps clientId → (capacity, rate); the bucket factory reads the rule when lazily creating the bucket, and rules can be hot-reloaded.

**Q [must]:** Leaky bucket vs token bucket?
**A:** Leaky bucket drains at a constant rate (smooths output, queues or drops input), giving no burst tolerance; token bucket allows bursts up to capacity. Use leaky bucket when you must protect a downstream with a strict steady rate.

**Q [must]:** How do you make the algorithm pluggable behind one interface?
**A:** Define `RateLimitStrategy.allow(key)` and provide `TokenBucketStrategy`, `SlidingWindowStrategy`, etc.; the limiter delegates, so swapping algorithms is a config change (Strategy pattern).

**Q [must]:** What's the right return type — boolean or richer?
**A:** Production limiters return a decision object: `allowed`, `remaining`, `retryAfter`/`resetAt`. Those feed `X-RateLimit-*` and `Retry-After` headers; a bare boolean is fine only for a toy.

**Q [must]:** How do you test a rate limiter deterministically given time dependence?
**A:** Inject a `Clock`/time supplier (don't call `System.currentTimeMillis()` directly) so tests can advance virtual time and assert exact allow/deny transitions across windows.

**Q [must]:** How does the library design map to a distributed rate limiter?
**A:** Replace the in-memory bucket with a shared store (Redis) using an atomic Lua script (token bucket or sliding window) keyed by clientId, so all app nodes share one global count. Same algorithm, different storage.

**Q [must]:** What's the consistency tradeoff in distributed rate limiting?
**A:** Strict global limits need a central store (Redis) and add a network hop; for scale you can shard the limit across nodes (each node gets limit/N) accepting some inaccuracy, or use approximate gossip-based counts.

**Q [must]:** How do you handle the Redis-down failure mode in a distributed limiter?
**A:** Choose fail-open (allow traffic, prioritize availability) or fail-closed (reject, prioritize protection) explicitly, often with a local in-memory fallback limiter so you degrade gracefully rather than DDoS yourself or your backend.

**Q [must]:** Why is a Lua script used for Redis rate limiting?
**A:** It makes read-modify-write atomic on the server in one round trip, avoiding race conditions between concurrent app nodes that a multi-command GET/SET sequence would have.

---

## LRU/LFU Cache

**Q [deep]:** What two data structures make an O(1) LRU cache and why each?
**A:** A `HashMap` for O(1) key→node lookup, and a doubly linked list for O(1) reordering/eviction. The map finds the node; the list maintains recency order.

**Q [must]:** Why a doubly linked list, not singly?
**A:** Eviction and "move to front" require removing an arbitrary node in O(1), which needs the predecessor pointer. A singly linked list would force an O(N) scan to find the previous node.

**Q [must]:** Walk through LRU `get(key)`.
**A:** Look up the node in the map; if absent return miss; if present, unlink it and move it to the head (most-recently-used) of the DLL, then return its value — all O(1).

**Q [must]:** Walk through LRU `put(key, value)`.
**A:** If the key exists, update value and move node to head; else create a node, insert at head, put in map, and if size > capacity, remove the tail node and delete its key from the map.

**Q [must]:** Why use sentinel/dummy head and tail nodes?
**A:** Sentinels eliminate null checks on insert/remove at the boundaries, so every node always has a non-null prev and next — fewer edge cases, fewer bugs.

**Q [must]:** Which end is MRU and which is LRU, and does it matter?
**A:** By convention head = MRU, tail = LRU (or vice versa) — consistency is what matters. Eviction always pops the LRU end; access always moves to the MRU end.

**Q [must]:** How do you make the LRU cache thread-safe simply?
**A:** Guard every operation with a single lock (the whole map+list mutate together on a hit, since even `get` reorders). A plain `ConcurrentHashMap` is insufficient because the DLL reordering still races.

**Q [must]:** Why isn't `ConcurrentHashMap` alone enough for a concurrent LRU?
**A:** The recency ordering lives in the DLL, and updating it on every read is a compound mutation that CHM doesn't protect; you'd corrupt the list under concurrency.

**Q [deep]:** How do you scale a concurrent LRU beyond one global lock?
**A:** Shard into N independent segments (hash key → segment), each its own lock + map + DLL, so contention drops ~N×. This trades strict global LRU for per-shard LRU (what real caches like Caffeine/Guava do).

**Q [must]:** How does Java's `LinkedHashMap` give you an LRU for free?
**A:** Construct it with `accessOrder=true` and override `removeEldestEntry()` to return `size > capacity`; it maintains access order internally. Good for single-threaded or externally-synchronized use.

**Q [must]:** What is the eviction policy interface abstraction?
**A:** Expose `EvictionPolicy` with `recordAccess(key)`, `recordInsert(key)`, `evictCandidate()`; LRU, LFU, FIFO, MRU become interchangeable implementations behind the same cache (Strategy pattern).

**Q [deep]:** How does LFU achieve O(1) eviction?
**A:** Keep a `HashMap<key,node>`, a `HashMap<freq, DLL-of-nodes>`, and a `minFreq` pointer; eviction removes the LRU node from the `minFreq` bucket. All ops are O(1).

**Q [must]:** Walk through LFU `get`.
**A:** Find the node, remove it from its current freq bucket, increment its freq, append to the freq+1 bucket; if the old bucket was at `minFreq` and is now empty, increment `minFreq`. Return the value.

**Q [must]:** Walk through LFU `put` on a full cache.
**A:** Evict the LRU node from the `minFreq` bucket (removing it from both maps), insert the new key with freq=1, and reset `minFreq = 1`. Within a frequency bucket, ties break by recency.

**Q [must]:** Why does each LFU frequency bucket itself need a DLL (or ordered set)?
**A:** To break ties when multiple keys share the minimum frequency — you evict the least-recently-used among them, which requires intra-bucket ordering.

**Q [must]:** Why does `minFreq` reset to 1 on insert but only increment on get?
**A:** A newly inserted key has frequency 1, so it's the new minimum; on a `get` the minimum only rises if you emptied the old min bucket by promoting its last member.

**Q [must]:** What's the classic flaw of pure LFU and how is it mitigated?
**A:** Cache pollution: an old item with a huge historical count never gets evicted even if no longer used. Mitigate with aging/decay of counts or a windowed/TinyLFU approach.

**Q [deep]:** What is TinyLFU / W-TinyLFU and why does it matter?
**A:** TinyLFU estimates frequency with a Count-Min Sketch (tiny memory) plus aging; W-TinyLFU adds a small LRU admission window. It's the policy behind Caffeine and beats plain LRU/LFU on hit ratio.

**Q [must]:** How do you add TTL / time-based expiration to the cache?
**A:** Store an `expiresAt` per entry, treat expired entries as misses on access (lazy expiration), and run a background sweeper or use a min-heap/timing-wheel keyed by expiry for active eviction.

**Q [must]:** Lazy vs active expiration tradeoff?
**A:** Lazy (check on read) is cheap but lets dead entries hold memory; active (sweeper/heap) reclaims promptly but costs CPU and a data structure. Real caches combine both.

**Q [must]:** How do you support a load-on-miss (read-through) cache cleanly?
**A:** Take a `Function<K,V> loader`; on miss, load and populate, ideally with per-key locking (or `computeIfAbsent`) so a hot missing key isn't loaded by many threads at once (cache stampede).

**Q [deep]:** How do you prevent a cache stampede / thundering herd on a hot miss?
**A:** Single-flight: per-key lock or a `CompletableFuture` placeholder in the map so the first thread loads while others await the same future, collapsing N loads into 1.

**Q [must]:** How does the LRU library map to a distributed cache?
**A:** The map becomes a sharded key-value store (Redis/Memcached) with consistent hashing across nodes; eviction (LRU/LFU/TTL) runs per node. The single-node DLL+map is the per-shard engine.

**Q [must]:** Cache-aside vs write-through vs write-back — one line each?
**A:** Cache-aside: app loads/writes cache and DB separately (lazy). Write-through: write hits cache then DB synchronously (consistent, slower). Write-back: write cache, flush to DB async (fast, risk of loss).

---

## Logger

**Q [must]:** What are the core components of a logging framework?
**A:** A `Logger` (entry point), `LogLevel` filter, a `LogEvent`/record, `Formatter`/Layout, and pluggable `Appender`s (sinks). Optionally an async dispatcher between logger and appenders.

**Q [must]:** How does level filtering work and why early?
**A:** Each logger has a threshold; if `event.level < threshold`, drop it before formatting or queuing. Filtering first avoids the cost of building/serializing messages that nobody will write.

**Q [must]:** Why make appenders pluggable behind an interface?
**A:** `Appender.append(LogEvent)` lets you add Console, File, Network, Database sinks without touching the logger, and attach multiple appenders to one logger (Strategy + composition).

**Q [must]:** How do you support multiple destinations for one log call?
**A:** The logger holds a `List<Appender>` and fans the event out to each; each appender independently filters, formats, and writes. This is the chain/composite of sinks.

**Q [must]:** Why separate Formatter from Appender?
**A:** Single Responsibility: an appender decides *where* (file/console/socket), a formatter decides *how it looks* (JSON, pattern, plain). You can reuse one JSON formatter across many appenders.

**Q [must]:** Why is synchronous logging a problem under load?
**A:** The caller thread blocks on disk/network I/O for every log line, so a slow sink adds latency directly to request handling and can stall the whole service.

**Q [must]:** How does async logging work?
**A:** The logger enqueues `LogEvent`s onto a thread-safe `BlockingQueue`; a dedicated consumer (drainer) thread dequeues and writes to appenders. The hot path only does an enqueue.

**Q [must]:** Why a `BlockingQueue` specifically?
**A:** It hands off events between producer threads and the drainer with built-in thread safety and back-pressure (a bounded queue blocks or rejects when full), without manual wait/notify.

**Q [must]:** Bounded vs unbounded log queue — the tradeoff?
**A:** Unbounded never blocks producers but can OOM if the sink can't keep up; bounded protects memory but forces a policy when full (block, drop, or overwrite oldest).

**Q [must]:** What policies handle a full async log queue?
**A:** Block the producer (back-pressure), drop the new event, drop the oldest, or downgrade (log a "lost N events" marker). The choice depends on whether logs or latency matter more.

**Q [must]:** How do you shut down an async logger without losing events?
**A:** Graceful shutdown: stop accepting new events, signal the drainer, let it flush the remaining queue and `flush()`/`close()` each appender, then join the thread (with a timeout).

**Q [must]:** How do you guarantee ordering with async logging?
**A:** A single drainer thread preserves global order; multiple drainers only preserve per-queue order. If strict global ordering matters, keep one consumer or attach monotonic sequence numbers.

**Q [deep]:** How does the Disruptor / ring buffer (Log4j2 async) improve on BlockingQueue?
**A:** A pre-allocated ring buffer with lock-free CAS sequencing avoids per-event allocation and lock contention, giving much higher throughput and lower latency than a `LinkedBlockingQueue`.

**Q [must]:** How do you implement log rotation in a file appender?
**A:** Track file size or time; on threshold, close the current file, rename/roll it (e.g. app.log → app.log.1), and open a fresh file. Cap retained files to bound disk usage.

**Q [must]:** How do hierarchical loggers and level inheritance work?
**A:** Loggers form a name hierarchy (e.g. `com.foo.Bar`); a logger with no explicit level inherits from the nearest configured ancestor up to root. This lets you tune verbosity per package.

**Q [must]:** How do you avoid building expensive log messages that get filtered out?
**A:** Guard with `isDebugEnabled()` or pass a `Supplier<String>`/parameterized message (`log.debug("x={}", x)`) so string concatenation happens only if the level passes.

**Q [must]:** How do you make the logger thread-safe?
**A:** The async queue handles producer/consumer safety; appenders must guard their I/O (synchronized write or single drainer). Logger configuration (level, appender list) should be read under a lock or be effectively immutable/volatile.

**Q [must]:** How is structured logging different and why prefer it?
**A:** Emit key-value/JSON records instead of free text, so logs are machine-parseable for indexing/querying (ELK, Splunk). The formatter produces JSON; the event carries a context/MDC map.

**Q [must]:** What is MDC (Mapped Diagnostic Context) and why does it matter?
**A:** A thread-local key-value map (e.g. requestId, userId) automatically attached to every log line on that thread, enabling correlation of all logs for one request — essential for tracing.

**Q [must]:** How does the logging library map to a distributed logging pipeline?
**A:** The network appender ships events to an aggregator (Fluentd/Logstash → Kafka → Elasticsearch); the BlockingQueue becomes Kafka, the drainer becomes consumer workers, and MDC's requestId becomes a distributed trace ID.

**Q [must]:** Singleton logger or instance per class — which and why?
**A:** A `LoggerFactory` returns per-name logger instances that share global config and appenders; the *factory/manager* is effectively a singleton. Per-class loggers enable hierarchical level control.

---

## Pub/Sub

**Q [must]:** What is the core in-process pub/sub contract?
**A:** `subscribe(topic, subscriber)`, `unsubscribe(topic, subscriber)`, and `publish(topic, message)`. Publishers and subscribers are decoupled — publishers don't know who consumes.

**Q [must]:** What's the central data structure of the broker?
**A:** A thread-safe registry mapping topic → set of subscribers, e.g. `ConcurrentHashMap<Topic, Set<Subscriber>>` (often `CopyOnWriteArraySet` per topic) so publish iterates while subscribe/unsubscribe mutate.

**Q [deep]:** Why `CopyOnWriteArraySet` (or copy-on-write) for the subscriber list?
**A:** Publishes (iteration) vastly outnumber subscribe/unsubscribe (mutation); COW gives lock-free, consistent iteration without `ConcurrentModificationException` during fan-out. Mutation is rare and can be costlier.

**Q [must]:** Why give each subscriber its own queue instead of calling them inline?
**A:** Per-subscriber queues decouple consumers so one slow subscriber doesn't block the publisher or other subscribers, and let each consume at its own pace (back-pressure is isolated).

**Q [must]:** Walk through async `publish`.
**A:** Look up the topic's subscribers, and for each, enqueue the message onto that subscriber's `BlockingQueue`; a per-subscriber worker thread drains its queue and invokes `onMessage`. Publish returns immediately.

**Q [must]:** Sync vs async delivery tradeoff?
**A:** Sync (publisher thread invokes each handler) is simple and ordered but couples publisher latency to the slowest subscriber and risks one handler's exception affecting others. Async isolates failures and latency at the cost of ordering/complexity.

**Q [must]:** How do you isolate a slow or failing subscriber?
**A:** Dedicated worker thread + bounded queue per subscriber; if its queue fills, apply a drop/DLQ policy to that subscriber only, never blocking the publisher or healthy subscribers.

**Q [must]:** What is a Dead Letter Queue (DLQ) and when is a message sent there?
**A:** A side queue for messages that couldn't be delivered/processed — after max retries, on handler exception, or when a subscriber's queue overflows. It prevents loss and enables later inspection/replay.

**Q [must]:** How do you implement retries before DLQ?
**A:** On handler failure, requeue with an attempt counter and backoff; after `maxRetries`, route to the DLQ with metadata (topic, error, attempts). Keeps poison messages from blocking the queue.

**Q [must]:** How do you handle exceptions thrown by a subscriber's handler?
**A:** Catch around each `onMessage` invocation so one bad handler can't kill the worker or affect others; log it, increment retries, and DLQ on exhaustion. The worker thread must never die on a handler exception.

**Q [must]:** How do you avoid races between publish and unsubscribe?
**A:** Use a concurrent/COW collection so iteration during publish sees a stable snapshot; a message already enqueued to a just-unsubscribed consumer is either delivered or discarded per defined semantics.

**Q [must]:** At-most-once vs at-least-once vs exactly-once — in this library?
**A:** At-most-once = fire-and-forget, may drop on overflow. At-least-once = retry + ack, may duplicate. Exactly-once is impractical in-process without idempotency/dedup; document the guarantee you actually provide.

**Q [must]:** How do consumer acknowledgements work and why?
**A:** The worker removes a message from its queue only after the handler succeeds (ack); on failure it retries or DLQs. This turns at-most-once into at-least-once delivery.

**Q [must]:** How would you support wildcard/topic-hierarchy subscriptions?
**A:** Store topics as a trie/tree of segments (e.g. `orders.*.created`) and match on publish, or maintain pattern subscribers checked per publish. Trade match cost for routing flexibility.

**Q [must]:** Topic-based vs content-based filtering?
**A:** Topic-based routes by a fixed channel name (fast, simple). Content-based evaluates a predicate over the message payload per subscriber (flexible, more CPU per publish). Most systems start topic-based.

**Q [must]:** How do you support graceful shutdown of the broker?
**A:** Stop accepting publishes, let each per-subscriber worker drain its queue (or persist remainder), then interrupt/join worker threads with a timeout, and flush DLQ state.

**Q [must]:** How do you bound memory across many subscribers and topics?
**A:** Bounded per-subscriber queues with an overflow policy, idle-subscriber cleanup, and capping total in-flight messages; otherwise a stalled consumer grows its queue until OOM.

**Q [must]:** Where do thread pools fit vs thread-per-subscriber?
**A:** Thread-per-subscriber maximizes isolation/ordering but doesn't scale to thousands of subscribers; a shared pool with per-subscriber serialized execution (one task in flight per key) scales better while preserving per-subscriber order.

**Q [must]:** How do you preserve per-subscriber message ordering with a thread pool?
**A:** Ensure only one task per subscriber runs at a time (single-threaded executor per key, or a "key affinity" executor); otherwise two pool threads could reorder one subscriber's messages.

**Q [must]:** How does this pub/sub map to Kafka?
**A:** Topic registry → Kafka topics+partitions, per-subscriber queue → consumer group offsets, broker thread → broker cluster with replication, DLQ → a dead-letter topic, in-memory durability → replicated commit log. Ordering is per-partition just like per-queue.

**Q [must]:** How does it map to a fan-out system like SNS/SQS?
**A:** SNS = the topic registry fan-out; each SQS queue = a per-subscriber queue with its own back-pressure and DLQ; the consumer worker = the SQS poller. Same decoupling, durable and cross-machine.

**Q [must]:** Push vs pull delivery model?
**A:** Push: broker invokes the subscriber (low latency, broker must handle slow consumers — our worker model). Pull: subscriber polls for messages (consumer-paced, natural back-pressure — Kafka's model).

---

## Cross-cutting

**Q [curveball]:** Which design patterns recur across all four systems?
**A:** Strategy (eviction policy, rate-limit algorithm, formatter), Observer/pub-sub (logger appenders, broker subscribers), Factory (logger/bucket creation), and Singleton (registry/factory). Recognizing them signals senior fluency.

**Q [curveball]:** What's the universal concurrency principle in these designs?
**A:** Minimize lock scope: lock per key/bucket/subscriber, prefer concurrent collections (CHM, COW, BlockingQueue) and CAS over global synchronization, and isolate slow consumers behind their own queues.

**Q [curveball]:** When do you reach for CAS/atomics vs locks?
**A:** CAS/atomics for a single small piece of state with high contention and a cheap retry (token count); locks when the critical section mutates multiple structures atomically (LRU map+DLL).

**Q [curveball]:** Why does the producer-consumer + BlockingQueue pattern appear in both Logger and Pub/Sub?
**A:** Both decouple a fast producer (caller/publisher) from slower consumers (sinks/subscribers) to keep the hot path non-blocking and absorb bursts; the queue is the buffer and the hand-off point.

**Q [curveball]:** How do you decide bounded vs unbounded queues universally?
**A:** Bounded by default in production to cap memory and surface back-pressure; unbounded only when loss is unacceptable and you've proven the consumer can keep up or you can shed elsewhere.

**Q [curveball]:** What's your default answer for "make it thread-safe"?
**A:** State the invariant, pick the smallest unit to lock, choose a concurrent data structure that matches the read/write ratio, and justify it — never just "wrap everything in synchronized."

**Q [curveball]:** How do you justify O(1) claims in an interview?
**A:** Name the structure giving O(1) (hash map lookup, DLL splice, atomic CAS) and show no operation hides a loop over N; for LRU/LFU explicitly walk get/put pointer moves.

**Q [curveball]:** How do you handle the time dependency that pervades these systems?
**A:** Inject a `Clock`/time source rather than calling the system clock directly, enabling deterministic tests and making refill/expiry/window logic verifiable.

**Q [curveball]:** What does "map the library to its distributed twin" demonstrate?
**A:** That you understand the same algorithm survives the jump to scale — only storage and coordination change (in-memory map → Redis/Kafka/Elasticsearch), which is exactly the Staff-level signal.

**Q [curveball]:** How do you choose fail-open vs fail-closed across these systems?
**A:** Tie it to the business risk: a rate limiter protecting a fragile backend fails closed; an availability-critical path with a logging or cache dependency fails open. Always make it an explicit, documented decision.

**Q [curveball]:** What's your interview strategy for these "build X" LLD prompts?
**A:** Clarify scope and the in-process vs distributed boundary, state the API, pick the data structures with Big-O, address concurrency and eviction/overflow policies, then note extensibility points and the distributed mapping.

**Q [curveball]:** What single sentence shows extensibility maturity?
**A:** "I'll put the varying part behind an interface (policy/strategy/appender) so new behavior is a new implementation, not an edit to the core" — open/closed, plug-in, and testable.
