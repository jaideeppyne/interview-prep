# Question → Pattern Map — 140+ Interview Questions, Each With a Direct or Composable Answer

> **The coverage guarantee:** every question below is either **covered directly** by a course class (column 3) or **composable** from the pattern playbooks (column 2 — `P#` = [`HLD_PATTERNS.md`](HLD_PATTERNS.md), `L#` = [`LLD_PATTERNS.md`](LLD_PATTERNS.md)). If an interviewer asks something not on this list, extract its trigger cues and compose anyway — that's what the playbooks are for.
>
> ★ = asked constantly. 🇮🇳 = especially common at Indian product companies (Flipkart, Swiggy, PhonePe, Razorpay, Zomato, Ola, Paytm, CRED, Zerodha, Dream11, Hotstar, Meesho).

---

## A. HLD — Foundational / building blocks

| Question | Pattern composition | Course home |
|---|---|---|
| ★ Design a URL shortener (TinyURL/Bitly) | P0+P1+P26+P6-lite | 07 (lecture + gold mock) |
| ★ Design a rate limiter | P0+P3; L8 distributed via Redis+Lua | 07, 17 (LLD twin), gold mock |
| ★ Design Pastebin | P6+P1+P26 | 07 |
| ★ Design a web crawler | P4+P22+P3 (politeness=per-host L8) + Bloom dedup | 07 (+ crawler mock) |
| ★ Design a notification system | P8+P13+P14+L14 dedup + provider failover (P27-lite) | 07 (+ notification mock) |
| ★ Design a distributed unique-ID generator | P26 | 07 |
| ★ Design a distributed cache (Redis-class) | P1+P3+P24-lite; internals in 04 | 04 (lecture + mock + internals) |
| ★ Design a distributed message queue (design Kafka) | P5+P17+P23; internals in 06 | 06 (lecture + internals) |
| Design a distributed KV store (DynamoDB-class) | P5(LSM)+P24+P25+P26 + quorums (Class 05) | 03+05 compose; gap noted in review → add mock |
| Design a blob/object store (S3) | P6+P23(master leases)+erasure-coding math | 20 (lecture + object-store mock) |
| Design a distributed file system (GFS/HDFS) | P6+P23+P17(chunk leases) | 20 (object store §; GFS model) |
| Design a CDN | P1(edge tiers)+P3+P24 | 02 (CDN deep dive) |
| Design DNS | P1(TTL hierarchy)+P24(anycast) | 02 |
| Design an API gateway | P27+L8+P25 + authn/z | 02, 18 |
| Design a distributed scheduler / cron service | P22+P23+L14 | 20 (lecture + scheduler mock) |
| Design a distributed lock service | P23 (the whole pattern) | 21 (lecture + dist-lock mock), 05 |
| Design a task queue (Celery/SQS) | P4+P22+L9 at scale | 06+20 compose |
| Design a metrics/monitoring platform (Datadog/Prometheus) | P4+P18+P19+P6(cold tier)+P25 | 26 mock (CI/CD & observability) + 10; compose |
| Design a logging pipeline (ELK) | P4+P20(log search)+P6 | 06+09 compose |
| Design a feature-flag system | P5(config log)+P1(edge eval)+P27 | 26 (feature-flags mock) |
| Design an A/B experimentation platform | P18+P19 + assignment hashing (L19) | 28 (experimentation mock) |
| Design a distributed tracing system | P4+P18 + sampling | 10 (observability) + compose |
| Design a CI/CD system | P22(DAG)+P13+P27 | 26 (CI/CD mock) |
| Design a webhook delivery platform | P4+L14+P13(retries+DLQ)+HMAC signing | 18+06 compose |
| Design a key-rotation/secrets manager | P23+P25(strong)+audit (P5) | 10 (security) + compose |

## B. HLD — Social / feed / media

| Question | Pattern composition | Course home |
|---|---|---|
| ★ Design Twitter/X (feed) | P0+P8+P2+P3+P1+P26 | 08 (lecture + feed gold mock), 01 mock |
| ★ Design Instagram | Twitter + P6(media)+P7-lite | 08 (exercise + compose) |
| ★ Design Facebook News Feed (ranked) | P8+P2 + two-stage ranking funnel (P20's funnel idea) | 08 |
| ★ Design WhatsApp / chat | P16+P17+P4(ingest)+P25 + E2EE notes | 08 (lecture + chat mock) |
| ★ Design Slack (channels, huge orgs) | P16+P8(push/pull flip at channel size)+P20(search) | 08 (Q&A + compose) |
| ★ Design YouTube | P6+P3+P18(views)+transcode DAG+ABR/CDN | 08 (lecture + video mock) |
| ★ Design Netflix | YouTube minus UGC + pre-position (Open Connect) | 08 |
| 🇮🇳 ★ Design Hotstar live streaming (50M concurrent) | P6+P3(the match IS the hot key)+P11+P16/edge-pull+P27 | 27 (live-streaming mock) |
| Design live comments / reactions at scale | P16+P18(aggregate reactions)+P8 | 27 (presence/reactions mock) |
| Design Stories (24h ephemeral) | P8+P6+L15(TTL at scale) | 08 exercise + compose |
| Design typeahead/autocomplete | P21+P3 | 09 (lecture + search mock §) |
| ★ Design search (Google/Twitter/e-commerce) | P20+P21+P1+two-stage rank | 09 (lecture + search mock) |
| Design a news aggregator (Google News) | P4+P8+P20+dedup (SimHash) | 07(crawler)+08(feed) compose |
| Design Reddit (posts, votes, ranking) | P8+P18(vote counts)+P3(hot post) | 08+09 compose |
| Design online presence / last-seen | P16+P25(eventual)+L15 | 27 (presence mock), 08 |
| Design Discord voice+text | P16+P17+media relay (SFU notes) | 08+27 compose |
| Design a collaborative editor (Google Docs) | P17+P16+P5+OT-vs-CRDT | 20 (lecture + collab mock) |
| Design Google Sheets collab | Docs + cell-grid recalc DAG | 20 (noted as variant; compose) |
| Design Zoom/video conferencing | P16+SFU/MCU topology+P24 | 27 compose (media §) |

## C. HLD — Commerce / booking / money 🇮🇳-heavy

| Question | Pattern composition | Course home |
|---|---|---|
| ★ Design a payment system | P12+P13+P14+P17+P25 | 09 (lecture + payment gold mock) |
| 🇮🇳 ★ Design UPI / PhonePe / Paytm | P12+P13(NPCI rails)+P17+P24(residency)+P27(bank isolation) | 09 + recipe in HLD_PATTERNS; compose |
| 🇮🇳 ★ Design a wallet/ledger service | P12(ledger core)+P17(per-account) | 09 (payments) compose |
| ★ Design Ticketmaster / BookMyShow | P9+P10+P11+P12+P3 | 09 (lecture + Ticketmaster mock), 16 (LLD twin) |
| 🇮🇳 ★ Design IRCTC (tatkal) | P11(defining)+P9+P10+P12+P3(one train) | recipe in HLD_PATTERNS + 09 compose |
| 🇮🇳 ★ Design Flipkart flash sale / Big Billion Day | P11+P9+P3+P1(browse eventual)+P25 | 25 (commerce mocks) + recipes |
| ★ Design an e-commerce platform (Amazon) | P25(browse vs checkout)+P9+P13+P20(search)+P1 | 25 + 09 compose |
| Design a hotel booking system (Booking.com/Airbnb) | P9+P10+P17(per-room)+P20(search)+P24 | 25 (booking mock) |
| 🇮🇳 ★ Design Swiggy/Zomato/DoorDash | P15+P13+P16+P12+P3+P11 | 25 (food-delivery mock) + recipe |
| Design a cart service | P10(cart holds)+P25(session vs durable)+CRDT notes | 05 (mock) + 25 |
| Design inventory management at scale | P9+P14+P18(forecast analytics) | 25+09 compose |
| 🇮🇳 Design Zerodha / stock broker | P17(order ordering)+P12+P16(ticks)+P22(settlement) | 21 (exchange mock adjacent) + compose |
| ★ Design a stock exchange / matching engine | P17(single-writer determinism)+P5(event-sourced)+P16(market data) | 21 (lecture + exchange gold mock) |
| 🇮🇳 Design Dream11 / fantasy sports | P11(contest join herd)+P18(live scoring)+P19(leaderboards)+P12 | 21(leaderboard)+25 compose |
| Design surge pricing | P15(per-cell supply/demand)+P18 | 08 (Uber §) |
| Design a coupon/promotion service | L10(rule registry)+P9(redemption caps)+L14 | 18 (rules engine) + compose |
| Design subscription billing (Stripe Billing) | P22(dunning)+P12+P13 | 09+20 compose |
| Design fraud detection (transactions) | P4+P18(features)+P19+ML scoring notes+P25 | 28 (fraud mock) |

## D. HLD — Geo / mobility / realtime

| Question | Pattern composition | Course home |
|---|---|---|
| ★ Design Uber/Ola | P15+P13(trip saga)+P16+P17(trip state)+P3(hot cells) | 08 (lecture; matching §) |
| ★ Design "find nearby" (Yelp/places) | P15+P1 | 08 |
| Design Google Maps (routing/ETA/traffic) | P15+P4(probe ingest)+P18(traffic)+precomputed routing tiles | 08 (ETA notes) + compose |
| Design live location sharing | P16+P15+L15 | 08 compose |
| 🇮🇳 Design Rapido/bike-taxi or Porter/logistics | Uber recipe with capacity/route variants | 08+25 compose |
| Design a food-courier dispatch optimizer | P15+batched window matching+P18 | 08 (noted), 25 |
| Design geofencing/alerting | P15+P16+P22 | compose |
| Design a multiplayer game backend | P16+P17(authoritative state)+P19+tick loops | 08+21 compose |
| ★ Design a leaderboard (gaming, real-time) | P19+P3+P18 | 21 (lecture + leaderboard mock) |

## E. HLD — Data / infra / analytics

| Question | Pattern composition | Course home |
|---|---|---|
| ★ Design ad click aggregation (billing-grade) | P4+P18+L14(dedup)+lambda reconciliation | 09 (lecture §F) |
| Design top-K trending (hashtags/products) | P19+P18 | 09+21 compose |
| Design a counting service (likes/views) | P18+P3(hot counter) | 08+09 |
| Design a recommendation system (architecture round) | P4(events)+P18(features)+two-stage funnel(P20's shape)+P1(serve) | 28 (ranking/fraud module) + compose |
| Design a data pipeline / ETL platform | P4+P5+P22(orchestration) | 06+20 compose |
| Design CDC replication (DB→warehouse) | P14+P5 | 03+06 |
| Design a time-series database | P4(LSM)+P18(rollups)+P6(cold) | 03 internals + compose |
| Design distributed counters (global, accurate-ish) | P18+CRDT G-counter (Class 05)+P25 | 05+09 |
| Design web analytics (Google Analytics) | P4+P18+P19+P6 | 09 §F + compose |
| Design an online code judge (LeetCode) | P22(job exec)+P27(sandbox cells)+L9 | 20(scheduler)+26 compose |
| Design a URL/content moderation pipeline | P4+P13+ML scoring+human-review queue (L9) | 28 compose |
| Design an ML feature store | P5(derived views)+P1(online serve)+P18(batch/stream parity) | 24 (AI/LLM appendix) + compose |
| Design an LLM-app serving layer (RAG, rate limits, caching) | P1(semantic cache)+L8+P4+P19(token budgets) | 24 (AI/LLM appendix) |

## F. LLD / machine coding — classics 🇮🇳 machine-coding round staples

| Question | Pattern composition | Course home |
|---|---|---|
| ★ Design a parking lot | L1+L3+L11+L12+L13 | 15 (lecture + gold mock + code) |
| ★ Design an elevator system | L4+L3(dispatch)+SCAN/LOOK+L13 | 15 |
| ★ Design a vending machine | L4+L1+L3(payment) | 15, 13 (state demo) |
| ★ Design BookMyShow (LLD) | L1+L2+L14+L6+L13 | 16 (lecture + gold mock + code) |
| ★ Design Splitwise | L3+L12+L18+L14 | 16 (lecture + runnable code) |
| ★ Design chess / tic-tac-toe / snake-&-ladder | polymorphic pieces+L4+L5+L3(AI) | 16 + your chess_lld_java reference |
| ★ Design an LRU/LFU cache | L7+L13 | 17 (lecture + code; LFU drill) |
| ★ Design a rate limiter (LLD) | L8+L15+L3 | 17 (lecture + code + mock) |
| ★ Design a logger framework | L9+L10+L3+L6 | 17 |
| ★ Design an in-memory pub/sub | L6+L9+L10 | 17 |
| ★ Design a KV store with TTL/transactions | L10+L15+L7+L5 | 22 (lecture + gold mock + code) |
| ★ Design a text editor (undo/redo) | L5+buffer-structure choice+L12 | 22 |
| ★ Design an in-memory file system | L16+L11+path resolution | 22 |
| ★ Design a meeting scheduler / calendar | L17+L1(room race)+RRULE expansion | 23 (lecture + gold mock + code) |
| ★ Design an ATM | L4+L1(debit-dispense atomicity)+greedy dispenser | 23 |
| ★ Design a deck of cards / poker game | L19+L3(hand eval)+L4 | 23 |
| 🇮🇳 ★ Design a library management system | L11(Book vs Copy)+L1+L4+L17 | recipe in LLD_PATTERNS; compose from 15/16 |
| 🇮🇳 ★ Design a cab-booking LLD (mini-Uber) | L1(driver assign)+L4(trip)+L3(matching strategy)+L6 | compose 15+16 + P15 notes |
| 🇮🇳 Design a food-ordering LLD (mini-Swiggy) | L4(order)+L3(pricing)+L6(status events)+L14 | compose 16+18 |
| Design a task scheduler (LLD) | L5+min-heap/L17+L2(leases)+L14 | recipe in LLD_PATTERNS; 20 HLD twin |
| Design a notification dispatcher (LLD) | L9+L10+L3+L14 | 17+07 compose |
| Design an online auction system | L1(bid CAS)+L4(auction lifecycle)+L6(outbid events)+L2(close timer) | recipe; compose 16+21 |
| Design a hotel-management LLD | L11+L1+L4+L17 | compose 23(calendar)+16(booking) |
| Design an inventory/warehouse LLD | L1+L11+L4+L14 | compose 15+16 |
| Design a snake game / 2048 / minesweeper | L4+L11+board model | compose 16 |
| Design a traffic-light controller | L4+timers (L17-lite) | compose 15 (state machines) |
| Design a coffee/beverage machine | L4+L3(recipes)+L1(ingredient inventory) | compose 15 |
| Design a wallet (LLD) | L12(Money)+L14+L5(txn log = mini-ledger) | compose 16+09 |
| Design Stack Overflow / forum (LLD) | L11(domain model)+L6(events)+L3(reputation rules) | compose 11+13 patterns |
| Design a chat app (LLD) | L6+L9+L4(message states)+L14 | compose 17 pub/sub + 08 HLD |
| Design a URL shortener (LLD flavor) | L10+L1(uniqueness)+P26 | 07 + compose |
| Design a config-management library | L20+L10+L12 | 18 |
| Design a dependency-injection container | L10+graph resolution+cycle detection | 18 (lecture + runnable DI container) |
| Design a feature-flag SDK (LLD) | L10+L3+L15(cache TTL) | 18+26 compose |
| Design a connection pool | L7-lite(idle DLL)+L13+L15(idle reaping)+L20 | 14 (concurrency) + compose |
| Design a thread-safe bounded blocking queue | L13+conditions (the classic) | 14 (lecture exercise — promote to code) |
| Design a producer-consumer pipeline | L9+L13 | 14 (runnable demo) |
| Design a browser-history / undo stack | L5+L7(capped DLL) | 22 compose |
| Design a versioned key-value store | L5(ops log)+snapshot+L15 | 22 compose |
| Design an expression evaluator / calculator | L16(expression tree)+interpreter notes | 22 compose (Composite) |

## G. Behavioral / leadership (the third loop dimension)

| Question | Where |
|---|---|
| ★ Hardest technical trade-off; disagree with leadership; failed project; influence without authority; mentoring; migration war story; "why principal not EM" | 19 (lecture + deep-dive + mock + story bank) |
| ADR/RFC writing; build-vs-buy; tech-debt strategy; deprecations | 19 + COST_SECURITY_MIGRATION_CHECKLIST.md |

---

## How to use this map in the last week before your loop

1. **Tier the list:** ★ rows are near-certain; do their course homes end-to-end (lecture → mock → deep-dive → rapid-fire).
2. **For every non-★ row, rehearse only the composition** — say the pattern sentence out loud: *"Swiggy is geo-matching plus an order saga plus live tracking push plus the payment trifecta; let me start with the matching tier."* That opening sentence, derived from this map, is 80% of the first impression.
3. **Self-test:** pick any random product (the interviewer will). Write its trigger cues, fire patterns, sketch in 5 minutes. If you can't, the gap is in pattern recall — drill the playbooks, not more case studies.
