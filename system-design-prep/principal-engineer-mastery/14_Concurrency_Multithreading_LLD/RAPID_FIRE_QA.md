# Concurrency & Multithreading — Rapid-Fire Q&A
## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

FAANG Principal/Staff LLD flashcard bank. Java-centric, but concepts are language-agnostic. Read the **Q**, answer aloud, then check **A**.

---

## Java Memory Model & Happens-Before

**Q [must]:** What problem does the Java Memory Model (JMM) solve?
**A:** It defines the rules for when writes by one thread become visible to reads by another, and which reorderings the compiler/CPU may perform. Without it, "shared memory" would have no portable, predictable semantics.

**Q [deep]:** What is the happens-before relation?
**A:** A partial ordering guarantee: if action A happens-before action B, then A's memory effects are visible to B. It is the JMM's core abstraction for reasoning about visibility and ordering.

**Q [must]:** Is happens-before transitive?
**A:** Yes. If A hb B and B hb C, then A hb C. This chaining is how you reason about visibility across multiple synchronization points.

**Q [deep]:** Name the main happens-before edges.
**A:** Program order within a thread; unlock-before-subsequent-lock on the same monitor; volatile write-before-subsequent-read of the same field; Thread.start() before the thread's actions; a thread's actions before another thread's join(); and constructor-finish for final fields.

**Q [deep]:** Does happens-before mean the actions execute in that wall-clock order?
**A:** No. It only constrains *visibility and ordering of effects*; the JVM may still reorder freely as long as a correctly-synchronized program cannot observe a violation.

**Q [must]:** What is a data race, precisely?
**A:** Two accesses to the same non-final, non-volatile variable, at least one a write, not ordered by happens-before. A data-race-free program is guaranteed sequentially consistent semantics.

**Q [must]:** Why is "it worked on my machine" dangerous for missing synchronization?
**A:** Visibility/reordering bugs are non-deterministic; x86's strong memory model often hides them, but ARM or a different JIT can surface stale reads. Correctness must come from happens-before, not luck.

---

## Volatile

**Q [must]:** What two guarantees does `volatile` provide?
**A:** Visibility (a read always sees the latest write) and ordering (it acts as a memory barrier preventing certain reorderings around it). It does NOT provide atomicity of compound operations.

**Q [must]:** The classic gotcha: does `volatile` fix `count++`?
**A:** No. `++` is read-modify-write (three steps); two threads can both read the same value, increment, and write back, losing an update. Volatile only fixes visibility, not the lost-update race.

**Q [must]:** When is a single `volatile` flag sufficient?
**A:** When exactly one writer publishes a value and others only read it, or for a boolean "stop"/"ready" flag where no compound logic depends on the old value.

**Q [must]:** How does the volatile "piggyback" / safe-publication idiom work?
**A:** Writing to a volatile field after writing other (non-volatile) fields, then reading that volatile first on the other thread, makes the earlier writes visible — because the volatile read establishes happens-before with the volatile write.

**Q [must]:** Does reading a volatile have a cost?
**A:** Yes — it inhibits certain compiler optimizations (caching in registers) and may emit memory fences, so it's cheaper than a lock but not free.

---

## Final Fields & Safe Publication

**Q [must]:** What special guarantee do `final` fields give?
**A:** If an object is properly constructed (no `this` escapes the constructor), any thread that sees a reference to it is guaranteed to see the correctly-initialized final fields without extra synchronization.

**Q [must]:** What breaks the final-field guarantee?
**A:** Letting `this` escape during construction (e.g., registering a listener, starting a thread, or storing `this` in a static field before the constructor finishes). Then another thread may see partially-built state.

**Q [must]:** What are the four safe-publication techniques?
**A:** Initialize a static field; store into a volatile field or AtomicReference; store into a final field; or store into a field guarded by a lock (publish under the lock other threads acquire).

**Q [must]:** Why can a non-volatile, non-final field publish a partially-constructed object?
**A:** Without a happens-before edge, the reference write may be reordered before the field writes inside the constructor, so another thread sees the reference but default (zeroed) field values.

---

## Atomicity vs Visibility

**Q [must]:** Distinguish atomicity from visibility.
**A:** Atomicity = an operation appears indivisible (no interleaving mid-operation). Visibility = effects of one thread's writes are seen by another. You often need both; fixing one does not fix the other.

**Q [must]:** Which is `synchronized` providing — atomicity, visibility, or both?
**A:** Both. The lock makes the critical section mutually exclusive (atomic w.r.t. that lock) and the unlock/lock pair establishes happens-before (visibility).

**Q [must]:** Are 64-bit `long`/`double` reads/writes atomic in Java?
**A:** Not guaranteed for non-volatile longs/doubles — the spec permits tearing into two 32-bit halves. Declaring them `volatile` makes the read/write atomic.

**Q [must]:** Is `x = 5` (reference or int assignment) atomic?
**A:** Yes, writes/reads of references and 32-bit primitives are atomic. But atomic ≠ visible; without synchronization the new value may not be seen by other threads.

**Q [must]:** Why is "check-then-act" inherently unsafe without synchronization?
**A:** The state can change between the check and the act (a race window), e.g. lazy-init `if (instance == null) instance = new X()`. You need the whole compound action to be atomic.

---

## Locks: synchronized

**Q [must]:** What does the `synchronized` keyword lock on?
**A:** A monitor associated with an object: `synchronized(obj)` or an instance method (locks `this`) or a static method (locks the Class object). Same monitor = mutual exclusion.

**Q [must]:** Is `synchronized` reentrant?
**A:** Yes. A thread already holding a monitor can re-acquire it (the JVM counts recursion depth), so a synchronized method calling another synchronized method on the same object won't self-deadlock.

**Q [must]:** Two synchronized methods on the same object — can two threads run them concurrently?
**A:** No. Both lock the same `this` monitor, so they're mutually exclusive. A common interview trap is assuming different methods means different locks.

**Q [must]:** Why is synchronizing on a `String` literal or boxed `Integer` a bug?
**A:** They may be interned/cached and shared across unrelated code, causing accidental contention or deadlock. Lock on a private `final Object lock = new Object()`.

**Q [deep]:** What is lock striping?
**A:** Splitting one lock into N locks each guarding a partition of the data (e.g., one lock per hash bucket), reducing contention. ConcurrentHashMap historically used this.

---

## Locks: ReentrantLock

**Q [must]:** What does `ReentrantLock` offer over `synchronized`?
**A:** tryLock (with timeout), interruptible lock acquisition, optional fairness, multiple Conditions per lock, and the ability to lock/unlock across method boundaries.

**Q [must]:** What's the mandatory idiom for ReentrantLock?
**A:** `lock.lock(); try { ... } finally { lock.unlock(); }`. The unlock must be in finally or an exception leaks the lock forever.

**Q [must]:** What is a fair lock and what's its cost?
**A:** A fair lock grants the lock in FIFO arrival order, preventing starvation, but has lower throughput due to more context switches and reduced barging. Default (non-fair) is usually faster.

**Q [must]:** When does `tryLock()` shine?
**A:** Acquiring multiple locks without risking deadlock (back off and retry if you can't get all), or implementing timeouts so a thread doesn't block forever.

**Q [deep]:** Does ReentrantLock have better visibility guarantees than synchronized?
**A:** Same guarantees — both establish happens-before via the lock's internal state (an AQS volatile). Neither is "more correct"; choose by feature need and contention profile.

---

## ReadWriteLock & StampedLock

**Q [must]:** When is a `ReadWriteLock` beneficial?
**A:** Read-heavy workloads where reads vastly outnumber writes — many readers share the read lock concurrently while writers get exclusive access.

**Q [must]:** What's the downside of ReentrantReadWriteLock?
**A:** Writer starvation under heavy read load, and the lock bookkeeping overhead can make it slower than a plain lock if writes are frequent or critical sections are short.

**Q [must]:** Can you upgrade a read lock to a write lock in ReentrantReadWriteLock?
**A:** No — upgrading deadlocks (you'd hold read while waiting for exclusive write that needs all readers gone). You can downgrade write→read safely.

**Q [deep]:** What does `StampedLock` add?
**A:** Optimistic read mode: read without blocking writers, then validate the stamp; if a write occurred, fall back to a real read lock. Great for read-mostly data, but it's not reentrant.

**Q [must]:** Why is StampedLock not reentrant a real hazard?
**A:** Re-acquiring it on the same thread self-deadlocks. Also, it doesn't support Conditions, and incorrect optimistic-read validation leads to reading torn/stale state.

---

## Deadlock & The Coffman Conditions

**Q [must]:** State the four Coffman conditions for deadlock.
**A:** Mutual exclusion, hold-and-wait, no preemption, and circular wait. All four must hold simultaneously; break any one to prevent deadlock.

**Q [must]:** Which Coffman condition is easiest to break in practice?
**A:** Circular wait — impose a global lock-ordering so all threads acquire locks in the same total order, making cycles impossible.

**Q [must]:** Give the canonical two-lock deadlock.
**A:** Thread1: lock A then B; Thread2: lock B then A. Each grabs its first and waits forever for the other's. Lock ordering (always A before B) fixes it.

**Q [must]:** How do you break hold-and-wait?
**A:** Acquire all needed locks atomically up front, or acquire none and release everything before retrying (e.g., tryLock-all-or-back-off).

**Q [must]:** What's a livelock?
**A:** Threads keep responding to each other and changing state but make no progress (like two people stepping aside in a hallway). Often arises from naive deadlock-avoidance retries; add randomized backoff.

**Q [must]:** What's lock-ordering by `System.identityHashCode`?
**A:** When two locks have no natural order, order them by identity hashcode (with a tie-breaker lock for collisions) to impose a consistent global ordering dynamically.

**Q [must]:** How do you detect deadlock at runtime in Java?
**A:** `jstack`/thread dump shows "Found one Java-level deadlock"; `ThreadMXBean.findDeadlockedThreads()` reports it programmatically.

**Q [must]:** What is lock convoy?
**A:** Many threads repeatedly contend for a lock, and a single slow holder forces a queue; throughput collapses as threads spend time blocking/waking rather than working.

---

## wait / notify / Spurious Wakeups

**Q [must]:** Why must `wait()` always be called inside a loop, not an `if`?
**A:** Because of spurious wakeups and because the condition may have changed by the time you reacquire the lock (another thread "stole" it). Re-check the predicate: `while (!cond) lock.wait();`.

**Q [must]:** What is a spurious wakeup?
**A:** A thread returns from `wait()` without being notified, due to OS/JVM-level realities. The while-loop re-check handles it transparently.

**Q [must]:** Why must you hold the monitor to call `wait()`/`notify()`?
**A:** `wait()` atomically releases the monitor and suspends; `notify()` requires the monitor to safely signal. Calling without it throws `IllegalMonitorStateException`.

**Q [must]:** Difference between `notify()` and `notifyAll()`?
**A:** `notify()` wakes one arbitrary waiter; `notifyAll()` wakes all. Prefer `notifyAll` unless you can prove all waiters are interchangeable and wait on the same condition, to avoid lost-wakeup bugs.

**Q [must]:** What is the lost-wakeup / missed-signal problem?
**A:** A notify fires before the consumer calls wait, so the signal is lost and the consumer blocks forever. Guard by checking the predicate under the lock before waiting.

**Q [must]:** What's the advantage of `Condition` over wait/notify?
**A:** Multiple Conditions per lock (e.g., separate notFull and notEmpty queues), so you can signal exactly the right group, avoiding the thundering-herd of notifyAll.

**Q [must]:** Does `wait()` release all locks the thread holds?
**A:** No — only the monitor of the object it's called on. Any other locks held are retained, a classic source of deadlock.

---

## Semaphore

**Q [must]:** What does a `Semaphore` model?
**A:** A set of N permits; acquire blocks until a permit is free, release returns one. It bounds concurrent access to a resource (e.g., a connection pool of size N).

**Q [must]:** Semaphore(1) vs a mutex — same thing?
**A:** Behaviorally similar for mutual exclusion, but a semaphore has no ownership: any thread can release a permit it never acquired. A lock is owned and reentrant; a binary semaphore is neither.

**Q [must]:** What is a counting semaphore good for in LLD?
**A:** Rate-limiting / throttling, bounding a resource pool, or implementing a bounded buffer. It expresses "at most N concurrent" cleanly.

**Q [must]:** Gotcha with Semaphore in a finally block?
**A:** Always release in finally, but only if you actually acquired — releasing without acquiring increases the permit count, corrupting the bound.

---

## CountDownLatch & CyclicBarrier & Phaser

**Q [must]:** What is a `CountDownLatch`?
**A:** A one-shot gate initialized to N; threads call `await()` until `countDown()` has been invoked N times. Used for "wait until all setup done" or "start all at once."

**Q [must]:** Can a CountDownLatch be reset/reused?
**A:** No — it's one-shot. Once it reaches zero it stays open. Use CyclicBarrier or Phaser for repeated phases.

**Q [must]:** What is a `CyclicBarrier`?
**A:** A reusable rendezvous: N parties each call `await()` and all block until the Nth arrives, then all proceed; it then resets for the next round. Optionally runs a barrier action.

**Q [must]:** Key difference: CountDownLatch vs CyclicBarrier?
**A:** Latch waits for *events* (any threads can count down, often N threads waited on by 1) and is one-shot; barrier waits for *parties* (the same threads rendezvous) and is reusable/cyclic.

**Q [must]:** What happens if one party of a CyclicBarrier times out or is interrupted?
**A:** The barrier breaks: all other waiting parties get a `BrokenBarrierException`, since the rendezvous can't complete. You typically reset() to recover.

**Q [must]:** When use a `Phaser`?
**A:** Dynamic number of parties that can register/deregister across multiple phases — more flexible than CyclicBarrier when participant count varies per phase.

---

## CAS, Atomics, ABA, LongAdder

**Q [deep]:** What is Compare-And-Swap (CAS)?
**A:** An atomic CPU instruction: "if memory == expected, set it to new and return true, else return false." It's the foundation of lock-free algorithms.

**Q [must]:** How does `AtomicInteger.incrementAndGet()` work without locks?
**A:** A CAS retry loop: read current, compute current+1, CAS; if it fails (someone else changed it), re-read and retry. This makes `++` actually atomic — unlike `volatile`.

**Q [deep]:** What is the ABA problem?
**A:** A CAS sees the value is still A and succeeds, but it was actually changed A→B→A in between, so a stale assumption slips through. The value matches but the "history" differs.

**Q [must]:** How do you solve ABA?
**A:** Use a version/stamp: `AtomicStampedReference` (value + int stamp) or `AtomicMarkableReference`, so CAS validates both value and counter, detecting intermediate changes.

**Q [must]:** When does CAS-based optimism beat locking?
**A:** Low-to-moderate contention with short operations. Under high contention the retry loop wastes CPU (livelock-ish spinning), and a lock may win.

**Q [deep]:** Why is `LongAdder` often faster than `AtomicLong` for counters?
**A:** It spreads increments across multiple internal cells (per-thread striping) to reduce CAS contention, then sums on read. Trade-off: `sum()` is approximate under concurrent updates and uses more memory.

**Q [must]:** When prefer AtomicLong over LongAdder?
**A:** When you need a precise, frequently-read current value, or contention is low. LongAdder shines for write-heavy, read-rarely counters/metrics.

**Q [must]:** What's the lock-free vs wait-free distinction?
**A:** Lock-free: at least one thread always makes progress system-wide (no deadlock, but individual threads may starve). Wait-free: every thread completes in bounded steps regardless of others.

**Q [deep]:** What is false sharing and why does it hurt atomics?
**A:** Two independent variables on the same cache line cause cores to invalidate each other's cache on unrelated writes. `@Contended`/padding (as LongAdder's cells use) mitigates it.

---

## Executors, Pool Sizing, Queues, Rejection

**Q [must]:** Why use a thread pool instead of `new Thread()` per task?
**A:** Thread creation is expensive, unbounded thread creation exhausts memory/CPU, and pools enable reuse, queuing, backpressure, and lifecycle management.

**Q [must]:** Why is `Executors.newFixedThreadPool` / `newCachedThreadPool` discouraged at scale?
**A:** Fixed uses an unbounded LinkedBlockingQueue (OOM risk under load); cached can spawn unbounded threads. Prefer constructing `ThreadPoolExecutor` directly with a bounded queue.

**Q [must]:** Rule of thumb for sizing a CPU-bound pool?
**A:** About N = number of cores (or cores + 1) — more threads just thrash the CPU with context switches without adding throughput.

**Q [must]:** Rule of thumb for sizing an I/O-bound pool?
**A:** Larger: N ≈ cores × (1 + waitTime/computeTime). Threads block on I/O, so you need many to keep the CPU busy. Measure, don't guess.

**Q [must]:** What's the role of the bounded queue in a ThreadPoolExecutor?
**A:** Backpressure — it caps pending work so a producer surge can't OOM you, and triggers the rejection policy when full (signaling overload).

**Q [must]:** Name the four built-in RejectedExecutionHandlers.
**A:** AbortPolicy (throws — default), CallerRunsPolicy (runs on submitting thread, throttling producers), DiscardPolicy (silently drops), DiscardOldestPolicy (drops oldest queued task).

**Q [must]:** Why is `CallerRunsPolicy` a clever backpressure mechanism?
**A:** When the pool is saturated, the submitting thread executes the task itself, slowing down the producer naturally and giving the pool time to drain — no dropped work.

**Q [deep]:** How do core vs max pool size interact with the queue?
**A:** Up to corePoolSize threads are created eagerly; further tasks queue; only when the queue is full does the pool grow toward maxPoolSize; beyond that, rejection fires. A common surprise: an unbounded queue means maxPoolSize is never reached.

**Q [must]:** Why should you name your threads / set a ThreadFactory?
**A:** Debuggability (thread dumps), setting daemon status, uncaught-exception handlers, and priorities. Anonymous "pool-1-thread-3" names make production incidents painful.

**Q [must]:** What happens to a task's exception in a pool via `submit` vs `execute`?
**A:** `execute` propagates to the thread's UncaughtExceptionHandler; `submit` captures it in the Future — so `future.get()` rethrows it. Forgetting to call get() silently swallows failures.

**Q [must]:** Why call `shutdown()`/`awaitTermination()` and avoid `shutdownNow()` blindly?
**A:** `shutdown()` drains queued tasks gracefully; `shutdownNow()` interrupts running tasks and abandons queued ones (you must handle the returned list). Always shut down pools to release threads.

---

## Concurrent Collections

**Q [must]:** Why not just wrap a HashMap with `Collections.synchronizedMap`?
**A:** It serializes every operation on one lock (poor throughput) and compound ops (check-then-put) still aren't atomic; iteration needs external synchronization. Use ConcurrentHashMap.

**Q [deep]:** How does modern `ConcurrentHashMap` achieve concurrency?
**A:** Fine-grained locking on individual bins/nodes (CAS for empty bins, synchronized on the bin head otherwise) plus volatile reads, allowing concurrent reads and largely concurrent writes.

**Q [must]:** Is a ConcurrentHashMap iterator consistent?
**A:** It's weakly consistent: it won't throw ConcurrentModificationException and reflects some-but-not-necessarily-all concurrent updates; it traverses a snapshot-ish view without locking.

**Q [must]:** Why use `computeIfAbsent` instead of `get`-then-`put`?
**A:** It's atomic — eliminating the check-then-act race where two threads both see absent and both put. The mapping function runs at most once per key (mostly).

**Q [must]:** What is `CopyOnWriteArrayList` good for?
**A:** Read-mostly lists (e.g., listener registries): reads are lock-free on an immutable snapshot; every write copies the whole array. Terrible for write-heavy use.

**Q [must]:** Difference between `ConcurrentLinkedQueue` and `LinkedBlockingQueue`?
**A:** ConcurrentLinkedQueue is non-blocking (lock-free, poll returns null when empty); LinkedBlockingQueue blocks producers/consumers and supports bounded capacity (good for producer-consumer).

**Q [must]:** What does a `null` key/value mean for ConcurrentHashMap?
**A:** Both are disallowed — because a null return from get() would be ambiguous (absent vs mapped-to-null) in a concurrent setting where you can't atomically containsKey-then-get.

**Q [must]:** What is a `BlockingQueue`'s role in producer-consumer?
**A:** It's the bounded buffer: `put` blocks when full, `take` blocks when empty, handling all the wait/notify internally so you don't write fragile signaling code.

---

## Virtual Threads (Project Loom)

**Q [must]:** What is a virtual thread?
**A:** A lightweight, JVM-scheduled thread (Java 21+) mapped many-to-few onto OS carrier threads. Millions can exist cheaply; blocking a virtual thread parks it without blocking the carrier.

**Q [must]:** What problem do virtual threads solve?
**A:** The "thread-per-request blocking I/O" model becomes scalable again: you write simple synchronous code, and the runtime handles the cheap context switches that reactive/async code used to require.

**Q [must]:** What is "pinning" and why does it matter?
**A:** A virtual thread pinned to its carrier can't unmount during a blocking op — historically caused by `synchronized` blocks or native frames — reducing scalability. Use ReentrantLock or newer JDKs that fix synchronized pinning.

**Q [must]:** Should you pool virtual threads?
**A:** No — they're cheap and disposable; use `newVirtualThreadPerTaskExecutor`. Pooling defeats their purpose. You still pool *limited resources* (DB connections) via semaphores.

**Q [must]:** Do virtual threads make CPU-bound work faster?
**A:** No — they help I/O-bound concurrency by avoiding thread-blocking cost. CPU-bound work is still limited by core count; virtual threads add no parallelism there.

**Q [must]:** What is structured concurrency?
**A:** Treating a group of concurrent subtasks as a single unit with a scope: they start together, and the scope waits for all (or cancels siblings on failure), preventing leaked/orphaned threads.

---

## Immutability & Thread Confinement

**Q [must]:** Why is immutability the strongest concurrency tool?
**A:** Immutable objects have no mutable state to race on, so they're inherently thread-safe and freely shareable without synchronization. "Don't share mutable state" beats "synchronize carefully."

**Q [must]:** What makes a class properly immutable in Java?
**A:** All fields final, no setters, `this` doesn't escape construction, and any mutable internal references are defensively copied on the way in and out (or never exposed).

**Q [must]:** What is thread confinement?
**A:** Restricting an object's access to a single thread so no synchronization is needed (e.g., a connection used by only one worker). If only one thread touches it, there's no race.

**Q [must]:** What is `ThreadLocal` and a key risk?
**A:** Per-thread storage giving each thread its own copy (e.g., SimpleDateFormat which isn't thread-safe). Risk: memory leaks in thread pools if you don't `remove()`, since pooled threads live long.

**Q [must]:** What is stack confinement?
**A:** Keeping an object in a local variable (on the stack) so it's never shared — the strongest, simplest confinement, requiring no discipline beyond not publishing the reference.

**Q [must]:** Why is `SimpleDateFormat` a notorious bug?
**A:** It's mutable and not thread-safe; sharing one across threads corrupts internal state silently. Confine it (ThreadLocal) or use immutable `java.time.DateTimeFormatter`.

---

## Producer-Consumer & Patterns

**Q [must]:** Sketch the producer-consumer pattern.
**A:** Producers put work into a bounded BlockingQueue; consumers take from it. The queue decouples rates, provides backpressure (producers block when full), and centralizes synchronization.

**Q [must]:** How do you signal consumers to stop in producer-consumer?
**A:** A "poison pill" sentinel value — producers enqueue one pill per consumer; each consumer exits on receiving it. Avoids racy flag-checking and ensures clean drain.

**Q [must]:** What is the thread-pool + future "scatter-gather" pattern?
**A:** Submit N independent subtasks, collect their Futures, then `get()` each (or use `invokeAll`/`CompletableFuture.allOf`) to aggregate. Parallelizes independent work cleanly.

**Q [must]:** What does `CompletableFuture` add over `Future`?
**A:** Non-blocking composition: `thenApply`, `thenCompose`, `thenCombine`, `exceptionally` — build async pipelines without blocking `get()`, and combine many futures declaratively.

**Q [deep]:** What is the double-checked locking pattern and its requirement?
**A:** Lazy singleton: check null, if null synchronize and check again, then init. The field MUST be `volatile` — otherwise reordering can publish a non-null but partially-constructed instance.

**Q [must]:** What's a simpler correct lazy-singleton than double-checked locking?
**A:** The initialization-on-demand holder idiom: a static nested class holds the instance, initialized lazily and safely by the classloader's guarantees — no volatile, no explicit locking.

**Q [must]:** What is the read-copy-update (RCU) style idea?
**A:** Readers see an immutable current version lock-free; a writer builds a new version and atomically swaps the reference (volatile/AtomicReference). Old readers finish on the old copy.

**Q [must]:** What is the actor model in one line?
**A:** Each actor has private state and a mailbox; it processes messages one at a time, so no shared mutable state and no locks — concurrency via message passing.

---

## Interruption, ThreadLocal, and Lifecycle

**Q [must]:** How does cooperative cancellation work in Java?
**A:** `Thread.interrupt()` sets a flag; blocking calls throw InterruptedException, and CPU loops must poll `Thread.interrupted()`. There's no safe forced kill (`stop()` is deprecated — leaves invariants broken).

**Q [must]:** What's the right way to handle InterruptedException?
**A:** Either propagate it, or restore the flag with `Thread.currentThread().interrupt()` before returning. Swallowing it silently destroys cancellation signals up the stack.

**Q [must]:** Why is `Thread.stop()` / `suspend()` deprecated?
**A:** They can release locks while objects are in inconsistent states (stop) or deadlock (suspend holding a lock), corrupting shared data unrecoverably.

**Q [must]:** Daemon vs non-daemon threads?
**A:** The JVM exits when only daemon threads remain; non-daemon (user) threads keep it alive. Background pools are often daemon so they don't block shutdown.

---

## Cross-Cutting Gotchas & Design Judgment

**Q [curveball]:** "Make the method synchronized" — when is that the wrong fix?
**A:** When it serializes a hot path unnecessarily, locks too coarsely (whole object vs one field), or when the real issue is a missing happens-before for a single flag (a volatile suffices).

**Q [curveball]:** What's the difference between contention and coordination overhead?
**A:** Contention is threads fighting for the same lock (serialized, scalability killer); coordination is the cost of synchronization primitives themselves. Reduce both by sharing less mutable state.

**Q [curveball]:** Why prefer higher-level concurrency utilities over wait/notify?
**A:** `java.util.concurrent` (latches, semaphores, blocking queues, executors) is battle-tested, less error-prone, and clearer in intent than hand-rolled monitor signaling.

**Q [curveball]:** How do you reason about scalability with Amdahl's Law?
**A:** Speedup is bounded by the serial fraction: if 10% of work is serialized (e.g., under a global lock), max speedup is ~10x no matter the core count. Minimize the serial section.

**Q [curveball]:** What's the first question to ask before adding threads?
**A:** "Is this CPU-bound or I/O-bound, and is the shared state truly necessary?" Often the best concurrency fix is removing shared mutable state, not adding synchronization.

**Q [curveball]:** Why are microbenchmarks of concurrent code so misleading?
**A:** JIT warmup, dead-code elimination, cache effects, and low contention in a microbench hide real-world behavior. Use JMH and test at realistic contention/core counts.

**Q [curveball]:** What's the danger of calling alien/unknown code while holding a lock?
**A:** A callback may acquire other locks (deadlock), block indefinitely, or re-enter — you lose control of lock duration. Hold locks only over code you fully control; copy data out first.

**Q [curveball]:** When is single-threaded the right answer?
**A:** When coordination overhead and bug risk outweigh parallelism gains — e.g., low throughput needs, or an event loop (Redis, Node) where a single thread plus async I/O is simpler and fast enough.

**Q [curveball]:** What's the difference between concurrency and parallelism?
**A:** Concurrency is *structuring* work as independently-progressing tasks (even on one core); parallelism is *executing* them simultaneously on multiple cores. You can have one without the other.

**Q [curveball]:** Why does adding more threads sometimes reduce throughput?
**A:** Context-switching, cache thrashing, lock contention, and GC pressure grow; past the optimal point, overhead dominates. Throughput vs thread count is a curve that peaks then declines.

**Q [curveball]:** What is a memory barrier / fence conceptually?
**A:** A CPU/compiler instruction that constrains reordering of memory ops across it (Load/Store fences). Volatile and locks emit fences; that's the hardware mechanism behind happens-before.

**Q [curveball]:** Sequential consistency vs the relaxed reality?
**A:** SC means all threads see a single global interleaving of operations in program order — intuitive but slow. Real hardware/JIT relax this for speed; the JMM gives SC *only* to data-race-free programs.
