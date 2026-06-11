# Flawed to Strong — Concurrency & Multithreading LLD

Use these drills after reading the mock. Each weak answer is a quote interviewers actually hear; the pushback is what they say next.

---

## Drill 1: Shared DLL under stripe locks

**Weak answer:**

> LRU with striped locks — lock stripe for the key, call moveToHead on the global list.

**Why it fails:**

Striped locks guard **per-key map entries**, but a **single shared doubly-linked list** (`head`/`tail`) means two keys on **different stripes** can concurrently mutate the same list → NPE, corruption, lost nodes.

**Interviewer pushback:**

> Thread A evicts tail for key "foo" (stripe 3). Thread B moves "bar" to head (stripe 17). Same global `head` pointer. What can go wrong?

**Strong repair:**

**Per-stripe DLL + per-stripe size counter** — each stripe owns its list segment. No cross-stripe list mutation → no lock ordering across stripes. Trade-off: **approximate global LRU** (one stripe full while another has capacity) — acceptable for interview; production uses Caffeine.

**One-sentence lesson:**

Striping the map doesn't stripe the list — shared mutable structure under per-key locks is still broken.

---

## Drill 2: `future.get()` on the HTTP thread

**Weak answer:**

> On cache miss, submit load to pool and `future.get()` on the request thread until data arrives.

**Why it fails:**

Blocking the **HTTP/Tomcat worker** on `get()` ties up the thread that should serve other requests. With 4 load threads at 80ms p99, max throughput ≈ **50 loads/sec** while misses need thousands/sec — hit ratio collapses.

**Interviewer pushback:**

> 640 concurrent HTTP threads, 4-thread load pool, dbLoad p99 = 80ms. How many cache loads per second can you complete?

**Strong repair:**

**Single-flight dedup** returning `CompletableFuture` — HTTP thread registers interest, **does not block**. Separate **load pool** sized by Little's Law: L = λ × W ≈ 640 × 0.08 ≈ **52 threads** (use 65). Complete via `DeferredResult` or async servlet.

**One-sentence lesson:**

Never block a request thread on a bounded pool — you serialize the front door behind the back room.

---

## Drill 3: Sizing pool from timeout instead of service time

**Weak answer:**

> Clients timeout at 5 seconds, so a 4-thread pool is fine — loads finish within the timeout.

**Why it fails:**

**Timeout is a client ceiling, not service time.** Pool sizing needs **W** (mean/p99 service time) and **λ** (arrival rate): L = λW. 5s timeout doesn't make `dbLoad` faster — at 80ms service time, 4 threads cap at ~50 ops/sec.

**Interviewer pushback:**

> Miss rate is 4,800/sec. Pool does 50/sec. What happens to hit ratio after 10 seconds?

**Strong repair:**

Size pool: target in-flight = concurrent_requests × p99_service_time. Example: 640 × 0.08s ≈ 52 threads. Bounded queue (256) with **CallerRunsPolicy** for backpressure. Separate **timeout** (client deadline) from **capacity** (pool threads).

**One-sentence lesson:**

Little's Law sizes pools — timeouts tell clients when to give up, not how many threads you need.

---

## Drill 4: `volatile` as the LRU fix

**Weak answer:**

> The NPE is a visibility issue — mark the node `volatile` and the LRU is thread-safe.

**Why it fails:**

`volatile` gives **visibility** of a field's reference/value, not **atomicity** of compound list surgery. NPE comes from **structure corruption** — node unlinked while another thread reads `node.next` — not stale reads.

**Interviewer pushback:**

> Two threads both pass the size check and evict. `volatile` on `tail` — still one eviction or two?

**Strong repair:**

Eviction check + insert = **one atomic critical section** under stripe lock. `volatile` on `value` for safe publication *after* node is fully linked — supplement, not fix. Use `ConcurrentHashMap` for the map; synchronized list ops under stripe lock.

**One-sentence lesson:**

Volatile solves visibility, not atomicity — list mutation bugs need locks, not keyword sprinkles.

---

## Drill 5: `synchronized` on every method

**Weak answer:**

> Just synchronize every method — simple and correct.

**Why it fails:**

Coarse locking may be "correct" but **serializes all operations** → throughput collapse at 8K RPS. Hides **compound-action bugs** (check-then-act outside one critical section). Invites **deadlock** if lock order isn't global.

**Interviewer pushback:**

> 8,000 RPS, one global lock, 2µs critical section. What's max throughput?

**Strong repair:**

Start from **invariants** (map + list consistent, size accurate). Choose **lock granularity** (per-stripe). Define **happens-before** edges. Document lock order to avoid cycles. Measure contention; downgrade to lock-free only where invariants are single-word (counters → `LongAdder`).

**One-sentence lesson:**

Correctness without contention analysis isn't a design — one big lock is a fancy single-threaded program.

---

## Drill 6: Unbounded work queue

**Weak answer:**

> Thread pool with an unbounded `LinkedBlockingQueue` — we'll never reject work.

**Why it fails:**

Under overload, unbounded queue **accumulates tasks** → GC pressure, latency explosion, OOM. Producers outrun consumers indefinitely; backpressure never propagates to callers.

**Interviewer pushback:**

> Traffic 10× for 60 seconds. Queue depth hits 500K tasks. p99 latency?

**Strong repair:**

**Bounded queue** (256) + **CallerRunsPolicy** — submitting thread slows down, propagating backpressure. Or `AbortPolicy` with 503 for non-critical paths. Monitor queue depth and rejection rate.

**One-sentence lesson:**

Unbounded queues hide overload until the JVM dies — bounded queues with a rejection policy are backpressure.

---

## Drill 7: `int` counters under contention

**Weak answer:**

> Increment `hits` and `misses` with `hits++` — it's one instruction.

**Why it fails:**

`hits++` is read-modify-write — **not atomic** across threads without synchronization. Lost updates skew hit-ratio metrics and any limit checks based on counts.

**Interviewer pushback:**

> 64 threads incrementing `hits++` on every request. Expected 1M hits — what does the counter show?

**Strong repair:**

`LongAdder` for per-stripe or global stats (low contention striping). `AtomicLong` if you need CAS on a single value. For cache size limits, enforce under the stripe lock, not a racy int.

**One-sentence lesson:**

`++` on a shared int is a data race — use `LongAdder` or atomics for hot counters.

---

## Drill 8: CAS overconfidence on compound state

**Weak answer:**

> Use CAS on the head pointer — lock-free LRU, maximum performance.

**Why it fails:**

CAS on one pointer doesn't atomically update **map + list + size** together. **ABA** can recycle nodes; retry loops can starve; compound invariants need multi-field atomicity or locks.

**Interviewer pushback:**

> CAS moves head successfully but size counter wasn't incremented. Cache thinks it has room. Eviction?

**Strong repair:**

CAS suits **single-word** state (stack top, counter). Compound structures: hold stripe lock, or use established concurrent caches (Caffeine). If CAS, explain retry loop, ABA tags (`AtomicStampedReference`), and when a simple lock wins.

**One-sentence lesson:**

Lock-free is for single-word invariants — LRU is a multi-object protocol, not a pointer swing.