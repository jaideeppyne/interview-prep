# Principal Engineer Interview Mastery — HLD + LLD

A self-contained course to prepare for **FAANG / MAANG Staff and Principal Engineer** interviews. Two tracks — **HLD (High Level / System Design)** and **LLD (Low Level / Object-Oriented Design)** — modeled on the structure of the author's existing `System Design` (deck-per-topic) and `LowLevelDesign` (runnable code projects) folders.

- **27 core classes** plus an optional AI/LLM system-design appendix, with each core class scoped to a **~4-hour session**. ~27,000+ lines of material; expanded HLD case-study coverage; 9 runnable Java programs (all compile & run).
- HLD classes are `LECTURE.md` notes deep enough to build slides or teach from directly.
- LLD classes ship `LECTURE.md` **plus runnable code** (Java, mirroring the `chess_lld_java` reference project).
- Every class includes: capacity math where relevant, ASCII + mermaid diagrams, trade-off tables, **"Principal-level signals"** callouts (what separates an L6/L7 answer from an L4/L5 one), interview drill-down Q&A, common pitfalls, and practice exercises.

### ⭐ START HERE: the Pattern Playbooks (`00_PATTERN_PLAYBOOKS/`)

The highest-leverage files in the course. Nearly every interview question is a **composition of reusable patterns** — learn the ~47 patterns once and you can compose an answer to questions you've never seen:

- [`HLD_PATTERNS.md`](00_PATTERN_PLAYBOOKS/HLD_PATTERNS.md) — **27 HLD patterns** (write-heavy ingestion funnel, fan-out hybrid, hot-key defense, atomic inventory decrement, hold-with-TTL, waiting room, exactly-once money trifecta, geo-sharded proximity, per-entity sequencer, cell isolation…), each with trigger cues → canonical shape → where it recurs → killer follow-ups, plus worked composition recipes (Swiggy, Hotstar, UPI, IRCTC…).
- [`LLD_PATTERNS.md`](00_PATTERN_PLAYBOOKS/LLD_PATTERNS.md) — **20 LLD patterns** (atomic conditional state transition, hold-with-TTL, strategy-at-variation-point, map+DLL, queue+drainer, lock-granularity ladder, idempotency dedup, Fisher–Yates…), same structure, plus composition recipes for every classic machine-coding prompt.
- [`QUESTION_TO_PATTERN_MAP.md`](00_PATTERN_PLAYBOOKS/QUESTION_TO_PATTERN_MAP.md) — **140+ real interview questions** (FAANG + Indian product companies: Flipkart sale, IRCTC tatkal, UPI, Swiggy, Hotstar, Dream11, Zerodha…), each mapped to its pattern composition and course home — the guarantee that every question has a direct or composable answer here.

Read the playbooks first and last: first to install the lens, last (week-of-loop) to drill composition speed.

> Audit status: [`STRICT_REVIEW_V2.md`](STRICT_REVIEW_V2.md) — file-level findings from a 23-agent adversarial review, what's already fixed, and the prioritized fix queue.

### Up to FIVE layers per class — the interview-readiness stack

Read top to bottom. Layers 2–5 are interview-focused depth layers. They are models for judgment, trade-off defense, and crisp recall; they are **not scripts to memorize verbatim**.

1. **`LECTURE.md`** — deep teaching material (concepts, mechanisms, diagrams, math). Build your foundation. *(all 27 core classes + optional appendix)*
2. **`MECHANISM_INTERNALS.md`** — the "go one level deeper when the interviewer probes the internals" layer: the actual machinery (canonical latency/availability math, B-tree/LSM page math, Raft safety proofs, Redis event loop, Kafka ISR, JMM/CAS hardware, SLO burn rates, OT/CRDT, object-store repair, matching-engine replay, distributed-lock fencing, observability cardinality, realtime media, ranking/fraud internals) with quantified trade-offs. *(mechanism-heavy classes: 01, 02, 03, 04, 05, 06, 10, 14, 17, 20, 21, 26, 27, 28)*
3. **`PRINCIPAL_DEEPDIVE.md`** — the differentiator layer: 60-second framing scripts, killer follow-up questions, **interviewer-pushback → your-defense** pairs, **L5-vs-L7 answer deltas**, numerical/implementation drills, curveballs, red flags, and a cheat sheet. *(all 27 core modules)*
4. **`GOLD_STANDARD_MOCK*.md`** — full end-to-end mock interview transcripts (`**Interviewer:**`/`**Candidate:**` dialogue, diagrams, numbers, deep dives, defenses). Multi-system modules include suffixed files (e.g., `GOLD_STANDARD_MOCK_CHAT.md`). See [`MOCKS_INDEX.md`](MOCKS_INDEX.md) for all **50 mocks** across 27 core modules.
5. **`RAPID_FIRE_QA.md`** — the recall bank for final-week review and weak-area repair. *(all 27 core modules)*

> Study loop per class: `LECTURE.md` (+ `MECHANISM_INTERNALS.md`) for understanding → `GOLD_STANDARD_MOCK*.md` to see a strong performance model → `PRINCIPAL_DEEPDIVE.md` for follow-up defense → `FLAWED_TO_STRONG.md` where present to practice recovery → `RAPID_FIRE_QA.md` for recall. Do not memorize fictional transcripts; adapt the reasoning, numbers, and stories to your own experience.

> Format note: the reference HLD folder uses Keynote (`.key`) decks. Those are binary and can't be authored here, so HLD content is delivered as comprehensive markdown you can teach from or convert to slides. LLD mirrors the runnable-code format exactly.

---

## How to use this course

1. Work the two tracks **in parallel** — one HLD + one LLD class per week is a sustainable ~12-week plan.
2. For each class: read the lecture, redo every diagram on a blank page from memory, then do the exercises **timed** (45 min, like a real round).
3. For LLD classes, **type the code yourself**, then compile and run it. Reading is not learning.
4. Keep a running `trade-offs.md` of your own — at principal level, the differentiator is *articulating* trade-offs, not reciting components.

### Who this is for

- Senior backend engineers preparing for Staff / Principal / SDE III+ loops.
- Strong SDE II candidates trying to raise system-design, LLD, and behavioral depth.
- Engineers who already know one production stack and need interview-grade breadth across distributed systems, API design, reliability, and OOD.

### Who should slow down first

- If you have never built or operated a backend service, start with Classes 01, 02, 03, 04, 11, and 12 only.
- If Java/OOD is new, do not start with the LLD mocks. Type and run the code examples first.
- If behavioral interviews are your weakest area, start a real story bank immediately; Class 19 examples are models, not reusable personal stories.

### Interview loop mapping

| Loop style | Highest-priority docs |
|------------|-----------------------|
| Amazon SDE III / Principal-style | Class 19 story bank + HLD Classes 01, 03, 06, 09, 10 + LLD Classes 14, 17, 18 |
| Google / Meta staff-style system design | Classes 01-06, 08-10, 20-21, 25-28, plus mock rubrics and failure-mode sections |
| Startup principal / architect | Classes 03, 06, 09, 10, 19, 20, 21, 25-28 plus cost, migration, security, and ADR sections |
| LLD-heavy loops | Classes 11-18, 22-23 plus code `TEST_PLAN.md` files |

### Study plans

| Time available | Path |
|----------------|------|
| 2 weeks | Read Class 01, 03, 06, 10, 14, 17, 19. Do 6 mocks only: payment, reliability, rate limiter, concurrency cache, leadership trade-off, one weak-area system. Use rapid-fire only for misses. |
| 6 weeks | Finish foundation Classes 01-06, one HLD case module per week, one LLD module per week, and Class 19 story bank. Do at least 10 timed mocks. |
| 12 weeks | Complete the 27 core modules selectively: all foundations, all HLD case modules, and your weakest LLD modules. For every module, produce one diagram from memory, one timed answer, one flawed-answer repair, and one trade-off table. |

### Do not memorize transcripts

The mock transcripts are intentionally idealized. In a real loop, interviewers interrupt, change constraints, and challenge assumptions. Use the mocks to learn:

- how to frame ambiguity,
- where to quantify,
- how to defend a trade-off,
- how to recover from a wrong first answer,
- what to cut when time is short.

For behavioral stories, replace every fictional detail with your real project, role, conflict, metrics, and lessons.

---

## Curriculum

### Track A — High Level Design (System Design)

| # | Class | Core focus |
|---|-------|-----------|
| 01 | [System Design Fundamentals & Capacity Estimation](01_SystemDesign_Fundamentals_And_Estimation/LECTURE.md) | Interview framework, NFRs, SLA/SLO/SLI, napkin math, Little's/Amdahl's law, tail latency |
| 02 | [Networking, Load Balancing, CDN & Protocols](02_Networking_LoadBalancing_CDN_Protocols/LECTURE.md) | TCP/TLS/QUIC, HTTP/1-2-3, gRPC/WS/SSE, DNS, L4/L7 LB, consistent hashing, CDN, API gateway |
| 03 | [Databases, Storage, Indexing, Replication & Sharding](03_Databases_Storage_Indexing_Replication_Sharding/LECTURE.md) | B-tree vs LSM, indexes, ACID/isolation/MVCC, 2PC/Saga, replication, partitioning, NewSQL |
| 04 | [Caching & Distributed Cache](04_Caching_And_Distributed_Cache/LECTURE.md) | Cache patterns, eviction, stampede, Redis vs Memcached, design a distributed cache |
| 05 | [Distributed Systems Theory: Consensus & Consistency](05_Distributed_Systems_Theory_Consensus_Consistency/LECTURE.md) | CAP/PACELC, clocks/vector clocks, Paxos/Raft, quorums, CRDTs, coordination, delivery semantics |
| 06 | [Messaging, Streaming & Event-Driven Architecture](06_Messaging_Streaming_EventDriven_Kafka/LECTURE.md) | Queues vs logs, Kafka internals, pub/sub, exactly-once, stream processing, CQRS/event sourcing |
| 07 | [HLD Case Studies I — Foundational](07_HLD_CaseStudies_I_Foundational/LECTURE.md) | TinyURL, rate limiter, pastebin, web crawler, notification system, unique ID generation |
| 08 | [HLD Case Studies II — Social, Video & Geo](08_HLD_CaseStudies_II_Social_Video_Geo/LECTURE.md) | News feed, chat/WhatsApp, YouTube/Netflix, Uber/maps, nearby/proximity |
| 09 | [HLD Case Studies III — Search, Payments & Storage](09_HLD_CaseStudies_III_Search_Payments_Storage/LECTURE.md) | Typeahead/search, payment system, ticketing, Dropbox/Drive, ad click aggregation |
| 10 | [Reliability, Observability, Scale & Security](10_Reliability_Observability_Scale_Security/LECTURE.md) | SRE, monitoring/tracing, capacity planning, multi-region/DR, security at scale |
| 20 | [HLD Case Studies IV — Collab Editing, Job Scheduler, Object Store](20_HLD_CaseStudies_IV_Collab_Scheduler_ObjectStore/LECTURE.md) | Google Docs (OT vs CRDT), distributed scheduler, S3/GFS (erasure coding) |
| 21 | [HLD Case Studies V — Leaderboard, Stock Exchange, Distributed Locks](21_HLD_CaseStudies_V_Leaderboard_Exchange_DistLock/LECTURE.md) | Redis sorted-set ranking, matching engine (LMAX), ZooKeeper locks + fencing |
| 25 | [HLD Case Studies VI — Commerce, Booking & Marketplace](25_HLD_CaseStudies_VI_Commerce_Booking_Marketplace/LECTURE.md) | E-commerce marketplace, checkout/inventory, food delivery, hotel/flight booking, pricing/coupons |
| 26 | [HLD Case Studies VII — Developer Platform & Observability](26_HLD_CaseStudies_VII_Developer_Platform_Observability/LECTURE.md) | Metrics, logging, tracing, feature flags/config, CI/CD |
| 27 | [HLD Case Studies VIII — Realtime Media & Collaboration](27_HLD_CaseStudies_VIII_Realtime_Media_Collaboration/LECTURE.md) | Zoom/video conferencing, Twitch/live streaming, whiteboard, comments/reactions, presence |
| 28 | [HLD Case Studies IX — Data Products, Ranking & Fraud](28_HLD_CaseStudies_IX_Data_Product_Ranking_Fraud/LECTURE.md) | Recommendations, A/B testing, feature store, fraud/risk, news/ranking |

### Track B — Low Level Design (Object-Oriented Design)

| # | Class | Core focus |
|---|-------|-----------|
| 11 | [OOP, SOLID, Clean Code & UML](11_OOP_SOLID_CleanCode_UML/LECTURE.md) | OOP pillars, SOLID, GRASP, UML, clean code, the LLD interview method |
| 12 | [Design Patterns I — Creational & Structural](12_DesignPatterns_I_Creational_Structural/LECTURE.md) | Factory, builder, singleton, adapter, decorator, facade, proxy, composite (+ code) |
| 13 | [Design Patterns II — Behavioral](13_DesignPatterns_II_Behavioral/LECTURE.md) | Strategy, observer, state, command, CoR, mediator, visitor, template (+ code) |
| 14 | [Concurrency & Multithreading LLD](14_Concurrency_Multithreading_LLD/LECTURE.md) | Memory model, locks, executors, concurrent collections, patterns (+ code) |
| 15 | [LLD Case Studies I — Parking Lot, Elevator, Vending Machine](15_LLD_CaseStudies_I_ParkingLot_Elevator_VendingMachine/LECTURE.md) | Classic state/strategy-heavy machine designs (+ code) |
| 16 | [LLD Case Studies II — Games, Splitwise, BookMyShow](16_LLD_CaseStudies_II_Games_Splitwise_BookMyShow/LECTURE.md) | Game engines, expense splitting, concurrent seat booking (+ code) |
| 17 | [LLD Case Studies III — Rate Limiter, LRU Cache, Logger, Pub/Sub](17_LLD_CaseStudies_III_RateLimiter_LRUCache_Logger_PubSub/LECTURE.md) | Library/framework-style designs (+ code) |
| 18 | [API Design, Frameworks & Machine Coding](18_API_Design_Frameworks_MachineCoding/LECTURE.md) | REST/gRPC API design, DI, building a mini framework, machine-coding rubric (+ code) |
| 22 | [LLD Case Studies IV — Text Editor, In-Memory DB, File System](22_LLD_CaseStudies_IV_TextEditor_InMemoryDB_FileSystem/LECTURE.md) | Undo/redo (Command), Redis-lite (TTL+eviction), Composite file tree (+ code) |
| 23 | [LLD Case Studies V — Calendar, Card Game, ATM](23_LLD_CaseStudies_V_Calendar_CardGame_ATM/LECTURE.md) | Recurrence + conflict detection, Fisher-Yates + hand eval, State + atomic dispense (+ code) |

### Capstone

| # | Class | Core focus |
|---|-------|-----------|
| 19 | [Principal Leadership: Trade-offs, ADRs & Behavioral](19_Principal_Leadership_Tradeoffs_ADRs_Behavioral/LECTURE.md) | Driving ambiguity, ADRs, migrations, build-vs-buy, tech strategy, staff+ behavioral |

### Optional Modern-System Appendix

| # | Class | Core focus |
|---|-------|-----------|
| 24 | [AI / LLM-Era System Design Appendix](24_AI_LLM_SystemDesign_Appendix/LECTURE.md) | RAG, vector search, model serving, evaluation, safety, cost, reliability |

---

## The two interview rubrics at a glance

**HLD (system design) — what's scored at principal level**
- Drives the conversation; scopes ruthlessly; states assumptions out loud.
- Quantifies (QPS, storage, bandwidth) before drawing boxes.
- Names *specific* trade-offs and picks, then defends under pushback.
- Goes deep-on-demand into any component (DB internals, consensus, failure modes).
- Talks about failure, operability, cost, and migration — not just the happy path.

**LLD (OOD) — what's scored**
- Clean class model; correct responsibility allocation (SRP/GRASP).
- Uses patterns where they *earn their keep*, not cargo-culted.
- Extensible to the interviewer's curveball without rewrites (OCP).
- Thread-safety and invariants handled explicitly.
- Working, compiling, testable code under time pressure.

---

## Reference shelf (used throughout)

- *Designing Data-Intensive Applications* — Martin Kleppmann (the spine of the HLD track)
- *Site Reliability Engineering* + *The SRE Workbook* — Google
- *System Design Interview* Vol 1 & 2 — Alex Xu
- *Database Internals* — Alex Petrov
- Papers: Dynamo, Bigtable, Spanner, GFS, MapReduce, Kafka, Raft, Paxos Made Simple, FLP, Chubby, Cassandra
- *Head First Design Patterns* + GoF — for the LLD track
- *Effective Java* — Bloch; *Java Concurrency in Practice* — Goetz

Each class repeats the relevant subset in its own "Further reading" section.

See also: [`CURRICULUM_INDEX.md`](CURRICULUM_INDEX.md) for cross-module topic lookup and canonical sources; [`MOCKS_INDEX.md`](MOCKS_INDEX.md) for every gold-standard mock transcript.

Cross-cutting tools:
- [`INTERVIEW_SCORECARD.md`](INTERVIEW_SCORECARD.md) — score every timed mock harshly across framing, math, trade-offs, failure modes, operability, security, cost, and recovery.
- [`COST_SECURITY_MIGRATION_CHECKLIST.md`](COST_SECURITY_MIGRATION_CHECKLIST.md) — apply to every HLD mock and any LLD problem touching money, user data, persistence, or concurrency.
