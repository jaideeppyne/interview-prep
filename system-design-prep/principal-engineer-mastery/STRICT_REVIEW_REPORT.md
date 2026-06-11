# Strict Review Report — PrincipalEngineerPrep

Review date: 2026-06-09

Scope reviewed:
- 126 Markdown documents, about 404k words.
- 23 module folders plus `README.md`, `CURRICULUM_INDEX.md`, and `MOCKS_INDEX.md`.
- 9 Java `Main.java` examples.
- Mechanical checks: Markdown local links, module layer coverage, rapid-fire Q counts, Java compilation in a temporary output directory.
- External calibration: Amazon's public SDE/SDE III interview prep says candidates are assessed on coding, system design, technical and non-technical competencies, leadership principles, practical system design, and behavior backed by metrics/data. Sources: https://amazon.jobs/content/en/how-we-hire/interview-prep/software-development-topics, https://amazon.jobs/content/en/how-we-hire/sde-iii-interview-prep, https://www.aboutamazon.com/about-us/leadership-principles.

## Executive Verdict

This is a strong raw knowledge base, but it is not yet a clean "principal engineer interview mastery" product.

The biggest strength is volume plus breadth: fundamentals, HLD case studies, LLD/OOD, concurrency, mocks, flashcards, and leadership are all present. The best files are genuinely useful: the payment mock, collaborative editing mock, database internals, reliability Q&A, and leadership trade-off transcript are above normal prep quality.

The biggest weakness is calibration. The repository repeatedly says "Principal / Staff / L6 / L7 / gold standard / perfect", but many lectures are still survey notes. Some mocks are excellent, but the learner sometimes jumps from overview lecture directly to idealized transcript without intermediate drills, rubric scoring, flawed-answer correction, or personal story adaptation. Principal interviews are not won by memorizing perfect scripts; they are won by making trade-offs under ambiguity, defending them, and showing judgment from actual experience.

My strict grade:
- Content breadth: A-
- Technical depth in strongest HLD docs: A-
- LLD runnable-code value: B+
- Principal-level behavioral realism: B
- Curriculum usability: B-
- Consistency/polish as a sellable course: C+
- Readiness for an actual L6/L7 loop without more personalization: B-

## What Is Already Good

1. The layered model is directionally right.
   `LECTURE.md`, `MECHANISM_INTERNALS.md`, `PRINCIPAL_DEEPDIVE.md`, `GOLD_STANDARD_MOCK*.md`, and `RAPID_FIRE_QA.md` create a useful study stack. That is much better than a flat collection of notes.

2. The HLD core is broad enough for senior/staff loops.
   Classes 01-06 cover estimation, networking, databases, caching, consensus, and streaming. Classes 07-10, 20-21 cover enough canonical case studies to prepare for most distributed-system design rounds.

3. The best mocks model trade-off defense, not just architecture.
   Strong examples: payment idempotency/reconciliation, collaborative editing OT vs CRDT, Ticketmaster seat holds, object store metadata/data-plane split, matching engine determinism, distributed locks with fencing.

4. The code examples compile.
   All 9 Java `Main.java` files compiled in a temporary output directory. This supports the README claim that the examples are runnable.

5. Local Markdown links are clean.
   I found zero broken local Markdown links.

6. The rapid-fire corpus is real, not ornamental.
   The rapid-fire docs contain about 2,650 `Q` entries. The README's "~2,600" claim is credible.

## Critical Fixes

### 1. Fix the README promise mismatch

Problem:
- `README.md` says every class has "up to five layers" and `MOCKS_INDEX.md` lists 37 mocks across 22 modules.
- Module 12 has no `GOLD_STANDARD_MOCK.md`.
- The README language says `PRINCIPAL_DEEPDIVE.md` is present for "all 22 content classes", but there are 23 class folders and module 12 has a deep dive too.

Strict fix:
- Either add `12_DesignPatterns_I_Creational_Structural/GOLD_STANDARD_MOCK.md`, or explicitly state that module 12 has no mock.
- Replace "all 22 content classes" with an exact statement: "all 23 modules" for deep dives, and "37 mocks across 22 modules; Class 12 currently has no mock" until fixed.

Recommended new module 12 mock:
- Prompt: "Design a plugin-based notification rendering library with Email/SMS/Push channels, retry policies, templating, and provider failover."
- It should force Factory, Abstract Factory, Builder, Adapter, Facade, Proxy, Decorator, and Composite where justified.
- It must include a pushback section that rejects pattern soup.

### 2. Stop calling everything "gold standard" unless each mock has a rubric

Problem:
- "Gold standard" is used as a label, but most mocks do not include a scoring rubric.
- A learner cannot tell which parts are required, optional, overkill, or risky in a real 45-60 minute round.

Strict fix for every `GOLD_STANDARD_MOCK*.md`:
- Add a final `Scoring Rubric` section:
  - Must say to pass.
  - Strong-hire signals.
  - Possible over-engineering.
  - Common interviewer objections.
  - What to cut if time is short.
  - What to deepen if interviewer is staff/principal-level.

### 3. Add flawed-answer repair drills

Problem:
- The course shows ideal answers, but not enough bad-to-good transformations.
- Principal interviews often fail because a candidate gives a plausible but incomplete answer and cannot recover under pushback.

Strict fix:
- Add `FLAWED_TO_STRONG.md` to every major module or at least modules 01, 03, 05, 07, 09, 10, 14, 15, 19, 20, 21.
- Format:
  - Weak answer.
  - Why it fails.
  - Interviewer pushback.
  - Strong repair.
  - One-sentence lesson.

Example:
- Weak: "Use Redis for distributed locks."
- Fails because: no fencing token, lease expiry, GC pause, stale holder write.
- Repair: "Use a consensus-backed lease service plus monotonic fencing token checked by the protected resource."

### 4. Add personalization guidance to leadership docs

Problem:
- `19_Principal_Leadership_Tradeoffs_ADRs_Behavioral/GOLD_STANDARD_MOCK.md` is polished, but dangerously easy for a learner to parrot.
- The story has invented company metrics, incidents, and role scope. That is useful as a model, but risky if used as-is.

Strict fix:
- Add `STORY_BANK_TEMPLATE.md`.
- For each story, require:
  - Real project.
  - Your actual role.
  - Decision you personally owned.
  - Conflict.
  - Data/metric.
  - Trade-off.
  - Failure or surprise.
  - What changed after you left.
  - Which company values/leadership principles it maps to.
- Add a warning: "Do not memorize fictional numbers. Replace with your real scope and evidence."

### 5. Add time-boxed interview variants

Problem:
- Some mocks are too complete for a real interview. They read as written ideal transcripts rather than spoken 45-minute performance.
- Candidate needs to know what to say in 30, 45, and 60 minutes.

Strict fix for each mock:
- Add:
  - `30-minute version`: scope, one architecture, one deep dive, one failure mode.
  - `45-minute version`: plus estimation and data model.
  - `60-minute version`: plus migration/observability/security/cost.
- Add a "do not say if short on time" list.

### 6. Add measurable exercises, not only practice prompts

Problem:
- `Practice exercises` are often prompts, not graded assignments.
- A motivated learner needs an answer key, constraints, and self-score rubric.

Strict fix:
- Every `LECTURE.md` should end with:
  - Timed exercise.
  - Expected artifacts: diagram, API, schema, bottleneck table, failure table.
  - Passing criteria.
  - Strong-hire criteria.
  - Red flags.
  - One model answer outline.

## Repository-Level Review

### README.md

Good:
- Clear promise, clear audience, clear HLD/LLD split.
- Good study loop.
- References are serious and appropriate.

Needs improvement:
- Overclaims slightly. "Walk in and dominate" and "perfect L6/L7" should be toned down or supported with rubrics.
- Claims should match the actual file set.
- The course needs an explicit "How to use this if your interview is in 2 weeks / 6 weeks / 12 weeks" plan.
- Add a prerequisites section. For absolute beginners, 404k words without prerequisites is too much.

Specific edits:
- Add `Who this is for`: senior backend engineers, staff candidates, and strong SDE II/SDE III candidates.
- Add `Who this is not for`: someone who has never coded distributed systems or never done Java/OOD, unless they follow a slower foundation track.
- Add `Interview loop mapping`: Amazon, Meta, Google-like, startup principal loops.
- Add `Do not memorize`: explain that mocks are models, not scripts.

### CURRICULUM_INDEX.md

Good:
- Useful canonical-home table.
- Good study order.

Needs improvement:
- Add missing cross-links:
  - Security/privacy appears across HLD, but canonical home is not explicit.
  - Migration/rollout appears in reliability and leadership, but case studies need cross-linking.
  - Cost/TCO appears in leadership and HLD but has no canonical "cost model" home.
  - Testing strategy for LLD has no canonical home.

Add rows:
- Cost/TCO modeling -> Class 01 + Class 19.
- Security/privacy/compliance -> Class 10.
- Migration/rollout/backfill -> Class 10 + Class 19.
- LLD test strategy -> Class 18 + each code README.
- AI/LLM-era system design -> new appendix or Class 24.

### MOCKS_INDEX.md

Good:
- Clear inventory.

Needs improvement:
- Add duration and interview type columns.
- Add "primary skill tested" column.
- Add "read before" prerequisites.
- Add "mock completeness" status: transcript only vs transcript + rubric + time-box variants.

## Document Family Review

### LECTURE.md files

Pattern observed:
- Foundation lectures are reasonable.
- Later case-study lectures vary sharply in length: some are around 1.7k words, while modules 20-21 are over 5.5k words.
- Many lectures are teaching notes, not slide-ready lesson plans.

Strict standard:
- Every lecture should have the same spine:
  - Outcomes.
  - Interview framing.
  - Requirements.
  - Estimation.
  - API.
  - Data model.
  - Architecture.
  - Deep dive.
  - Failure modes.
  - Operability.
  - Cost/security/privacy.
  - Migration.
  - Exercises with scoring.

Fix:
- Normalize all lectures to this skeleton, even when some sections are short.
- For survey modules with many systems in one lecture, split into sub-lessons or add a "minimum viable answer" per system.

### MECHANISM_INTERNALS.md files

Good:
- Best differentiator layer.
- Classes 03, 05, 06, and 14 are especially valuable because they explain internals interviewers can probe.

Needs improvement:
- Mechanism internals are absent from many modules where they would help.

Add mechanism files for:
- Class 10: SLO math, burn-rate alerting, tracing cardinality, incident timelines, threat modeling.
- Class 20: OT/CRDT algorithm mechanics, scheduler leases, object-store erasure coding math.
- Class 21: matching engine data structures, Redis sorted-set internals, ZooKeeper/etcd lease semantics.
- Class 17: token bucket edge cases, LRU concurrent correctness, async logger backpressure.

### PRINCIPAL_DEEPDIVE.md files

Good:
- The repeated format is helpful: scripts, follow-ups, pushback, L5 vs L7 deltas, drills, curveballs, red flags.

Needs improvement:
- The L5 vs L7 deltas are sometimes generic. They should be more concrete and tied to artifacts.

Fix:
- For every delta, show the exact difference:
  - L5 says: "Use Kafka for async processing."
  - L7 says: "Separate OTP and marketing topics because provider throttling and DLQ replay policies differ; choose partition key by recipient or tenant depending on ordering semantics; define duplicate-send idempotency key."

### GOLD_STANDARD_MOCK*.md files

Good:
- Best part of the repository when they are concrete.
- The payment, Google Docs, Ticketmaster, and matching-engine mocks are strong.

Needs improvement:
- Add rubrics, time-box versions, and "interviewer scorecard".
- Some transcripts are too smooth. Real interviews have interruptions, misunderstandings, and scope changes.

Fix:
- Add a "hostile interviewer" variant for 10 key mocks.
- Add "candidate recovers from mistake" sequences.
- Add "what I would draw on the board" ASCII or Mermaid diagram section after each transcript.

### RAPID_FIRE_QA.md files

Good:
- Quantity is excellent.
- Good for final-week recall.

Needs improvement:
- Some files are too large to be "rapid" without tags.
- Need difficulty labels and "must know vs optional".

Fix:
- Add tags: `[must]`, `[deep]`, `[curveball]`, `[company-specific]`.
- Add spaced repetition order: Day 1, Day 3, Day 7, day-before-loop.
- Add "dangerous half-truth" questions, e.g. "Is Kafka exactly once?" with a stricter answer.

### code/README.md and Main.java files

Good:
- All Java examples compile.
- Single-file nested-class style is practical for interview prep.

Needs improvement:
- Code lacks automated tests.
- Current demos are runnable examples, not interview-grade machine-coding harnesses.
- Some examples use `System.out.println` assertions rather than real validation.

Fix:
- Add `TEST_PLAN.md` or a small `TestMain.java` per code module.
- Add explicit invariants:
  - Parking lot: no spot double assignment, correct fit matrix, release idempotency.
  - BookMyShow: no double booking under concurrent holds.
  - LRU: capacity, update existing key, eviction order.
  - Logger: async queue overflow policy.
  - Calendar: recurrence expansion and conflict detection.
- Add "extension tasks" tied to code changes.

## Module-by-Module Review

### 01 System Design Fundamentals & Estimation

Good:
- Strong foundation for requirements, SLO/SLA/SLI, availability, estimation, queueing, tail latency.
- Rapid-fire file is broad and useful.

Strict fixes:
- Add a one-page `ESTIMATION_CHEATSHEET.md` with reusable constants.
- Add exercises where learners must detect bad math.
- Add more cost modeling: cloud egress, storage replication, cache memory cost, engineering operational cost.
- Add "what to say when you do not know a number" because real interviews reward bounded assumptions over fake precision.

### 02 Networking, Load Balancing, CDN & Protocols

Good:
- Broad coverage of TCP/TLS/QUIC/HTTP, DNS, L4/L7, CDN, gateway, mesh.

Strict fixes:
- Add a packet-level request walkthrough: browser to origin with DNS, TLS, CDN, LB, app, DB.
- Add failure labs: bad DNS TTL, CDN cache poisoning, TLS handshake latency, L7 retry storm.
- Add trade-off table for REST vs gRPC vs GraphQL vs WebSocket vs SSE using decision criteria.
- Add cost/security specifics for CDN and WAF.

### 03 Databases, Storage, Indexing, Replication & Sharding

Good:
- One of the strongest modules.
- `MECHANISM_INTERNALS.md` has real internals: B-tree, LSM, MVCC, WAL, quorum, Spanner.

Strict fixes:
- Add query-plan reading exercises.
- Add a "choose the datastore" decision matrix with anti-patterns.
- Add migration/backfill playbook: online schema change, dual-write, backfill, verification, cutover.
- Add more real operational incidents: vacuum bloat, hot partitions, index backfill killing prod.

### 04 Caching & Distributed Cache

Good:
- Useful patterns and stampede coverage.

Strict fixes:
- Add a formal consistency taxonomy: read-your-writes, monotonic reads, stale windows, invalidation latency.
- Add "cache is not database" failure drills.
- Add Redis cluster mechanics, eviction policy implications, hot-key mitigation, and local-cache coherence.
- Add a cache-cost calculator: memory, replication factor, hit ratio, origin QPS saved.

### 05 Distributed Systems Theory, Consensus & Consistency

Good:
- Necessary module for principal-level HLD.

Strict fixes:
- Security and migration coverage is thin.
- Add more applied examples. Theory should be tied to case studies: cart, inventory, locks, scheduler, ledger, collaborative docs.
- Add "when not to use consensus" because principal answers should avoid correctness theater.
- Add a CAP/PACELC correction section for common myths.

### 06 Messaging, Streaming & Kafka

Good:
- Strong domain coverage and useful for many designs.

Strict fixes:
- Add consumer-group rebalancing failure walkthrough.
- Add schema evolution exercises.
- Add end-to-end exactly-once-effect explanation with idempotent consumers and transactional outbox.
- Add cost model: partitions, retention, replication factor, broker disk/network.

### 07 HLD Foundational Case Studies

Good:
- Good set: ID generator, rate limiter, TinyURL, crawler, notification.
- Several mocks are useful.

Strict fixes:
- Lecture is too compressed for five systems.
- Add per-system minimum viable design and principal extension.
- Add migration/rollout sections. Foundational systems are often introduced into existing platforms.
- Add "what not to build" for each system.

### 08 Social, Video & Geo

Good:
- High-value systems: feed, chat, video, ride-hailing.

Strict fixes:
- Failure coverage is too light relative to the topic size.
- Add privacy/abuse/governance for chat, feed, and video.
- Add ranking/feed product architecture, not just backend fanout.
- Add geo-specific correctness: H3/S2 trade-offs, stale driver location, dispatch fairness, ETA model degradation.
- Add migration from polling to WebSocket for chat.

### 09 Search, Payments & Storage

Good:
- Payment mock is one of the best files in the repo.
- Ticketmaster and typeahead mocks are strong.

Strict fixes:
- Lecture should split payments into its own deeper unit or add a payments mechanism appendix.
- Add fraud/risk/compliance boundaries for payments.
- Add reconciliation dashboard examples.
- Add search relevance/ranking evaluation and A/B testing.
- Add data retention and deletion requirements for storage/sync.

### 10 Reliability, Observability, Scale & Security

Good:
- Very relevant to principal loops.
- Rapid-fire file is large and useful.

Strict fixes:
- Add `MECHANISM_INTERNALS.md`.
- Add concrete burn-rate alert formulas and example alert rules.
- Add incident review template with "action item quality bar".
- Add threat-model exercise with STRIDE or equivalent.
- Add cost/reliability trade-off drill: multi-region active-active vs active-passive vs backup/restore.

### 11 OOP, SOLID, Clean Code & UML

Good:
- Useful foundation for LLD.
- Good focus on GRASP and responsibility assignment.

Strict fixes:
- Add more bad-code refactoring exercises.
- Add unit-testing approach for LLD interviews.
- Add "UML under time pressure" examples: what to draw in 2 minutes vs 8 minutes.
- Avoid repeating Parking Lot too heavily because Class 15 already owns it.

### 12 Design Patterns I

Good:
- Clear and concise.

Critical gap:
- No `GOLD_STANDARD_MOCK.md`.

Strict fixes:
- Add mock.
- Add code exercises for all patterns, not just selected demos.
- Add anti-pattern examples where pattern usage makes design worse.
- Add "which pattern should I not name?" guidance. Pattern literacy must not become pattern theater.

### 13 Design Patterns II

Good:
- Behavioral patterns fit LLD interview prep well.

Strict fixes:
- Add richer mediator/visitor/template examples. These are often misunderstood.
- Add "strategy vs state" live refactor.
- Add tests showing observer memory leaks, command undo/redo correctness, and chain-of-responsibility ordering.

### 14 Concurrency & Multithreading LLD

Good:
- Mechanism internals are valuable.
- Java memory model/CAS material is important.

Strict fixes:
- Add security not needed, but add safety wording: data races, deadlock, starvation, ABA, publication.
- Add runnable race demos and failing tests, not only correct code.
- Add "explain happens-before on a whiteboard" script.
- Add structured comparison: synchronized, ReentrantLock, StampedLock, Atomic*, ConcurrentHashMap, BlockingQueue.

### 15 LLD Case Studies I

Good:
- Parking lot code compiles and demonstrates strategies/CAS.
- Mock is detailed.

Strict fixes:
- Lecture is short for three systems.
- The code mostly implements parking lot, with elevator minimal and no vending implementation. Either split code by system or state that code is parking-lot-first.
- Add tests/invariants.
- Add "interviewer changes requirement" drills: multi-entry gate, reserved spots, EV charging billing, elevator emergency mode, vending refunds.

### 16 LLD Case Studies II

Good:
- BookMyShow/Splitwise/game topics are high-yield.

Strict fixes:
- Cost/security/observability coverage is weak.
- BookMyShow needs a stronger concurrency proof with hold expiry, payment callback, and idempotency.
- Splitwise needs settlement simplification and precision/rounding rules.
- Game design needs turn rules, state transitions, and extensibility.
- Add separate mocks for Splitwise and game if this is meant to be complete.

### 17 LLD Case Studies III

Good:
- Rate limiter/LRU/logger/pubsub are useful machine-coding domains.

Strict fixes:
- Migration section is irrelevant for pure LLD but rollout/extension strategy is missing.
- Add tests for LRU, pub/sub delivery guarantees, logger backpressure.
- Add failure policies: queue full, subscriber slow, appenders failing, rate-limit store down.
- Add thread-safety contracts to every public class.

### 18 API Design, Frameworks & Machine Coding

Good:
- Correct module to tie REST/gRPC, DI, mini-frameworks, and coding rubric.

Strict fixes:
- Add one full machine-coding prompt with acceptance tests.
- Add API versioning and backwards compatibility.
- Add OpenAPI/gRPC IDL examples.
- Add error model section: validation error, auth error, rate limit, idempotency conflict, partial failure.

### 19 Principal Leadership, Trade-offs, ADRs & Behavioral

Good:
- Strong conceptual module.
- Mock transcript is polished and shows metrics, conflict, rollback, reflection.

Strict fixes:
- Add personalization template and anti-fabrication warning.
- Add multiple story archetypes:
  - migration,
  - incident,
  - conflict with senior leader,
  - mentored engineer,
  - technical strategy,
  - failed bet,
  - deprecation,
  - security/compliance incident.
- Add company-specific mapping:
  - Amazon leadership principles.
  - Meta-like impact/scope/execution.
  - Google-like leadership/googlyness/collaboration/general cognitive ability.
- Add "story cannot be used if..." filters: no personal ownership, no measurable result, no conflict, no learning.

### 20 HLD Case Studies IV

Good:
- Strong advanced set: collaborative editing, scheduler, object store.
- Google Docs mock is very strong.

Strict fixes:
- Add `MECHANISM_INTERNALS.md`.
- Collaborative editing needs test cases for OT/CRDT correctness.
- Scheduler needs leader election, lease expiry, retry semantics, misfire policy, and idempotency made testable.
- Object store needs erasure coding math, repair bandwidth, metadata hot spot mitigation, and read-after-write semantics.
- Split the lecture if the learner is expected to master all three.

### 21 HLD Case Studies V

Good:
- Matching engine and distributed locking are advanced and valuable.
- Redlock/fencing coverage is a good principal signal.

Strict fixes:
- Add `MECHANISM_INTERNALS.md`.
- Matching engine needs more market-specific correctness: order types, cancels, partial fills, self-trade prevention, replay, market data sequence gaps.
- Leaderboard needs anti-cheat, bot abuse, delayed writes, season resets, and approximate-rank correctness.
- Distributed lock needs concrete protected-resource examples where fencing is enforced.

### 22 LLD Case Studies IV

Good:
- Text editor, in-memory DB, file system are strong LLD prompts.
- Multiple mocks help.

Strict fixes:
- Security coverage is absent; for file system and DB, add permissions/authz even if scoped out.
- Add tests for TTL, eviction, undo/redo, command registry, filesystem tree invariants.
- Add complexity analysis for gap buffer vs rope vs piece table.
- Add persistence/WAL extension for in-memory DB.

### 23 LLD Case Studies V

Good:
- Calendar, card game, ATM are useful and varied.

Strict fixes:
- Calendar recurrence is difficult; add RFC 5545-like recurrence rules, timezone/DST examples, and conflict edge cases.
- ATM needs stronger financial correctness: ledger, dispense failure, reconciliation, audit log, idempotent retry.
- Card game needs fairness/security: shuffling proof, predictable RNG risk, cheating, deterministic tests.
- Add separate code tests for all three.

## Cross-Cutting Missing Topics

Add these as new appendices or integrate into existing modules:

1. AI/LLM-era system design.
   Principal loops increasingly include AI infrastructure, RAG, vector search, model serving, evaluation, safety, and cost. Add Class 24 or an appendix.

2. Product architecture.
   Current HLD is backend-heavy. Staff/principal interviews often expect product trade-offs: ranking quality, user trust, abuse, data freshness, experimentation.

3. Privacy, compliance, and data governance.
   Present but scattered. Add a canonical framework: data classification, retention, deletion, consent, audit, encryption, access controls.

4. Cost and FinOps.
   Principal engineers are expected to reason about cost. Add a reusable cost worksheet per HLD mock.

5. Migration and adoption.
   Many systems are greenfield. Principal work is often brownfield. Add "migrate from current system" to every major design.

6. Testing strategy.
   Add property tests, load tests, chaos tests, fault injection, contract tests, and correctness invariants.

7. Interview self-assessment.
   Add a scoring sheet after each module: clarity, structure, math, trade-offs, failure modes, depth, leadership signal, communication.

## Inch-by-Inch Improvement Plan

### Phase 1 — Fix promises and navigation

1. Fix README counts and wording.
2. Add missing Class 12 mock.
3. Add duration/type columns to `MOCKS_INDEX.md`.
4. Add canonical rows to `CURRICULUM_INDEX.md` for cost, security, migration, testing, AI/LLM.
5. Add a 2-week, 6-week, and 12-week study plan.

### Phase 2 — Make mocks interview-usable

1. Add scoring rubric to every mock.
2. Add 30/45/60-minute versions to top 15 mocks.
3. Add hostile-interviewer pushback variants.
4. Add "what to draw" diagrams after each mock.
5. Add "if you are running out of time, say this" sections.

### Phase 3 — Add deliberate practice

1. Add `FLAWED_TO_STRONG.md` for top modules.
2. Add graded exercises to every lecture.
3. Add answer outlines.
4. Add bad-math correction drills.
5. Add personal story templates for leadership.

### Phase 4 — Strengthen LLD code

1. Add tests or deterministic validation harnesses.
2. Add concurrency stress tests where relevant.
3. Add complexity and invariants to code READMEs.
4. Split multi-system code where current implementation only covers one system deeply.
5. Add extension tasks with expected design changes.

### Phase 5 — Add principal-level operating reality

1. Add migration sections to every major HLD case.
2. Add observability dashboards and alert examples.
3. Add cost worksheets.
4. Add security/privacy/compliance threat-model checkpoints.
5. Add incident and postmortem exercises.

## Top 20 Concrete Edits To Make First

1. Add `12_DesignPatterns_I_Creational_Structural/GOLD_STANDARD_MOCK.md`.
2. Correct `README.md` layer/count language.
3. Add mock rubrics to Classes 09, 20, 21 first.
4. Add `19_Principal_Leadership_Tradeoffs_ADRs_Behavioral/STORY_BANK_TEMPLATE.md`.
5. Add `10_Reliability_Observability_Scale_Security/MECHANISM_INTERNALS.md`.
6. Add `20_HLD_CaseStudies_IV_Collab_Scheduler_ObjectStore/MECHANISM_INTERNALS.md`.
7. Add `21_HLD_CaseStudies_V_Leaderboard_Exchange_DistLock/MECHANISM_INTERNALS.md`.
8. Add test harness for Class 17 LRU/rate limiter/logger/pubsub.
9. Add test harness for Class 16 BookMyShow seat booking.
10. Add one-page estimation cheat sheet in Class 01.
11. Add migration/backfill appendix to Class 03.
12. Add burn-rate alert examples to Class 10.
13. Add "bad answer to strong answer" for distributed locks.
14. Add "bad answer to strong answer" for payment exactly-once.
15. Add "bad answer to strong answer" for OT vs CRDT.
16. Add company-specific behavioral mapping in Class 19.
17. Add security/privacy canonical framework in Class 10.
18. Add AI/LLM system design appendix.
19. Add study plans to README.
20. Add tags to rapid-fire questions: `[must]`, `[deep]`, `[curveball]`.

## Final Strict Take

This repository has enough raw material to become an excellent principal/staff prep course, but it currently reads like a generated mega-pack in places: huge, impressive, occasionally excellent, but not always calibrated to the real interview room.

The next improvement should not be "add more content." The next improvement should be:
- make claims exact,
- make mocks scorable,
- add flawed-answer repair,
- add personal-story adaptation,
- add tests for code,
- add migration/cost/security operating reality,
- and teach what to cut under time pressure.

That will move it from "large knowledge base" to "interview training system."
