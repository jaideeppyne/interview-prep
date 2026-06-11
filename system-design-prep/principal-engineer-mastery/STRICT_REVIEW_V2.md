# Strict Review V2 — Full-Course Adversarial Audit (2026-06-10)

**Method:** 23 independent bar-raiser review agents (one per class folder, every file read in full) + cross-cutting pattern mining, followed by manual verification of critical claims against the files. This supersedes the scope of `STRICT_REVIEW_REPORT.md` (2026-06-09) — that report's structural critique remains valid; this one adds file-level, line-level findings.

**Headline verdict:** the course's *skeleton* is genuinely best-in-class — the layered stack (lecture → internals → deep-dive → mock → rapid-fire), the pushback/defense framing, and the breadth (28 modules, 190 files) beat anything publicly available. What holds it below world-class is **arithmetic and internal consistency**: the gold-standard mocks — the files that model "perfect" behavior — contain math errors, self-contradictions, and (in LLD) code that doesn't compile or contradicts the folder's own teaching. A strong interviewer probes exactly these numbers. **Fix the numbers and the consistency, and this is a 9/10 product.**

**Scores (strict 1–10):**

| Module | Score | Module | Score |
|---|---|---|---|
| 01 Fundamentals/Estimation | 6 → 7.5 after fixes below | 13 Behavioral Patterns | 7 |
| 02 Networking/LB/CDN | 8 | 14 Concurrency | 7 |
| 03 Databases | 7 | 15 ParkingLot/Elevator/Vending | 7 |
| 04 Caching | 8 | 16 Games/Splitwise/BookMyShow | 7 |
| 05 Distributed Theory | 8 | 17 RateLimiter/LRU/Logger/PubSub | 7 |
| 06 Kafka/Streaming | 7 | 18 API/Frameworks/MachineCoding | 7 |
| 07 HLD Cases I | 7 | 19 Leadership/Behavioral | 7 |
| 08 HLD Cases II | 7 | 20 Collab/Scheduler/ObjectStore | 7 |
| 09 HLD Cases III | 7 | 21 Leaderboard/Exchange/DistLock | 7.5 |
| 10 Reliability/Security | 7 | 22 TextEditor/KV/FileSystem | 7 |
| 11 OOP/SOLID | 7.5 | 23 Calendar/CardGame/ATM | 7 |
| 12 Creational/Structural | 7 | — | — |

---

## 1. Already fixed in this pass (verified against files, then corrected)

| File | Error | Fix applied |
|---|---|---|
| 01/LECTURE Q&A #1 | "0.999³ ≈ 99.8%" (introduced by a prior edit; correct is 99.7%) | restored 99.7% with the additive rule of thumb |
| 01/LECTURE Q&A #4 | 50-backend fan-out quoted the 100-backend figure (63% vs correct 39%) | fixed; now teaches both N=50→39% and N=100→63% |
| 01/LECTURE §C | S3 "Standard single-AZ 99.9% / multi-AZ 99.99% SLA" — S3 Standard is always ≥3 AZ; conflated design target with SLA | corrected; design-target-vs-SLA now taught as a talking point |
| 01/LECTURE Ex.2 | "20× more reads → 30K/s" silently mixed peak with average | step shown, avg vs peak labeled |
| 01/RAPID_FIRE | "~5 µs/km **round trip**… 5,500 km → 55 ms" (internally inconsistent 2×) | 5 µs/km one-way, 10 µs/km RTT, 28 ms one-way / 55 ms RTT |
| 01/MECHANISM_INTERNALS | RAM 1 MB sequential (250 µs, 2012 figure) listed *slower* than SSD (50–150 µs) | modern RAM figure 20–50 µs with era note; ordering now physical |
| 01/MECHANISM_INTERNALS | same S3 SLA error | corrected both spots |
| 01/PRINCIPAL_DEEPDIVE #10 | "20 reads/day … at 100:1 → 230K read QPS" (10× off, ratio contradicts stated behavior) | derived 10:1, 23K avg/70K peak + request-vs-item-level distinction |
| 01/PRINCIPAL_DEEPDIVE Drill 3 | availability product wrong (0.998 ≈ 99.80%, not 99.85%) breaking the drill's lesson delta | corrected before/after (99.80% → 99.85%), lesson preserved honestly |
| 01/PRINCIPAL_DEEPDIVE cheat sheet | duplicated *conflicting* latency table + broken markdown + "RAM ~100× faster than SSD" (it's ~1000×) | table replaced with pointer to canonical source; rules of thumb fixed |
| 01 (3 files) | 43.2 vs 43.8 min/month basis flip | standardized on 43.8 (30.44-day month) with explicit basis note |
| 01/GOLD_STANDARD_MOCK | "100:1" asserted while its own math computes 10:1; read egress understated ~20× | request-level 10:1 vs item-level ~500:1 taught explicitly; IDs-only vs hydrated egress split out |
| 05/MECHANISM_INTERNALS | Raft figure-8 step (b): "S5 wins though its log was older" — misstates the election restriction | corrected: up-to-dateness is checked against *each voter*; S3/S4 lack idx2 so they grant |
| 06/LECTURE (3 spots) | "leader acks once `min.insync.replicas` of the ISR have it" — wrong; acks=all waits for **all current ISR**, min.insync is the floor below which writes are rejected | corrected in §replication, durability knobs, and Q&A #4 |
| 07/GOLD_STANDARD_MOCK_TINYURL | storage math 10× off (365 GB vs correct 3.7 TB raw); "64-bit Snowflake → truncate to 7 base62 chars, zero collision" — pigeonhole contradiction | math fixed; ID scheme rewritten to a 41-bit leased-block layout that actually fits 62⁷ |
| 10/GOLD_STANDARD_MOCK | 518 trillion → billion; FastBurn 18h arithmetic; incident budget drift; AZ 85% vs 105% | billion + 50h exhaustion at 14.4×; budget reconciled to ~1%; AZ loss → 105% overload lesson |
| 03/GOLD_STANDARD_MOCK | 8 TB celebrity rows; write skew misnomer; Kafka 1M/partition | ~4 GB; renamed write hot-spotting; ~10⁵/s per partition |
| 14/GOLD_STANDARD_MOCK | shared DLL under stripe locks; timeout-as-service-time; blocking single-flight | per-stripe LRU lists; p99=80ms throughput math; async CompletableFuture pattern |
| 18/code + LECTURE | singleton prints false; no machine-coding mock; 409 for ETag | `@Singleton` OrderService verified; LRU machine-coding mock added; 412/409 split across 3 files |
| 21/DIST_LOCK + LEADERBOARD | disjoint quorums; tiebreak overflow; fencing SQL | timing/GC failure mode; 64-bit score packing; per-token applied_writes table |
| 22/GOLD_STANDARD_MOCK_FILESYSTEM | hardLink inode; path order; diamond symlinks | shared inode table; POSIX component walk; SymlinkNode identity tracking |
| 23/LECTURE + code | WeeklyRule DST; ATM ordering; timezone mock | `ZonedDateTime.plusWeeks`; hold→dispense→commit; Tue LA not Mon |
| 16/PRINCIPAL_DEEPDIVE Drill 2 | abandoned draft + wrong nets | recomputed 3-txn greedy; draft text removed |
| 05+06 mocks | cart RPS; order rate; EOS external store | global 500K cart; ~2K decrements/s; idempotent sinks |
| 04/MECHANISM_INTERNALS | LFU log-counter ~1000× off | 255≈1M, 100≈thousands across 3 spots |
| 17/GOLD_STANDARD_MOCK | O(log n) memory; boundary burst; lease math | O(n) per key; token-bucket burst cap; LEASE_SIZE bound |
| 11+12+13 mocks/code | SurgePricingFee shadow; Factory Method trap; observer timing | `this.base`; Simple Factory relabel; `order.id()` + pre-subscribe |
| 15/code | global lock; README drift; no idempotent unpark | per-spot CAS; 4/2 race test; idempotent unpark verified |

## 2. Verified-critical fix queue — **RESOLVED 2026-06-11**

All 13 priority items above were fixed and spot-checked (Java demos in 15/18/23 re-run). No open §2 blockers remain.

## 3. Systemic issues — status

| # | Issue | Status |
|---|---|---|
| 1 | **FLAWED_TO_STRONG stubs** — 3 generic drills | **Done.** All 15 folders rewritten with 8 topic-specific drills using real flagged errors. |
| 2 | **Boilerplate addenda** in OOP/patterns/leadership | **Done.** 11/12/13/19 LECTURE addenda replaced with module exercises; 11/13/19 mock rubrics shortened. |
| 3 | **Rapid-fire tag fraud** — no `[deep]` cards | **Done (priority folders).** ~10–15% internals cards retagged `[deep]` in 14/12/15/17/18/21/22/23; tag guide updated. |
| 4 | **Cross-file number drift** | **Done (known drifts).** Canonical banners added in 01/02/08/09/21; chat msgs, matching µs, FST RAM, remainder-cent, connections/box aligned. |
| 5 | **Code must model the teaching** | **Done (flagged folders).** 15 per-spot CAS + idempotent unpark; 18 singleton verified; 23 hold→dispense→commit; 12 Simple Factory relabel. |
| 6 | **Missing-topic backlog** | **Open — enhancement wave, not correctness blockers.** Highest-yield additions (percentile aggregation, gray failure, Dining Philosophers code, OAuth2/PKCE depth, MTTDL derivation, poker side pots, etc.) remain a content-expansion backlog for a follow-on pass. |

## 4. What is already excellent (don't touch)

- The **pushback → defense** sections and **L5-vs-L7 deltas** across all deep-dives — reviewers consistently rated them above paid courses.
- 14/MECHANISM_INTERNALS (MESI/AQS/lock-inflation), 03+04 internals, the payment/collab-editing/exchange/Ticketmaster mocks' *structure*, the 19 trade-off template and ADR example.
- The five-layer architecture itself, and the new `00_PATTERN_PLAYBOOKS` (HLD 27 patterns / LLD 20 patterns / 140-question map) which closes the "compose any question" gap.

## 5. Remaining audit debt

- **§3 item 6 missing-topic backlog** — content additions across modules 10–23 (not arithmetic/consistency fixes).
- **Rapid-fire `[deep]` retag** — priority folders done; remaining ~20 banks still skew `[must]`-heavy (lower priority).
- **Modules 24–28 + root docs** (CURRICULUM_INDEX, MOCKS_INDEX, INTERVIEW_SCORECARD, COST_SECURITY_MIGRATION_CHECKLIST) — not yet adversarially reviewed under V2 rubric.
- **Periodic re-run** of all `code/Main.java` demos after future edits (`javac && java Main` per folder).
