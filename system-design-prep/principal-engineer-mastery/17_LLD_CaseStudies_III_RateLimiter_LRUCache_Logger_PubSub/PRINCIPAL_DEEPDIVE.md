# LLD Case Studies III — Rate Limiter, LRU/LFU Cache, Logger, Pub/Sub (Principal Deep-Dive)

These four are "library" designs: small surface, brutal internals. The interviewer probes the **exact data structure** and the **thread-safety model**. Vague answers ("use a map") fail. You must say *which* map, *which* lock granularity, and *which* race you're avoiding. This doc is one level above standard prep — straight to the hard follow-ups.

---

## The Build Order (per system)

**LRU Cache**
1. State the contract: `get(k)` and `put(k,v)` both O(1), capacity-bounded, evict least-recently-used.
2. Reach immediately for: **HashMap<K, Node> + doubly-linked list** (head=MRU, tail=LRU). Sentinel head/tail nodes to kill null checks.
3. `get`: map lookup → unlink node → move to head. `put`: if present update+move; else insert head, if over capacity remove tail.
4. Concurrency last: wrap mutations in a lock; discuss striping/approximation only when pushed.

**LFU Cache**
1. Contract: O(1) get/put, evict least-*frequently*-used; tie-break by LRU within a frequency.
2. Reach for: **HashMap<K,Node> + HashMap<freq, DLL> + `minFreq` int**. Each node knows its freq.
3. On access: move node from `freqMap[f]` DLL to `freqMap[f+1]` DLL; if old bucket empty and `f==minFreq`, bump `minFreq`.
4. Evict: tail of `freqMap[minFreq]`. New inserts set `minFreq=1`.

**Rate Limiter**
1. Pick the algorithm to the requirement: token bucket (smooth + bursty), sliding-window-counter (accurate, cheap), fixed-window (cheapest, boundary burst).
2. Reach for: **per-key bucket in a ConcurrentHashMap**; bucket = `{tokens, lastRefillNanos}`.
3. Lazy refill on each request (no background thread), then atomically check-and-consume.
4. Bound memory: evict idle buckets. Then distributed: Redis + Lua.

**Logger**
1. Contract: `log(level, msg)`; non-blocking hot path; pluggable sinks; level + hierarchy filtering.
2. Reach for: **producer/consumer — bounded BlockingQueue + dedicated drainer thread(s)**; appenders behind a `Appender` interface.
3. Hot path: format lazily, offer to queue, return. Drainer batches to appenders.
4. Then: durability policy (sync flush vs async), overflow policy (block/drop/drop-oldest).

**Pub/Sub (in-process)**
1. Contract: topics, subscribe/unsubscribe, publish; a slow subscriber must not stall others.
2. Reach for: **ConcurrentHashMap<Topic, CopyOnWriteArrayList<Subscriber>>** for the registry; **one bounded queue + worker per subscriber** for delivery isolation.
3. Publish = enqueue to each subscriber's queue (fan-out), return fast.
4. Then: retries, DLQ, ordering, at-least-once + dedup.

---

## Killer Follow-Up Questions & Model Answers

**1. LRU O(1) — why a *doubly*-linked list, not singly?**
Eviction needs the LRU node (tail) and re-linking on every `get` needs O(1) removal of an *arbitrary* node. To unlink a node you must splice its predecessor to its successor — that requires the `prev` pointer in O(1). A singly list forces an O(n) scan to find the predecessor, breaking the O(1) contract. HashMap gives you the node by key directly; the DLL gives you O(1) reorder + O(1) tail eviction. Sentinel head/tail nodes remove edge-case branches.

**2. Extend LRU to LFU keeping O(1).**
Add `freqMap: HashMap<Integer, DLL>` and `minFreq`. Each node stores `freq`. On touch: `oldDLL.remove(node)`; `node.freq++`; `freqMap[node.freq].addFirst(node)`; if `oldDLL` empty and old freq == `minFreq`, `minFreq++`. Insert: node.freq=1, `freqMap[1].addFirst`, `minFreq=1`. Evict: `freqMap[minFreq].removeLast()` (LRU tie-break is free because each bucket is itself an LRU DLL). Every op is O(1) — no heap (a heap gives O(log n) and that's the wrong answer here).

**3. Make the LRU thread-safe. Walk the options.**
- **Global lock** (`ReentrantLock` / `synchronized`): correct, trivial, but every `get` mutates the list so reads serialize → contention ceiling. Fine for moderate QPS.
- **Lock striping / sharding**: partition by `hash(key) % N` into N independent caches each with its own lock + its own DLL. N-way concurrency, but global LRU ordering and exact capacity are lost (per-shard capacity). This is what Guava/Caffeine-style caches do.
- **Approximate LRU (sampling / second-chance)**: don't move nodes on read; keep a per-entry access bit/timestamp and on eviction sample K entries, evict the coldest (Redis `allkeys-lru` does this). Reads become lock-free; eviction is approximate. Best for read-heavy. Caffeine goes further: a lock-free ring buffer records accesses, replayed asynchronously under a try-lock so reads never block.

**4. Token bucket: how does lazy refill work and where's the bug?**
Bucket holds `{tokens, lastRefillNanos}`. On request: `now=nanoTime(); elapsed=now-lastRefill; tokens=min(cap, tokens + elapsed*rate); lastRefill=now; if(tokens>=1){tokens--; allow}`. No timer thread — refill is computed lazily from elapsed time.
**The bug:** refill→check→consume is three steps. Under concurrency, two threads read `tokens=1`, both pass the check, both decrement → tokens go negative / double-spend. The refill itself races too (lost updates to `lastRefill`). **Fix:** make the whole sequence atomic per bucket — `synchronized(bucket)` / per-bucket lock, or a CAS loop on a packed `(tokens,timestamp)` long via `AtomicLong`, or single-thread it in distributed land with a Lua script.

**5. Bound rate-limiter memory — millions of keys.**
Each key = a live bucket; naive `ConcurrentHashMap` grows unbounded (one IP that hit you once stays forever). Options: (a) wrap buckets in a size/TTL-bounded cache (Caffeine `expireAfterAccess(window)`) so idle buckets evict — safe because an evicted-then-returning bucket just starts full, which is the correct semantic after a long idle. (b) Background sweeper removing buckets where `now-lastRefill > window`. Watch the eviction-vs-refill race: evicting a bucket mid-refill must not lose an in-flight decrement — evict only buckets idle longer than the window.

**6. Sliding-window-counter vs fixed-window — the boundary burst.**
Fixed window (counter per `floor(now/window)`): cheap, but allows **2× burst at the boundary** — `limit` requests in the last ms of window W and `limit` in the first ms of W+1 = 2×limit in a sub-window. Sliding-window-counter fixes this cheaply: keep current + previous window counts, weight the previous by overlap: `est = curr + prev * (1 - elapsedInCurr/window)`. O(1) memory, no per-request log. The exact answer (sliding-window-*log*: a sorted timestamp set, evict < now-window) is accurate but O(requests) memory — only when precision is mandated.

**7. Async logging — why a queue, and what's the durability cost?**
Synchronous logging puts disk/network I/O on the application's hot path: a slow disk stalls request threads. Decouple: hot path formats and `offer()`s a `LogEvent` to a bounded `BlockingQueue`; a dedicated drainer thread (or few) takes/batches and writes to appenders. The hot path pays ~enqueue cost only.
**Durability trade-off:** events sit in an in-memory queue; a crash loses un-drained events. Knobs: queue full policy (BLOCK = backpressure/correct but stalls; DROP / DROP-OLDEST = bounded but lossy); `flush`/`fsync` cadence (per-event = durable+slow, batched = fast+window-of-loss). Disruptor (LMAX ring buffer) is the high-end variant — lock-free, mechanical-sympathy.

**8. Pluggable appenders + hierarchical loggers — what patterns?**
Appenders behind an `Appender` interface (`append(LogEvent)`): Console/File/Network/Kafka are interchangeable — **Strategy** for the sink, and the logger fanning one event to N appenders is **Observer**. Logger hierarchy by dotted name (`com.foo.bar`): each logger has a level and parent; effective level inherits from the nearest ancestor with an explicit level (Log4j/SLF4J semantics). An event walks up the parent chain hitting each logger's appenders unless `additivity=false`. Lets you set `com.foo=WARN` but `com.foo.bar=DEBUG`.

**9. Pub/Sub — how do you stop a slow subscriber from blocking everyone?**
Never call subscribers synchronously on the publisher thread. Give **each subscriber its own bounded queue + worker thread**. Publish = fan-out enqueue and return; each subscriber drains at its own pace. A slow subscriber backs up *its own* queue only. When its queue fills, apply per-subscriber overflow policy (drop / block-this-one / DLQ) — isolation is the whole point. Shared executor pool is the cheaper variant but a slow handler can starve pool threads; dedicated queue-per-subscriber is the principal-grade answer.

**10. Thread-safe subscriber registry — concurrent publish + (un)subscribe.**
`ConcurrentHashMap<Topic, CopyOnWriteArrayList<Subscriber>>`. Publish iterates the COW list — a stable snapshot, no `ConcurrentModificationException`, lock-free reads. Subscribe/unsubscribe mutate (copy-on-write: O(n) per write but writes are rare vs publishes). Use `computeIfAbsent` to create the topic list atomically. COW is correct precisely because publish is read-heavy and subscription churn is low. (If churn is high, swap to a concurrent set and accept weakly-consistent iteration.)

**11. A subscriber keeps failing — retries + DLQ.**
Worker delivers; on exception, retry with **bounded attempts + exponential backoff + jitter**. After N failures, move the message to a **Dead Letter Queue** (per-subscriber or global) with metadata (topic, attempts, last error, timestamp) for inspection/replay. Critically: a poison message must not block the queue head forever — cap retries then DLQ-and-advance. Distinguish transient (retry) from permanent (DLQ immediately) where possible.

**12. Map each to its distributed twin.**
- **LRU/LFU cache** → Redis/Memcached (`maxmemory` + `allkeys-lru`/`allkeys-lfu`, approximate sampling).
- **Rate limiter** → Redis + **Lua** script (atomic refill-check-consume server-side, single-threaded = no race) or a sharded token-bucket service; cell-based / sticky routing to keep a key's counter local.
- **Logger** → log shipper (Fluentd/Vector) → Kafka → ELK/Splunk; the BlockingQueue becomes Kafka, the drainer becomes a consumer group.
- **Pub/Sub** → Kafka / SNS+SQS / Pulsar; per-subscriber queue → consumer group + partition; DLQ → Kafka DLT topic.

**13. LRU `get` must move a node — show the exact splice.**
```java
void moveToHead(Node n){ unlink(n); insertAfterHead(n); }
void unlink(Node n){ n.prev.next=n.next; n.next.prev=n.prev; }       // needs n.prev → DOUBLY
void insertAfterHead(Node n){ n.next=head.next; n.prev=head; head.next.prev=n; head.next=n; }
```
Sentinels mean `n.prev`/`n.next` are never null even at the ends — no branching.

**14. Why not `LinkedHashMap` and call it done?**
`LinkedHashMap(cap, 0.75f, accessOrder=true)` + override `removeEldestEntry` *is* an O(1) LRU and is the right pragmatic answer for single-threaded. But the interviewer wants the mechanism — be ready to implement the HashMap+DLL by hand, and note `LinkedHashMap` is **not thread-safe** (and `Collections.synchronizedMap` gives you a global lock, no concurrency). LFU isn't expressible in `LinkedHashMap` at all.

**15. Token bucket vs leaky bucket — when which?**
Token bucket allows bursts up to bucket capacity then smooths to refill rate — good for APIs that tolerate spikes. Leaky bucket (queue draining at fixed rate) enforces a *strictly smooth* output rate, no bursts — good for protecting a downstream that can't absorb spikes (e.g., a payment processor). Token bucket is the default; mention leaky bucket when "smooth downstream" is the requirement.

---

## Interviewer Pushback → Your Defense

**"Just use a global `synchronized` on the cache — why complicate it?"**
That's my v1 and it's correct. I'd ship it if QPS fits. Pushback only matters when the lock is the bottleneck — then I shard by key hash for N-way concurrency, or go approximate-LRU so reads don't mutate shared state. I escalate on evidence (contention profile), not speculatively.

**"Your async logger can lose logs on crash. That's unacceptable."**
It's a knob, not a flaw. For audit/financial logs I switch the queue to BLOCK and flush per-event (durable, slower). For diagnostics I keep async drop-oldest (availability over completeness). I'd never silently pick one — I expose the policy and default to what the log's purpose demands.

**"COW list copies on every subscribe — that's O(n) writes."**
Correct, and intentional: publish is the hot path and must be lock-free/snapshot-stable; subscription is rare. I'm trading rare O(n) writes for frequent lock-free reads. If churn were high I'd switch to a `ConcurrentHashMap.newKeySet()` and accept weakly-consistent iteration.

**"Lazy refill means no background thread — but a burst of threads on one key all recompute refill. Wasteful?"**
The recompute is a few arithmetic ops under a per-key lock — cheaper than a timer thread per key (millions of keys = millions of timers, dead). Lazy refill scales to key cardinality; that's the point. Contention is per-key, not global.

**"Per-subscriber thread doesn't scale to 10k subscribers."**
Right — that's why dedicated threads are for the isolation-critical tier. At scale I use a bounded worker pool with per-subscriber queues and work-stealing, or push to Kafka consumer groups. The invariant I defend is *queue-level isolation*, not thread-per-subscriber literally.

**"Approximate LRU evicts the wrong thing sometimes."**
Yes, by design. Exact LRU requires mutating shared order on every read — the contention isn't worth it at scale. Redis ships sampled LRU and nobody complains; the hit-rate delta vs exact is tiny while the throughput gain is large. I'd only go exact if a benchmark showed the hit-rate loss mattered.

**"Sliding-window-counter is an *estimate*. I want exact."**
Then sliding-window-log: a per-key sorted timestamp structure, evict < now-window, count. Exact, but O(requests/window) memory and per-request cleanup. I default to the counter because the estimate error is bounded and tiny; I pay for exactness only when a contract (billing) demands it.

**"Why isolate the registry lock from the delivery path at all?"**
Because publish frequency dwarfs subscription churn. Coupling them (one lock for both) makes every publish contend with rare subscribes. Separating registry reads (COW snapshot) from delivery (per-sub queues) means the hot path never waits on a writer.

---

## L5 vs L7 Answer Deltas

**LRU concurrency**
- L5: "Wrap it in `synchronized`."
- L7: "Global lock is v1; if reads contend I shard by hash or go approximate-LRU (Caffeine's lock-free read buffer replayed under try-lock) — naming the contention source and the trade in ordering/capacity exactness."

**Rate limiter atomicity**
- L5: "Decrement the token count."
- L7: "Refill-check-consume must be one atomic step per key or you double-spend at the boundary; I'd CAS a packed long or push it into a Redis Lua script in distributed mode."

**Logging**
- L5: "Write to a file in `log()`."
- L7: "Decouple via bounded queue + drainer so I/O is off the hot path; then I make the durability/overflow policy explicit because it's the real design decision."

**Pub/Sub slow subscriber**
- L5: "Loop over subscribers and call them."
- L7: "Synchronous fan-out couples subscriber latency to publisher throughput; per-subscriber bounded queue + worker isolates failure and slowness, with retries→DLQ for poison messages."

**Memory**
- L5: doesn't mention it.
- L7: "Unbounded per-key buckets are a leak — Caffeine `expireAfterAccess(window)` or a sweeper, and an evicted bucket correctly restarts full."

**Eviction correctness**
- L5: "Remove the oldest."
- L7: "Define LRU vs LFU tie-breaking precisely; for LFU each freq bucket is itself an LRU DLL so tie-break is free and the whole thing stays O(1) — a heap would be O(log n), wrong."

**Scope discipline**
- L5: jumps to distributed Redis immediately.
- L7: "Single-node correct + O(1) + thread-safe first; the distributed twin (Redis+Lua / Kafka) is a mapping I reach for only when the cardinality or HA requirement forces it."

---

## Implementation Drills (worked)

**Drill 1 — LRU node-move correctness.**
Bug: junior code does `remove(node); addFirst(node)` but `remove` only fixes `next` pointers (treats list as singly). Symptom: after a few `get`s the `prev` chain is corrupt, tail eviction removes the wrong node or NPEs.
Fix: every unlink touches *both* neighbors *both* directions, with sentinels so ends need no special case:
```java
private void unlink(Node n){ n.prev.next = n.next; n.next.prev = n.prev; }
private void pushFront(Node n){ n.next = head.next; n.prev = head; head.next.prev = n; head.next = n; }
Node get(K k){ Node n = map.get(k); if(n==null) return null; unlink(n); pushFront(n); return n; }
// evict: Node lru = tail.prev; unlink(lru); map.remove(lru.key);
```

**Drill 2 — token-bucket race + fix.**
Broken (non-atomic):
```java
refill(b);                         // T1,T2 both refill to tokens=1
if (b.tokens >= 1) { b.tokens--; allow; }   // both read 1, both decrement → -1, double-allow
```
Fixed (atomic per bucket via CAS on a packed long: high 32 bits = tokens, low 32 = lastRefill seconds):
```java
boolean tryConsume(Bucket b){
  while(true){
    long s = b.state.get();
    int tokens = (int)(s>>>32); int last = (int)s;
    int now = nowSec();
    int refilled = Math.min(cap, tokens + (now-last)*rate);
    if(refilled < 1) return false;
    long ns = ((long)(refilled-1)<<32) | (now & 0xffffffffL);
    if(b.state.compareAndSet(s, ns)) return true;   // retry on contention
  }
}
```
CAS loop makes refill+check+consume one indivisible transition — no double-spend, no lost refill. (Simpler: `synchronized(b)` around the three steps.)

**Drill 3 — pub/sub slow-subscriber isolation.**
Broken: `for(Sub s: subs) s.onMessage(m);` — one `onMessage` that blocks 5s freezes the publisher and every other subscriber.
Fixed:
```java
class Subscription {
  final BlockingQueue<Msg> q = new ArrayBlockingQueue<>(1000);
  final Thread worker;
  Subscription(Subscriber s){ worker = new Thread(()->{
     while(running){ Msg m=q.take(); deliverWithRetry(s,m); }}); worker.start(); }
  void offer(Msg m){ if(!q.offer(m)) overflowPolicy(m); } // drop / DLQ / block — per-subscriber
}
void publish(Topic t, Msg m){ for(Subscription sub : registry.get(t)) sub.offer(m); } // fan-out, returns fast
```
Slow subscriber fills only *its* queue; `overflowPolicy` (drop-oldest / DLQ) contains the damage. Publisher latency is decoupled from subscriber latency.

---

## Curveballs & "Extend the Design"

**1. Add TTL eviction to the cache.**
Per-entry `expireAt`. Lazy: on `get`, if expired → remove, return miss. Active: a min-heap / `DelayQueue` keyed by expiry, or time-wheel for many TTLs, swept by a background thread. Combine with LRU: an entry can be evicted by capacity *or* TTL, whichever first. Caffeine: `expireAfterWrite` + `expireAfterAccess` via a hierarchical timer wheel.

**2. Make the rate limiter distributed.**
Per-key bucket in Redis; the refill-check-consume runs as a **Lua script** (Redis is single-threaded so the script is atomic — kills the race for free). Key sharded across the cluster by limiter key. For lower latency, do approximate local limiting (each node gets a slice of the budget) + periodic reconciliation, accepting slight over-admission. Sticky/cell routing keeps a key's counter on one node to avoid cross-node coordination.

**3. Log sampling + level hierarchy.**
At high volume, sample: keep all WARN/ERROR, sample INFO/DEBUG at rate r (or adaptive: drop more under load). Per-logger effective level via the dotted hierarchy (`com.foo.bar` inherits from `com.foo`). Sampling decision is on the hot path and must be cheap (counter mod / probabilistic). Combine with rate-limited logging (dedup identical messages: "logged 1000× in last 10s").

**4. Guarantee ordered delivery in pub/sub.**
Single-threaded worker *per subscriber* preserves per-publisher order into one subscriber. Global total order needs a single serialization point (one partition / sequencer) — kills parallelism. Realistic answer: **partition by key**, order *within* a key (Kafka partition semantics), no cross-key order. State the granularity explicitly; "ordered" is meaningless without "ordered by what."

**5. Add backpressure end-to-end.**
Bounded queues everywhere. When a subscriber queue fills, the policy propagates: block the publisher (true backpressure — slows the source), or shed load (drop/sample), or spill to disk/Kafka. The bounded queue is the backpressure signal. Distributed twin: Kafka consumer lag + pause/resume, reactive-streams `request(n)` demand.

**6. At-least-once + dedup (exactly-once-ish).**
Retries → duplicates. To dedup, attach a unique `messageId`; subscriber keeps a seen-id set (bounded, TTL'd — e.g., a windowed Bloom filter or Redis set with expiry) and skips dups → **idempotent consumer**. True exactly-once needs transactional dedup (Kafka EOS: idempotent producer + transactional offsets). Cheapest correct answer: at-least-once delivery + idempotent handlers (dedup key).

**7. Cache stampede / thundering herd on a miss.**
Many threads miss the same hot key simultaneously and all recompute. Fix: per-key in-flight lock / `ConcurrentHashMap.computeIfAbsent` so one loader computes and the rest await (request coalescing / single-flight). Add probabilistic early refresh (refresh before expiry with rising probability) to avoid synchronized expiry storms.

---

## Instant Red Flags (+ fixes)

- **Singly-linked list for LRU.** Can't unlink an arbitrary node in O(1) (no `prev`) → eviction/reorder becomes O(n). Fix: doubly-linked list with sentinel head/tail.
- **Heap for LFU.** O(log n) per op — fails the O(1) contract. Fix: freqMap of DLLs + `minFreq` pointer.
- **Non-atomic rate-limit decrement.** Separate refill / check / consume → double-spend at concurrency. Fix: per-key lock or CAS on packed state, or Redis Lua.
- **Unbounded per-key bucket map.** Memory leak from one-shot keys. Fix: `expireAfterAccess(window)` / sweeper.
- **Synchronous logging on the hot path.** Disk/network I/O stalls request threads. Fix: bounded queue + drainer thread; explicit overflow/durability policy.
- **Unbounded log queue.** OOM under burst. Fix: bounded queue + drop/block policy.
- **Synchronous fan-out in pub/sub.** One slow subscriber blocks publisher + all peers. Fix: per-subscriber bounded queue + worker.
- **No retry cap / no DLQ.** A poison message loops forever or blocks the queue head. Fix: bounded retries with backoff → DLQ-and-advance.
- **Mutating shared `ArrayList` of subscribers during publish.** `ConcurrentModificationException` / torn reads. Fix: `CopyOnWriteArrayList` (snapshot iteration) or concurrent set.
- **`LinkedHashMap` shared across threads unguarded.** Not thread-safe → corruption. Fix: external lock, or hand-rolled concurrent cache.

---

## Memorize-Cold Cheat Sheet

**LRU** = `HashMap<K,Node>` + doubly-linked list (sentinels). get/put O(1). DOUBLY because unlink-arbitrary needs `prev`. Evict tail. (`LinkedHashMap(accessOrder=true)` = pragmatic single-thread version.)

**LFU** = `HashMap<K,Node>` + `HashMap<freq,DLL>` + `minFreq`. Touch: move node to next freq bucket, bump `minFreq` if old bucket emptied. Evict tail of `freqMap[minFreq]`. O(1). No heap.

**Rate-limit algos:**
- Token bucket: `{tokens,lastRefill}`, lazy refill `min(cap, tokens+elapsed*rate)`, atomic check-consume. Allows bursts to cap.
- Leaky bucket: fixed drain rate, strictly smooth, no burst.
- Fixed window: count per window → 2× boundary burst.
- Sliding window counter: `curr + prev*(1-elapsed/window)`, O(1), no boundary burst.
- Sliding window log: sorted timestamps, exact, O(n) memory.

**Async logging pipeline:** hot path → format → bounded `BlockingQueue.offer` → drainer thread → batch → `Appender`s. Policies: overflow (block/drop/drop-oldest), durability (per-event flush vs batched). Appender = Strategy; multi-appender fan-out = Observer. Logger hierarchy: dotted name, effective level inherited from nearest ancestor.

**Pub/Sub threading:** registry = `ConcurrentHashMap<Topic, CopyOnWriteArrayList<Sub>>` (lock-free publish snapshot). Delivery = per-subscriber bounded queue + worker thread (isolation). Publish = fan-out enqueue, return fast. Failures: bounded retry + backoff+jitter → DLQ. Ordering: per-key/per-partition only.

**Distributed twin mapping:**
- LRU/LFU → Redis/Memcached (`maxmemory` + sampled `allkeys-lru/lfu`).
- Rate limiter → Redis + Lua (atomic, single-threaded) / sharded token service.
- Logger → Fluentd/Vector → Kafka → ELK; queue=Kafka, drainer=consumer group.
- Pub/Sub → Kafka / SNS+SQS / Pulsar; per-sub queue=consumer group, DLQ=DLT topic.

**Always say:** O(1) + which DS + which lock granularity + which race avoided. Single-node correct first, distributed twin only when cardinality/HA forces it.
