# Class 17 — LLD Case Studies III: Rate Limiter, LRU Cache, Logger & Pub/Sub

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff · **Code:** [`code/Main.java`](code/Main.java) (all four, runnable)

> Goal: "library/framework" LLD problems — small surface, deep correctness, heavy on **data-structure choice + thread-safety**. These are the most common coding-round LLD asks. Each has an exact right data structure and a concurrency story. All four are implemented and runnable in `code/`.

---

## 0. Session plan

| Block | Time | System | Core |
|------|------|--------|------|
| A | 45 min | LRU & LFU cache | HashMap + doubly-linked list (O(1)) |
| B | 45 min | Rate limiter | Token bucket / sliding window, thread-safe |
| C | 40 min | Logging framework | Chain/levels, appenders, async |
| D | 40 min | Pub/Sub system | Topics, subscribers, delivery, threading |
| — | 30 min | Code + exercises |

---

## A. LRU Cache (the #1 LLD coding question)

**Requirement:** `get(key)` and `put(key, value)` both **O(1)**; on capacity overflow, evict the **least-recently-used** entry.

**Data structure (must know cold):** a **HashMap** (key → node) + a **doubly-linked list** ordered by recency (most-recent at head, least-recent at tail).
- `get`: map lookup → move node to head → return value. O(1).
- `put`: if present, update + move to head; else insert at head; if over capacity, **remove tail** (LRU) and its map entry. O(1).
- The **doubly**-linked list is essential: O(1) removal of an arbitrary node (need prev pointer) and O(1) move-to-head.

```
HEAD ⇄ [k3] ⇄ [k1] ⇄ [k2] ⇄ TAIL        map: k1→node, k2→node, k3→node
 get(k2): unlink k2, move to head; evict = remove TAIL on overflow
```

**Java shortcut:** `LinkedHashMap(capacity, 0.75f, true)` with `removeEldestEntry` override gives LRU in ~5 lines (access-order mode) — *mention it, but be able to hand-roll the HashMap+DLL* (that's what's tested).

**LFU cache (harder follow-up):** evict **least-frequently-used** (tie-break by recency). Structure: map key→(value,freq) + map freq→ordered set of keys (a DLL per frequency) + a `minFreq` pointer. `get`/`put` move a key from its freq bucket to freq+1; evict from the `minFreq` bucket's LRU end. Still O(1). This is the principal-level extension.

**Thread-safety:** wrap operations in a lock, or use striped locks; note that "O(1) lock-free LRU" is hard — a global lock is the honest answer, with per-segment striping for scale (or accept approximate LRU like Redis/Caffeine's W-TinyLFU sampling, Class 04).

> **Principal-level signals:** HashMap+DLL for **true O(1)** (explain *why doubly*-linked), the **LFU** extension with freq-buckets + minFreq, and a candid **thread-safety** discussion (global lock vs striping vs approximate eviction). Connect to Class 04 (eviction policy trade-offs).

---

## B. Rate Limiter (LLD of Class 07's design)

**Requirement:** `allow(clientId)` → true/false, enforcing N requests per window; **thread-safe**; low memory per client.

**Token bucket (the standard):** per client store `(tokens, lastRefillTime)`. On `allow`: refill lazily `tokens = min(capacity, tokens + elapsed × refillRate)`, then if `tokens ≥ 1` consume one → allow, else deny. Allows bursts up to `capacity`.
- **Thread-safety:** the refill-check-consume must be **atomic** per key (synchronized on the bucket, or a `ReentrantLock`, or CAS on a packed state) — otherwise two threads both see 1 token and both pass (Class 14). 
- **Memory:** one small bucket per active client; evict idle clients (TTL / LRU) to bound memory.

**Other algorithms (Class 07 recap):** fixed window (cheap, boundary-burst), sliding window log (exact, memory-heavy), sliding window counter (smooth, cheap), leaky bucket (constant output). Be ready to implement the sliding window counter too.

**Distributed note:** for multiple servers, the bucket lives in Redis with an atomic Lua script (Class 07); the LLD here is the **single-node, in-memory, thread-safe** version that the Redis version mirrors.

> **Principal-level signals:** token bucket with **lazy refill**, **atomic per-key** refill-check-consume (the concurrency bug everyone misses), per-client **bucket eviction** for memory, and the bridge to the distributed Redis+Lua version. Name the fixed-window boundary-burst pitfall.

---

## C. Logging Framework (extensibility showcase)

**Requirement:** log messages at **levels** (DEBUG < INFO < WARN < ERROR), route to multiple **destinations** (console, file, network), filter by a configured threshold, format messages, and not block the app (async).

**Design (patterns galore):**
- `LogLevel` (enum, ordered).
- `LogMessage` (level, text, timestamp, thread, logger name).
- `Appender`/`Handler` (**Strategy/observer**) — `ConsoleAppender`, `FileAppender`, `NetworkAppender`; a logger fans a message to its appenders. Adding a sink = one class (OCP).
- `Formatter` (**Strategy**) — pattern/JSON formatting, injected into appenders.
- `Logger` — holds a **level threshold** (drop messages below it) and a list of appenders; optionally a **parent chain** (hierarchical loggers — like Log4j's `com.app.module` inheriting config — a use of Chain/Composite).
- **Async logging:** the logger enqueues into a **BlockingQueue**; a background worker thread drains it to appenders → the app thread isn't blocked on I/O (producer-consumer, Class 14). Trade-off: possible loss of buffered logs on crash (bounded queue + flush on shutdown).
- **Thread-safety:** appenders writing to a shared file need synchronization or a single consumer thread (the async design gives this naturally — one drainer = no contention).

```
 app thread → Logger.info(msg) → [level filter] → BlockingQueue
                                                      │ (async)
                                          drainer thread → Formatter → Appenders (console/file)
```

> **Principal-level signals:** **Appender as Strategy/Observer** (pluggable sinks), **level threshold filtering**, **async via a queue + drainer** (don't block app threads on I/O), **hierarchical loggers** (config inheritance), and the durability trade-off of async buffering. Singleton/DI for the `LoggerFactory`.

---

## D. Pub/Sub System (in-process)

**Requirement:** publishers send messages to **topics**; **subscribers** registered to a topic receive them; support multiple subscribers per topic (fan-out), subscribe/unsubscribe, and (extension) async delivery + at-least-once with retries.

**Design:**
- `Topic` (name) → list of `Subscriber`s.
- `Subscriber` (interface) — `onMessage(topic, message)` (**Observer**).
- `Broker`/`PubSubService` — `Map<Topic, List<Subscriber>>`; `publish(topic, msg)` fans out to all subscribers; `subscribe/unsubscribe` (thread-safe — use `ConcurrentHashMap` + `CopyOnWriteArrayList` for read-heavy subscriber lists, Class 14).
- **Delivery threading:** synchronous (publisher thread invokes each subscriber — simple, but a slow subscriber blocks the publisher) vs **async** (each subscriber has a queue + worker, or a thread pool dispatches) — decouples slow consumers, the principal-level choice. This is the in-process version of Class 06 (Kafka) and Class 13 (Observer).
- **Extensions:** per-subscriber queues + offsets (replay), backpressure (bounded queues), retries + DLQ for failing subscribers, ordering per topic (single drainer per subscriber).

```
 publisher → Broker.publish("orders", msg) → fan-out
                                      ├─▶ Subscriber A (own queue + worker)
                                      └─▶ Subscriber B (own queue + worker)   (async, isolated)
```

> **Principal-level signals:** **Observer fan-out** with **thread-safe subscriber registry** (CoW list), **async per-subscriber queues** so one slow subscriber doesn't block others or the publisher, and the explicit mapping to distributed pub/sub (Class 06: topics=Kafka topics, per-subscriber queue=consumer group offset, retries+DLQ).

---

## Common pitfalls

1. LRU with a singly-linked list (can't remove arbitrary node in O(1)) or with array shifting (O(n)).
2. Rate limiter without atomic refill-check-consume → over-admits under concurrency.
3. Unbounded per-client rate-limit state → memory leak (no eviction of idle clients).
4. Synchronous logging on the request path doing file/network I/O → latency spikes.
5. Pub/sub where a slow/throwing subscriber blocks the publisher or other subscribers.
6. Mutating a subscriber list while iterating during publish (ConcurrentModificationException) — use CoW.
7. Forgetting to flush async buffers on shutdown (lost logs/messages).

---

## Interview drill-down Q&A

1. **"Data structure for an O(1) LRU cache?"** HashMap (key→node) + doubly-linked list ordered by recency; get/put move-to-head and evict tail; doubly-linked enables O(1) arbitrary removal.
2. **"Why doubly-linked, not singly?"** To unlink an arbitrary node (and the tail) in O(1) you need the predecessor pointer; singly-linked would be O(n) to find prev.
3. **"Extend to LFU."** Map key→(value,freq) + map freq→DLL of keys + minFreq pointer; on access bump freq bucket; evict from minFreq bucket's LRU end; O(1).
4. **"Make the LRU thread-safe."** Global lock (simple/correct) or striped locks for scale; true lock-free LRU is hard — or accept approximate eviction (sampling) like production caches.
5. **"Rate limiter concurrency bug?"** Non-atomic refill-check-consume lets two threads both consume the 'last' token; guard per-bucket with a lock/CAS.
6. **"Bound rate-limiter memory?"** Evict idle client buckets via TTL/LRU; one small bucket per active client only.
7. **"How do you keep logging off the hot path?"** Async: enqueue to a BlockingQueue, a drainer thread writes to appenders; flush on shutdown; accept a small loss window on crash.
8. **"Add a new log destination without touching existing code?"** New Appender implementing the interface (Strategy/Observer) — registered with the logger; Open/Closed.
9. **"Pub/sub: stop a slow subscriber from blocking everyone?"** Async delivery with per-subscriber bounded queues + workers; publisher just enqueues; backpressure when full.
10. **"Thread-safe subscriber registry?"** ConcurrentHashMap of topic→CopyOnWriteArrayList (read-heavy publish, rare subscribe) to avoid locking on every publish and CME during iteration.
11. **"How does this in-process pub/sub map to Kafka?"** Topics↔topics, per-subscriber queue↔consumer-group offset/partition, retries+DLQ↔Kafka retry topics+DLQ, async workers↔consumers.
12. **"LinkedHashMap for LRU — when acceptable?"** For a single-threaded or externally-synchronized cache, `LinkedHashMap` access-order + `removeEldestEntry` is fine and concise; hand-roll when asked to demonstrate the mechanism or for custom eviction.

---

## Practice exercises

1. Implement LRU with HashMap + DLL from scratch (no LinkedHashMap), then add thread-safety and benchmark global-lock vs striped.
2. Extend the cache to LFU with freq-buckets + minFreq; test the eviction order against a known sequence.
3. Implement a thread-safe token-bucket rate limiter and a sliding-window-counter limiter; show the fixed-window boundary burst that the sliding window avoids.
4. Build the async logging framework: level filtering, two appenders, a formatter Strategy, a BlockingQueue + drainer, and graceful flush on shutdown.
5. Build the in-process pub/sub with async per-subscriber delivery, then add retries + a DLQ for a subscriber that throws.

---

## Further reading

- LeetCode 146 (LRU) & 460 (LFU) — the canonical implementations.
- *Java Concurrency in Practice* — BlockingQueue, CopyOnWriteArrayList, producer-consumer (the threading here).
- Log4j2 / SLF4J architecture (appenders, async loggers, hierarchical config).
- Class 04 (caching/eviction trade-offs), Class 06 (distributed pub/sub), Class 07 (distributed rate limiter), Class 14 (concurrency).
- See [`code/Main.java`](code/Main.java) for runnable LRU, token-bucket rate limiter, leveled logger, and in-process pub/sub.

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
