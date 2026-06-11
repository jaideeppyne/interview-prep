# Principal/Staff Deep-Dive: Search, Payments, Storage & Aggregation

> ELITE interview-only material. One level above standard HLD prep. Assumes you already know the textbook answer for each system; this is about the second and third move, the correctness traps, and the L7 framing that separates "good design" from "I have shipped this and here is where it breaks."

---

## The 60-Second Whiteboard Script (per system)

Use these as openers. Each names the **signature problem** out loud in the first 60 seconds — that single act signals seniority more than any box-drawing.

**Typeahead / Autocomplete.** "This is a read-amplified, write-batched system. 99.9% of traffic is lookups returning top-K completions in <100ms p99 per keystroke; updates are async and aggregated. The signature problem is **top-K-per-prefix at scale**: I will NOT walk the trie subtree at query time — I precompute top-K at every node. The interesting tensions are (a) freshness vs. cost of recompute, (b) blending stable popularity with a fast-moving **trending** signal, and (c) personalization without blowing the cache. I'll treat it as a precomputed-suggestion serving system, not a search problem."

**Search Engine (inverted index).** "Core is an inverted index: term → posting list of (docID, positions, tf). The signature decision is **partitioning: document-partitioned vs term-partitioned**. I'll default to doc-partitioned (scatter-gather across shards) because it bounds the blast radius and parallelizes ranking, and I'll spend my time on the **tail latency of scatter-gather** and the **two-phase retrieval→re-rank funnel**: cheap BM25 to get top-1000 per shard, then an expensive ML re-ranker on the merged top-N. NRT freshness comes from immutable segments, not in-place mutation."

**Payment System.** "A payment system has exactly one job: **move money exactly once, and always know the truth about what happened.** The signature problem is that the network is unreliable but money is not idempotent. My three pillars are **idempotency keys** (client-generated, end-to-end), an **immutable double-entry ledger** as source of truth, and **reconciliation** as the safety net that assumes everything else will eventually be wrong. I orchestrate the multi-step flow as a Saga with explicit compensations. I never trust a single ACK."

**Ticket / Seat Booking.** "This is a **contention + correctness** problem disguised as a CRUD app. The signature problem is the **oversell**: two users must never book the same seat, and a held-but-unpaid seat must be reclaimed without a race against a late payment. I model each seat as a tiny state machine `available→held→booked` mutated only by **atomic compare-and-swap**, with a **hold TTL**, and I design the **expiry-vs-payment race** explicitly. On-sale spikes get a **waiting room** to flatten the herd."

**Dropbox / Drive (file sync).** "Sync is a **distributed state-reconciliation** problem, not a file-upload problem. The signature decisions are **content-defined chunking + delta sync + dedup** (only move the bytes that changed), a clean **metadata/block split** (small mutable metadata DB, immutable content-addressed blocks in object storage), and **version-vector conflict detection** producing a 'conflicted copy' rather than silently losing an edit. The hard part is the client-side sync engine and the watermark of what each device has seen."

**Ad Click Aggregation.** "This is **stream aggregation where the output is money**, so approximate-but-fast and exact-but-slow must coexist. The signature problem is **event-time correctness under late and duplicate events**. I use event-time windows with **watermarks** for the real-time path, **idempotent dedup** on event IDs, **HyperLogLog** for unique-counts at cheap memory, and a **Lambda/Kappa batch recompute** that is the billing-grade source of truth that corrects the speed layer."

---

## Killer Follow-Up Questions & Model Answers

**Q1. Typeahead: how do you serve top-K completions for a prefix in <10ms without scanning the subtree?**
Precompute. At **every trie node** store the materialized top-K (K≈5–10) completions of the subtree rooted there, sorted by score. A lookup is: walk the prefix (≤20 hops), read the node's precomputed list, done — O(prefix length), no subtree traversal. Build cost: bottom-up merge — each node's top-K is the K-way merge of its children's top-K lists plus its own terminal weight; near-linear in trie size. Store the serving form as a flat map `prefix → [suggestions]` in an in-memory store (or compiled FST/DAWG to share suffixes and shrink RAM 5–10×). Rebuild offline daily/hourly from query logs; ship as an immutable blob and atomically swap.

**Q2. Typeahead: stable popularity is days stale. How do you surface trending queries (e.g., breaking news) in minutes?**
Two-layer score blend at serve time. Layer 1 = the precomputed stable top-K (slow, high-quality). Layer 2 = a **trending overlay**: a streaming job computes per-prefix velocity (counts in a sliding 5-min window vs. a baseline) and emits a small hot-map of `prefix → trending suggestions`, refreshed every 1–2 min. At query time, merge: `final = α·stable_score + β·trend_score`, re-sort the small union, return top-K. The trending map is tiny (thousands of hot prefixes), so it lives fully in memory and is cheap to hot-swap. This gives day-grade quality with minute-grade reactivity without rebuilding the trie.

**Q3. Typeahead: logging every keystroke is enormous. How do you keep counts without storing everything?**
**Sampling + sketching.** You don't need exact counts to rank — you need ordering. Sample raw keystroke events at 1–10% for the long tail (popularity is heavy-tailed; head queries survive sampling fine). Aggregate with **count-min sketch** for approximate frequencies in sub-linear memory, and reserve exact counters only for the head via a heavy-hitters (Space-Saving) structure. Pre-aggregate at the edge (per-minute partial counts per prefix) before shipping to the aggregation tier so you ship rollups, not raw events. The trending layer reads these sketches directly.

**Q4. Search: document-partitioned vs term-partitioned index — which and why?**
**Doc-partitioned (local index) by default.** Each shard owns a disjoint set of docs and a full inverted index over just those docs. A query scatters to all shards, each computes its local top-K, and a coordinator gathers and merges. Pros: writes/indexing are shard-local, every query parallelizes across all hardware, and one hot term doesn't create one giant posting list on a single node. Cons: every query hits every shard → fan-out cost and **tail-latency amplification**. **Term-partitioned (global index)** routes a query only to the shards owning its terms (less fan-out, lower aggregate work) but creates massive skewed posting lists for hot terms, makes multi-term intersection cross-node, and makes indexing a scatter. At web scale, doc-partitioned wins because it's operationally simpler and load-balanced; the tail is the price you engineer around.

**Q5. Search: scatter-gather means waiting for the slowest of N shards. How do you fix the tail?**
This is the **tail-at-scale** problem: with 100 shards, even a 99th-percentile-fast shard means most queries hit *someone's* slow path. Defenses: (1) **hedged requests** — after p95, send a duplicate to a replica and take the first responder; cuts p99 dramatically at ~5% extra load. (2) **Tied requests / backup with cancellation** so the loser is killed. (3) Smaller shards (more shards, less per-shard work, lower per-shard variance) up to the fan-out coordination limit. (4) **Partial results with a deadline** — return after 95/100 shards respond past a timeout; for search, missing 5% of shards is usually acceptable and you flag it. (5) Co-locate replicas to avoid cross-AZ jitter on the hot path. Never let one GC pause on one shard define user-visible latency.

**Q6. Search: how do you go from a posting-list match to a good ranked result?**
**Two-phase retrieval→re-rank funnel.** Phase 1 (retrieval / candidate generation): cheap, recall-oriented. Walk posting lists, score with **BM25** (tf-idf with length normalization and saturation), keep top ~1000 per shard. This must be fast because it touches everything matching. Phase 2 (re-ranking / precision): take the merged top-N (few hundred to few thousand), run an expensive **learned ranker** (GBDT/LambdaMART historically, now neural cross-encoders) over rich features — query-doc semantic similarity, freshness, click models, personalization, authority. You only pay the expensive model on a tiny candidate set. Optionally a Phase 0 (query understanding/rewriting) and Phase 3 (diversity/business rules). The funnel exists purely so cost scales with quality, not with corpus size.

**Q7. Search: how do you index new documents in near-real-time without rewriting the index?**
**Immutable segments (LSM-style, à la Lucene).** New/updated docs go into a small in-memory buffer; on flush it becomes a new **immutable on-disk segment**. Queries fan out across ALL segments (large old ones + small new ones) and merge — so a new doc is searchable within seconds of its segment being visible. Deletes/updates are **tombstones**: mark the old docID dead in a deletes bitmap, write the new version as a fresh doc; tombstones are physically purged during background **segment merge** (compaction merges many small segments into fewer big ones, reclaiming deleted space and bounding segment count for query fan-out). Immutability is what makes it lock-free for readers and crash-safe.

**Q8. Payments: where exactly does the idempotency key live and how does it prevent a double charge across the whole chain?**
The key is **client-generated** (UUID per logical attempt, NOT per retry) and passed unchanged through every hop: client → your API → your payment service → the **PSP/acquirer** (Stripe et al. accept an `Idempotency-Key` header). At your service boundary you keep an **idempotency store**: `key → (status, response)`. First request: atomically `INSERT` the key in `PENDING` (unique constraint = the concurrency guard), do the work, store the final response, mark `COMPLETE`. Retry with same key: you find the record and **return the stored response** instead of re-executing. Crucially you also pass the same key to the PSP so even if YOUR retry slips through, the PSP collapses it. The key must be scoped/validated to the same request payload to reject "same key, different amount."

**Q9. Payments: a charge call to the PSP times out. You don't know if the money moved. What now?**
**Never blindly retry a money-moving call on timeout.** A timeout is unknown, not failure. Resolution: (1) Mark the local transaction `UNKNOWN`/`PENDING`, do NOT show success or failure. (2) **Query-on-timeout**: call the PSP's "get charge by idempotency key / retrieve" endpoint to learn the true outcome. (3) If still unknown, a background poller retries the *query* (not the charge) with backoff. (4) The same idempotency key guarantees that if you do re-issue the charge, the PSP won't double-charge. (5) Reconciliation eventually catches any transaction stuck in `UNKNOWN` past SLA. The principle: **make the retry safe (idempotency) and make the outcome knowable (query), then reconcile what's left.**

**Q10. Payments: why an immutable double-entry ledger instead of just a `balance` column you UPDATE?**
A mutable balance is a lossy aggregate: you can't audit it, you can't recompute it, a bad concurrent update silently corrupts it, and you have no record of *why* it's that value. The **double-entry ledger** is an append-only log of entries where every transaction writes balanced debits and credits (sum to zero) across accounts; balance is a **derived** value = sum of entries for an account. Properties this buys you: full auditability (every cent traceable), recomputability (replay to reconstruct any balance at any time), the invariant `Σ debits = Σ credits` as a continuous correctness check, and natural idempotency (a transaction is one immutable, keyed batch of entries). You can cache the current balance as a materialized view, but the ledger is truth. This is non-negotiable for anything financial/regulated.

**Q11. Payments: idempotency + ledger are correct in theory. Why do you STILL need reconciliation?**
Because your system and the PSP/bank are two independent state machines connected by an unreliable network, and at scale "rare" bugs happen thousands of times a day: dropped webhooks, partial failures, clock skew, PSP-side reversals, manual interventions, code bugs. **Reconciliation is the safety net that assumes the rest will be wrong.** Daily (and intraday) you pull the PSP's settlement/transaction report and **diff it against your ledger**: find amounts the PSP has that you don't (missing capture → credit user/fix ledger), amounts you have that they don't (stuck PENDING → resolve via query), and mismatched amounts (alert + manual queue). It turns silent money discrepancies into a bounded, alarmed exception queue. No serious payments team operates without it — idempotency prevents the common error, reconciliation catches the uncommon one.

**Q12. Payments: a payment touches auth, fraud, ledger, fulfillment. How do you keep them consistent without a distributed 2PC transaction?**
A **Saga**: a sequence of local transactions, each with a **compensating** action, coordinated (orchestration preferred for payments — a central state machine you can audit and resume). Forward: reserve funds → fraud check → capture → debit ledger → notify fulfillment. If a later step fails, run compensations **in reverse** for completed steps: refund/void the capture, release the reservation, write a reversing ledger entry. Key principles: every step idempotent (retry-safe), compensations idempotent too, the orchestrator persists state at each step (so a crash resumes, not restarts), and compensations are *semantic* undo (you don't delete a captured charge, you issue a refund entry). 2PC is rejected because it holds locks across services and the PSP can't participate in your XA transaction anyway.

**Q13. Seat booking: how do you guarantee two users can't book the same seat, atomically?**
Model each seat as a state machine: `available → held → booked` (plus `held → available` on expiry). Mutate **only via atomic compare-and-swap**: "set seat X to HELD **if and only if** current state is AVAILABLE, stamping holder_id + hold_expiry." In SQL: `UPDATE seats SET state='held', holder=:u, expiry=now()+5min WHERE id=:s AND state='available'` and check `rows_affected==1`. In Redis: a Lua script doing compare-and-set, or `SET seat:X holder NX`. The CAS is the entire correctness guarantee — exactly one concurrent request gets `rows_affected==1`; everyone else gets 0 and is told "seat taken." Booking is a second CAS `held→booked WHERE holder==me`. No row locks held across the user's think-time; the state column + conditional update is the lock.

**Q14. Seat booking: a hold expires at the exact moment the user's payment confirms. Who wins?**
This **expiry-vs-payment race** is the classic correctness trap. Make confirmation a conditional CAS, not a blind write: `UPDATE seats SET state='booked' WHERE id=:s AND state='held' AND holder=:me AND expiry > now()`. If the hold already expired (or was swept), `rows_affected==0` → the booking fails *even though payment succeeded* → you must **refund** (payment and seat are separate resources; reconcile via the Saga). Equally important: the **expiry sweeper** must also CAS (`held→available WHERE expiry<now()`), so if payment's CAS wins first, the sweeper's CAS finds state already `booked` and no-ops. Two conditional updates on the same row = exactly one transition; the loser compensates. Tighten with a small grace buffer (don't expire a hold while a payment for it is in-flight, tracked by a payment-pending flag).

**Q15. Seat booking: per-seat locks vs one lock per show — what's the granularity tradeoff?**
**Per-seat (fine-grained)** is the right default: maximum concurrency — thousands of users book different seats in the same show simultaneously, contention only on the *same* seat. Cost: more lock objects, and "pick me any 4 adjacent seats" becomes a multi-row transaction with ordering to avoid deadlock. **Per-show (coarse)** is trivially correct (serialize all bookings for a show) but collapses throughput on exactly the hot shows you care about — a popular concert serializes the whole arena. Middle ground: **per-section** locks, or optimistic per-seat CAS with no held locks at all (preferred — CAS scales, no lock manager). For "best available seat" allocation, use a per-section counter/queue so you're not scanning. Principle: lock at the granularity of true contention, which for seats is the individual seat.

**Q16. Ad aggregation: events arrive late and duplicated. How do you bill accurately on a stream?**
Three mechanisms. (1) **Event-time windows + watermarks**: window by when the click *happened*, not when it arrived; a watermark ("I believe I've seen all events up to time T") triggers window finalization and tolerates bounded lateness; events later than the allowed lateness go to a side-output for the batch layer. (2) **Idempotent dedup**: every click has a unique event_id; dedup within a window via a keyed set / Bloom filter (probabilistic, with batch as backstop) so retries and at-least-once delivery don't double-bill. (3) **HyperLogLog** for unique-user/unique-IP counts at fixed tiny memory. The real-time numbers are *approximate and fast* for dashboards/budget-pacing; the authoritative billing number comes from the **batch/reconciliation layer** (next): Lambda = speed layer for now + batch layer for truth; Kappa = one replayable log reprocessed for corrections. Bill from the corrected layer, pace budgets from the speed layer.

---

## Interviewer Pushback → Your Defense

**Pushback: "Just walk the trie subtree for top-K at query time — simpler."**
Defense: Subtree of a short prefix like "a" can be millions of nodes; you'd do millions of reads and a top-K heap per keystroke at >100k QPS. Precompute moves that cost offline and makes serving O(prefix len). I trade build cost and freshness lag (acceptable, hours) for a 1000× cheaper hot path. *Graceful change:* for rarely-queried long prefixes I can fall back to on-the-fly traversal to save precompute storage — hybrid by prefix popularity.

**Pushback: "Term-partitioned index does less total work per query — use it."**
Defense: True for single-term queries, but it concentrates hot terms onto single nodes (load skew + a posting list for "the" that won't fit/serve fast), makes multi-term AND a cross-node intersection, and makes indexing a scatter-write. Doc-partitioned spreads load evenly and parallelizes ranking. *Graceful change:* I'd consider term-partitioning only for a specialized, low-cardinality-query workload, or a hybrid (term-partition the long tail, doc-partition the head).

**Pushback: "Why not just retry the failed charge automatically?"**
Defense: A failed-looking response is often a *timeout*, which is **unknown**, not failed — a blind retry double-charges. I retry only with the same idempotency key (so the PSP collapses it) and prefer to *query* the outcome before re-issuing. The retry must be made safe before it's made automatic.

**Pushback: "A balance column with row locks is simpler than a ledger."**
Defense: It's simpler until you need an audit, a dispute resolution, a recompute after a bug, or proof to a regulator — then a mutable balance has destroyed the evidence. The ledger is append-only truth; I cache the balance as a derived view for speed. I'm not giving up auditability to save a join.

**Pushback: "Reconciliation sounds like admitting your system is buggy."**
Defense: It's admitting that two independent systems over an unreliable network *will* diverge — that's physics, not a bug. Reconciliation converts silent, unbounded money loss into a bounded, alarmed exception queue. Every real payments org runs it. Designing without it is the actually-naive choice.

**Pushback: "Use a distributed transaction (2PC) across services for the payment — it's correct."**
Defense: 2PC holds locks across service boundaries (latency + cascading stalls), needs a coordinator that's a failure/blocking point, and the external PSP literally cannot enlist in my XA transaction. A Saga with idempotent steps and compensations gives me eventual correctness without cross-service locks and is resumable after a crash.

**Pushback: "Just hold a DB row lock on the seat during checkout."**
Defense: Checkout includes user think-time and an external payment round-trip — holding a transaction/row lock for minutes destroys throughput and risks lock-manager exhaustion on hot shows. A state-column CAS with a TTL is a lock that *survives* without holding a transaction open and self-heals on expiry. *Graceful change:* short DB lock only for the millisecond CAS itself, not for the human's session.

**Pushback: "Sync the whole file on every change — chunking is over-engineering."**
Defense: A one-line edit to a 2GB video would re-upload 2GB per save across millions of users — bandwidth and storage cost explode, and mobile users on metered networks suffer. Content-defined chunking moves only changed chunks (kilobytes), dedups identical chunks across users (huge storage savings), and makes resumable uploads trivial. The complexity pays for itself at the first large file.

**Pushback: "Just count clicks in the database with COUNT(DISTINCT) — skip the stream."**
Defense: At millions of events/sec, `COUNT(DISTINCT user)` over raw rows is unservable and storing every event is wasteful. HLL gives unique counts at ~1.5% error in ~12KB per counter; windowed stream aggregation gives sub-second dashboards. I keep the exact batch path for billing truth, but the hot path must be sketches, not full scans.

---

## L5 vs L7 Answer Deltas

**Typeahead.** L5: "Trie with top-K at each node, cache in Redis." L7: Same core, but adds the **freshness/trending blend**, **sampling + count-min** to make logging affordable, FST compression for RAM, atomic blob swap for deploys, and an explicit statement of which signals are stale and by how much — i.e., owns the *quality-vs-cost-vs-freshness* triangle, not just the data structure.

**Search partitioning.** L5: "Shard the index across machines." L7: Names doc- vs term-partitioned *with the tradeoff*, picks doc-partitioned for load balance, then immediately pivots to **tail-latency at scale** (hedged requests, partial results) because that's the actual operational risk at 100+ shards — anticipates the failure mode the L5 hasn't reached yet.

**Search ranking.** L5: "Rank by relevance / BM25." L7: Frames the **retrieval→re-rank funnel** so compute scales with quality not corpus size, discusses BM25 as cheap recall + learned re-ranker as expensive precision, and mentions training-data feedback loops (click models) and position bias — connects systems design to ML serving cost.

**Payment correctness.** L5: "Use idempotency keys." L7: Names the **trifecta** (idempotency + immutable ledger + reconciliation) and, critically, explains *why each alone is insufficient* — idempotency prevents the common double-charge, the ledger gives auditable truth, reconciliation catches the residual divergence between you and the PSP. Designs for the failures that survive the first two layers.

**Payment flow.** L5: "Call the payment provider, update the order." L7: Models it as a **Saga with compensations**, handles **timeout = unknown** with query-on-timeout, and treats payment and order/seat as **separate resources** that can diverge and must be reconciled (refund a paid-but-unfulfilled). Thinks in terms of partial failure as the normal case.

**Seat booking.** L5: "Lock the seat row during booking." L7: **Atomic CAS state machine** with TTL, the **expiry-vs-payment race** solved with two conditional updates, and a deliberate **lock-granularity** choice (per-seat) plus a **waiting room** for on-sale herds — separates the contention problem from the human-session problem.

**File sync.** L5: "Chunk files and upload to S3." L7: **Content-defined** (not fixed-size) chunking so an insert doesn't reshuffle every downstream chunk, **metadata/block split**, **version vectors** for conflict → conflicted-copy (never silent loss), and owns the **client sync engine** as the hard part (watermarks, what each device has acked). Knows where the real complexity hides.

**Ad aggregation.** L5: "Stream into Kafka, aggregate, store counts." L7: **Event-time vs processing-time** with watermarks, **dedup** for at-least-once, **HLL** for cardinality, and the **Lambda/Kappa split** because *the output is money* so an approximate speed layer must be reconciled by an exact batch layer. Distinguishes "good enough for pacing" from "correct enough to bill."

---

## Numerical Drills (worked)

**Drill 1 — Typeahead trie build size.**
Suppose 500M distinct historical queries, average query length 25 chars, vocabulary served as completions. Trie nodes ≈ number of distinct prefixes. If shared prefixes give ~5 chars saved per query, distinct prefix-chars ≈ 500M × 20 ≈ 10B nodes — too big naively. So: (1) prune to queries with frequency ≥ threshold (head + warm tail), cutting 500M → ~50M queries. (2) Store top-K=5 per node, each suggestion a ~32-byte (string ref + score) entry → ~160 bytes payload/node. (3) Use an **FST/DAWG** to share suffixes, shrinking node count ~5–10×. **Canonical serving size** (from `GOLD_STANDARD_MOCK_SEARCH.md`): 50M queries → **~150M FST states × ~4 bytes ≈ ~600 MB** compressed structure — fits in RAM on one machine; **shard for QPS, not storage**. Takeaway: pruning + FST turn an impossible 10B-node trie into a sub-GB serving footprint.

**Drill 2 — Search scatter-gather tail latency.**
100 shards, each shard's response time p50=20ms, p99=80ms. Naive fan-out waits for the **max** of 100 draws. P(all 100 ≤ 80ms) = 0.99^100 ≈ 0.366 → so ~63% of queries have at least one shard over its own p99 → the *query* p99 is far worse than 80ms (roughly the per-shard p99.99, ~150–200ms). Fix math: with **hedged requests** fired at the per-shard p95 (~60ms), the chance a *replica pair* both exceed 60ms ≈ 0.05² = 0.0025, so P(all 100 pairs ok) = 0.9975^100 ≈ 0.78 — and the slow ones only add the hedge delay, not a full timeout. Result: query p99 drops from ~180ms toward ~90–100ms at ~5% extra request load. Takeaway: at fan-out 100, you must engineer the tail; the mean is irrelevant.

**Drill 3 — Payment idempotency store sizing.**
10M payments/day, each idempotency record = key(36B) + status + stored response (~1KB) ≈ 1.1KB. Retention: keys must outlive the longest client retry window + dispute window for safe replay — say 30 days hot, 1 year cold. Hot store: 10M/day × 30 × 1.1KB ≈ **~330GB** in a fast KV/SQL with a unique index on the key (the index is the concurrency guard). Write rate: 10M/86400 ≈ 116 writes/s avg, peak ~10× ≈ 1.2k/s — trivial. The constraint isn't size, it's the **atomic unique-insert** under concurrent retries (must be a single round-trip CAS/INSERT, not read-then-write). Older keys age to object storage; reconciliation reads cold keys for stuck transactions. Takeaway: cheap to store, but the uniqueness guarantee must be ironclad and single-round-trip.

**Drill 4 — Ad cardinality with HLL memory.**
Goal: unique users per (campaign, hour). 100k campaigns × 24 hours = 2.4M counters/day. Exact `Set<userId>` for a campaign with 50M uniques = 50M × 8B ≈ 400MB **per counter** → impossible (×2.4M). **HyperLogLog** with 2^14=16384 registers @ ~5 bits ≈ **12KB per counter** gives ~0.81% standard error regardless of cardinality (even 50M uniques). Total: 2.4M × 12KB ≈ **~29GB/day** of HLL sketches vs. petabytes for exact sets. Bonus: HLLs are **mergeable** — union hourly→daily→campaign-lifetime by register-wise max, no recount. Billing-grade exact counts come from the batch layer over deduped raw logs; HLL drives real-time pacing. Takeaway: 12KB fixed buys you unique-counting at any scale with ~1% error — exactness only where money demands it.

---

## Curveballs & "Extend the Design"

1. **"Add personalized autocomplete (per-user history) without a per-user trie."** Keep one global precomputed trie; add a small per-user recent-queries cache (last N, in the client or a tiny KV). At serve time, merge global top-K with the user's matching history (boosted), re-rank the small union. Personalization is an overlay, never a fork of the global structure.

2. **"Make search support 'as you type' incremental queries."** Prefix matching on terms (FST/edge n-grams) for the last token; reuse the typeahead path for the in-progress word and the full retrieval funnel once the query stabilizes. Debounce and cancel in-flight scatter-gathers to avoid wasting fan-out on every keystroke.

3. **"Support multi-currency in the ledger."** Ledger entries carry currency; never net across currencies — every transaction balances *within* a currency. FX is itself a transaction (debit USD account, credit EUR account, plus an FX-spread entry) with the rate stamped at execution time for auditability. Balances are per-(account, currency).

4. **"A concert sells 50k tickets in 10 seconds (Taylor Swift)."** **Waiting room**: admit users into the buying phase in controlled batches (token-bucket / queue with a position page), so backend sees a flat admission rate instead of a 500k-concurrent herd. Pre-warm caches, pre-shard seats, use optimistic CAS (no held locks), and a queue for 'best available' so you're not scanning. The waiting room converts a thundering herd into a paced stream.

5. **"Two devices edit the same Dropbox file offline, then both come online."** Version vectors detect concurrent (non-causal) edits → you cannot auto-merge binary content → create a **conflicted copy** ("file (user's conflicted copy date).ext"), keep both, surface to the user. Never silently pick a winner for content. (Text could 3-way merge, but the safe default is conflicted-copy.)

6. **"Detect click fraud in the ad pipeline."** Add a real-time scoring stage before billing: per-IP/per-device velocity, HLL-based "too many uniques from one source," bot signatures, and a delayed-confirmation window (bill only clicks that survive a fraud-review lag). Fraud filtering lives between the speed layer and the billing/batch layer — the batch reconciliation is where confirmed-fraudulent clicks are removed from invoices.

7. **"Refund a payment that's part of a split/multi-party transaction (marketplace)."** Reverse the *specific* ledger entries for the relevant legs (buyer refund, platform-fee reversal, seller debit) as new compensating entries — never edit originals. If the seller's already been paid out, the refund creates a negative balance / clawback obligation tracked as its own ledger state. Partial refunds = partial reversing entries.

8. **"Index documents that update 1000×/sec (live scores, prices) in search."** Don't make these immutable-segment churn — that's merge-storm hell. Split storage: keep the volatile fields in a **fast mutable side-store (KV)** joined at query time, while the inverted index holds only the stable text. Or use a dedicated NRT tier with very aggressive small-segment flush + frequent merges and a short retention. Match the index strategy to the mutation rate.

---

## Instant Red Flags (and the fix)

- **Double-charge:** Retrying a money call on timeout without an idempotency key. → **Fix:** client-generated idempotency key passed to the PSP + query-on-timeout; treat timeout as UNKNOWN, never as FAILED.
- **Double-book / oversell:** "Read seat is available, then write booked" (read-then-write race). → **Fix:** single atomic CAS `available→held WHERE state=available`, check rows_affected==1.
- **Lost data on sync:** Last-writer-wins overwrites a concurrent edit silently. → **Fix:** version vectors detect concurrency → conflicted copy, never silent overwrite.
- **Lost money on partial failure:** Captured the charge but the fulfillment/seat step failed and nothing reconciles. → **Fix:** Saga compensation (refund) + daily reconciliation against PSP report.
- **Stuck PENDING forever:** No process resolves transactions in UNKNOWN state. → **Fix:** background query poller + reconciliation sweep with an SLA and alarm.
- **Mutable balance with no audit trail:** UPDATE balance column. → **Fix:** append-only double-entry ledger; balance is a derived/cached view.
- **Tail latency ignored:** Scatter-gather waits for the slowest shard with no hedge/deadline. → **Fix:** hedged/tied requests + partial-result deadline.
- **Re-uploading whole files:** Fixed-size or whole-file sync. → **Fix:** content-defined chunking + delta + dedup.
- **Double-billing ads:** Counting at-least-once stream events without dedup, or processing-time windows. → **Fix:** event_id dedup + event-time watermarks + batch reconciliation for billing truth.
- **Expiry race:** Sweeper deletes a hold while payment confirms (or vice versa) with blind writes. → **Fix:** both transitions are conditional CAS on the same row; loser compensates.

---

## Memorize-Cold Cheat Sheet

**Trie top-K (typeahead).** Precompute top-K at every node (bottom-up K-way merge). Lookup = walk prefix → read node list = O(prefix). FST/DAWG to share suffixes → **~600 MB** compressed serving footprint (50M queries). Trending = streaming velocity overlay blended at serve time (`α·stable + β·trend`). Counts = sampling + count-min + heavy-hitters. Build offline, atomic blob swap.

**Inverted index sharding (search).** term→postings(docID, pos, tf). **Doc-partitioned** default = scatter-gather, load-balanced, tail-prone → fix tail with **hedged requests + partial results**. Term-partitioned = less fan-out but hot-term skew. Funnel: **BM25 retrieve top-1000/shard → ML re-rank top-N**. NRT = **immutable segments** + tombstone deletes + background merge.

**Payment trifecta.** (1) **Idempotency key** — client-generated, passed to PSP, unique-insert as the guard, query-on-timeout. (2) **Immutable double-entry ledger** — append-only, Σdebits=Σcredits, balance is derived; **fee = round(amount×rate) in minor units, merchant = amount−fee**. (3) **Reconciliation** — diff your ledger vs PSP settlement report daily → bounded alarmed exception queue. Orchestrate multi-step flow as a **Saga + compensations**. Timeout = UNKNOWN.

**Seat CAS.** seat = state machine `available→held→booked`, mutated only by **atomic conditional update** (rows_affected==1). Hold **TTL**. Confirm = `held→booked WHERE holder=me AND expiry>now()`. Sweeper = `held→available WHERE expiry<now()` (also CAS). Loser of expiry-vs-payment race compensates (refund). Per-seat granularity. **Waiting room** for on-sale herds.

**Chunk dedup (Dropbox).** **Content-defined chunking** (rolling hash boundaries, not fixed offsets) → insert doesn't reshuffle. **Metadata/block split**: small mutable metadata DB + content-addressed immutable blocks in object store. **Delta sync** (only changed chunks) + **dedup** (hash = address, shared across users). **Version vectors** → conflicted copy, never silent loss. Hard part = client sync engine + per-device watermark.

**Ad-agg lambda.** **Event-time windows + watermarks** (not processing-time). **Dedup** on event_id (at-least-once). **HLL** for uniques (~12KB, ~1% error, mergeable). **Speed layer** = approximate/fast for pacing; **batch (Lambda) or replay (Kappa) layer** = exact, billing-grade, corrects the speed layer. Bill from the corrected layer.
