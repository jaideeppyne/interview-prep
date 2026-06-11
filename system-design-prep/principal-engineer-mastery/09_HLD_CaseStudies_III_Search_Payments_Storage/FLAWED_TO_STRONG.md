# Flawed to Strong — Search, Payments & Storage

Use these drills after reading the mocks. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: Payment exactly-once myth

**Weak answer:**

> Make the payment API exactly once.

**Why it fails:**

Networks timeout and PSP outcomes can be unknown; exactly-once *calls* are not guaranteed over the wire.

**Interviewer pushback:**

> Client retries after a timeout. How do you know whether money moved?

**Strong repair:**

Use idempotency keys, immutable double-entry ledger, per-payment state machine, PSP status query on unknown outcome, and async reconciliation — aim for exactly-once *effect*, not exactly-once delivery.

**One-sentence lesson:**

Money correctness is at-least-once delivery plus idempotent processing and reconciliation, never a magic RPC guarantee.

## Drill 2: Mutable balance column

**Weak answer:**

> Store `balance` on the account row and decrement it on charge.

**Why it fails:**

A mutable aggregate has no audit trail, suffers lost-update races, and gives no global invariant to detect corruption — the exact trap flagged in the payment mock.

**Interviewer pushback:**

> Why not cache the balance for speed and update it in place?

**Strong repair:**

Append-only double-entry ledger as source of truth; derive balances from entries; cache materialized balance as a read model; reconcile ledger against PSP settlement files.

**One-sentence lesson:**

For money, immutability and auditability beat a fast `UPDATE balance = balance - x`.

## Drill 3: Term-partitioned search index by default

**Weak answer:**

> Shard the inverted index by term so each query hits one shard.

**Why it fails:**

Hot terms become single-shard hotspots; multi-term AND queries cross shards; writes fan out to every shard touching a document.

**Interviewer pushback:**

> Single-term lookup sounds faster — defend doc-partitioning.

**Strong repair:**

Default to **doc-partitioned** shards: scatter-gather per query, merge local top-K, then ML re-rank the merged candidate set; reserve term-partitioning only for specialized workloads.

**One-sentence lesson:**

Doc-partitioning trades scatter-gather latency for even load and cheap writes — the standard search-engine trade.

## Drill 4: Typeahead subtree walk

**Weak answer:**

> Walk the trie prefix and search the subtree for top completions.

**Why it fails:**

Subtree search is O(subtree size), ignores ranking/trending, and cannot serve <100 ms at scale.

**Interviewer pushback:**

> How do you return top-K in O(prefix length)?

**Strong repair:**

Offline-build trie with **precomputed top-K per node**, shard by prefix, edge-cache hot prefixes, and merge a small trending overlay at read time.

**One-sentence lesson:**

Typeahead is a serving problem — precompute rankings at build time, not query time.

## Drill 5: Seat read-then-write

**Weak answer:**

> `SELECT` seat availability, then `UPDATE` if free.

**Why it fails:**

Two concurrent checkouts pass the read and both write — classic TOCTOU double-booking under a 100K-demand / 10K-seat on-sale.

**Interviewer pushback:**

> Would `SELECT … FOR UPDATE` on the whole seat table work?

**Strong repair:**

Per-seat state machine (`AVAILABLE → HELD → BOOKED`) with **atomic conditional CAS** (`UPDATE … WHERE state='AVAILABLE'`), hold TTL, payment-confirm idempotency key, and a **waiting room** to pace the herd.

**One-sentence lesson:**

Inventory correctness needs one atomic winner per seat, not a lock held across human checkout time.

## Drill 6: Re-upload the whole file

**Weak answer:**

> On edit, upload the full file again to object storage.

**Why it fails:**

A 1-byte change to a 1 GB file re-uploads 1 GB; bandwidth and sync latency collapse.

**Interviewer pushback:**

> How does Dropbox-style sync stay efficient?

**Strong repair:**

Content-defined chunking, hash each chunk, upload only changed chunks to a content-addressed block store, commit new manifest to strongly-consistent metadata, notify other devices.

**One-sentence lesson:**

File sync is a manifest-of-chunks problem — delta upload, not whole-file upload.

## Drill 7: Ad counts at query time

**Weak answer:**

> Store every click in a DB and `COUNT(*)` at billing time.

**Why it fails:**

Millions of events/sec and high cardinality (ad × region × minute) make raw storage and query-time aggregation impossible.

**Interviewer pushback:**

> Late and duplicate events will show up — what then?

**Strong repair:**

Kafka → stream processor with **event-time windows + watermarks**, dedup by `event_id`, pre-aggregate to OLAP; **HyperLogLog** for unique counts; **Lambda/Kappa batch layer** recomputes exact billing truth.

**One-sentence lesson:**

Real-time ad analytics is approximate-fast plus exact-slow — bill from the reconciled layer, pace from the speed layer.

## Drill 8: Scatter-gather without re-rank funnel

**Weak answer:**

> Each shard returns results; merge and return.

**Why it fails:**

You either rank poorly (BM25 only on a tiny merged set) or pay ML inference on the whole corpus.

**Interviewer pushback:**

> Where does ML ranking fit without blowing the latency budget?

**Strong repair:**

Two-stage funnel: cheap BM25 retrieval → top ~1000 per shard → merge → expensive ML re-rank on top ~100 → business rules; cache hot queries.

**One-sentence lesson:**

Search quality scales via a retrieval→re-rank funnel, not a single-pass sort over billions of docs.