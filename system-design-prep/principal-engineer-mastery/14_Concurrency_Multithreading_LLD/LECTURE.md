# Class 14 — Concurrency & Multithreading (LLD)

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff · **Code:** [`code/Main.java`](code/Main.java)

> Goal: concurrency is the deepest LLD probe — thread-safety bugs are where senior candidates separate from the rest. You must reason about the memory model, choose the right synchronization primitive, avoid deadlock/livelock, and use high-level concurrency utilities correctly (not hand-rolled `wait/notify`). Examples are Java, but the concepts (happens-before, CAS, lock-free) are universal.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 25 min | Why it's hard: race conditions, atomicity, visibility, ordering |
| B | 30 min | The Java Memory Model: happens-before, `volatile`, `final` |
| C | 35 min | Locks: synchronized, ReentrantLock, ReadWriteLock, deadlock |
| D | 30 min | Coordination: wait/notify, condition vars, semaphore, latch, barrier |
| E | 30 min | Lock-free: atomics, CAS, the ABA problem |
| F | 30 min | Executors, thread pools, futures, CompletableFuture |
| G | 25 min | Concurrent collections + concurrency design patterns |
| — | 35 min | Code the demo + exercises |

---

## A. Why concurrency is hard

Three distinct problems (often conflated as "race condition"):
- **Atomicity:** `count++` is read-modify-write (3 ops); two threads interleave → lost update. Needs atomic execution.
- **Visibility:** a write by thread A may not be *seen* by thread B (cached in a register/core cache) without a memory barrier → B reads stale data, possibly forever.
- **Ordering:** the compiler/CPU **reorders** instructions for performance; without synchronization, another thread can observe operations out of program order.

A **race condition** = correctness depends on the timing/interleaving of threads. A **data race** = concurrent access to a shared variable where at least one is a write, without synchronization (undefined behavior in the memory model). Fix by establishing **happens-before** relationships.

> **Principal-level signal:** separate **atomicity** from **visibility** explicitly. Many candidates "fix" a counter with `volatile` (which gives visibility but **not** atomicity for `++`) — the correct fix is `AtomicInteger`/`synchronized`. Knowing this distinction is a strong signal.

---

## B. The Java Memory Model (JMM)

The JMM defines when one thread's writes are visible to another via the **happens-before** relation. If A happens-before B, A's effects are visible to B. Key edges:
- **Program order** within a single thread.
- **Monitor lock:** unlocking a monitor happens-before a subsequent lock of the same monitor (so everything before `synchronized` exit is visible after the next entry).
- **volatile:** a write to a `volatile` field happens-before every subsequent read of it → guarantees **visibility** and prevents reordering across it (acts as a memory barrier). Does **not** make compound actions atomic.
- **Thread start/join:** `Thread.start()` happens-before the thread's actions; a thread's actions happen-before another's return from `join()`.
- **final fields:** safely published after construction (no partially-constructed object visible) if `this` doesn't escape the constructor.

**Safe publication:** to share an object across threads, publish it via a volatile field, a `final` field, an `AtomicReference`, a concurrent collection, or under a lock — otherwise a reader may see a partially-constructed object.

> **Principal-level signal:** reason in terms of happens-before, mention `volatile` for flags/double-checked locking, and `final` for safe publication of immutables.

---

## C. Locks

- **`synchronized`** (intrinsic monitor lock): mutual exclusion + visibility; **reentrant**; auto-released on exit/exception. Simple but: no timeout, no interruptibility, no fairness control, can't try-lock.
- **`ReentrantLock`:** explicit lock/unlock (always `unlock()` in `finally`); supports **tryLock (with timeout)**, **interruptible** acquisition, **fairness** option, and multiple **Condition** objects. Use when you need those features.
- **`ReadWriteLock` / `StampedLock`:** many concurrent readers **or** one writer → big throughput win for **read-heavy** shared state. StampedLock adds optimistic reads.
- **Lock granularity:** **coarse** (one big lock — simple, low concurrency) vs **fine-grained** (per-bucket/striped locks — more concurrency, more deadlock risk). `ConcurrentHashMap` uses fine-grained/striped locking + CAS.

### Deadlock & friends
**Deadlock** needs all four **Coffman conditions**: mutual exclusion, hold-and-wait, no preemption, circular wait. Break any one:
- **Lock ordering:** always acquire multiple locks in a **global consistent order** (the most common fix for circular wait).
- **tryLock with timeout + backoff:** don't block forever; release and retry.
- **No nested locks** where avoidable; reduce hold time.
- **Livelock:** threads keep responding to each other and make no progress (two people stepping aside in a hallway) → add randomized backoff.
- **Starvation:** a thread never gets the resource (unfair scheduling) → fairness/priorities.

```java
// Classic deadlock: T1 locks A then B; T2 locks B then A → circular wait.
// Fix: both acquire in a fixed order (e.g., by System.identityHashCode / id).
```

> **Principal-level signal:** state the Coffman conditions and pick **lock ordering** or **tryLock-with-timeout** to break circular wait; prefer `ReadWriteLock` for read-heavy state; always `unlock()` in `finally`.

---

## D. Coordination primitives

- **wait/notify (guarded blocks):** a thread `wait()`s on a condition (releasing the monitor) until another `notify()`s. **Always wait in a `while` loop** (not `if`) to guard against **spurious wakeups** and lost/stolen signals. Low-level — prefer the utilities below.
- **Condition** (with ReentrantLock): like wait/notify but multiple condition queues per lock (e.g., `notFull`/`notEmpty` for a bounded buffer).
- **Semaphore:** N permits → limit concurrent access to a resource (a connection pool of size 10 = a semaphore with 10 permits). 
- **CountDownLatch:** one-shot "wait for N events" (wait until N tasks finish; a start gate). Can't reset.
- **CyclicBarrier:** N threads wait for each other at a barrier, then all proceed; **reusable** (phased parallel computation).
- **Phaser:** flexible, dynamic-party barrier.
- **Exchanger:** two threads swap objects.

**Producer-consumer:** the canonical coordination problem — solved cleanly with a **`BlockingQueue`** (put blocks when full, take blocks when empty) instead of hand-rolled wait/notify. (In `code/Main.java`.)

---

## E. Lock-free programming

- **Atomic classes** (`AtomicInteger`, `AtomicLong`, `AtomicReference`): use **CAS (Compare-And-Swap)** — a hardware instruction that atomically sets a value *only if* it still equals an expected value. The basis of lock-free algorithms.
```java
AtomicInteger ctr = new AtomicInteger();
ctr.incrementAndGet();                 // atomic, no lock
// CAS retry loop:
int cur; do { cur = ctr.get(); } while (!ctr.compareAndSet(cur, cur + 1));
```
- **Optimistic concurrency:** assume no conflict, attempt CAS, **retry** on failure. Great under low contention (no lock overhead, no deadlock); wasteful under high contention (spin/retry). `LongAdder` reduces contention by striping counters.
- **ABA problem:** a value goes A→B→A between your read and CAS; CAS succeeds though state changed underneath. Fix with a **version/stamp** (`AtomicStampedReference`) so the CAS checks (value, stamp).
- **Lock-free vs wait-free:** lock-free = system-wide progress guaranteed (some thread advances); wait-free = every thread advances in bounded steps (stronger, rarer).

> **Principal-level signal:** know that atomics use CAS, when optimistic beats locking (low contention), the ABA problem + its fix, and `LongAdder` for hot counters. This is a frequent depth probe.

---

## F. Executors, thread pools, futures

**Never `new Thread()` per task** at scale — thread creation is expensive and unbounded threads exhaust memory. Use an **`ExecutorService`** (thread pool):
- `Executors.newFixedThreadPool(n)`, `newCachedThreadPool()`, `newSingleThreadExecutor()`, `newVirtualThreadPerTaskExecutor()` (Java 21 virtual threads — cheap, millions of blocking tasks).
- **Pool sizing:** CPU-bound ≈ #cores (+1); I/O-bound = #cores × (1 + wait/compute) — more threads to hide I/O wait (relates to Little's Law, Class 01).
- **`ThreadPoolExecutor` knobs:** core/max pool size, the **work queue** (bounded! an unbounded queue hides overload and OOMs), keep-alive, and a **rejection policy** (AbortPolicy, CallerRunsPolicy for backpressure, DiscardPolicy). A **bounded queue + CallerRunsPolicy** gives natural backpressure (Class 10).
- **Future / CompletableFuture:** submit returns a `Future`; `CompletableFuture` composes async pipelines (`thenApply`, `thenCompose`, `allOf`, `exceptionally`) without blocking — the modern async style.
- **Graceful shutdown:** `shutdown()` then `awaitTermination()`, `shutdownNow()` to interrupt; handle `InterruptedException` by restoring the interrupt flag, not swallowing it.

> **Principal-level signal:** size pools from the workload (CPU vs I/O bound), insist on a **bounded** queue + rejection policy for backpressure, compose with CompletableFuture, and handle interruption correctly. Mention virtual threads for massive I/O concurrency.

---

## G. Concurrent collections & design patterns

- **`ConcurrentHashMap`** — fine-grained/striped locking + CAS; `compute`/`merge`/`putIfAbsent` are atomic. Use over `Collections.synchronizedMap` (which is coarse-locked and not atomic for check-then-act).
- **`CopyOnWriteArrayList`** — snapshot-on-write; perfect for **read-heavy, rarely-written** observer lists.
- **`BlockingQueue`** (`ArrayBlockingQueue`, `LinkedBlockingQueue`) — producer/consumer; bounded for backpressure.
- **`ConcurrentLinkedQueue`** — lock-free MPMC queue.

**Concurrency design patterns:**
- **Immutability** — the simplest thread-safety: immutable objects need no synchronization (Class 11). *Prefer it.*
- **Thread confinement** — keep data in one thread (ThreadLocal, stack-confined locals) → no sharing, no synchronization.
- **Producer-Consumer** — decouple via a blocking queue (also the in-process version of Class 06).
- **Read-Write lock** — read-heavy shared state.
- **Thread pool / Worker** — bounded workers draining a queue.
- **Active Object / Actor** — each object owns a mailbox + single thread; serialize access by message-passing (no shared locks). 
- **Monitor object** — encapsulate shared state + its lock together (don't leak the lock).
- **Double-checked locking** (for lazy singletons) — requires a `volatile` field to be correct (visibility of the partially-constructed object); prefer the holder idiom (Class 12).

> **Principal-level signal:** lead with **immutability and confinement** ("the best lock is no shared state"), reach for `ConcurrentHashMap`/`BlockingQueue` over hand-rolled synchronization, and only drop to locks/atomics when genuinely sharing mutable state.

---

## Common pitfalls

1. `volatile` to fix `count++` (gives visibility, not atomicity) — use `AtomicInteger`/lock.
2. `if` instead of `while` around `wait()` → spurious-wakeup/lost-signal bugs.
3. Acquiring multiple locks in inconsistent order → deadlock.
4. Unbounded work queue / unbounded threads → OOM under load (no backpressure).
5. `new Thread()` per request instead of a pool.
6. Swallowing `InterruptedException` (breaks cancellation) — restore the interrupt flag.
7. Check-then-act on `synchronizedMap` (not atomic) — use `ConcurrentHashMap.compute`.
8. Holding a lock during a slow/blocking call (I/O) → contention collapse.
9. ABA bug in a CAS loop on a reused reference — use a stamped reference.

---

## Interview drill-down Q&A

1. **"Does `volatile` make `count++` thread-safe?"** No — it ensures visibility/ordering but `++` is read-modify-write (not atomic). Use `AtomicInteger` or `synchronized`.
2. **"Atomicity vs visibility?"** Atomicity = an action happens indivisibly (no interleaving); visibility = one thread's writes become observable to others. Different problems, different fixes.
3. **"What is happens-before?"** A JMM ordering guaranteeing one action's effects are visible to a later one; established by locks, volatile, thread start/join, final fields.
4. **"How do you prevent deadlock?"** Break a Coffman condition — most often impose a global lock-acquisition order, or use tryLock with timeout + backoff; minimize lock scope.
5. **"synchronized vs ReentrantLock?"** ReentrantLock adds tryLock/timeout, interruptibility, fairness, and multiple conditions; synchronized is simpler and auto-released. Use ReentrantLock when you need its extra features.
6. **"How does CAS work and what's ABA?"** CAS atomically sets a value if it equals an expected one; ABA = value changes A→B→A so CAS wrongly succeeds — fix with a version stamp (AtomicStampedReference).
7. **"Size a thread pool."** CPU-bound ≈ cores+1; I/O-bound ≈ cores × (1 + wait/compute). Use a bounded queue + rejection policy for backpressure.
8. **"Implement producer-consumer correctly."** Use a `BlockingQueue` (put/take handle blocking + signaling); avoid hand-rolled wait/notify, but if used, wait in a while-loop.
9. **"Why a while-loop around wait()?"** Spurious wakeups and signal stealing — re-check the condition after waking.
10. **"ConcurrentHashMap vs synchronizedMap?"** CHM uses fine-grained locking/CAS and offers atomic compute/merge; synchronizedMap is coarse-locked and not atomic for check-then-act.
11. **"How do you make a class thread-safe without locks?"** Immutability or thread confinement (no shared mutable state) — the simplest and safest approach.
12. **"How do you cancel a running task cleanly?"** Interruption: check `Thread.interrupted()`/respond to `InterruptedException`, restore the flag, and stop cooperatively; `Future.cancel(true)`.

---

## Practice exercises

1. Implement a thread-safe counter three ways (synchronized, AtomicInteger, LongAdder) and reason about which wins under high contention and why.
2. Build a bounded blocking queue from scratch using ReentrantLock + two Conditions (notFull/notEmpty); then rewrite using `ArrayBlockingQueue`.
3. Write code that deadlocks two threads via inconsistent lock order, then fix it with global ordering and again with tryLock+timeout.
4. Implement a thread-safe LRU cache (foreshadows Class 17): pick the locking strategy and justify it for a read-heavy workload.
5. Build a `CompletableFuture` pipeline that calls three services in parallel, combines results, and falls back on failure with a timeout.

---

## Further reading

- *Java Concurrency in Practice*, Brian Goetz — the definitive text (JMM, safe publication, executors, patterns).
- *Effective Java*, Bloch — concurrency items (immutability, executors, avoid `wait/notify`).
- *The Art of Multiprocessor Programming*, Herlihy & Shavit — locks, lock-free, ABA, wait-freedom (deep theory).
- JLS Ch. 17 (Java Memory Model); Doug Lea's `java.util.concurrent` design notes.
- See [`code/Main.java`](code/Main.java) for runnable race-vs-atomic, producer-consumer (BlockingQueue), thread-pool, and CompletableFuture demos.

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
