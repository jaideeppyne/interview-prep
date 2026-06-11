# Class 09 — HLD Case Studies III: Search, Payments & Storage

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: the systems that demand **correctness** (payments, ticketing) or **specialized data structures** (search/typeahead, sync). Signature problems: inverted-index search, typeahead tries, exactly-once money movement, concurrent inventory, file sync/chunking, and high-cardinality real-time aggregation.

---

## 0. Session plan

| Block | Time | System | Signature problem |
|------|------|--------|-------------------|
| A | 35 min | Typeahead / autocomplete | Trie + ranking + caching |
| B | 40 min | Search engine | Inverted index, sharding, relevance |
| C | 45 min | Payment system | Exactly-once, idempotency, ledger, reconciliation |
| D | 35 min | Ticketmaster / booking | Concurrent inventory, holds, no double-book |
| E | 40 min | Dropbox / Google Drive | Chunking, dedup, sync, metadata |
| F | 25 min | Ad click aggregation | High-cardinality real-time counting |
| — | 20 min | Exercises |

---

## A. Typeahead / Autocomplete

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_SEARCH.md`](GOLD_STANDARD_MOCK_SEARCH.md)

**Requirements.** As the user types a prefix, return top-K suggestions ranked by popularity, **<100 ms**, updated as trends change. Read-dominated.

**Core structure: Trie (prefix tree).** Each node = a character; a path = a prefix. Store at each node (or precompute) the **top-K completions** by frequency for that prefix → query = walk to the prefix node, return its precomputed top-K (O(prefix length), not O(subtree)).

```
        (root)
         └ c → a → t  [top-K: "cat","cats","category"...]
                  → r  [top-K: "car","card","care"...]
```

**Design.**
- **Build offline:** aggregate query logs → frequencies → build the trie with top-K cached per node (a periodic batch/stream job, e.g., daily + incremental). Serving tries are **read-only, replicated, sharded by prefix** (e.g., by first letters) and held **in memory**.
- **Ranking:** popularity (frequency), recency/trending (time-decay), personalization (optional). Top-K per node precomputed so queries are O(1)-ish.
- **Caching:** cache hot prefixes at the edge/Redis (most traffic is short, popular prefixes). 
- **Updates:** can't rebuild the whole trie per query → batch rebuild + a smaller "recent/trending" overlay merged at read time (like feed hybrid).
- **Scale:** shard the trie by prefix across servers; a router sends the prefix to the right shard. Sampling for frequency (don't count every keystroke).

> **Principal-level signal:** precompute **top-K per trie node** (turns a subtree search into a lookup); separate the **offline build** from **online serving**; shard by prefix; handle trends via an incremental overlay. Mention sampling and edge-caching of popular prefixes.

---

## B. Search Engine (full-text)

**Requirements.** Index billions of documents; query returns ranked relevant results in <200 ms; near-real-time indexing; faceting/filters. (Elasticsearch/Solr/Lucene under the hood.)

**Core structure: Inverted index.** `term → posting list` (sorted list of doc ids containing the term, + positions/frequencies for phrase/relevance). Query "distributed systems" → intersect posting lists for "distributed" and "systems".
- **Build:** documents → tokenize → normalize (lowercase, stemming, stop-words) → analyzers → postings. 
- **Ranking/relevance:** **TF-IDF** / **BM25** (term frequency × inverse document frequency, length-normalized) → score each candidate; optional ML re-ranking (learning-to-rank) on the top candidates.

**Distributed design.**
```
 docs → [Indexing pipeline] → shards (index partitioned by doc id)
 query → [Query coordinator] → scatter to all shards → each returns top-K local
                              → gather → merge → global top-K → re-rank → return
```
- **Sharding:** partition the index by **document** (each shard a self-contained mini-index over a doc subset). A query **scatters to all shards** (each computes local top-K), then the coordinator **gathers and merges** → global top-K. **Replicas** per shard for read scale + HA.
- **Why doc-partitioning (local index)** over term-partitioning: writes touch one shard; queries scatter-gather but each shard is parallel and small. (Term-partitioned indexes concentrate hot terms and complicate writes — Class 03 local vs global index trade-off.)
- **Near-real-time indexing:** Lucene segments (immutable, like LSM SSTables) + periodic refresh + merge; new docs searchable within seconds.
- **Caching:** query result cache + filter cache; CDN for popular queries.
- **Relevance pipeline:** cheap retrieval (BM25, get top ~1000) → expensive ML re-rank (top ~100) → present. This two-stage funnel is standard.

> **Principal-level signal:** inverted index + **doc-partitioned shards with scatter-gather + merge**, BM25 retrieval then ML re-rank funnel, immutable segments for NRT indexing, and result/filter caching. Distinguish doc- vs term-partitioning explicitly.

---

## C. Payment System (correctness above all)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK.md`](GOLD_STANDARD_MOCK.md)

**Requirements.** Move money reliably: **no double-charge, no lost payment, exactly-once *effect*** (at-least-once delivery + idempotent processing — not true exactly-once over the network), auditable, idempotent, integrates external PSPs (Stripe/bank rails), handles failures/retries/timeouts, reconciliation. Strong consistency where money is involved.

**Core principles.**
- **Idempotency keys:** the client generates a unique key per payment attempt; the server dedupes so retries (which *will* happen on timeouts) don't double-charge. Store `(idempotency_key → result)`; same key → return the prior result. **This is the single most important mechanism.**
- **Double-entry ledger:** every transaction is recorded as balanced debits/credits across accounts; the ledger is **append-only/immutable** (event-sourced). Balances are derived. This gives auditability and makes reconciliation possible. Never `UPDATE balance = balance - x` as the source of truth.
- **Remainder-cent policy (marketplace splits):** all amounts in integer minor units; compute `platform_fee = round(amount × rate)` first, `merchant_payable = amount − platform_fee` (merchant absorbs remainder). Example: 4999¢ at 1% → fee 50¢ + merchant 4949¢.
- **State machine per payment:** `initiated → authorized → captured → settled / failed / refunded`, persisted, with transitions idempotent.
- **Saga / orchestration** across services (order, payment, inventory, notification) with **compensating actions** (refund) — distributed transactions, not 2PC (Class 03). 
- **Exactly-once with external PSPs:** you can't make the external charge truly exactly-once, so you (1) send your idempotency key to the PSP (they dedupe too), (2) record intent before calling, (3) on unknown outcome (timeout) **query the PSP** rather than blindly retrying, (4) reconcile asynchronously.
- **Reconciliation:** a batch/stream job compares your ledger against PSP/bank settlement reports to catch discrepancies (missed callbacks, partial failures) → the safety net that catches anything the online path missed.
- **Consistency:** payment writes are **strongly consistent** (single-row/account serialization, `SELECT FOR UPDATE` or per-account ordering); use an OLTP DB (Postgres) for the ledger, not eventual-consistency stores.

```
 client → [Payment API] idempotency_key
            │ record intent (ledger: PENDING)  [strongly consistent DB]
            │ call PSP with idempotency_key
            │   timeout? → query PSP status (don't blind-retry)
            │ on success → ledger: double-entry CAPTURED (atomic)
            │ emit event (outbox) → notify, fulfill
 async   [Reconciliation job] ⇄ PSP/bank settlement files → flag mismatches
```

> **Principal-level signal:** the trifecta is **idempotency keys + immutable double-entry ledger + reconciliation**, with a **state machine** and **Saga compensation**, and the explicit acknowledgment that external charges are at-least-once → you dedupe and reconcile. Strong consistency, audit trail, and "never trust a single online path for money" are the signals.

---

## D. Ticketmaster / Booking System (concurrency)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_TICKETMASTER.md`](GOLD_STANDARD_MOCK_TICKETMASTER.md)

**Requirements.** Sell limited inventory (seats/rooms/tickets) with **no double-booking** under massive contention (a hot concert: 100 K users for 10 K seats), show availability, hold seats during checkout, expire holds, handle payment. Strong consistency on inventory.

**The signature problem: concurrent inventory / no double-book.**
- **Seat hold (reservation) pattern:** when a user selects a seat → create a **temporary hold** with a TTL (e.g., 10 min) that makes the seat unavailable to others; on payment success → convert to a **booking**; on timeout/cancel → release. This decouples "selecting" from "paying" without overselling.
- **Atomic state transition:** seat state `available → held(by user, expiry) → booked`. The transition `available → held` must be **atomic and conditional** (compare-and-set): `UPDATE seat SET state='held' WHERE id=? AND state='available'` — exactly one winner; losers get "seat taken". Or **`SELECT ... FOR UPDATE`** (pessimistic) for hot rows, or **optimistic concurrency** with a version column.
- **Expiry:** holds expire via TTL → a sweeper or a Redis key expiry releases them. Must be race-free with conversion-to-booking.
- **Hot row contention:** a single super-popular event → its seats are a contention hotspot. Mitigate with a **virtual waiting room / queue** (admit users in batches — Ticketmaster's actual approach), and shard inventory by event/section.

```
 select seat → CAS available→held(TTL) → success → checkout
                                        → fail → "seat taken", suggest others
 pay success → held→booked (atomic, idempotent w/ payment idempotency key)
 timeout → held→available (sweeper / TTL)
 surge → [Waiting room queue] admits N users/sec to protect inventory tier
```

**Data/consistency.** Inventory in a **strongly consistent** store (RDBMS row locks or a transactional KV). Reads of availability can be slightly stale/cached, but the **decrement must be linearizable** (CAS/transaction). Payment via the §C design (idempotency).

> **Principal-level signal:** **hold-with-TTL + atomic conditional state transition (CAS / SELECT FOR UPDATE)** is the core; add a **waiting room** for hot events to protect the inventory tier; reads can be eventually consistent but the booking decrement must be linearizable; tie booking to a payment idempotency key.

---

## E. Dropbox / Google Drive (file sync & storage)

**Requirements.** Upload/download/sync files across devices; large files; efficient updates (don't re-upload the whole file for a small change); dedup; sharing; conflict handling; offline edits. 

**Core ideas.**
- **Chunking:** split files into **fixed or content-defined chunks** (e.g., 4 MB). Upload/sync only **changed chunks** (delta sync) → editing a 1 GB file's tail re-uploads one chunk, not 1 GB. Each chunk identified by a **content hash**.
- **Deduplication:** identical chunks (same hash) stored once globally (or per user) → big storage savings; the file = an ordered list of chunk hashes (a manifest). 
- **Separate metadata from blocks:** **Metadata service** (file tree, versions, chunk manifests, permissions, sharing) in a strongly-consistent DB; **Block store** (chunks) in object storage (S3), content-addressed. (Same metadata/content split as Pastebin/photo.)
- **Sync:** clients **watch for changes** (long-poll/notification service) → on change, fetch the updated manifest → download missing chunks. A **sync/notification service** tells other devices "file X changed, version v+1". 
- **Conflict handling:** concurrent edits on two offline devices → detect via version vectors → keep both as "conflicted copy" (Dropbox's approach) or merge if possible; never silently lose data.
- **Consistency:** metadata strongly consistent (so the file tree is coherent); chunk uploads idempotent (content-addressed → re-upload is a no-op).

```
 device → split file into chunks (hash each) → ask metadata svc which chunks are new
        → upload only new chunks to block store (S3, content-addressed, deduped)
        → commit new manifest (version) to metadata svc (strongly consistent)
 metadata svc → notify other devices (notification svc) → they pull new manifest + missing chunks
```

**Estimation.** Mostly storage + bandwidth bound; dedup + delta sync cut both dramatically. Hot files via CDN.

> **Principal-level signal:** **content-addressed chunking + delta sync + dedup**, **metadata/block separation** (strongly-consistent metadata, object-store blocks), a **notification-driven sync** loop, and **version-vector conflict detection** (conflicted copies, never lose data). These four are the whole design.

---

## F. Ad Click Aggregation (high-cardinality real-time analytics)

**Requirements.** Count ad clicks/impressions in near-real-time for billing + dashboards at **millions of events/s**, with high cardinality (per ad × per region × per minute), tolerate late/duplicate events, be reasonably accurate (billing → must reconcile to exact).

**Design (stream processing — Class 06).**
```
 click events → [Kafka] → [Stream processor: Flink/Spark Streaming]
                            tumbling windows (1 min) by (ad_id, dimensions)
                            event-time + watermarks (late events)
                            dedup by event_id (idempotency)
                          → write aggregates to OLAP store (Druid/ClickHouse/Cassandra)
 dashboards/billing ← query pre-aggregated counts
 nightly batch (Lambda/Kappa) recomputes exact counts for billing reconciliation
```
- **Pre-aggregate** in stream windows (don't store raw at query time); roll up by dimensions.
- **Event-time + watermarks** for correctness with late/out-of-order events (Class 06).
- **Exactly-once-ish:** dedup by event id; use idempotent sinks; reconcile with a batch job for billing accuracy (**Lambda architecture**: fast approximate stream layer + accurate batch layer; or **Kappa**: stream-only with replay).
- **High cardinality:** approximate structures where exactness isn't required — **HyperLogLog** for unique counts (unique viewers) at tiny memory; exact counts only where billed.
- **Hot keys:** a viral ad → key splitting / partial aggregation before global merge (combiner pattern).

> **Principal-level signal:** **stream aggregation with event-time windows + watermarks**, **dedup for at-least-once**, **HyperLogLog for unique cardinality**, and **Lambda/Kappa** to reconcile fast-but-approximate with slow-but-exact for billing. Don't store raw events for query; pre-aggregate.

---

## Common pitfalls

1. Subtree search for typeahead instead of precomputed top-K per node.
2. Term-partitioning a search index by default (hot terms, write fan-out) vs doc-partitioning.
3. Payments without idempotency keys → double charges on retries.
4. Mutable balance column as source of truth instead of an immutable ledger.
5. Booking with a read-then-write check (TOCTOU race) instead of atomic CAS/lock → double-booking.
6. Re-uploading whole files instead of delta-syncing changed chunks.
7. Storing raw ad events and aggregating at query time (won't scale).
8. Ignoring late/out-of-order events in real-time aggregation.

---

## Interview drill-down Q&A

1. **"How does autocomplete return top-K in O(prefix)?"** Precompute and cache the top-K completions at each trie node during an offline build; query walks to the node and returns the cached list.
2. **"Doc vs term partitioning for a search index?"** Doc-partitioned (local index): cheap writes, scatter-gather reads, each shard parallel — the default. Term-partitioned: single-shard reads but multi-shard writes and hot-term skew.
3. **"BM25 then what?"** Two-stage funnel: cheap BM25 retrieval for top ~1000, then expensive ML re-rank for the top ~100 shown.
4. **"How do you prevent double charges on a flaky network?"** Idempotency keys deduped server-side (and passed to the PSP); on timeout, query status instead of blind retry; reconcile asynchronously.
5. **"Why a double-entry ledger?"** Immutable, auditable, balances derived from append-only entries; enables reconciliation; avoids lost-update bugs of a mutable balance.
6. **"How do you avoid double-booking a seat under contention?"** Atomic conditional transition (CAS `WHERE state='available'` / SELECT FOR UPDATE), temporary hold with TTL, convert on payment; waiting room for hot events.
7. **"How does Dropbox sync a 1-byte change to a 1 GB file efficiently?"** Content-defined chunking + delta sync: only the changed chunk's hash differs, upload that one chunk; manifest updated.
8. **"How is storage deduplicated?"** Content-addressed chunks: identical chunks share one stored copy; files are manifests of chunk hashes.
9. **"How do you handle concurrent offline edits in Drive?"** Version vectors detect conflicts; create a conflicted copy (or merge) — never silently overwrite.
10. **"Real-time ad counts at millions/s — exact or approximate?"** Stream pre-aggregation with event-time windows for near-real-time (approximate, HLL for uniques); nightly batch recomputes exact counts for billing (Lambda).
11. **"How do you handle late ad-click events?"** Event-time windows + watermarks + allowed lateness; dedup by event id for at-least-once delivery.
12. **"Where must payments be strongly consistent vs eventually?"** Ledger writes/inventory decrement strongly consistent (linearizable); notifications, analytics, dashboards eventually consistent.

---

## Practice exercises

1. Design Google-scale typeahead handling 10 B queries/day with trending terms surfacing within minutes. Specify the build pipeline, sharding, and trending overlay.
2. Design a search system for an e-commerce catalog (filters: price, brand, in-stock; relevance + popularity). Sharding, NRT indexing, and the ranking funnel.
3. Design a payment service integrating Stripe that must never double-charge across client retries, app crashes, and PSP timeouts. Detail idempotency, the ledger, the state machine, and reconciliation.
4. Design seat booking for a 100 K-demand / 10 K-seat concert. Prevent double-booking and overselling; handle the thundering herd at on-sale.
5. Design Dropbox sync including offline conflict resolution and sharing. Show the chunking, dedup, metadata vs block split, and the conflict case.

---

## Further reading

- Alex Xu, *System Design Interview* Vol 1 & 2 — typeahead, search, payment, hotel/ticket reservation, Google Drive, ad click aggregation chapters.
- Elasticsearch/Lucene docs (inverted index, segments, scatter-gather); the BM25 paper (Robertson).
- Stripe engineering: idempotency, "Designing robust and predictable APIs with idempotency"; ledger/double-entry accounting references.
- Dropbox tech blog: "Streaming File Synchronization," content-defined chunking; rsync algorithm.
- "HyperLogLog" (Flajolet); Nathan Marz, *Big Data* (Lambda architecture); Jay Kreps, "Questioning the Lambda Architecture" (Kappa).

---

## Graded Interview Exercise Addendum

Use this after the practice exercises. Treat it as the deliverable for a timed mock, not as extra reading.

### Timed exercise

45 minutes. Produce the smallest complete answer that preserves the core invariant of this module.

### Expected artifacts

- Scope and non-goals.
- Requirements and constraints.
- Back-of-the-envelope estimate or complexity analysis.
- API, class model, or operation contract.
- Data model and ownership boundaries.
- Architecture or object interaction diagram.
- Bottleneck table.
- Failure-mode table.
- Observability, test, or validation plan.
- Trade-off recap with one explicit alternative rejected.

### Passing criteria

- The main invariant is stated explicitly.
- The design handles the happy path and at least two realistic failures.
- The API/data model/class model is concrete enough to implement.
- The answer has one clear trade-off, not a list of technologies.
- The candidate can cut scope if interrupted.

### Strong-hire criteria

- Quantifies the design or complexity before optimizing.
- Defends a decision under pushback.
- Names migration, rollback, cost, security, or operability where relevant.
- Identifies what changes at 10x scale or stricter correctness.
- Includes a recovery plan for a wrong first answer.

### Red flags

- Starts drawing components before clarifying the invariant.
- Uses a tool, pattern, queue, cache, or consensus without explaining why.
- Ignores failure modes, testing, and observability.
- Gives a memorized answer that does not adapt to the prompt.
- Cannot explain what to cut in a shorter interview.

### Model answer outline

1. One-sentence framing.
2. Requirements and non-goals.
3. Estimate or complexity bound.
4. Core design.
5. Deep dive into the hardest mechanism.
6. Failure/operability plan.
7. Trade-off recap and alternative rejected.
