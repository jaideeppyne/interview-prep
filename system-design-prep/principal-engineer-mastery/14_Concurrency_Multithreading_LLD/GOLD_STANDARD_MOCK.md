# Gold-Standard Mock Interview — Debug a Concurrent Cache (Whiteboard)

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** Race vs atomic, striped locks, thread pool sizing with Little's Law.

---

## 0. Framing — The Bug Report

**Interviewer:** Your team shipped an in-memory cache wrapper used by 40 microservices. Under load testing, you're seeing: (1) occasional `NullPointerException` on `get`, (2) cache hit ratio dropping from 92% to 60% at 8K RPS, (3) thread pool queue depth growing unbounded. Here's the code. Find the bugs and fix the architecture.

**Candidate:** Before I touch the code, let me classify the three symptoms — they might share a root cause or be independent:

1. **NPE on get** → likely a **visibility or race** issue — one thread sees a partially constructed or evicted entry.
2. **Hit ratio cliff** → could be **incorrect eviction under contention** (evicting hot keys), **thundering herd** on miss, or **broken LRU order** from unsynchronized list mutation.
3. **Unbounded queue** → **thread pool mis-sizing** — producers outpace consumers, or tasks block on a lock held by other pool threads (pool-induced deadlock).

Let me read the code, identify the concurrency bugs, then redesign with striped locks and a properly sized pool.

**Interviewer:** Here's the simplified code on the whiteboard:

```java
class ConcurrentCache<K, V> {
    Map<K, Node<K,V>> map = new HashMap<>();
    Node<K,V> head, tail;
    int capacity = 10_000;
    ExecutorService pool = Executors.newFixedThreadPool(4);

    V get(K key) {
        Node<K,V> node = map.get(key);
        if (node == null) return loadAsync(key);  // submits to pool
        moveToHead(node);                          // not synchronized
        return node.value;
    }

    void put(K key, V value) {
        if (map.size() >= capacity) evictTail();
        Node<K,V> node = new Node<>(key, value);
        map.put(key, node);
        addToHead(node);
    }

    V loadAsync(K key) {
        Future<V> f = pool.submit(() -> dbLoad(key));
        return f.get(5, TimeUnit.SECONDS);  // blocks calling thread
    }

    int hits, misses;  // plain ints
}
```

**Candidate:** I see **at least six bugs**. Let me walk them in order of severity.

---

## 1. Bug Analysis — Race vs Atomic

**Candidate:** The first thing I want to separate is **atomicity** vs **visibility** — interviewers test whether candidates know `volatile` alone doesn't fix `count++`.

### Bug 1: `HashMap` is not thread-safe (DATA RACE — undefined behavior)

Two threads call `put` concurrently → infinite loop, lost entries, or `NullPointerException` on `get`. **Classic `HashMap` corruption.**

**Fix:** `ConcurrentHashMap<K, Node<K,V>>` — but that alone doesn't fix the LRU list.

### Bug 2: LRU list mutation without synchronization (RACE on structure)

`moveToHead`, `addToHead`, `evictTail` mutate a doubly-linked list shared across threads. Thread A evicts tail while Thread B moves that same node to head → **corrupted pointers → NPE or infinite loop**.

This is the **NPE root cause**: `node.value` is read after `moveToHead` unlinks a node that's simultaneously evicted; another thread sets `node = null` or unlinks it.

**Fix options (in order of preference):**
1. **Striped locks** (discussed below) — one lock per bucket stripe.
2. **Single lock** around the entire `get`/`put` — correct, limits throughput.
3. **ConcurrentHashMap + LinkedHashMap with lock** — the honest production answer.

### Bug 3: Check-then-act race on `map.size() >= capacity` (ATOMICITY)

Two threads both see `size == 9999`, both skip eviction, both insert → **size = 10001**. Unbounded growth → GC pressure → hit ratio drops (cache thrashes, constant eviction of hot entries).

**Fix:** eviction check + insert must be **one atomic critical section** under the stripe lock.

### Bug 4: `hits` and `misses` are plain `int` (VISIBILITY + ATOMICITY)

`hits++` is read-modify-write — lost updates. Also no happens-before → one thread's increments invisible to metrics thread.

**Fix:** `AtomicInteger hits, misses` — or `LongAdder` for high-contention counters (less cache-line bouncing).

### Bug 5: `loadAsync` blocks the calling thread on `f.get()` (POOL-INDUCED DEADLOCK)

`get()` is called from HTTP worker threads. On miss, it submits to a **4-thread pool** and **blocks the HTTP thread waiting**. At 8K RPS with 60% miss rate → **4,800 blocked threads** waiting on a 4-thread pool. The pool can't make progress because all HTTP threads are blocked waiting for pool threads, which need HTTP threads to return connections.

With 4 pool threads and `dbLoad` p99 = 80 ms: max throughput = **4 / 0.08s ≈ 50 loads/sec** vs 4,800 misses/sec needed. The 5 s timeout is a **client-side ceiling**, not service time — sizing with timeout instead of W is how teams under-provision by 100×. Hit ratio collapses because nothing gets cached in time.

**Fix:** **Caller-runs policy** or **separate load pool sized via Little's Law**; return `Optional.empty()` / `CompletableFuture` and let caller handle miss asynchronously. Never block a request thread on a bounded pool.

### Bug 6: Thundering herd on miss (LOGICAL RACE)

100 threads miss on key `K` simultaneously → 100 `dbLoad(K)` calls. DB melts, pool saturates, hit ratio dies.

**Fix:** **per-key in-flight dedup** (single-flight pattern): first miss submits load; subsequent misses await the same `CompletableFuture`.

**Interviewer:** Good hunt. Show me the striped-lock fix and size the thread pool.

---

## 2. Striped Locks Design — Per-Stripe LRU (Correct Pattern)

**Candidate:** A global lock on 10K entries at 8K RPS would serialize everything → ~1 op at a time → useless. **Striped locking** helps — but the trap is mutating a **shared** `head`/`tail` DLL under per-stripe locks. Two keys on different stripes still corrupt the same list.

**Wrong pattern (looks fixed, still races):**
```java
// BUG: head/tail are global; stripe lock on key A does not exclude stripe lock on key B
lock(stripe(key)).lock();
moveToHead(node);  // mutates shared DLL — NPE/corruption returns
```

**Correct pattern — per-stripe LRU lists, capacity split across stripes:**

```java
class ConcurrentCache<K, V> {
    final int STRIPES = 64;
    final int CAPACITY = 10_000;
    final int PER_STRIPE_CAP = CAPACITY / STRIPES;  // ~156 per stripe

    final Lock[] locks = new ReentrantLock[STRIPES];
    final ConcurrentHashMap<K, Node<K,V>> map = new ConcurrentHashMap<>();
    final Node<K,V>[] heads = new Node[STRIPES];   // sentinel per stripe
    final Node<K,V>[] tails = new Node[STRIPES];
    final int[] sizes = new int[STRIPES];

    int stripe(K key) { return (key.hashCode() & 0x7FFFFFFF) & (STRIPES - 1); }

    V get(K key) {
        Node<K,V> node = map.get(key);  // CHM read is safe
        if (node == null) {
            misses.increment();
            return loadWithSingleFlight(key).join();  // see §4 — async on miss path
        }
        int s = stripe(key);
        locks[s].lock();
        try {
            moveToHead(s, node);  // only this stripe's DLL
        } finally {
            locks[s].unlock();
        }
        hits.increment();
        return node.value;
    }

    void put(K key, V value) {
        int s = stripe(key);
        locks[s].lock();
        try {
            if (sizes[s] >= PER_STRIPE_CAP) evictTail(s);  // evict within stripe only
            Node<K,V> node = new Node<>(key, value);
            map.put(key, node);
            addToHead(s, node);
            sizes[s]++;
        } finally {
            locks[s].unlock();
        }
    }
}
```

Each stripe owns its own DLL + size counter. **No cross-stripe list mutation** → no lock ordering, no double-lock on eviction. Trade-off: LRU is **approximate globally** (hot keys on one stripe can evict while another stripe has spare capacity) — acceptable for an interview hand-roll; production uses Caffeine.

**Alternative — global LRU lock (strict LRU, simpler):** keep one `head`/`tail`, but acquire a **single `lruLock`** for every `moveToHead` / `addToHead` / `evictTail`. Stripes guard only `put`'s check-then-act on `map.size()`. Correct and strict, but list ops serialize — fine when hits dominate and list surgery is O(1) and brief.

| Approach | Correctness | Throughput | LRU quality |
|----------|-------------|------------|-------------|
| Shared DLL + stripe locks | **Broken** | — | — |
| **Per-stripe DLL + split capacity** | Safe | High (64-way) | Approximate global LRU |
| Global `lruLock` + CHM | Safe | Moderate | Strict LRU |

At 8K RPS / 64 stripes ≈ **125 ops/sec/stripe** — low contention. I'd pick **64** stripes (power of 2 → `hash & 63`).

**Alternative — Caffeine/W-TinyLFU:** in production I'd use Caffeine cache with `maximumSize(10_000)` — battle-tested eviction, lock-free reads, sampled LRU. The hand-rolled version is the interview exercise; the production answer is "don't write your own."

**Interviewer:** Size the load thread pool. Show me Little's Law.

---

## 3. Thread Pool Sizing — Little's Law

**Candidate:** Little's Law: **`L = λ × W`** (average concurrency = arrival rate × average service time).

**Given:**
- Miss rate after fixing bugs: ~8% (realistic with coalescing) → **8K × 0.08 = 640 misses/sec**.
- `dbLoad(key)` p50 = 20 ms, p99 = 80 ms. Size for p99: **W = 0.08 s**.

**Required concurrency (threads):**
```
L = λ × W = 640 × 0.08 = 51.2 ≈ 52 threads
```

Add 25% headroom for burst → **~65 threads** for the load pool.

**NOT 4 threads** (original) — that caps throughput at `4 / 0.08 = 50 loads/sec` vs needed 640/sec. **12× under-provisioned.**

**Queue sizing:**
- **Unbounded queue** (default `LinkedBlockingQueue` in `FixedThreadPool`) → the symptom we saw. Tasks pile up, latency explodes, timeouts cascade.
- **Bounded queue** with `CallerRunsPolicy`: queue depth = `λ_burst × W × 2` = `1280 × 0.08 × 2 ≈ 205`. Round to **256-capacity `ArrayBlockingQueue`**.
- When full, caller runs the load itself → **backpressure** propagates to the HTTP tier, which is healthier than silent queue growth.

```java
ThreadPoolExecutor loadPool = new ThreadPoolExecutor(
    52, 65,                          // core, max
    60, TimeUnit.SECONDS,
    new ArrayBlockingQueue<>(256),
    new ThreadPoolExecutor.CallerRunsPolicy()
);
```

**Separate pools:**
- **Load pool** (I/O-bound, 65 threads) — for `dbLoad`.
- **HTTP worker pool** (separate, e.g., Tomcat 200 threads) — never block HTTP threads on load pool `get()`.

**Verification metric:**
- Pool active threads ≈ 52 at steady state.
- Queue depth ≈ 0–10 normally; sustained > 100 → DB is slow, scale pool or fix DB.
- Rejected tasks = 0 with CallerRuns (backpressure instead of reject).

**Interviewer:** Pushback. `LongAdder` for hits/misses but `AtomicInteger` for the LRU — isn't that inconsistent? And why not lock-free?

---

## 4. Pushback & Advanced Topics

### Pushback 1 — "Why not lock-free LRU?"

**Candidate:** A lock-free LRU requires **CAS on both the HashMap entry and the linked list pointers simultaneously** — classic ABA risk on list nodes, and complex memory reclamation (hazard pointers / epoch-based). Caffeine achieves near-lock-free reads with **sampled eviction** (not strict LRU) — a deliberate accuracy trade.

For this interview problem, **striped locks give correct strict LRU at O(1)** with 64-way parallelism. Lock-free LRU is a PhD thesis, not a whiteboard fix. I'd say: "strict LRU → striped locks; approximate LRU at scale → Caffeine."

### Pushback 2 — "Single-flight dedup — show me the code."

**Candidate:** Single-flight must **not** block the HTTP worker on `future.get()`. Two valid patterns:

**Pattern A — return `CompletableFuture` (non-blocking HTTP path):**

```java
ConcurrentHashMap<K, CompletableFuture<V>> inFlight = new ConcurrentHashMap<>();

CompletableFuture<V> loadWithSingleFlight(K key) {
    return inFlight.computeIfAbsent(key, k ->
        CompletableFuture.supplyAsync(() -> dbLoad(k), loadPool)
            .whenComplete((v, err) -> {
                inFlight.remove(k);
                if (v != null) put(k, v);  // populate cache on load pool thread
            })
    );
}

// HTTP handler — never calls get() on the request thread:
CompletableFuture<V> miss = loadWithSingleFlight(key);
return miss.orTimeout(5, TimeUnit.SECONDS);  // framework composes async response
```

**Pattern B — blocking `get()`, but only on a dedicated load-coordinator path:**

```java
// HTTP thread: record miss, return 202 / stale-while-revalidate — does NOT call get()
// Separate loadPool worker (not Tomcat thread) calls future.get() and completes a DeferredResult
```

The original bug was **`get()` on the HTTP thread** waiting on a 4-thread pool. `loadPool` (65 threads, I/O-bound) must be **separate from HTTP workers**. `get()` is acceptable only on the load-coordinator thread that *owns* waiting — never on the request thread that must stay free for accept/read/write.

`computeIfAbsent` is atomic — only one future per key. 100 concurrent misses on `K` → **1 DB call**, 99 attach to the same future. This alone recovers hit ratio from 60% → 90%+.

### Pushback 3 — "`volatile` on Node.value` would fix the NPE, right?"

**Candidate:** **No.** `volatile` gives visibility of the reference, not atomicity of the LRU list surgery. The NPE comes from the **list structure being corrupted** (node unlinked while another thread reads `node.next`), not from a stale value read. `volatile` on `value` is correct for safe publication of the value *after* the node is fully linked — I'd use it as a supplement, not the fix. The fix is **synchronized list mutation under the stripe lock**.

---

## 5. Failure Modes & Wrap-Up

**Interviewer:** You fix all this and deploy. p99 latency still spikes every 60 seconds. What next?

**Candidate:** Periodic spike → suspect **GC pause** or **eviction burst**. Check:
1. **Eviction batch:** if `evictTail()` runs synchronously under lock and evicts multiple entries to get under capacity, it extends lock hold time → latency spike. Fix: evict **one entry per put**, not batch.
2. **Full GC:** 10K entries with large values → promotion to old gen. Switch to **off-heap** (Caffeine + maximumWeight) or reduce entry size.
3. **Lock contention metric:** if one stripe is hot (similar keys hash to same bucket), increase stripes to 128 or use `stripedLock` with a better hash spread.

**Interviewer:** 60-second recap.

**Candidate:** Three symptoms, three root causes: **NPE** from unsynchronized LRU list mutation on a non-thread-safe `HashMap` — fix with `ConcurrentHashMap` + **per-stripe LRU lists** (split capacity across 64 stripes; never mutate a shared DLL under stripe locks). **Hit ratio collapse** from a 4-thread pool capped at **~50 loads/sec** (`4 × 1/0.08s`) while HTTP threads block on `f.get()` — fix with **single-flight dedup** returning `CompletableFuture`, a **65-thread load pool** sized by **Little's Law** (`L = 640 × 0.08 ≈ 52`), and **no `get()` on HTTP workers**. **Unbounded queue** → bounded 256-cap queue with `CallerRunsPolicy` for backpressure. Counters: `LongAdder`, not `int`. Production: use Caffeine. The meta-lesson: **never block a request thread on a bounded pool**, and **separate atomicity bugs from visibility bugs**.

**Interviewer:** Strong hire.

---

### Why this reads as STRONG HIRE
- Classified bugs into **atomicity vs visibility vs pool deadlock** — not just "add synchronized."
- **Striped locks** with stripe count justified by contention math.
- **Little's Law** applied with real numbers (640 λ, 80 ms W, 52 threads).
- Named **per-stripe LRU** (not shared DLL under stripe locks), **single-flight without blocking HTTP threads**, and **CallerRunsPolicy** backpressure.
- Correctly rejected `volatile` as the LRU fix.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
