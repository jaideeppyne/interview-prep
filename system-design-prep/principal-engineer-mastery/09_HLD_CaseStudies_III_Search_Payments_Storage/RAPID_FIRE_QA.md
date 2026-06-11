# Rapid-Fire Q&A — Correctness & Specialized HLD Case Studies (L6/L7)

> **Canonical numbers:** FST serving **~600 MB** compressed (`GOLD_STANDARD_MOCK_SEARCH.md`); marketplace fee split: compute fee in minor units first, merchant gets **amount − fee** (e.g. 4999¢ → fee 50¢ + merchant 4949¢) — see `GOLD_STANDARD_MOCK.md`.

## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

Flashcard bank for Principal/Staff system design interviews. Each card is a tight question→answer pair. Optimized for recall under pressure: signature decisions first, hard follow-ups second.

---

## Typeahead / Autocomplete

**Q [must]:** What are the headline numbers you assume for a Google-scale typeahead?
**A:** ~5B searches/day, ~10% generate suggestions, p99 latency budget ~100ms end-to-end (so ~50ms server-side). Index ~hundreds of millions of unique prefixes; QPS in the millions at peak.

**Q [must]:** Why is the latency budget so brutal for typeahead vs normal search?
**A:** A request fires on (nearly) every keystroke, so you get 4-6x the query volume of an actual search and the user perceives lag if the suggestion doesn't render before the next keystroke (~50-100ms typing cadence).

**Q [must]:** Core data structure for prefix matching?
**A:** A trie (prefix tree) where each node = one character; the path root→node spells a prefix. Terminal/branch nodes store the top-K completions for that prefix.

**Q [must]:** Why precompute top-K at each trie node instead of walking the subtree per query?
**A:** Walking the subtree to rank candidates is O(subtree size) per keystroke — far too slow. Storing top-K (e.g. K=5-10) at the node makes a query an O(prefix length) walk + a constant read.

**Q [must]:** How do you build the top-K at each node?
**A:** Post-order DFS: each node merges the top-K lists of its children plus its own terminal weight, keeping only the K highest-scored. Equivalent to a merge of sorted lists capped at K.

**Q [must]:** What's the trade-off of storing top-K at every node?
**A:** Massive space blowup (each completion duplicated along every prefix it satisfies) for O(L) query latency. You bound it by only materializing top-K at branch points / sampled depths and falling back to subtree scan rarely.

**Q [must]:** How do you score/rank suggestions?
**A:** Primarily historical query frequency (popularity), often time-decayed, blended with personalization signals (user history, location) and freshness boosts. Score is precomputed offline into the node weights.

**Q [must]:** How do you keep the trie fresh as query popularity shifts?
**A:** Two-tier: a heavy offline rebuild (hours/daily) from aggregated logs, plus a lightweight real-time layer that captures trending terms via stream aggregation and overlays them at serve time.

**Q [must]:** How do you aggregate query frequencies at scale to feed the trie?
**A:** Stream queries → partition by query string → count in a windowed aggregator (Flink/Spark) → write top queries to a store. Sampling (e.g. 1/100) is acceptable since you only need relative ordering for top-K.

**Q [must]:** The trie is too big for one machine. How do you shard it?
**A:** Shard by prefix range / first 1-2 characters, or hash of the prefix. A query for prefix P routes deterministically to the shard owning P. Replicate hot shards (common prefixes) more heavily.

**Q [must]:** Problem with sharding by first character?
**A:** Severe skew — far more queries start with common letters/terms. Use a balanced split (assign character ranges by traffic, not alphabetically) or hash-shard and accept that prefix locality is lost.

**Q [must]:** How do you serve the trie — disk or memory?
**A:** In memory. The serving tier holds the (sharded) FST/trie in RAM for sub-ms lookups; persistence is just for rebuild/recovery. Canonical compressed FST is **~600 MB** total — shard for QPS (~50 shards at peak), not storage.

**Q [must]:** How do you handle typos / fuzzy matching in typeahead?
**A:** Edit-distance-tolerant matching via a Levenshtein automaton or precomputed common-misspelling map; or a secondary correction pass. Most interviews scope this out initially, then add it as an extension.

**Q [must]:** How do you debounce on the client to protect the backend?
**A:** Client waits ~50-100ms of typing inactivity before firing, cancels in-flight requests on new keystrokes, and caches prefix results locally so backspace/retype hits cache, not the server.

**Q [must]:** How do you prevent offensive or unsafe suggestions?
**A:** A blocklist/policy filter applied at index-build time (drop disallowed completions) and a runtime safety filter; some terms are suppressed entirely or only shown above a confidence threshold.

**Q [must]:** Why not just use a SQL `LIKE 'prefix%'` query?
**A:** It can use an index for prefix scans but can't cheaply return top-K by popularity across millions of completions per keystroke at millions of QPS; the trie precomputes exactly that.

**Q [must]:** How does personalization fit without exploding the trie?
**A:** Keep a global trie for the base ranking, then re-rank the top-N candidates at serve time using a per-user feature lookup. Don't bake per-user data into the shared trie.

**Q [must]:** What caching layers exist for typeahead?
**A:** Client-side prefix cache, an edge/CDN cache for the most common short prefixes (huge hit rate since prefixes are heavily Zipf-distributed), and in-memory serving tier. Most keystrokes never reach the trie shard.

**Q [must]:** How do you measure typeahead quality?
**A:** Suggestion CTR, mean reciprocal rank of the chosen suggestion, fraction of searches that used a suggestion, and coverage (queries with ≥1 good suggestion). Plus p99 latency as a hard SLO.

---

## Search Engine / Inverted Index

**Q [must]:** What is an inverted index?
**A:** A map from term → posting list of documents containing that term (with positions, term frequency, etc.). It inverts the doc→terms relationship so you can answer "which docs contain word W" in O(1) lookup + list scan.

**Q [must]:** Sketch the offline indexing pipeline.
**A:** Crawl → parse/extract text → tokenize + normalize (lowercase, stem, stopword removal) → build per-shard inverted index → compute scoring stats (term freq, doc freq, doc length) → publish index segments to serving tier.

**Q [must]:** Document partitioning vs term partitioning — define both.
**A:** Document partitioning (local index): each shard holds a full inverted index for a subset of docs. Term partitioning (global index): each shard owns a subset of terms and the full posting list for those terms across all docs.

**Q [must]:** Which partitioning do real web search engines use and why?
**A:** Document partitioning. A query fans out to all shards in parallel, each returns its local top-K, and a merger combines them. It load-balances naturally, isolates failures, and avoids giant single-term posting lists on one node.

**Q [must]:** Downside of document partitioning?
**A:** Every query touches every shard (fan-out = shard count), so tail latency is governed by the slowest shard and total work grows with cluster size. You mitigate with tiering and replication.

**Q [must]:** When is term partitioning attractive, and its failure mode?
**A:** Low fan-out per query (only shards owning the query's terms are hit), good for concurrency. But hot terms create giant skewed posting lists and a multi-term query must intersect lists across nodes (network-heavy); load is uneven.

**Q [must]:** How do you compute relevance — what's the baseline?
**A:** TF-IDF or BM25 as the textual relevance signal, combined with query-independent signals (PageRank/authority, freshness, click signals) in a learned ranking model (learning-to-rank) for the final order.

**Q [must]:** Why BM25 over plain TF-IDF?
**A:** BM25 adds term-frequency saturation (diminishing returns on repeated terms) and document-length normalization, which empirically ranks better than raw TF-IDF on web/document corpora.

**Q [must]:** How do you get top-K results fast without scanning entire posting lists?
**A:** Dynamic pruning algorithms like WAND / BlockMax-WAND: skip documents that can't beat the current K-th best score using per-block max-score upper bounds. Posting lists are sorted/structured to allow skipping.

**Q [must]:** How do you handle multi-word queries (AND semantics)?
**A:** Intersect the posting lists of each term. Process shortest list first, and use skip pointers / galloping search to advance through the longer lists efficiently rather than linear scan.

**Q [must]:** How do you compress posting lists?
**A:** Delta-encode doc IDs (store gaps) then variable-byte or PForDelta / Roaring bitmap encoding. Sorted doc IDs make gaps small; compression cuts I/O and lets more index sit in RAM.

**Q [must]:** How do you serve fresh documents when the main index rebuilds slowly?
**A:** A small, frequently-updated real-time index segment in memory holds recent docs; queries hit both the large static segments and the fresh segment, merging results. Periodic compaction folds fresh data into static segments (LSM-like).

**Q [must]:** Why are inverted indexes typically immutable segments?
**A:** In-place updates to posting lists are expensive and fragmenting. Instead, write new immutable segments and merge/compact them (as in Lucene), and handle deletes with a tombstone bitmap filtered at query time.

**Q [must]:** How do you scale read throughput?
**A:** Replicate each document shard N ways behind a load balancer. Fan-out hits one replica per shard; replicas serve independent queries, so QPS scales with replica count while shard count handles corpus size.

**Q [must]:** Two-phase ranking — why?
**A:** Phase 1: cheap retrieval (BM25 + pruning) gets ~1000 candidates per shard fast. Phase 2: expensive ML re-ranking (rich features, possibly cross-shard) on the merged few-hundred candidates. Keeps cost bounded.

**Q [must]:** How do you support phrase / proximity queries?
**A:** Store term positions in postings; a phrase match requires the terms appear at adjacent (or near) positions in the same doc. Positional intersection is more expensive, so it's done after the cheaper doc-level AND.

**Q [must]:** How do you handle the crawl's scale and politeness?
**A:** Distributed crawlers with a URL frontier (priority queue), per-domain rate limiting and robots.txt compliance, dedup via URL/content hashing, and freshness-based re-crawl scheduling.

**Q [must]:** How do you dedup near-duplicate documents?
**A:** SimHash / MinHash fingerprints; documents with Hamming/Jaccard similarity above threshold are clustered and only the canonical one is indexed, saving index space and improving result quality.

**Q [must]:** How do you decide shard count?
**A:** Bound per-shard index size so a single shard fits in RAM and meets the per-shard latency target (e.g. ≤a few GB, ≤tens of ms). Corpus size / target shard size = shard count, then add replicas for QPS.

**Q [must]:** What's the tiered-index optimization for tail latency/cost?
**A:** Keep a small high-quality tier (top documents) that answers most queries fully; only fall through to the large tier when the small tier yields too few/low-confidence results. Saves fan-out on the common case.

---

## Payment System

**Q [must]:** What is the single most important correctness property of a payment system?
**A:** Exactly-once financial effect: a given payment must move money once and only once, even under retries, duplicate requests, timeouts, and partial failures. Achieved via idempotency + a ledger, not by hoping the network behaves.

**Q [must]:** How do you implement idempotency for payment requests?
**A:** Client sends a unique idempotency key per logical payment. Server stores key→result; a retry with the same key returns the stored result instead of charging again. The key + result write must be atomic with the charge.

**Q [must]:** Where does the idempotency key live and for how long?
**A:** In a fast durable store (e.g. a DB table or Redis with persistence) keyed uniquely, retained at least as long as clients might retry (hours to days). A unique constraint on the key enforces single execution.

**Q [must]:** What is the ledger and why double-entry?
**A:** An append-only record of every money movement. Double-entry: every transaction writes balanced debit + credit entries (sum to zero), so the books are always internally consistent and balances are derivable by summing entries.

**Q [must]:** Why is the ledger append-only / immutable?
**A:** Auditability and correctness: you never mutate or delete an entry. Corrections are new compensating entries (reversals). This gives a complete, tamper-evident history and makes reconciliation possible.

**Q [must]:** How do you debit one account and credit another atomically across services?
**A:** Use a transaction within a single ledger DB if co-located, or the Saga pattern with compensating transactions across services, coordinated through an orchestrator/state machine and an outbox for reliable event emission.

**Q [must]:** What is the outbox pattern and why use it here?
**A:** Write the business state change and an "event to publish" row in the same local DB transaction; a relay reads the outbox and publishes to the message bus. Prevents the dual-write problem (DB committed but event lost, or vice versa).

**Q [must]:** Why avoid 2PC / distributed transactions for payments?
**A:** 2PC blocks on coordinator failure, holds locks across services, and scales poorly. Sagas with idempotent steps + compensations give availability and eventual consistency without a blocking coordinator.

**Q [must]:** What is reconciliation and why is it mandatory?
**A:** A periodic (often nightly) job that compares your internal ledger against external sources of truth — bank statements, payment-processor settlement files — and flags mismatches. It's the backstop that catches bugs/drift no amount of in-line code guarantees.

**Q [must]:** What do you do when reconciliation finds a discrepancy?
**A:** Quarantine the transaction, alert, and resolve via compensating ledger entries or manual ops — never silently auto-adjust. Track a discrepancy rate as a key health metric.

**Q [must]:** How do you model a payment's lifecycle?
**A:** As an explicit state machine: e.g. CREATED → AUTHORIZED → CAPTURED → SETTLED, with FAILED/REVERSED/REFUNDED branches. Transitions are durable, idempotent, and only legal edges are allowed.

**Q [must]:** Authorization vs capture — why split them?
**A:** Auth holds funds and validates the card; capture actually moves money (possibly later, e.g. when goods ship). Splitting supports holds, partial captures, and cancellations without double-charging.

**Q [must]:** How do you handle a payment processor timeout (you don't know if it succeeded)?
**A:** Don't blindly retry the charge. Re-query the processor by your idempotency key/transaction ID to learn the true outcome, or retry with the same idempotency key so the processor dedups. Reconcile later as a safety net.

**Q [must]:** Consistency model for balances — strong or eventual?
**A:** Strong for the authoritative ledger / balance check (you must not double-spend a balance), achieved via row locks or conditional updates. Read-side aggregates/dashboards can be eventually consistent.

**Q [must]:** How do you prevent double-spend on a wallet balance?
**A:** Atomic conditional decrement: `UPDATE balance SET amt = amt - X WHERE id = ? AND amt >= X` (or SELECT ... FOR UPDATE within a txn). The row lock serializes concurrent debits; insufficient funds → no-op.

**Q [must]:** How do you handle exactly-once when consuming payment events from a queue?
**A:** Idempotent consumers: dedup by event/message ID against a processed-IDs store, and make the side effect itself idempotent (e.g. upsert on idempotency key). Assume at-least-once delivery from the bus.

**Q [must]:** How do you ensure PCI compliance / not store raw card data?
**A:** Tokenize: send card data directly to a PCI-compliant vault/processor that returns a token; your systems store and use only the token. Reduces PCI scope drastically.

**Q [must]:** How do you scale ledger writes?
**A:** Partition the ledger by account/customer ID so each account's entries are co-located and serializable; cross-account transfers touch two partitions and use a saga. Hot accounts get dedicated handling.

**Q [must]:** How do you compute a current balance efficiently if the ledger is append-only and huge?
**A:** Maintain a materialized balance per account updated transactionally with each entry, and/or periodic snapshots (checkpoints) so you only sum entries since the last snapshot rather than from the beginning of time.

**Q [must]:** How do you handle currency and rounding correctly?
**A:** Store money as integer minor units (cents) — never floats. For marketplace splits: compute the platform fee in minor units first (`fee = round(amount × rate)`), merchant gets **amount − fee** (remainder stays with merchant so debits = credits). Example: 4999¢ at 1% → fee 50¢, merchant 4949¢. Document the rule once; never use floats mid-flow.

**Q [must]:** What ordering guarantees do you need for a single account's transactions?
**A:** Per-account total ordering (serialize debits/credits) so balance checks are correct. Across accounts, no global order is required, which is what makes partition-by-account scale.

**Q [must]:** How do you implement refunds correctly?
**A:** As a new linked transaction (compensating ledger entries), idempotent on a refund key, bounded by the original captured amount, and itself going through the processor. Never mutate the original payment record.

**Q [must]:** What's your fraud/risk hook in the flow?
**A:** A synchronous risk check at authorization (rules + ML score) that can decline/hold, plus async monitoring. It must be fast (low ms) on the critical path or fail-open/closed per policy.

---

## Ticket / Seat Booking

**Q [must]:** What's the central correctness challenge in seat booking?
**A:** Preventing double-booking: two users must never both confirm the same seat, even under massive concurrent demand (flash sale / popular event) where thousands contend for the same few seats.

**Q [must]:** Walk through the seat reservation lifecycle.
**A:** AVAILABLE → HELD (reserved, TTL countdown) → BOOKED (paid/confirmed). If payment doesn't complete before the TTL expires, the hold auto-releases back to AVAILABLE.

**Q [must]:** Why a temporary hold/TTL instead of locking until payment finishes?
**A:** Users abandon checkout; an indefinite lock would strand seats. A short TTL (e.g. 5-10 min) reserves the seat during checkout but guarantees it returns to inventory if the user vanishes.

**Q [must]:** How do you implement the hold atomically?
**A:** Compare-and-set: atomically transition the seat row from AVAILABLE→HELD only if currently AVAILABLE (`UPDATE ... WHERE seat_id=? AND status='AVAILABLE'`). Affected-rows=0 means someone else got it. The DB row lock serializes contenders.

**Q [must]:** How do you implement the TTL expiry?
**A:** Store an expiry timestamp on the hold; either a sweeper job releases expired holds, or use a store with native TTL (Redis key expiry) plus lazy checks at read time so an expired hold is treated as available.

**Q [must]:** Why is CAS preferred over SELECT-then-UPDATE here?
**A:** SELECT-then-UPDATE has a race window between read and write (TOCTOU). A single conditional UPDATE (CAS) is atomic in the DB, eliminating the window without an explicit application-level lock.

**Q [must]:** How do you handle a flash sale where 100k users hit the same 1k seats?
**A:** A virtual waiting room / queue throttles entry to the booking service so backend concurrency stays bounded; seat-level CAS handles the residual contention; over-provisioned read replicas serve the seat-map browsing load.

**Q [must]:** Strong or eventual consistency for inventory?
**A:** Strong for the seat-status write path — double-booking is unacceptable. The seat map shown to browsers can be slightly stale (eventual), with the authoritative check happening at hold time.

**Q [must]:** How do you avoid showing a seat as available when it's actually held?
**A:** Accept brief staleness in the browse view but always re-validate at hold via CAS; if it fails, prompt the user to pick again. Optionally push hold events to refresh the map in near-real-time.

**Q [must]:** How do you partition seat inventory?
**A:** By event (and within a large event, by section), so each event's seats are co-located and contention is contained. A popular event becomes its own hot partition you can isolate and scale independently.

**Q [must]:** What if the payment succeeds but the booking write fails (or vice versa)?
**A:** Tie them with a saga/idempotency key: payment captured but seat not booked triggers either a retry to finalize the booking or an automatic refund (compensation). The hold's TTL prevents the seat from being lost meanwhile.

**Q [must]:** How do you handle "select N adjacent seats together"?
**A:** Treat the group as one atomic reservation: attempt to CAS all N seats in a single transaction; if any fails, roll back the whole group (release the ones you grabbed) and report failure.

**Q [must]:** How do you prevent one user/bot from holding huge swaths of inventory?
**A:** Per-user hold limits, rate limiting, CAPTCHA/waiting-room, and bot detection. Enforce a max concurrent holds and seats-per-transaction cap at the booking service.

**Q [must]:** Can you use Redis as the source of truth for seats?
**A:** You can use Redis for fast holds/TTL, but the authoritative confirmed booking should be in a durable transactional store. A common design: Redis for the fast hold layer, DB for committed bookings, reconciled on confirm.

**Q [must]:** What idempotency do you need on the confirm/booking endpoint?
**A:** A booking idempotency key so a client retry after a timeout doesn't create two bookings or double-charge; the confirm operation upserts on that key.

**Q [must]:** How do you scale reads for the seat map during a hot event?
**A:** Cache the seat map at the edge/CDN with short TTL and serve from replicas; only the (small) write path of holds/confirms hits the strongly-consistent primary. Reads vastly outnumber writes.

---

## Dropbox / Google Drive File Sync

**Q [must]:** Why chunk files instead of syncing whole files?
**A:** So you only upload/download the parts that changed (delta sync), dedup identical chunks across files/users, parallelize transfer, and resume interrupted uploads. Typical chunk size ~4MB.

**Q [must]:** How do you chunk — fixed or content-defined?
**A:** Content-defined chunking (rolling hash, e.g. Rabin fingerprint) is preferable so an insertion near the start doesn't reshuffle all downstream chunk boundaries; fixed-size is simpler but suffers the "boundary shift" problem on edits.

**Q [must]:** How does chunk-level deduplication work?
**A:** Hash each chunk (e.g. SHA-256); the content hash is its ID. Before uploading, ask the server if that hash exists; if so, skip the upload and just reference it. Identical content is stored once globally (or per-namespace).

**Q [must]:** What are the core services in a Dropbox-like design?
**A:** A metadata service (file tree, versions, chunk lists, who has what), a block/chunk storage service (content-addressed blobs in object storage like S3), a notification/sync service (tells clients about changes), and the client agent.

**Q [must]:** How does a client learn another device changed a file?
**A:** Long-polling or a persistent connection to a notification service; on change, the server pushes a cursor/notification and the client pulls the metadata delta, then fetches only the new chunks it lacks.

**Q [must]:** What is the metadata you store per file?
**A:** File path/name, version, size, an ordered list of chunk hashes, modification time, and a per-namespace monotonically increasing version/cursor used to compute deltas since the client last synced.

**Q [must]:** How do you do delta sync efficiently?
**A:** Client sends its last-known cursor; server returns the changed files and their new chunk lists since that cursor. Client diffs old vs new chunk lists and downloads only the chunks whose hashes it doesn't already have locally.

**Q [must]:** How do you handle conflicting edits to the same file from two offline devices?
**A:** Detect via version vectors / parent-version mismatch: both edited version N. Don't silently overwrite — keep both as a "conflicted copy" (Dropbox's approach) or resolve via last-writer-wins with the loser preserved.

**Q [must]:** Why version vectors over last-writer-wins timestamps for conflict detection?
**A:** Wall-clock timestamps can't reliably distinguish concurrent edits from sequential ones (clock skew) and silently lose data. Version vectors capture causal history so you can tell concurrent edits apart and preserve both.

**Q [must]:** How do you store chunks durably and cheaply?
**A:** Content-addressed objects in blob storage (S3/GCS) keyed by chunk hash, with multi-region replication/erasure coding for durability. Metadata DB stores the hash→location mapping and reference counts.

**Q [must]:** How do you garbage-collect chunks no longer referenced?
**A:** Reference counting or mark-and-sweep over the metadata: a chunk with zero referencing file-versions becomes eligible for deletion. Run GC carefully/asynchronously to avoid deleting a chunk a concurrent upload just referenced.

**Q [must]:** What consistency model for file metadata?
**A:** Strong/read-your-writes for a user's own namespace (you must see your own latest change), so metadata lives in a transactional/strongly-consistent store; chunk storage is eventually consistent and durable.

**Q [must]:** How do you keep the upload resumable and fault-tolerant?
**A:** Upload chunks independently with the server tracking which chunk hashes are received; on resume, the client re-queries received chunks and uploads only the missing ones. No single giant atomic upload.

**Q [must]:** How do you compress / minimize bandwidth further?
**A:** Compress chunks before transfer, dedup at the chunk level (skip already-present hashes), and for small edits send only changed chunks. Optionally client-side encryption before upload for security.

**Q [must]:** How do you handle very large files (e.g. 50GB)?
**A:** Split into thousands of chunks uploaded in parallel; metadata holds the ordered hash list; download streams/reassembles in order. The chunk list itself may be large, so it can be paginated or stored as its own object.

**Q [must]:** How do you scale the metadata service?
**A:** Shard by user/namespace ID so a user's whole tree is co-located (tree operations stay local), with read replicas for sync-status reads. Cross-user sharing is handled via shared-namespace references.

**Q [must]:** How does sharing a folder across users work?
**A:** A shared namespace that multiple users mount; permissions stored separately; changes propagate to all members via their notification channels. Chunk dedup means the shared content isn't physically duplicated per member.

**Q [must]:** What's the watcher mechanism on the client?
**A:** A filesystem watcher (inotify/FSEvents) detects local changes, hashes affected chunks, computes the diff against last-synced metadata, and queues uploads. A monitor/queue decouples detection from transfer.

---

## Ad Click Aggregation

**Q [must]:** What's the core problem in ad-click aggregation?
**A:** Ingest a huge firehose of click/impression events (millions/sec at peak), aggregate counts by dimensions (ad ID, campaign, time window) in near-real-time for dashboards/billing, while being correct enough to charge advertisers.

**Q [must]:** What's the standard architecture and why?
**A:** Lambda architecture: a fast speed layer (stream processing) for low-latency approximate results plus a batch layer (recompute from raw logs) for accurate, corrected results. The serving layer merges both.

**Q [must]:** Why keep a batch layer if the streaming layer already aggregates?
**A:** The stream layer is approximate and can miss/double-count under failures or late data; the nightly batch recompute over the immutable raw log is the source of truth that corrects the speed layer's drift — critical because money is involved.

**Q [must]:** What is a watermark in stream processing?
**A:** A monotonically advancing marker asserting "no more events with timestamp ≤ T are expected." It lets you decide when a time-window aggregation is complete and can be emitted, despite out-of-order arrivals.

**Q [must]:** Why are watermarks necessary here?
**A:** Events arrive out of order and late (mobile devices buffer offline, network delays). Watermarks bound how long you wait for stragglers before finalizing a window, trading completeness vs latency.

**Q [must]:** Event time vs processing time — which do you aggregate on?
**A:** Event time (when the click actually happened), not processing time, so results are correct regardless of ingestion delays. This is exactly why watermarks/late-data handling are needed.

**Q [must]:** How do you handle late events that arrive after the watermark passed?
**A:** Allow a grace/lateness period that reopens the window for late updates, or route very-late events to a side output for the batch layer to reconcile. Billing relies on the batch correction for the long tail.

**Q [must]:** How do you count unique users (e.g. unique reach) at this scale cheaply?
**A:** HyperLogLog: a probabilistic cardinality estimator using ~kilobytes to count billions of distinct items with ~1-2% error, and it's mergeable across shards/windows — exact distinct counts would need prohibitive memory.

**Q [must]:** When is HLL acceptable vs not?
**A:** Acceptable for reach/unique-views dashboards where ~1% error is fine; not acceptable for billing exact clicks (use exact counts there). Choose approximate structures only where the error is tolerable.

**Q [must]:** How do you achieve exactly-once counting for billing?
**A:** Dedup events by a unique event ID and use a stream processor with exactly-once semantics (checkpointed offsets + idempotent/transactional sinks), and reconcile against the batch recompute. At-least-once + dedup is the practical path.

**Q [must]:** How do you partition the event stream?
**A:** Partition by aggregation key (e.g. ad ID or campaign ID) so all events for a key land on the same processor instance, enabling local stateful aggregation without cross-shard coordination. Watch for hot keys (viral ads).

**Q [must]:** How do you handle a hot key (one ad getting a huge share of clicks)?
**A:** Salt the key (split into ad_id + random bucket) to spread load across partitions, aggregate sub-counts in parallel, then sum the buckets in a second stage. Or pre-aggregate at the edge before the main pipeline.

**Q [must]:** How do you detect/filter click fraud?
**A:** Rules + ML on signals (click rate per IP/device, time-to-click, bot fingerprints); flag/exclude fraudulent clicks before billing. Often a separate scoring stage so billing counts only validated clicks.

**Q [must]:** What storage do you use for the aggregated time-series results?
**A:** A time-series / OLAP store (e.g. a columnar store, Druid, Cassandra, or time-partitioned tables) keyed by (dimension, time bucket) supporting fast range and rollup queries for dashboards.

**Q [must]:** How do you support multiple time granularities (minute, hour, day)?
**A:** Roll up: compute fine-grained (per-minute) aggregates in the stream, then progressively aggregate up to hour/day either in the pipeline or at query time. Pre-rolled coarse buckets keep dashboard queries fast.

**Q [must]:** How do you make the ingestion pipeline durable against consumer crashes?
**A:** Buffer raw events in a replayable, retained log (Kafka) with checkpointed consumer offsets; on crash, restart from the last checkpoint and reprocess. The retained raw log also feeds the batch layer.

**Q [must]:** Why retain the raw event log immutably?
**A:** It's the source of truth: enables batch recompute, reprocessing after bug fixes, auditing, and onboarding new aggregations historically. Aggregates are derived and disposable; raw events are not.

**Q [must]:** How do you reconcile speed-layer and batch-layer numbers for the serving view?
**A:** Serve batch results for finalized older windows and stream results for the recent window not yet covered by batch; as batch catches up, it overwrites the speed-layer estimate for that window. Track the divergence as a metric.

**Q [must]:** How do you bound aggregation state memory in the stream layer?
**A:** Only keep state for currently-open windows; once the watermark closes a window, emit and evict it. Use incremental aggregation (running sums) not buffered raw events, and spill large state to RocksDB-backed state backends.

**Q [must]:** What end-to-end latency is realistic for the speed layer?
**A:** Seconds to low minutes for near-real-time dashboards; the batch-corrected, billing-grade numbers land hours later (e.g. next-day). Communicate this two-tier SLA explicitly to advertisers.

---

## Cross-Cutting Correctness Themes (quick recall)

**Q [curveball]:** Idempotency — one-line definition for interviews?
**A:** The same operation applied multiple times has the same effect as applying it once; achieved with a client-supplied key + dedup store, essential under at-least-once delivery and retries.

**Q [curveball]:** Exactly-once delivery — is it real?
**A:** Not at the network layer. You get at-least-once delivery + idempotent processing = effectively-once. Frameworks calling it "exactly-once" mean checkpointed offsets + transactional/idempotent sinks, not magic.

**Q [curveball]:** Saga vs 2PC — one-liner?
**A:** 2PC: synchronous, blocking, strong but fragile and non-scalable. Saga: sequence of local transactions with compensating actions on failure — available and scalable at the cost of eventual consistency.

**Q [curveball]:** Outbox pattern — why?
**A:** To atomically commit a state change and the intent to publish its event in one local transaction, then relay reliably — solving the dual-write inconsistency between DB and message bus.

**Q [curveball]:** CAS / conditional write — where did it show up?
**A:** Seat holds (AVAILABLE→HELD), wallet decrements (amt ≥ X), and optimistic concurrency on file metadata versions. It's the lock-free way to serialize contending writers via the storage layer.

**Q [curveball]:** Lambda architecture — one-liner and its main critique?
**A:** Speed layer (fast/approximate) + batch layer (slow/accurate) merged at serving. Critique: maintaining two codepaths is costly; Kappa architecture (one streaming path with replay) is the modern alternative when the engine is strong enough.

**Q [curveball]:** Reconciliation — universal principle?
**A:** Never trust in-line code alone for money/inventory; run an independent periodic job comparing your records against an authoritative external source and surface discrepancies. Defense in depth for correctness.

**Q [curveball]:** Precompute vs query-time compute — the recurring tradeoff?
**A:** Typeahead top-K and search rollups precompute to hit latency SLOs at the cost of storage and freshness; you reach for precompute when read latency/QPS dominates and the read pattern is predictable.
