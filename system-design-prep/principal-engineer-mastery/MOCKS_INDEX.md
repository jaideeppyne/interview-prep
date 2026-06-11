# Gold-Standard Mock Index

All mock interview transcripts. Primary file per module is `GOLD_STANDARD_MOCK.md`; multi-system modules add suffixed files. Every mock should now be read with its appended calibration addendum: scoring rubric, 30/45/60-minute variants, cut/deepen guidance, and recovery notes.

Status labels:
- `Transcript + calibration`: full transcript plus rubric/time-box addendum.
- `New`: added during the HLD expansion to close frequent-prompt coverage gaps.

## Fundamentals & Theory

| Module | Mock file | System / topic | Type | Target duration | Read before | Status |
|--------|-----------|----------------|------|-----------------|-------------|--------|
| 01 | `GOLD_STANDARD_MOCK.md` | Twitter-scale fundamentals + framework | HLD foundation | 30-45 min | 01 lecture + internals | Transcript + calibration |
| 02 | `GOLD_STANDARD_MOCK.md` | Global news HTTPS TTFB + CDN | HLD deep dive | 45 min | 02 lecture + internals | Transcript + calibration |
| 03 | `GOLD_STANDARD_MOCK.md` | Instagram feed storage + hot shard | HLD storage | 45-60 min | 03 lecture + internals | Transcript + calibration |
| 04 | `GOLD_STANDARD_MOCK.md` | Distributed cache | HLD infra | 45 min | 04 lecture + internals | Transcript + calibration |
| 05 | `GOLD_STANDARD_MOCK.md` | Multi-region cart + inventory | HLD consistency | 45-60 min | 05 lecture + internals | Transcript + calibration |
| 06 | `GOLD_STANDARD_MOCK.md` | Kafka 1M events/s ingestion | HLD streaming | 45 min | 06 lecture + internals | Transcript + calibration |
| 10 | `GOLD_STANDARD_MOCK.md` | SLO/burn-rate + incident | Reliability / SRE | 45 min | 10 lecture + internals | Transcript + calibration |
| 14 | `GOLD_STANDARD_MOCK.md` | Debug concurrent cache | LLD concurrency | 45 min | 14 lecture + internals | Transcript + calibration |

## HLD Case Studies

| Module | Mock file | System / topic | Type | Target duration | Read before | Status |
|--------|-----------|----------------|------|-----------------|-------------|--------|
| 07 | `GOLD_STANDARD_MOCK.md` | Distributed rate limiter | HLD infra | 45 min | 07 lecture | Transcript + calibration |
| 07 | `GOLD_STANDARD_MOCK_TINYURL.md` | URL shortener | HLD foundational | 30-45 min | 07 lecture | Transcript + calibration |
| 07 | `GOLD_STANDARD_MOCK_NOTIFICATION.md` | Multi-channel notifications | HLD workflow | 45 min | 07 lecture + 06 streaming | Transcript + calibration |
| 07 | `GOLD_STANDARD_MOCK_CRAWLER.md` | Web crawler at scale | HLD web-scale | 45-60 min | 07 lecture + 02 networking | Transcript + calibration |
| 08 | `GOLD_STANDARD_MOCK.md` | Twitter news feed | HLD social | 45-60 min | 08 lecture + 03 storage | Transcript + calibration |
| 08 | `GOLD_STANDARD_MOCK_CHAT.md` | WhatsApp-scale chat | HLD realtime | 45-60 min | 08 lecture + 02 networking | Transcript + calibration |
| 08 | `GOLD_STANDARD_MOCK_VIDEO.md` | YouTube ingest pipeline | HLD media | 45-60 min | 08 lecture + 06 streaming | Transcript + calibration |
| 09 | `GOLD_STANDARD_MOCK.md` | Payment system | HLD correctness | 60 min | 09 lecture + 03 storage | Transcript + calibration |
| 09 | `GOLD_STANDARD_MOCK_TICKETMASTER.md` | Concert ticketing | HLD concurrency | 45-60 min | 09 lecture + 05 consistency | Transcript + calibration |
| 09 | `GOLD_STANDARD_MOCK_SEARCH.md` | Typeahead search | HLD search | 45 min | 09 lecture + 03 storage | Transcript + calibration |
| 20 | `GOLD_STANDARD_MOCK.md` | Collaborative editing (OT) | HLD collaboration | 60 min | 20 lecture + internals | Transcript + calibration |
| 20 | `GOLD_STANDARD_MOCK_SCHEDULER.md` | Distributed job scheduler | HLD scheduling | 45-60 min | 20 lecture + 05 consensus | Transcript + calibration |
| 20 | `GOLD_STANDARD_MOCK_OBJECT_STORE.md` | S3-class object store | HLD storage infra | 60 min | 20 lecture + internals | Transcript + calibration |
| 21 | `GOLD_STANDARD_MOCK.md` | Stock matching engine | HLD low-latency | 60 min | 21 lecture + internals | Transcript + calibration |
| 21 | `GOLD_STANDARD_MOCK_LEADERBOARD.md` | Real-time leaderboard | HLD ranking | 45 min | 21 lecture | Transcript + calibration |
| 21 | `GOLD_STANDARD_MOCK_DIST_LOCK.md` | Distributed locking + fencing | HLD coordination | 45 min | 21 lecture + 05 consensus | Transcript + calibration |
| 25 | `GOLD_STANDARD_MOCK.md` | E-commerce checkout + inventory reservation | HLD commerce correctness | 45-60 min | 25 lecture + 09 payments | New |
| 25 | `GOLD_STANDARD_MOCK_BOOKING.md` | Hotel / flight booking | HLD booking correctness | 45-60 min | 25 lecture + 05 consistency | New |
| 25 | `GOLD_STANDARD_MOCK_FOOD_DELIVERY.md` | Food delivery / dispatch | HLD logistics | 45 min | 25 lecture + 08 geo | New |
| 26 | `GOLD_STANDARD_MOCK.md` | Metrics / monitoring system | HLD observability | 45-60 min | 26 lecture + internals | New |
| 26 | `GOLD_STANDARD_MOCK_FEATURE_FLAGS.md` | Feature flags / dynamic config | HLD control plane | 45 min | 26 lecture | New |
| 26 | `GOLD_STANDARD_MOCK_CICD.md` | CI/CD build pipeline | HLD developer platform | 45 min | 26 lecture | New |
| 27 | `GOLD_STANDARD_MOCK.md` | Zoom / video conferencing | HLD realtime media | 45-60 min | 27 lecture + internals | New |
| 27 | `GOLD_STANDARD_MOCK_LIVE_STREAMING.md` | Twitch / live streaming | HLD live media | 45 min | 27 lecture + 02 CDN | New |
| 27 | `GOLD_STANDARD_MOCK_PRESENCE_REACTIONS.md` | Presence, comments, likes, reactions | HLD social infrastructure | 45 min | 27 lecture + 08 social | New |
| 28 | `GOLD_STANDARD_MOCK.md` | Recommendation system | HLD ranking/data product | 45-60 min | 28 lecture + internals | New |
| 28 | `GOLD_STANDARD_MOCK_EXPERIMENTATION.md` | A/B experimentation platform | HLD data platform | 45 min | 28 lecture | New |
| 28 | `GOLD_STANDARD_MOCK_FRAUD.md` | Real-time fraud detection | HLD risk/correctness | 45-60 min | 28 lecture + 09 payments | New |

## LLD Case Studies

| Module | Mock file | System / topic | Type | Target duration | Read before | Status |
|--------|-----------|----------------|------|-----------------|-------------|--------|
| 11 | `GOLD_STANDARD_MOCK.md` | Parking Lot (GRASP/SOLID) | LLD/OOD foundation | 45 min | 11 lecture | Transcript + calibration |
| 12 | `GOLD_STANDARD_MOCK.md` | Plugin-based notification rendering library | LLD patterns | 45 min | 12 lecture + code | New |
| 13 | `GOLD_STANDARD_MOCK.md` | Extensible checkout (behavioral) | LLD patterns | 45 min | 13 lecture + code | Transcript + calibration |
| 15 | `GOLD_STANDARD_MOCK.md` | Parking Lot concurrency | LLD case | 45 min | 15 lecture + code | Transcript + calibration |
| 16 | `GOLD_STANDARD_MOCK.md` | BookMyShow seat booking | LLD case | 45 min | 16 lecture + code | Transcript + calibration |
| 17 | `GOLD_STANDARD_MOCK.md` | Distributed rate limiter (45 min) | LLD/library | 45 min | 17 lecture + code | Transcript + calibration |
| 18 | `GOLD_STANDARD_MOCK.md` | Library loan REST API | API / machine coding | 45 min | 18 lecture + code | Transcript + calibration |
| 22 | `GOLD_STANDARD_MOCK.md` | In-memory KV store (embedded) | LLD storage | 45 min | 22 lecture + code | Transcript + calibration |
| 22 | `GOLD_STANDARD_MOCK_TEXT_EDITOR.md` | Text editor undo/redo | LLD editor | 45 min | 22 lecture + code | Transcript + calibration |
| 22 | `GOLD_STANDARD_MOCK_FILESYSTEM.md` | Composite file system | LLD filesystem | 45 min | 22 lecture + code | Transcript + calibration |
| 23 | `GOLD_STANDARD_MOCK.md` | Calendar + recurrence | LLD calendar | 45 min | 23 lecture + code | Transcript + calibration |
| 23 | `GOLD_STANDARD_MOCK_CARD_GAME.md` | Card game engine | LLD game | 45 min | 23 lecture + code | Transcript + calibration |
| 23 | `GOLD_STANDARD_MOCK_ATM.md` | ATM state machine + WAL | LLD correctness | 45 min | 23 lecture + code | Transcript + calibration |

## Leadership

| Module | Mock file | Topic | Type | Target duration | Read before | Status |
|--------|-----------|-------|------|-----------------|-------------|--------|
| 19 | `GOLD_STANDARD_MOCK.md` | Major technical trade-off (STAR) | Behavioral / leadership | 30-45 min | 19 lecture + story template | Transcript + calibration |

**Total: 50 mock transcripts** across 27 core modules.

## Mock Selection Rules

1. If the interview is in less than 2 weeks, do not attempt all mocks. Pick one storage/correctness mock, one realtime/mock, one reliability mock, one LLD mock, and one leadership mock.
2. If you cannot answer a mock in 45 minutes, use the 30-minute variant first. Principal signal comes from prioritization, not saying everything.
3. After every mock, score yourself on: framing, math, API/data model, trade-off, failure mode, operability, cost/security, and response to pushback.
4. If you used a memorized sentence, rewrite it in your own words and tie it to a real system you have touched.
