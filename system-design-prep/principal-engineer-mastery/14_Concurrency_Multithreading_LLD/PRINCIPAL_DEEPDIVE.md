# Concurrency & Multithreading — Principal/Staff LLD Deep Dive

> Interview-only. One level above standard. Assumes you already know what a thread/lock is.
> The probe here is whether you can *reason* about correctness under the JMM, not recite API names.

---

## The Concurrency Reasoning Script

On the whiteboard, never jump to `synchronized`. Run this script out loud — interviewers grade the *order* of your thinking:

1. **Find the shared mutable state.** Concurrency bugs live nowhere else. Single-thread fields, stack locals, and immutables can't race. Literally point at each field and ask: "Read or written by >1 thread?" If no field qualifies, you're done — say so.
2. **Try to delete the sharing.** In priority order:
   - **Immutability** — make the object `final`-fielded and never mutate after construction. A correctly published immutable object needs *zero* synchronization for readers. This is the strongest answer and L7s reach for it first.
   - **Confinement** — give each thread its own copy. Thread-local, per-request object, partition the data by key so one thread owns one shard (the "single-writer principle"). No contention, linear scaling.
   - **Hand-off** — transfer ownership through a queue (`BlockingQueue`) instead of sharing. The actor/SEDA model. State is confined to the consumer.
3. **Only what's left needs a primitive.** Now choose the *minimum* tool:
   - One flag/reference, publish-only → `volatile`.
   - One counter, high write rate → `LongAdder` / `AtomicLong`.
   - A compound invariant across multiple fields → a lock (or `synchronized`).
   - Read-mostly map → `ConcurrentHashMap`. Read-mostly small list → `CopyOnWriteArrayList`.
   - Read-mostly with rare writes and you want optimism → `StampedLock`.
4. **State the invariant the lock protects, and the lock's scope.** "Lock `L` guards the pair `(balance, lastTxn)`; both reads and writes hold `L`." Visibility *and* atomicity flow from this; a lock you hold on write but not on read is a bug.
5. **Justify granularity vs. contention.** Coarse lock = simple + correct but serializes. Fine-grained/striping = scalable but deadlock-prone. State the tradeoff and pick deliberately.

> The line to say: **"The fastest, most correct concurrent code is the code that shares no mutable state. I'll spend my first effort removing the sharing, and only synchronize what survives."**

---

## Killer Follow-Up Questions & Model Answers

**Q1. `count++` is one statement. Why isn't `volatile int count` thread-safe?**
`volatile` gives *visibility* and ordering, not *atomicity*. `count++` is read-modify-write (3 ops). Two threads read 41, both write 42 — a lost update. `volatile` only guarantees each *individual* read/write is seen; it can't make the compound op indivisible. Fix: `AtomicInteger.incrementAndGet()` (CAS) or `LongAdder` under contention, or a lock. Rule: **volatile fixes visibility, never compound atomicity.**

**Q2. What exactly does "happens-before" buy me, and what is safe publication?**
Happens-before (HB) is the JMM's partial order: if A *hb* B, A's writes are visible to B. Key edges: program order within a thread; `unlock → subsequent lock` on same monitor; `volatile write → subsequent volatile read`; `Thread.start() → first action in that thread`; `last action in thread → join()`; constructor's `final`-field writes → publication of the reference. **Safe publication** = making a fully-constructed object visible so readers never see a partially-built one. Four safe ways: (1) store the ref in a `final` field, (2) `volatile`/`AtomicReference`, (3) guard with a lock, (4) static initializer. Publishing via a plain field is a data race; readers may see nulls or default field values.

**Q3. How do you prevent deadlock, concretely?**
Deadlock needs all four **Coffman conditions** simultaneously: mutual exclusion, hold-and-wait, no preemption, circular wait. Break any one:
- **Lock ordering** (kills circular wait): impose a global order on locks, e.g., acquire by `System.identityHashCode` or a tie-broken ID. The bank-transfer classic:
  ```java
  Account a = from.id < to.id ? from : to, b = a == from ? to : from;
  synchronized (a) { synchronized (b) { /* transfer */ } }
  ```
- **`tryLock` with timeout** (adds preemption): `if (l1.tryLock(t) && l2.tryLock(t)) {...} else backoff/retry`. Always release acquired locks in `finally` before retry. Add randomized backoff to avoid livelock.
- **Open calls** (kills hold-and-wait): never call alien/callback code while holding a lock.

**Q4. `synchronized` vs `ReentrantLock` vs `ReadWriteLock` vs `StampedLock` — when each?**
- `synchronized`: default. Simple, JVM-optimized (biased/lightweight locking), auto-released on exception, works with `wait/notify`. Use unless you need more.
- `ReentrantLock`: when you need `tryLock`, timed/interruptible acquisition, fairness, or multiple `Condition`s. Costs a mandatory `try/finally unlock`.
- `ReadWriteLock`: many readers, few writers, and read critical sections are *long*. Writers starve under heavy reads; reentrant read→write upgrade is **not** allowed (deadlocks).
- `StampedLock`: best read-mostly perf via **optimistic reads** (no lock, just a stamp + `validate()`). Not reentrant, doesn't support `Condition`, must re-read into locals then validate. Use when reads vastly dominate and you've measured contention.

**Q5. Why `while`, not `if`, around `wait()`?**
```java
synchronized (lock) { while (!ready) lock.wait(); /* use */ }
```
Three reasons: (1) **spurious wakeups** — `wait` may return without a `notify`; (2) `notifyAll` wakes *every* waiter but only one may proceed — the rest must re-check; (3) the condition could change between wake and reacquiring the monitor. An `if` lets a thread proceed on a false predicate. Always loop; always re-test the guarded condition.

**Q6. Explain CAS and the ABA problem.**
CAS = `compareAndSet(expected, new)`: atomically set to `new` iff current == `expected`, returns success. It's the hardware (`CMPXCHG`) primitive under all java.util.concurrent atomics — lock-free, no blocking. **ABA**: thread reads A, gets descheduled; another thread does A→B→A. The CAS sees A and succeeds, oblivious that the value cycled — disastrous for pointer-based structures (a popped-and-recycled node). Fix: pair the value with a monotonic stamp via `AtomicStampedReference` (CAS on (ref, stamp)), or `AtomicMarkableReference` for a single bit. GC masks ABA for many Java cases but never assume it.

**Q7. Optimistic vs pessimistic locking, and what about a hot counter?**
Pessimistic (locks) assumes conflict, serializes upfront — best under *high* contention where retries would thrash. Optimistic (CAS retry loops, `StampedLock` optimistic read) assumes no conflict, validates at commit — best under *low* contention; degrades to a livelock-ish retry storm when contended. For an extremely hot counter, even `AtomicLong` CAS becomes a cache-line ping-pong bottleneck. **`LongAdder`** solves it by *striping*: N internal cells, threads hash to different cells (avoiding false sharing), `sum()` adds them up. Trade exact-instant reads for write throughput. This (counter under contention → LongAdder) is a classic L6 differentiator.

**Q8. How do you size a thread pool?**
Two regimes:
- **CPU-bound**: `threads ≈ Ncpu + 1`. More just adds context-switch overhead.
- **IO-bound**: `threads ≈ Ncpu × (1 + W/C)` where W = wait time, C = compute time. A task that waits 90% wants ~10× cores.
Then: **always use a *bounded* queue.** Unbounded queue (`Executors.newFixedThreadPool` default) hides backpressure and OOMs under overload. Bound the queue, then choose a **rejection policy**: `CallerRunsPolicy` is the elegant backpressure throttle — it makes the submitter execute the task, slowing the producer. `AbortPolicy` fails fast; `DiscardOldest` for stale-tolerant work. Never `Executors.newFixedThreadPool` blindly in an L7 answer — build the `ThreadPoolExecutor` explicitly with a bounded queue and named threads.

**Q9. `ConcurrentHashMap` vs `Collections.synchronizedMap`?**
`synchronizedMap` wraps every method in one lock — single point of contention, and *compound* ops still aren't atomic (`if (!map.containsKey(k)) map.put(...)` races). `ConcurrentHashMap` uses fine-grained locking (per-bin CAS + synchronized on bin head) for concurrent reads/writes, and crucially exposes **atomic compound ops**: `computeIfAbsent`, `merge`, `putIfAbsent`, `compute`. Use those instead of check-then-act. Note: `size()` is approximate, iteration is weakly-consistent (no `ConcurrentModificationException`).

**Q10. When `CopyOnWriteArrayList`?**
Read-heavy, write-rare, small collections — e.g., an event-listener registry. Each write copies the whole backing array, so writes are O(n) and GC-heavy; reads are lock-free and snapshot-consistent (iterators never throw, but don't see later writes). Wrong choice for write-heavy or large lists.

**Q11. How do you handle `InterruptedException`?**
Interruption is Java's cooperative cancellation. Two correct responses, never swallow: (1) propagate it, or (2) **restore the flag**: `Thread.currentThread().interrupt();` then return/cleanup. A task should periodically check `Thread.interrupted()` in loops and bail. Blocking lib calls throw it for you. Swallowing it silently breaks cancellation/shutdown — a guaranteed red flag.

**Q12. Is double-checked locking correct? What's the catch?**
Correct *only* with `volatile`:
```java
private volatile Singleton inst;
Singleton get() {
  if (inst == null) synchronized (this) { if (inst == null) inst = new Singleton(); }
  return inst;
}
```
Without `volatile`, the write `inst = new Singleton()` can be reordered so the reference is visible *before* the constructor finishes — another thread sees a non-null but half-built object. `volatile` forbids that reordering and establishes HB. (Cleaner alternative: the **initialization-on-demand holder** idiom — a static nested class — gets lazy + thread-safe for free via class-init semantics, no `volatile`.)

**Q13. When do virtual threads (Java 21) change your answer?**
Virtual threads are JVM-scheduled, cheap (millions), mounted onto a small carrier pool. They make the **thread-per-request** model viable for *IO-bound* work — you stop sizing pools for IO concurrency and just `Thread.ofVirtual().start()` or use `newVirtualThreadPerTaskExecutor()`. They do **not** speed up CPU-bound work (still bounded by cores). Watch: `synchronized` blocks can *pin* a virtual thread to its carrier (use `ReentrantLock` for long blocking sections); don't pool virtual threads. The L7 framing: "VTs collapse the IO pool-sizing problem; CPU-bound still needs `Ncpu`-sized parallelism via structured concurrency / `ForkJoinPool`."

**Q14. What is false sharing and when does it bite?**
Two independent variables on the same 64-byte cache line: a write to one invalidates the other in every other core's cache, causing coherence ping-pong though there's no logical contention. Bites hot per-thread counters/flags. Fix: pad to a cache line or use `@Contended` (JDK does this inside `LongAdder`'s cells). Mention this when asked why striping helps or why a "lock-free" counter is still slow.

**Q15. Difference between `CountDownLatch`, `CyclicBarrier`, `Semaphore`, `Phaser`?**
- `CountDownLatch`: one-shot gate; N parties count down, waiters released at 0. Can't reset. ("Wait for startup of N services.")
- `CyclicBarrier`: reusable; all N parties rendezvous, optional barrier action, then all proceed; resets. ("Iterative simulation, sync each round.")
- `Semaphore`: permit set; bounds concurrency (e.g., connection pool of 10). Not reentrant; acquire/release can be on different threads.
- `Phaser`: dynamic party count + multi-phase; for variable-participant staged pipelines.

---

## Interviewer Pushback → Your Defense

1. **"Just make everything `synchronized` — simpler, right?"**
   → Correct but serializes the system; under load it becomes a single-threaded bottleneck with thread parking overhead. I lock only the invariant that needs it, and prefer immutability/confinement to remove the lock entirely. Correctness *and* throughput are both requirements.

2. **"Your `tryLock`-with-timeout retry can livelock."**
   → Right — two threads can repeatedly grab-and-release in lockstep. I add randomized exponential backoff between retries, which breaks the symmetry. If contention is structurally high, I'd switch to strict lock ordering (no retries) instead.

3. **"Why not `AtomicLong` for the counter — it's lock-free?"**
   → Lock-free ≠ contention-free. Under heavy writes the single CAS target is a cache-line hotspot, so all cores serialize on coherence traffic. `LongAdder` stripes across cells to spread the writes; I pay with an approximate, slightly-costlier `sum()`. I'd benchmark, but for a write-hot counter LongAdder wins.

4. **"`ConcurrentHashMap` is thread-safe, so `map.get(k)+1 → map.put` is fine."**
   → Each call is atomic but the *sequence* isn't — two threads interleave and lose an update. I use `merge(k, 1, Integer::sum)` or `compute`, which are atomic per-key. Per-method safety never implies compound safety.

5. **"Use a `ReadWriteLock` — we read a lot."**
   → Only if read sections are long; for short reads the RW-lock bookkeeping costs more than it saves, and writers can starve. If reads truly dominate I'd reach for `StampedLock` optimistic reads (no lock on the happy path) or an immutable snapshot swapped via `volatile`.

6. **"This pool with an unbounded queue handles spikes nicely."**
   → It hides overload until it OOMs — unbounded queue = unbounded latency and memory. I bound the queue to create backpressure, and use `CallerRunsPolicy` so the producer throttles itself. Visible push-back beats invisible collapse.

7. **"You don't need `volatile` on the DCL flag; the lock handles it."**
   → The lock only orders threads that *enter* it. The fast-path read happens *outside* the lock, so without `volatile` it can observe a reordered, half-constructed object. `volatile` is load-bearing here, or I use the holder-class idiom.

8. **"Just `catch (InterruptedException e) {}` to keep the loop running."**
   → That silently destroys cancellation — shutdown signals get eaten and the thread never stops. I restore the interrupt flag (`Thread.currentThread().interrupt()`) and exit the blocking region, letting higher layers decide.

9. **"Make the whole API change atomic by holding the lock across the callback."**
   → Calling alien/callback code under a lock is a deadlock and re-entrancy hazard (the callback may grab another lock or call back in). I do an **open call**: capture state under the lock, release, then invoke the callback outside it. For multi-step external changes I'd use a copy-then-swap (build a new immutable snapshot, publish via one `volatile`/CAS) so readers see all-or-nothing.

---

## L5 vs L7 Answer Deltas

| Topic | L5 says | L7 says |
|---|---|---|
| Thread safety | "I'll synchronize the methods." | "First I'll remove shared mutable state via immutability/confinement; I synchronize only the surviving invariant, naming the lock's scope and the HB edge it creates." |
| Counter | "Use `AtomicInteger`." | "Atomic for low contention; `LongAdder` for write-hot to avoid cache-line ping-pong; I'd measure and note the approximate-read tradeoff." |
| Deadlock | "Be careful with lock order." | "Enforce a global lock order by ID, or `tryLock`+timeout+backoff; both target specific Coffman conditions; and no alien calls under a lock." |
| Pools | "`newFixedThreadPool(10)`." | "Explicit `ThreadPoolExecutor`, sized `Ncpu+1` (CPU) or `Ncpu(1+W/C)` (IO), bounded queue, `CallerRunsPolicy` for backpressure, named threads + metrics; or virtual threads for IO." |
| Map | "Use `ConcurrentHashMap`." | "CHM with atomic `compute/merge` for compound ops; size() is approximate; iteration weakly consistent — and I'll justify vs an immutable copy-on-write snapshot." |
| Correctness argument | "Tests pass." | "I argue correctness from happens-before edges and a stated invariant; races aren't found by testing — they're argued away or designed out." |
| Cancellation | "I'll add a `boolean stop` flag." | "Cooperative interruption with flag restoration + periodic checks; flag must be `volatile`; integrate with `ExecutorService.shutdownNow` and `awaitTermination`." |

---

## Spot-The-Bug Drills (worked)

**1. Lost update (race).**
```java
class Hits { private int n = 0;
  void hit() { n++; }              // BUG: read-modify-write not atomic
  int get() { return n; } }
```
Two threads lose increments; `get` may also see stale `n`. **Fix:** `AtomicInteger n; n.incrementAndGet();` (or `LongAdder` if hot, then `sum()`).

**2. Deadlock (circular wait).**
```java
void transfer(Acct a, Acct b, int amt) {
  synchronized (a) { synchronized (b) { a.debit(amt); b.credit(amt); } } // BUG
}
```
`transfer(x,y)` and `transfer(y,x)` deadlock. **Fix:** order locks by a stable id:
```java
Acct first = a.id < b.id ? a : b, second = first == a ? b : a;
synchronized (first) { synchronized (second) { ... } }
```

**3. Half-published object (visibility / safe publication).**
```java
class Holder { private Config cfg;            // BUG: plain field
  void init() { cfg = new Config(loadAll()); }
  Config get() { return cfg; } }              // reader may see null or partial Config
```
**Fix:** make `cfg` `volatile` (or `final` set in constructor, or guard both with a lock). Establishes HB so readers see a fully-built `Config`.

**4. ABA in a lock-free stack.**
```java
Node pop() {
  Node h;
  do { h = top.get(); if (h == null) return null; }
  while (!top.compareAndSet(h, h.next));   // BUG: A→B→A recycles h, CAS wrongly succeeds
  return h;
}
```
If `h` is popped, reused, and pushed back as the same node while we slept, the CAS succeeds against a stale `next`. **Fix:** `AtomicStampedReference<Node>` and CAS on `(node, stamp)` with a monotonic stamp, so the recycled-A is distinguishable from the original-A.

---

## Curveballs & "Extend the Design"

1. **Thread-safe LRU cache.** Start: `Collections.synchronizedMap(new LinkedHashMap(...,true))` for correctness. Scale: shard the cache by `hash(key) % N` (each shard its own lock) to cut contention; or use Caffeine (lock-free reads, write buffers + amortized eviction). If asked "no off-the-shelf": `ConcurrentHashMap` for lookups + a sharded recency structure; accept approximate-LRU under concurrency (exact LRU forces a global lock).

2. **Thread-safe cache with cache stampede protection.** On miss, many threads recompute the same key. Use `computeIfAbsent` so only one thread builds it — but beware: a long computation under `computeIfAbsent` blocks that bin. Better: store `CompletableFuture<V>` as the value via `computeIfAbsent`; first thread starts the async load, others get the same future and await. One computation, no bin-blocking.

3. **Rate limiter (token bucket) under high contention.** State = (tokens, lastRefillNanos). Lock-free: pack both into a single `long` or an `AtomicReference<State>` and CAS-refill-and-consume in a retry loop — no lock on the hot path. Distributed version: Redis Lua script (atomic) or a sliding-window with sharded counters reconciled periodically. Mention monotonic `System.nanoTime()` for refill, never wall clock.

4. **Counter at extreme contention.** `LongAdder` (striped cells, `@Contended` to dodge false sharing). If you need a windowed rate, an array of `LongAdder` ring-buffer per time bucket.

5. **Producer–consumer pipeline.** `ArrayBlockingQueue` (bounded → backpressure) between stages; producers block on `put` when full, consumers block on `take` when empty — no manual `wait/notify`. Multiple consumers scale reads; a poison-pill or `volatile boolean running` + interrupt for shutdown. For higher throughput, mention the **Disruptor** (ring buffer, single-writer, mechanical-sympathy, no locks). Contrast `SynchronousQueue` (direct hand-off, zero capacity) for `newCachedThreadPool`-style.

6. **Graceful shutdown.** The canonical sequence:
   ```java
   pool.shutdown();                                  // stop accepting, drain queue
   if (!pool.awaitTermination(30, SECONDS)) {
       pool.shutdownNow();                            // interrupt running tasks
       pool.awaitTermination(10, SECONDS);
   }
   ```
   Tasks must honor interruption (Q11). Add a JVM shutdown hook, in-flight request draining, and idempotent retries so an interrupted task is safely re-runnable.

---

## Instant Red Flags

- Saying `volatile` makes `count++` thread-safe. → It only fixes visibility; use atomics/locks for compound ops.
- `synchronized` on `get` but not `set` (or vice versa). → Visibility needs the *same* lock on **both** sides.
- `if (cond) wait();` instead of `while`. → Spurious wakeups / stale predicate. Always loop.
- `Executors.newFixedThreadPool`/`newCachedThreadPool` with no thought to the queue. → Unbounded queue OOM / unbounded threads. Build `ThreadPoolExecutor` with a bounded queue + rejection policy.
- `catch (InterruptedException e) {}`. → Swallows cancellation. Restore the flag or propagate.
- DCL without `volatile`. → Partially-constructed object visible. Use `volatile` or the holder idiom.
- Calling listener/callback code while holding a lock. → Deadlock / re-entrancy. Use an open call.
- "Tests pass, so it's thread-safe." → Races are non-deterministic; argue from happens-before, don't test your way to confidence.
- Nested locks acquired in inconsistent order. → Deadlock. Impose a global lock order.
- Reentrant read→write upgrade on a `ReadWriteLock`. → Deadlocks; release read first or use `StampedLock.tryConvert`.
- Using wall-clock (`currentTimeMillis`) for timeouts/rate limits. → Non-monotonic; use `nanoTime`.

---

## Memorize-Cold Cheat Sheet

**Happens-before edges (visibility flows along these):**
- Program order within a thread.
- `unlock(M)` → subsequent `lock(M)` (same monitor).
- `volatile write` → subsequent `volatile read` (same field).
- `Thread.start()` → first action in started thread.
- last action in a thread → `Thread.join()` returning.
- constructor writes to **final** fields → publication of the reference.
- `release()`→`acquire()` on a Semaphore; `countDown()`→`await()` return; queue `put`→`take`.

**Primitive selection:**
| Need | Use |
|---|---|
| Publish one flag/ref | `volatile` |
| Hot counter | `LongAdder` (or `AtomicLong` if low contention) |
| Compound invariant over fields | `synchronized` / `ReentrantLock` |
| Many long readers, few writers | `ReadWriteLock` |
| Read-mostly, want optimistic fast path | `StampedLock` |
| Concurrent map w/ atomic compute | `ConcurrentHashMap` + `compute/merge` |
| Read-heavy tiny list | `CopyOnWriteArrayList` |
| Bound concurrency | `Semaphore` |
| Wait for N events (once) | `CountDownLatch` |
| Repeated rendezvous | `CyclicBarrier` |
| Bounded hand-off | `ArrayBlockingQueue` |
| Millions of IO tasks (Java 21) | Virtual threads |

**Pool sizing:** CPU-bound `Ncpu + 1`. IO-bound `Ncpu × (1 + W/C)` (W=wait, C=compute). Always **bounded queue** + rejection policy (`CallerRunsPolicy` for backpressure).

**Coffman conditions (need all 4 → break any 1):** mutual exclusion · hold-and-wait · no preemption · circular wait.
Tools: lock ordering (kills circular wait), `tryLock`+timeout (adds preemption), open calls (kill hold-and-wait).

**CAS / ABA:** CAS = `compareAndSet(exp,new)`, lock-free atomic. ABA fix = `AtomicStampedReference` (value + monotonic stamp).

**The rule above all rules:** *The best lock is no shared mutable state.* Immutability → confinement → hand-off → (only then) synchronize the remainder. Argue correctness from happens-before and a named invariant, never from "the tests passed."
