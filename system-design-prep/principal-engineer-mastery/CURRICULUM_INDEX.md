# Curriculum Index — Cross-Module Reference

Quick lookup for topics that appear in multiple modules. **Canonical home** is listed first; other modules link or review only.

| Topic | Canonical module | Also appears in |
|-------|------------------|-----------------|
| Latency / availability math | [01 — MECHANISM_INTERNALS](01_SystemDesign_Fundamentals_And_Estimation/MECHANISM_INTERNALS.md) | All HLD modules |
| CAP / PACELC / quorum | [05 — Distributed Systems](05_Distributed_Systems_Theory_Consensus_Consistency/LECTURE.md) | 01 RAPID_FIRE (cross-ref), 03 |
| Caching patterns / stampede | [04 — Caching](04_Caching_And_Distributed_Cache/LECTURE.md) | 01 RAPID_FIRE (cross-ref), 07 |
| Token bucket / rate limiting | [07 — Foundational HLD](07_HLD_CaseStudies_I_Foundational/LECTURE.md) | 17 code, 10 |
| Fan-out hybrid | [08 — Social/Video/Geo](08_HLD_CaseStudies_II_Social_Video_Geo/LECTURE.md) | 07 notifications |
| Payment idempotency / exactly-once effect | [09 — Payments](09_HLD_CaseStudies_III_Search_Payments_Storage/GOLD_STANDARD_MOCK.md) | 16, 18 |
| SLO / burn-rate / incident | [10 — Reliability](10_Reliability_Observability_Scale_Security/GOLD_STANDARD_MOCK.md) | 01 |
| SOLID / GRASP / LLD method | [11 — OOP/SOLID](11_OOP_SOLID_CleanCode_UML/PRINCIPAL_DEEPDIVE.md) | 12–18 |
| Decorator vs Proxy vs Adapter | [12 — Patterns I](12_DesignPatterns_I_Creational_Structural/PRINCIPAL_DEEPDIVE.md) | 11, 13 |
| Strategy vs State | [13 — Patterns II](13_DesignPatterns_II_Behavioral/PRINCIPAL_DEEPDIVE.md) | 15, 16, 17 |
| Concurrency / JMM / CAS | [14 — Concurrency](14_Concurrency_Multithreading_LLD/MECHANISM_INTERNALS.md) | 15, 16, 17 |
| Parking lot CAS | [15 — LLD I](15_LLD_CaseStudies_I_ParkingLot_Elevator_VendingMachine/code/Main.java) | 11 GOLD_STANDARD |
| BookMyShow seat hold | [16 — LLD II](16_LLD_CaseStudies_II_Games_Splitwise_BookMyShow/GOLD_STANDARD_MOCK.md) | 16 code |
| ADRs / behavioral / leadership | [19 — Capstone](19_Principal_Leadership_Tradeoffs_ADRs_Behavioral/PRINCIPAL_DEEPDIVE.md) | — |
| Cost / TCO / FinOps | [19 — Capstone](19_Principal_Leadership_Tradeoffs_ADRs_Behavioral/LECTURE.md) | 01 estimation, 10 reliability, all HLD mocks |
| Security / privacy / compliance | [10 — Reliability/Security](10_Reliability_Observability_Scale_Security/LECTURE.md) | 02 edge security, 09 payments, 18 API design |
| Migration / rollout / rollback | [19 — Capstone](19_Principal_Leadership_Tradeoffs_ADRs_Behavioral/GOLD_STANDARD_MOCK.md) | 03 storage migration, 10 reliability, all HLD case studies |
| Cross-cutting cost/security/migration checklist | [Root checklist](COST_SECURITY_MIGRATION_CHECKLIST.md) | All HLD mocks; LLD with data, money, persistence, concurrency |
| Interview self-assessment | [Root scorecard](INTERVIEW_SCORECARD.md) | Use after every timed mock |
| Burn-rate alerting / SLO math | [10 — MECHANISM_INTERNALS](10_Reliability_Observability_Scale_Security/MECHANISM_INTERNALS.md) | 01 availability math |
| OT / CRDT internals | [20 — MECHANISM_INTERNALS](20_HLD_CaseStudies_IV_Collab_Scheduler_ObjectStore/MECHANISM_INTERNALS.md) | 05 CRDTs, 20 collaborative-editing mock |
| Matching engine / distributed-lock internals | [21 — MECHANISM_INTERNALS](21_HLD_CaseStudies_V_Leaderboard_Exchange_DistLock/MECHANISM_INTERNALS.md) | 05 consensus, 14 concurrency |
| E-commerce checkout / inventory reservation | [25 — Commerce](25_HLD_CaseStudies_VI_Commerce_Booking_Marketplace/LECTURE.md) | 09 payments, 03 transactions |
| Booking / supplier hold / travel inventory | [25 — Booking mock](25_HLD_CaseStudies_VI_Commerce_Booking_Marketplace/GOLD_STANDARD_MOCK_BOOKING.md) | 09 Ticketmaster, 05 consistency |
| Food delivery / dispatch | [25 — Food delivery mock](25_HLD_CaseStudies_VI_Commerce_Booking_Marketplace/GOLD_STANDARD_MOCK_FOOD_DELIVERY.md) | 08 geo/ride-hailing |
| Metrics / logging / tracing platform | [26 — Developer Platform](26_HLD_CaseStudies_VII_Developer_Platform_Observability/LECTURE.md) | 10 observability |
| Feature flags / dynamic config | [26 — Feature flags mock](26_HLD_CaseStudies_VII_Developer_Platform_Observability/GOLD_STANDARD_MOCK_FEATURE_FLAGS.md) | 10 rollout, 19 migrations |
| CI/CD / build pipeline | [26 — CI/CD mock](26_HLD_CaseStudies_VII_Developer_Platform_Observability/GOLD_STANDARD_MOCK_CICD.md) | 19 ADRs, 10 reliability |
| Video conferencing / SFU / WebRTC | [27 — Realtime Media](27_HLD_CaseStudies_VIII_Realtime_Media_Collaboration/GOLD_STANDARD_MOCK.md) | 02 protocols, 08 video |
| Live streaming / Twitch | [27 — Live streaming mock](27_HLD_CaseStudies_VIII_Realtime_Media_Collaboration/GOLD_STANDARD_MOCK_LIVE_STREAMING.md) | 08 video, 02 CDN |
| Presence / reactions / comments | [27 — Presence & reactions mock](27_HLD_CaseStudies_VIII_Realtime_Media_Collaboration/GOLD_STANDARD_MOCK_PRESENCE_REACTIONS.md) | 08 social/feed |
| Recommendations / ranking | [28 — Recommendations mock](28_HLD_CaseStudies_IX_Data_Product_Ranking_Fraud/GOLD_STANDARD_MOCK.md) | 08 feed, 24 AI appendix |
| Experimentation / A/B platform | [28 — Experimentation mock](28_HLD_CaseStudies_IX_Data_Product_Ranking_Fraud/GOLD_STANDARD_MOCK_EXPERIMENTATION.md) | 26 feature flags |
| Feature store / training-serving skew | [28 — MECHANISM_INTERNALS](28_HLD_CaseStudies_IX_Data_Product_Ranking_Fraud/MECHANISM_INTERNALS.md) | 24 AI appendix |
| Fraud / risk detection | [28 — Fraud mock](28_HLD_CaseStudies_IX_Data_Product_Ranking_Fraud/GOLD_STANDARD_MOCK_FRAUD.md) | 09 payments, 25 commerce |
| LLD test strategy / invariants | [18 — API/Machine Coding](18_API_Design_Frameworks_MachineCoding/LECTURE.md) | code `TEST_PLAN.md` files in 12-18, 22-23 |
| Flawed-answer repair | `FLAWED_TO_STRONG.md` in key modules | 01, 03, 05, 07, 09, 10, 14, 15, 19, 20, 21 |
| AI / LLM-era system design | [24 — AI/LLM Appendix](24_AI_LLM_SystemDesign_Appendix/LECTURE.md) | 03 vector storage, 06 streaming, 10 reliability |

## Mock transcripts

Full list of all 50 gold-standard mocks: [`MOCKS_INDEX.md`](MOCKS_INDEX.md).

## Study order (recommended)

1. **Foundation:** 01 → 02 → 03 → 04 → 05 → 06
2. **Parallel tracks:** one HLD case study (07–10, 20–21, 25–28) + one LLD module (11–18, 22–23) per week
3. **Capstone:** 19 (after completing at least 10 content modules)
4. **AI/LLM appendix:** 24, after 03, 06, and 10 if your target loop includes modern AI product/platform design.

## Doc-type priority before interviews

1. `GOLD_STANDARD_MOCK.md` (if present)
2. `PRINCIPAL_DEEPDIVE.md`
3. `MECHANISM_INTERNALS.md` (if present)
4. `FLAWED_TO_STRONG.md` (if present; use this for recovery practice)
5. `RAPID_FIRE_QA.md` (delta questions only)
6. `LECTURE.md` (skim once for gaps)
