# Class 14 — Concurrency & Multithreading (runnable demo)

Run:
```bash
cd 14_Concurrency_Multithreading_LLD/code
javac Main.java
java Main
```

Demonstrates:
1. **Race condition vs `AtomicInteger`** — 8 threads × 100k increments. Plain `int++` loses updates; `AtomicInteger` is exactly correct.
2. **`volatile` visibility trap** — `volatile int` still loses updates on `++` (visibility ≠ atomicity).
3. **`LongAdder`** — striped counter that stays correct under high contention with less CAS retry overhead.
4. **Producer-Consumer via `BlockingQueue`** — bounded `ArrayBlockingQueue` gives backpressure; a poison pill ends the consumer.
5. **Thread pool + Futures** — `newFixedThreadPool` is an intentional demo simplification; production prefers a named bounded pool with explicit rejection policy.
6. **CompletableFuture** — parallel async calls combined, plus failure fallback via `handle`.
7. **Deadlock avoidance** — consistent global lock ordering (by identity hash) prevents circular wait.

> Note: the exact "lost updates" number in sections 1–2 varies per run (races are nondeterministic), but the unsafe/volatile counts are always well below 800000 while `AtomicInteger`/`LongAdder` are always exactly 800000.