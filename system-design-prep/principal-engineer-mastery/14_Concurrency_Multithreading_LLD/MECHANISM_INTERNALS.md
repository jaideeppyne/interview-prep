# Concurrency Mechanism Internals — L6/L7 Deep Reference

> The "go-deeper" layer. Assumes you already know `synchronized`, `volatile`, `AtomicInteger`, thread pools at the API level. This is about the *machinery underneath* and the edge cases that get probed when the interviewer wants to find the ceiling of your knowledge.

---

## Why This Matters In The Room

At L6/L7 the API-level answer ("use a `ConcurrentHashMap`", "`volatile` makes it visible") is table stakes — it tells the interviewer nothing. The differentiators:

- You can explain **why** a guarantee holds, down to the memory barrier or cache-coherence protocol, so the panel trusts you to reason about a novel concurrency bug nobody has a Stack Overflow answer for.
- You can do **contention cost math** — "this CAS loop will ping-pong a cache line across 32 cores at ~100ns/miss, that's your bottleneck, not the lock" — which is what turns a design review from hand-waving into a quantitative decision.
- You know the **failure modes** (false sharing, lock convoy, ABA, pinned virtual threads) by name and can spot them in a code read.
- You can say "the JMM doesn't guarantee that" and explain the *exact* happens-before edge that is missing. This is the single highest-signal concurrency move in an interview.

The frame: **a memory model is a contract between you and the compiler+CPU about what reorderings are legal.** Bugs are places where you assumed a stronger contract than you were given.

---

## The Java Memory Model, Formalized

The JMM (JSR-133, Java 5+) defines legal executions in terms of a **happens-before (HB)** partial order. If action A happens-before action B, then A's memory effects are visible to and ordered before B. If two accesses to the same location are **not** ordered by HB and at least one is a write, you have a **data race** and the result is undefined (you can observe out-of-thin-air-ish behavior, torn reads on non-volatile longs/doubles, etc.).

**Happens-before edges (memorize these — they are the entire model):**

1. **Program order** — within a single thread, each action HB the next (as written in source, for the purposes of *that thread's* observation).
2. **Monitor lock** — unlock of monitor M HB every subsequent lock of M.
3. **volatile** — a write to volatile field v HB every subsequent read of v.
4. **Thread start** — `Thread.start()` HB every action in the started thread.
5. **Thread join** — every action in a thread HB another thread's successful return from `join()` on it.
6. **Thread interruption** — a thread calling `interrupt()` HB the interrupted thread detecting it.
7. **Constructor → finalizer** *(deprecated since Java 9; prefer `Cleaner`/try-with-resources)* — end of a constructor HB the start of that object's finalizer. Mention only if asked about legacy code.
8. **Transitivity** — if A HB B and B HB C, then A HB C.

Everything in `java.util.concurrent` is built on these. E.g., `AtomicX` volatile-write semantics, `CountDownLatch.countDown()` HB `await()` return, putting into a `BlockingQueue` HB taking it out, `Executor.submit` of a task HB its execution, completion of a task HB return from `Future.get()`.

**DRF-SC theorem (the key insight):** *A program that is correctly synchronized (data-race-free under sequentially-consistent execution) will appear to execute in a sequentially consistent manner.* In plain English: **if you have no data races, you can reason as if everything is interleaved in a single global order and you can forget about reorderings entirely.** Races are exactly where SC breaks. This is *the* reason to chase data-race-freedom rather than try to reason about reorderings directly.

**Why reorderings exist at all:** the compiler (JIT) reorders for register allocation/scheduling; the CPU reorders via out-of-order execution and store buffers. The JMM permits any reordering that preserves single-thread program order *as observed by that thread* (the "as-if-serial" rule) and the HB edges above.

### `volatile` = memory barriers

A volatile field read/write compiles to fences that forbid specific reorderings. The classic four-barrier taxonomy (JSR-133 cookbook):

- **LoadLoad** — `Load1; LoadLoad; Load2` → Load1 completes before Load2. Prevents reordering two reads.
- **StoreStore** — `Store1; StoreStore; Store2` → Store1 visible before Store2. Prevents reordering two writes.
- **LoadStore** — Load before a later Store.
- **StoreLoad** — Store visible before a later Load. **The expensive one** — it's the only barrier that requires draining the store buffer; maps to `MFENCE` / locked instruction on x86.

Required fencing for volatile:
- **volatile read:** emit `LoadLoad` + `LoadStore` *after* the read (so subsequent loads/stores can't hoist above it).
- **volatile write:** emit `StoreStore` + `LoadStore` *before* the write, and `StoreLoad` *after* (so the write is globally visible before any later load — this is what makes the next thread's volatile read see it).

On x86 (TSO — Total Store Order) the hardware already gives you LoadLoad/StoreStore/LoadStore for free; only **StoreLoad** needs a real instruction. So a volatile write on x86 ≈ a `lock`-prefixed/`mfence` op (~tens of ns); a volatile read is nearly free. On ARM/Power (weakly ordered) all four cost real fences (`dmb`), which is why concurrency bugs that "never reproduce on my Intel laptop" suddenly appear on ARM Graviton/Apple Silicon.

### final-field freeze semantics

A `final` field gets a **freeze** at the end of the constructor: a `StoreStore` barrier is inserted so that the final field's write (and everything reachable from it) is published *before* the constructor returns the reference. Guarantee: **if an object is properly constructed (the `this` reference does not escape during construction), any thread that obtains a reference to it — even via a data race — is guaranteed to see the correctly initialized values of its final fields.** This is why immutable objects (`String`, `Integer`) are safe to share without synchronization. The escape hatch caveat: if `this` leaks from the constructor (registering a listener, storing into a static), the guarantee is void.

---

## CPU & Cache Level

### Cache coherence: MESI

Each cache line (typically **64 bytes**) on each core is in one of four states:
- **M**odified — this core has the only, dirty copy. Memory is stale.
- **E**xclusive — this core has the only, clean copy.
- **S**hared — multiple cores have clean read-only copies.
- **I**nvalid — line is not valid here.

Coherence protocol (snooping/directory): to write, a core must get the line into **M**, which means sending an *invalidate* to all other cores holding it (S→I) and waiting for acks. A read of a line another core holds in M forces that core to write back (M→S). The **coherence traffic** is what makes shared-write workloads slow — not the arithmetic.

### Store buffers → why reordering happens

A core doesn't wait for the invalidate-ack before continuing; it parks the write in a per-core **store buffer** and moves on. So a store can be locally retired but **not yet visible** to other cores. The store buffer is *also* why x86, despite being "strongly ordered," still reorders **store-then-load** (StoreLoad): a later load to a *different* address can complete (reading from cache) before the buffered earlier store drains. `MFENCE`/`lock` forces the store buffer to drain — that's the cost of a StoreLoad fence. **Store-to-load forwarding** lets the same core read its own buffered store, which is why a thread always sees its own writes (program order) but other threads may not yet.

### False sharing + `@Contended`

Two *independent* variables that happen to land on the **same 64-byte cache line** will cause coherence ping-pong even though logically there's no sharing: every write by core A invalidates the line in core B's cache, so B's read of *its own unrelated* variable now misses. Classic symptom: an array of per-thread counters that scales *negatively* with thread count.

Fixes:
- **Padding** — surround the hot field with 7 `long`s (56 bytes) so it owns a line. Fragile (JIT field reordering, dead-code elimination of unread padding fields).
- **`@jdk.internal.vm.annotation.Contended`** (public `sun.misc.Contended` pre-9) — JVM inserts padding automatically; requires `-XX:-RestrictContended` for app code. Used internally by `LongAdder`'s `Cell[]`, `ConcurrentHashMap` `CounterCell`, and `Thread`'s random seed fields.

### Memory fences in Java 9+

`VarHandle` exposes explicit fences: `fullFence()` (StoreLoad), `acquireFence()` (LoadLoad+LoadStore), `releaseFence()` (StoreStore+LoadStore), `loadLoadFence`, `storeStoreFence`. Plus access modes: `getPlain` (no ordering), `getOpaque` (no reordering of same-var, no HB), `getAcquire`/`setRelease` (acquire/release semantics, cheaper than volatile — no StoreLoad), `getVolatile`/`setVolatile`. **Release/acquire is the sweet spot** for lock-free structures: it's an HB edge without the full-fence StoreLoad cost.

---

## CAS at the Hardware Level

`compareAndSet(expected, new)` compiles to:
- **x86:** `LOCK CMPXCHG` — atomic compare-and-exchange; the `LOCK` prefix asserts cache-line ownership (M state) for the duration, which is itself a full barrier.
- **ARM/Power:** **LL/SC** — `LDAXR`/`STXR` (Load-Linked / Store-Conditional). LL reads + sets a reservation on the line; SC succeeds only if no one wrote the line since. SC can **spuriously fail** (context switch, interrupt, cache eviction) → the JDK retries in a loop. ARMv8.1 added a true `CAS` instruction (LSE atomics) closer to x86 semantics.

**Cache-line ping-pong under contention:** every successful CAS must hold the line in **M**. Under N contending threads, the line bounces M→I→M across cores; each transfer is a coherence miss (~tens to ~100+ ns). N threads CAS-spinning on one location degrade roughly **O(N)** in latency and waste throughput — the line spends its life in transit, not in any core's L1. This is the cost wall behind every "lock-free is faster" claim: it's faster *until contention*, then it's a coherence storm.

**Why `LongAdder` beats `AtomicLong` under write contention:** instead of all threads CASing one `value`, `LongAdder` keeps a base plus a striped `Cell[]` (each `@Contended`-padded to its own line). A thread hashes (its probe) to a cell and CASes *that* cell; collisions trigger growth of the array. Threads on different cells touch different lines → **no shared line, no ping-pong**. Cost: `sum()` is now O(#cells) and not atomic w.r.t. concurrent updates (fine for monitoring counters, wrong for a value you must read-exactly). Trade write-scalability for read-cost + non-linearizable reads.

---

## Lock Internals

### Intrinsic (`synchronized`) lock inflation

The JVM (HotSpot) escalates a monitor through stages to keep the uncontended case cheap:

1. **Biased locking** (deprecated/disabled by default JDK 15+, removed 18+) — the object header's mark word records the owning thread; reacquiring needs no atomic op at all. Great for single-threaded-then-occasionally-shared objects. Killed because revocation (when a second thread shows up) is a stop-the-world-ish safepoint cost, and modern CAS is cheap enough that the bias wasn't worth the complexity.
2. **Thin / lightweight lock** — no contention yet: the locking thread CASes a pointer to an on-stack **lock record** into the object's mark word. Lock/unlock = one CAS each, no OS involvement.
3. **Fat / inflated lock** — on contention (CAS fails / a thread must block), the monitor **inflates**: an `ObjectMonitor` (heavyweight, OS mutex + wait/entry queues) is allocated and the mark word points to it. Blocking now parks the thread via the OS. Inflation is one-way-ish and expensive; it's why a briefly-contended lock can stay "fat" and slow.

The **mark word** (64-bit header) is overloaded: it holds identity hashCode, GC age, and lock state — which is why calling `System.identityHashCode()` on an object can **disable biased locking** for it (the hash displaces the bias bits).

### `ReentrantLock` + AQS + CLH queue

`AbstractQueuedSynchronizer` (AQS) is the substrate for `ReentrantLock`, `Semaphore`, `CountDownLatch`, `ReentrantReadWriteLock`, `ThreadPoolExecutor`'s worker, etc. Core:
- A single `volatile int state` (meaning is subclass-defined — for `ReentrantLock` it's the reentrant hold count; 0 = free).
- A **CLH-variant FIFO queue** of waiter nodes. Each node has a `waitStatus` and points to its predecessor; a thread spins/parks watching whether *its predecessor* is the head (i.e., it's next in line). On release, the holder unparks the successor.
- Acquire path: `tryAcquire` (CAS the state, fast path) → if it fails, enqueue node, then park via `LockSupport.park()`. `park`/`unpark` use a **permit** (binary, non-counting), so an unpark that precedes a park is not lost.

**Fair vs unfair:** unfair `ReentrantLock` lets a newly-arriving thread `tryAcquire` and **barge** ahead of the queued waiters — higher throughput (avoids the unpark→schedule→reacquire latency gap, a form of lock handoff), at the cost of possible starvation. Fair mode checks `hasQueuedPredecessors()` and never barges. Default is unfair *for a reason* — fairness can cut throughput by an order of magnitude under contention.

### `ReentrantReadWriteLock` — state packing

One AQS `int state` encodes **both** lock counts: the **high 16 bits = shared (read) hold count**, **low 16 bits = exclusive (write) hold count**. So max 65535 readers / 65535 reentrant writes. Per-thread read hold counts live in a `ThreadLocal` (for reentrancy + correct release). Writers are exclusive; readers are shared; it supports **lock downgrade** (acquire write → acquire read → release write) but **not upgrade** (read→write deadlocks if two readers both try). Write-heavy or even balanced workloads often perform *worse* than a plain mutex because of reader/writer coordination overhead and writer starvation risk.

### `StampedLock` — optimistic reads

Three modes: writing, reading (pessimistic shared), and **optimistic read**. Optimistic read returns a `stamp` *without acquiring anything* (no CAS, no cache-line write — readers don't contend with each other at all). You read the fields, then call `validate(stamp)`; if a writer intervened since the stamp, validation fails and you fall back to a pessimistic read lock. This is the fastest read path in the JDK for read-mostly data (no coherence traffic on the read path). Caveats: **not reentrant**, doesn't support `Condition`, and you **must copy fields into locals before validating** (a writer can mutate mid-read; validate only tells you afterward whether what you read was consistent). Misuse → torn reads.

---

## ABA & `AtomicStampedReference`

**The ABA problem:** thread T1 reads value A, gets preempted; T2 changes A→B→A; T1's `compareAndSet(A, ...)` *succeeds* because the value is bitwise A again — but the world changed underneath (e.g., the node T1 holds was freed and recycled, or a stack popped and re-pushed). Lock-free stacks/queues built on raw pointer CAS are the classic victims.

Fixes:
- **`AtomicStampedReference<V>`** — pairs the reference with an `int` stamp; `compareAndSet(expRef, newRef, expStamp, newStamp)` succeeds only if *both* match. You bump the stamp on every mutation → A-with-stamp-1 ≠ A-with-stamp-3. (Internally boxes the pair, costing an allocation per update.)
- **`AtomicMarkableReference`** — reference + single boolean (for "logically deleted" flags in lock-free lists, e.g., Harris's linked list).
- Hardware **double-width CAS** (`CMPXCHG16B` / `DCAS`) lets you atomically swap pointer+counter without boxing — what high-perf native code uses.
- GC sidesteps the *memory-reuse* form of ABA (a node can't be freed while T1 references it) but **not** the logical form.

---

## Blocking Queue Internals

### `ArrayBlockingQueue` — single lock

Bounded ring buffer, **one `ReentrantLock`** guarding both ends, with two `Condition`s: `notEmpty` (consumers await) and `notFull` (producers await). A `put` and a `take` **cannot proceed concurrently** — every enqueue and dequeue serializes on the same lock. Lower overhead per op, predictable, no extra allocation (array is pre-sized), but the single lock is the throughput ceiling under producer+consumer contention.

### `LinkedBlockingQueue` — two locks

Linked-node queue with **separate `putLock` and `takeLock`**, so a producer and a consumer can operate **concurrently** at opposite ends. Size is tracked with an `AtomicInteger count` (the two locks can't share a plain int). A producer that fills the queue signals `notEmpty` (handing across locks); the "cascading signal" wakes one consumer. Higher concurrency than ABQ for balanced producer/consumer, but: per-node allocation (GC pressure), optionally unbounded (`Integer.MAX_VALUE` default — a memory-leak/OOM footgun in pools), and the `count` atomic is itself a contention point. Rule of thumb: **ABQ for bounded + predictable memory; LBQ for high concurrent throughput; never default-unbounded LBQ in a thread pool.**

`SynchronousQueue` (zero capacity, direct handoff) and `LinkedTransferQueue` (transfer = producer blocks until consumed) round out the family — `SynchronousQueue` is the backing queue for `newCachedThreadPool`.

---

## `ThreadPoolExecutor` Internals

The whole executor state lives in **one `AtomicInteger ctl`** that packs **runState (high 3 bits)** + **worker count (low 29 bits)**. States: `RUNNING` → `SHUTDOWN` (no new tasks, drain queue) → `STOP` (interrupt workers, drop queue) → `TIDYING` → `TERMINATED`. Packing both in one atomic lets state transitions and worker-count changes be done with a single CAS, avoiding a separate lock for the lifecycle.

**`execute()` decision state machine:**
1. If `workerCount < corePoolSize` → start a **new core worker** with this task (even if other workers are idle — pools grow to core eagerly).
2. Else try to **enqueue** the task into the work queue (re-check runState after offering; back out if shut down).
3. If the queue is **full** → try to start a **non-core worker** up to `maximumPoolSize`.
4. If that fails (at max, queue full) → **reject** via the `RejectedExecutionHandler`.

**Critical consequence:** with an **unbounded queue** (default `LinkedBlockingQueue` in `newFixedThreadPool`), step 2 *always* succeeds, so the pool **never grows past core** and `maximumPoolSize` is dead config. To actually use max threads you need a **bounded queue** (or `SynchronousQueue`). This is the #1 thread-pool gotcha.

**Worker lifecycle:** each `Worker` extends AQS (its own non-reentrant lock, used to tell "is this worker running a task" vs "idle/interruptible"). Workers loop in `runWorker`: pull a task (`getTask()` blocks on the queue, with `poll(keepAliveTime)` for non-core / `allowCoreThreadTimeOut` workers so idle ones die), run it, repeat. Exceptions in tasks kill the worker, which then replaces itself. Rejection handlers: `AbortPolicy` (throw, default), `CallerRunsPolicy` (run on the submitting thread — natural backpressure), `DiscardPolicy`, `DiscardOldestPolicy`.

**Sizing math:** for CPU-bound work, threads ≈ #cores. For I/O-bound, `threads ≈ #cores × (1 + waitTime/computeTime)` (Little's-law-ish): a task that's 90% blocked wants ~10× cores to keep CPUs busy. Oversizing → context-switch thrash + memory (each platform thread ≈ 1MB stack).

---

## Virtual Threads & Continuations

Project Loom (JDK 21). A **virtual thread** is a `Thread` whose execution is a **continuation** scheduled by the JVM onto a small pool of **carrier (platform) threads** (default = #cores, a `ForkJoinPool`). When a virtual thread hits a blocking call (`I/O`, `park`, lock), the JVM **unmounts** it: its continuation stack is copied to the heap, the carrier is freed to run another virtual thread. When the blocking op completes, the continuation is **remounted** (possibly on a different carrier) and resumes. This is **cooperative M:N scheduling** at the yield points the JDK instrumented (almost all of `java.*` blocking calls were rewritten to be unmount-friendly).

Result: millions of virtual threads on a handful of carriers; "thread-per-request" becomes cheap again, no async/reactive callback hell. The thread *is* the unit of concurrency, blocking is fine.

**Pinning — the thing they'll probe:** a virtual thread that blocks while it **cannot be unmounted** stays glued to its carrier, burning a real OS thread. Causes:
- Inside a `synchronized` block/method (the monitor is tied to the carrier) — **fixed in JDK 24** (synchronized no longer pins), but classic answer pre-24: **use `ReentrantLock` instead of `synchronized` on hot blocking paths.**
- Executing a **native frame / JNI** call while blocked.

If enough carriers get pinned simultaneously, you can **deadlock or starve** the carrier pool. Diagnose with `-Djdk.tracePinnedThreads=full`. Other notes: virtual threads are **always daemon**, **not poolable** (don't pool them — create one per task), and have a tiny initial footprint that grows with stack depth. `ThreadLocal` still works but is discouraged at millions-of-threads scale (memory); prefer scoped values.

---

## Contention & Cost Math

Rough latency ladder (modern x86 server, order-of-magnitude — quote the *ratios*, not exact ns):

| Operation | ~Latency | Notes |
|---|---|---|
| L1 cache hit | ~1 ns (4 cycles) | the "free" case |
| L2 hit | ~4 ns | |
| L3 hit (shared) | ~15–40 ns | cross-core coherence often lands here |
| **Cache-line transfer (coherence miss, core↔core)** | **~40–100+ ns** | the cost of contention |
| Main memory (DRAM) | ~100 ns | |
| Uncontended CAS / lock (thin) | ~10–25 ns | basically one atomic + maybe a fence |
| `MFENCE` / StoreLoad / volatile write (x86) | ~20–50 ns | drains store buffer |
| Contended CAS spin (per failed attempt under N cores) | N × line-transfer | this is the O(N) ping-pong |
| Uncontended `synchronized` (thin/biased) | ~20 ns | |
| Inflated monitor + OS block/unblock (futex) | ~1–10 µs | context switch dominates |
| Context switch (OS thread) | ~1–5 µs | + cache pollution after |
| Virtual thread mount/unmount | ~hundreds of ns | continuation copy, no OS switch |
| Thread creation: platform vs virtual | ~1 ms / ~1 µs | + 1MB vs ~KB footprint |

**Takeaways to say out loud:** (1) the cost of concurrency is **cache coherence + context switches**, not the arithmetic. (2) Contended CAS scales **O(N)** and can be *slower* than a lock once N is large (the lock at least serializes cleanly instead of N cores fighting over one line). (3) False sharing turns logically-independent work into coherence traffic — invisible in the code, brutal in profiles. (4) Uncontended locks are cheap (~20ns); the cost is **contention**, so optimize for *reducing contention* (striping, sharding, immutability, thread-locals) before reaching for clever lock-free code.

---

## The Internals Questions That Separate L7

**Q1. Why does double-checked locking require `volatile`, and what exactly breaks without it?**
`instance = new Foo()` is three steps: allocate, run constructor, publish reference. Without `volatile`, steps 2 and 3 can be **reordered** — another thread can see a non-null reference (passing the first null-check) pointing at a **partially-constructed object** (final/constructor writes not yet visible). `volatile` adds the StoreStore (write side) + LoadLoad (read side) barriers so the construction HB the publication. JDK 5+ semantics make this correct; pre-5 DCL was *unfixably* broken. Alternative that needs no volatile: **initialization-on-demand holder idiom** (lazy class init is guarded by the JVM's own lock + a HB edge from class init).

**Q2. On x86, do I even need `volatile` for visibility, given TSO?**
TSO gives you LoadLoad/StoreStore/LoadStore for free, so on x86 *visibility* mostly "just works" — **but** (a) you still need to stop the **compiler/JIT** from hoisting the read into a register (a non-volatile field can be cached in a register forever → infinite loop on a flag); `volatile` forbids that. (b) StoreLoad still reorders without a fence. (c) Your code must run on ARM/Power too. So "it works on x86" is a trap — the JMM is the contract, not the chip.

**Q3. Walk me through MESI when two cores increment the same counter without atomics.**
Core A reads line → E or S. Core A writes → must go to M → sends invalidate to B (B: S→I). Core B reads → A writes back (M→S), both S. Core B writes → invalidate A → B goes M. The line ping-pongs M↔M, every increment is a coherence miss, and because the read-modify-write isn't atomic you *also* lose updates (lost-update race). `LOCK INC` (or CAS) makes it atomic but **not** free of the ping-pong — that's why you stripe (`LongAdder`).

**Q4. Why is barging (unfair lock) faster than strict FIFO fairness?**
With fairness, on release you must unpark the head waiter, wait for the scheduler to run it, and only then does it acquire — a window where the lock is **free but nobody holds it** (the "lock handoff gap"). An unfair lock lets a running thread grab the lock immediately in that window (`tryAcquire` barge), keeping the lock hot and avoiding a context switch. Cost: tail latency / starvation for queued threads. Throughput vs fairness is a real, quantifiable trade.

**Q5. How can `StampedLock` optimistic read return stale/torn data, and how do you use it safely?**
`tryOptimisticRead()` doesn't lock; a writer can mutate fields *while you're reading them*. You must **read each field into a local, then `validate(stamp)`**; if validation fails, retry under a real read lock. If you use the fields *before* validating, or you read a field whose intermediate state is invalid (e.g., a resized array + stale length), you get torn reads. It's a *speculate-then-verify* pattern, not a lock you hold.

**Q6. What's a lock convoy and how is it different from a deadlock?**
A **convoy**: many threads repeatedly contend on a lock with short critical sections; once one thread blocks and the lock inflates / goes through the OS, the unpark/schedule overhead dwarfs the actual work, and threads pile up behind the lock in lockstep — throughput collapses even though no thread is permanently stuck (unlike a deadlock, which is a permanent circular wait). Fixes: reduce critical-section size, lock striping, use lock-free/optimistic paths, or back off. Related: **lock starvation** (fair-lock-less unfair barging can starve a waiter), **livelock** (threads keep retrying/backing off and make no progress).

**Q7. Why doesn't `ConcurrentHashMap` lock the whole map, and what replaced segment locking?**
Pre-Java 8: ~16 **segments**, each a mini hashtable with its own lock → up to 16-way write concurrency. Java 8+: dropped segments for **per-bin (per-bucket) locking** — `synchronized` on the **first node of the bin** for writes, CAS to install the first node in an empty bin, and `volatile` node `next`/`val` for lock-free reads (reads never block). Resizing is **cooperative** (multiple threads help transfer bins, marked with a `ForwardingNode`). Counting uses `LongAdder`-style striped `CounterCell`s to avoid a single hot size counter. Reads are weakly consistent (may not reflect in-flight writes), and aggregate ops like `size()` are not point-in-time exact.

**Q8. When is lock-free actually slower than a mutex?**
Under **high contention on a single hot location**: every CAS contender holds the line in M, so N threads generate ~O(N) coherence traffic and most CAS attempts fail-and-retry (wasted work + no progress for losers). A mutex serializes access — exactly one line owner at a time, losers *park* (off the CPU) instead of spinning and polluting caches. Lock-free wins when contention is low/medium or work is spread across many locations (striping); it loses when everyone hammers one word. "Lock-free" ≠ "wait-free" ≠ "fast."

**Q9. Why are virtual threads not a drop-in win, and where do they hurt?**
They help **I/O-bound, high-fan-out** workloads (thread-per-request) by removing the OS-thread ceiling. They do **nothing** for CPU-bound work (you're still limited by cores) and can **regress** if: code **pins** carriers (`synchronized`/JNI while blocked) starving the carrier pool; heavy `ThreadLocal` usage explodes memory at millions of threads; or you wrongly **pool** them. They also change failure modes — a slow downstream now spawns millions of waiting virtual threads instead of bounded queueing, so you may need explicit concurrency limits/semaphores for backpressure you used to get "for free" from a bounded thread pool.

**Q10. Explain the difference between `setRelease`/`getAcquire` and `setVolatile`/`getVolatile`, and why you'd choose the cheaper pair.**
Volatile read/write give full sequential-consistency-for-that-var including the expensive **StoreLoad** fence on the write. Release/acquire give you the HB edge (a release-store HB an acquire-load that reads it) **without** StoreLoad — so a `setRelease` is cheaper than a `setVolatile` (no store-buffer drain) and is sufficient for the **publish-then-consume** pattern that underlies most lock-free structures (publish a fully-built node with `setRelease`, the consumer `getAcquire`s it). You drop to volatile only when you genuinely need StoreLoad ordering (e.g., Dekker-style mutual exclusion / a store that must be visible before a later independent load).

---

## Memorize-Cold Internals Cheat Sheet

- **JMM = happens-before partial order.** No data race ⇒ sequentially consistent (DRF-SC). Bugs live at the missing HB edge.
- **HB edges:** program order, unlock→lock, volatile-write→volatile-read, start→thread, thread→join, interrupt→detect, ctor-end→finalize, transitivity.
- **volatile fences:** write = StoreStore+LoadStore before, **StoreLoad after** (the costly one). read = LoadLoad+LoadStore after. x86 only pays for StoreLoad; ARM pays for all.
- **final freeze:** StoreStore at ctor end ⇒ final fields visible to any thread that gets the ref, *if `this` didn't escape*.
- **Cache line = 64B. MESI.** Writing a shared line = invalidate everyone + own it (M). Coherence miss ≈ 40–100ns.
- **Store buffer** ⇒ store-then-load reorders even on x86; MFENCE drains it. Store-to-load forwarding ⇒ you see your own writes.
- **False sharing:** unrelated vars on one line. Fix with `@Contended` / 7-long padding. `LongAdder` cells are `@Contended`.
- **CAS:** x86 `LOCK CMPXCHG`; ARM **LL/SC** (can spuriously fail → retry). Contended CAS ping-pongs the line **O(N)**.
- **LongAdder > AtomicLong** under write contention: striped padded cells, no shared line. Cost: O(cells) non-atomic `sum()`.
- **synchronized inflation:** biased (gone ≥18) → thin (one CAS) → fat (`ObjectMonitor` + OS mutex). Mark word holds hash/age/lock.
- **AQS:** `volatile int state` + CLH FIFO; `park`/`unpark` permits. Unfair = **barging** (faster, may starve); fair checks predecessors.
- **RW lock:** packs reader count (hi 16) + writer count (lo 16) in one int; downgrade ok, upgrade deadlocks.
- **StampedLock:** optimistic read = stamp, no lock, no coherence; **copy fields then `validate`**; not reentrant.
- **ABA:** value back to A but world changed. Fix: `AtomicStampedReference` (version), `AtomicMarkableReference`, DCAS.
- **ABQ** = one lock, ring buffer, put/take serialize. **LBQ** = two locks (put/take concurrent) + `AtomicInteger` count; default unbounded = OOM footgun.
- **TPE `ctl`** = runState(3 hi bits) + workerCount(29 lo) in one atomic. execute: core worker → enqueue → max worker → reject. **Unbounded queue ⇒ max threads never used.**
- **I/O pool size** ≈ cores × (1 + wait/compute). CPU pool ≈ cores.
- **Virtual threads:** continuations on carrier threads (M:N). Unmount on blocking. **Pinning** by `synchronized`(pre-24)/JNI keeps carrier busy → starvation. Don't pool; always daemon.
- **release/acquire < volatile** in cost (no StoreLoad); use for publish/consume.
- **Lock-free loses to a mutex** when N threads hammer one location (coherence storm + wasted retries); mutex parks losers off-CPU.
