# The HLD Pattern Language — 27 Reusable Patterns That Answer Every System Design Question

> **How to use this file:** almost no interview question is new — it is a *composition of 3–6 of these patterns*. Read the question, extract the **trigger cues** (read:write ratio, contention, geo, money, realtime, audit…), fire the matching patterns, and compose. Each pattern below gives: **Trigger** (the cues in the requirements that should fire it), **Shape** (the canonical solution and the trade-off it accepts), **Recurs in** (questions where it is the core), and **Killer follow-ups** (what the interviewer asks next — with the answer's direction).
>
> Companion files: [`LLD_PATTERNS.md`](LLD_PATTERNS.md) (the code-level twin of many of these) and [`QUESTION_TO_PATTERN_MAP.md`](QUESTION_TO_PATTERN_MAP.md) (~130 real questions → pattern compositions).

---

## How to read a question as pattern triggers (the 60-second scan)

| If the requirements say… | Fire pattern(s) |
|---|---|
| reads ≫ writes (10:1+) | P1 Cache Layering, P2 Precompute-on-Write |
| writes ≫ reads / bursty ingest | P4 Write-Heavy Ingestion Funnel, P5 Log-then-Derive |
| "everyone sees the same scarce thing" (seats, stock, slots) | P9 Atomic Inventory Decrement, P10 Hold-with-TTL, P11 Waiting Room |
| money / "never lose / never double" | P12 Exactly-Once Money Trifecta, P13 Saga, P14 Outbox/CDC |
| one user/item dominates traffic | P3 Hot-Key Defense, P8 Fan-out Hybrid |
| "nearby" / location / maps | P15 Geo-Sharded Proximity Index |
| "instantly" / live / chat / presence | P16 Persistent-Connection Push, P17 Per-Entity Sequencer |
| counts, metrics, analytics, top-K | P18 Stream Pre-Aggregation, P19 Top-K / Heavy Hitters |
| search / autocomplete | P20 Inverted-Index Scatter-Gather, P21 Trie Precompute |
| files, photos, video | P6 Blob/Metadata Split, P7 Chunk-Dedup-DeltaSync |
| cron, jobs, workflows | P22 Sharded Scheduler, P13 Saga |
| locks, leader, "only one may…" | P23 Coordination + Fencing |
| global users / region failure | P24 Multi-Region Split, P27 Cell Isolation |
| any vague big system | P25 Consistency Split, P26 ID Generation, P0 Estimation Spine |

---

## P0 — The Estimation Spine (fires on every question)

- **Trigger:** always. Numbers come before boxes.
- **Shape:** population → per-user actions/day → ÷86,400 (≈10⁵) → ×2–3 peak → derive read:write ratio *from the stated behavior* (never assert one that contradicts it) → bytes/record → storage/day ×retention ×replication → "does the hot set fit in RAM?" → name the binding constraint (CPU / RAM / IOPS / NIC / $). Every number must produce a **design consequence** or it is noise.
- **Recurs in:** literally every HLD question; the first 5 minutes of all of them.
- **Killer follow-ups:** "Your ratio says 100:1 but your numbers compute 10:1 — which is it?" (derive, don't assert); "what's the hot-set size?" (drives cache tier); "which resource saturates first?"

## P1 — Cache Layering (read-heavy default)

- **Trigger:** reads ≫ writes; latency SLO < 200 ms; tolerable staleness; repeated access to the same items.
- **Shape:** layer caches from client → CDN/edge → per-node L1 → distributed L2 (Redis) → DB buffer pool. Cache-aside + TTL + delete-on-write as the default; each layer absorbs a band of the traffic so the origin sees ~1–5%. **Trade-off accepted:** bounded staleness and invalidation complexity for 10–100× backend reduction.
- **Recurs in:** TinyURL, news feed, product page, Twitter timeline, YouTube metadata, any read API.
- **Killer follow-ups:** stampede on hot-key expiry → single-flight + jittered TTL + stale-while-revalidate; "how do all app servers see the invalidation?" → versioned keys or CDC-driven invalidation; falling hit ratio = silent DB overload → hit-ratio as an SLO.

## P2 — Precompute-on-Write (materialized read models)

- **Trigger:** the read is expensive to assemble (join/fan-in) but the data changes less often than it is read; feed/timeline/dashboard semantics.
- **Shape:** do the work at write time: write triggers async materialization of the read view (timeline lists, denormalized documents, pre-joined pages) into a fast store; reads become O(1) lookups. **Trade-off:** write amplification + eventual consistency of the view for constant-time reads.
- **Recurs in:** news feed (fan-out-on-write), notification badges, leaderboards, analytics dashboards, search-index updates, read-model side of CQRS.
- **Killer follow-ups:** "what about users with 100M followers?" → P8 hybrid; "view is stale after a failure?" → rebuildable from the source of truth (log replay); "write storms?" → bound with queues (P4).

## P3 — Hot-Key Defense

- **Trigger:** power-law access: a celebrity, a viral item, a flash-sale SKU, one tenant = 40% of traffic. *Averages look fine; one shard melts.*
- **Shape:** detect via sampled top-K; then (a) replicate the hot key to many cache nodes and read a random replica, (b) add per-node L1 so the hot key never leaves the box, (c) split the key (`item#0..N` shards of a counter, summed on read), (d) for hot *writes*, key-salt and pre-aggregate. **Trade-off:** extra copies/complexity for tail survival.
- **Recurs in:** celebrity tweet, viral video, flash sale, trending hashtag, IPL match on Hotstar, one-product Black Friday.
- **Killer follow-ups:** "how do you *detect* hot keys?" (sampling/sketches, not full counting); "replicas now serve stale counts?" (bounded staleness is the accepted cost); "hot partition on the DB too?" (salt the partition key — the write twin of this pattern).

## P4 — Write-Heavy Ingestion Funnel

- **Trigger:** writes ≫ reads; bursty; producers must never block; loss budget definable (or zero with acks).
- **Shape:** producers → **log buffer (Kafka)** → consumers drain at their own pace into an **LSM store** (Cassandra/RocksDB) built for sequential writes; batch + compress en route. Backpressure is explicit (bounded queues), not accidental (OOM). **Trade-off:** read-path lag (consumer offset) and read amplification in LSM for sustained write throughput.
- **Recurs in:** metrics/logging pipelines, IoT telemetry, clickstream, chat message ingest, GPS pings (Uber), order events, audit trails.
- **Killer follow-ups:** "consumer lag grows — now what?" (scale consumers ≤ partitions; shed/sample; size partitions up front); "exactly-once into the store?" (idempotent upserts keyed by event id); "why not write straight to the DB?" (burst absorption + replay + multi-consumer).

## P5 — Log-then-Derive (the log as source of truth)

- **Trigger:** multiple downstream views of the same events (search index + cache + warehouse + notifications); need replay/audit; "keep X and Y in sync."
- **Shape:** append every change to a durable, ordered log (Kafka / event store); all materializations (DB, index, cache, analytics) are **derived** consumers that can be rebuilt by replay. CQRS is this pattern with names. **Trade-off:** eventual consistency between views + schema/versioning discipline for unbounded fan-out of consumers and rebuildability.
- **Recurs in:** event sourcing (banking/orders), CDC pipelines, search-index sync, cache invalidation at scale, "design Kafka" itself, ledger systems.
- **Killer follow-ups:** "dual-write problem?" → outbox/CDC (P14); "GDPR delete from an immutable log?" → crypto-shredding (per-user keys, drop the key); "replay takes hours?" → snapshots + compacted topics.

## P6 — Blob/Metadata Split

- **Trigger:** payloads are large (images, video, files, pastes) — anything > a few hundred KB.
- **Shape:** metadata (small, queryable, transactional) in a DB/KV; bytes in an **object store** (S3) — content-addressed where possible; serve via CDN; DB row holds the pointer + content hash. Upload via presigned URLs so bytes never transit your API tier. **Trade-off:** two systems and a consistency seam (commit metadata only after blob is durable) for independent scaling of bytes and queries.
- **Recurs in:** Instagram/photo service, YouTube, Dropbox, Pastebin, WhatsApp media, résumé/document stores.
- **Killer follow-ups:** "orphaned blobs?" (write blob first, metadata second; GC orphans); "11 nines durability how?" (replication/erasure coding — and availability ≠ durability); "small-file problem?" (pack small objects into larger segments).

## P7 — Chunk–Dedup–DeltaSync

- **Trigger:** big mutable files synced across devices; "don't re-upload the whole file"; storage dedup.
- **Shape:** split files into content-defined chunks; address each by hash; a file = a manifest of chunk hashes; upload only missing chunks (delta sync); identical chunks stored once globally. Conflicts detected with version vectors → conflicted copies. **Trade-off:** manifest/chunk bookkeeping for ~10–100× bandwidth/storage savings.
- **Recurs in:** Dropbox/Drive/OneDrive, git internals, backup systems, container image layers, software updates.
- **Killer follow-ups:** "1-byte edit in a 1 GB file?" (content-defined chunking limits re-upload to ~1 chunk); "two offline edits?" (version vectors; never silently merge); "dedup across users = security?" (convergent encryption trade-offs).

## P8 — Fan-out Hybrid (push/pull by cardinality)

- **Trigger:** delivery to followers/subscribers where audience size is power-law (most small, some enormous).
- **Shape:** **push** (precompute into per-recipient inboxes/timelines) for normal producers; **pull at read time** for celebrity producers and inactive recipients; merge both at read. Cap precomputed lists (~800 entries) and hydrate IDs → content from a cached store. **Trade-off:** two code paths for avoiding both the celebrity write storm (pure push) and slow reads (pure pull).
- **Recurs in:** Twitter/Instagram feed, notification fan-out, group-chat delivery (small groups push, huge channels pull), email lists, activity streams.
- **Killer follow-ups:** "where's the threshold?" (cost crossover: fanout-writes/tweet vs merge-reads/request — give the formula, not a magic number); "feed freshness SLO?" (async fan-out lag is the accepted cost); "dedup when push and pull overlap?" (merge by ID).

## P9 — Atomic Inventory Decrement (contention on scarce resources)

- **Trigger:** N buyers, K units, K ≪ N; "no double-booking / no oversell" — the *correctness* trigger, regardless of scale.
- **Shape:** the decrement must be **linearizable**: a conditional atomic op — `UPDATE … SET qty=qty-1 WHERE qty>0` / CAS / `SELECT FOR UPDATE` — exactly one winner per unit; reads of availability may be stale, but the *mutation* never is. Partition inventory by item so contention is per-SKU, not global. **Trade-off:** a serialization point (bounded throughput per item) in exchange for correctness — then engineer around its smallness.
- **Recurs in:** Ticketmaster/BookMyShow seats, flash-sale stock, hotel rooms, IRCTC tatkal, ride-driver assignment, ad-slot auctions, appointment slots.
- **Killer follow-ups:** "10K QPS on ONE SKU?" → queue per SKU (single-writer, P17) or sharded sub-pools with rebalancing; "DB row lock melts?" → move the counter to Redis+Lua with WAL backup, or admission-control upstream (P11); "what does the loser see?" → fast deterministic failure, never a hang.

## P10 — Hold-with-TTL

- **Trigger:** selection precedes slow confirmation (payment, approval): "reserve, then pay within 10 minutes."
- **Shape:** three-state machine `AVAILABLE → HELD(holder, hold_id, expiry) → CONFIRMED`, with `HELD → AVAILABLE` on TTL expiry (sweeper or lazy check). Conversion `HELD→CONFIRMED` must validate **hold_id + not-expired** atomically (the expiry-vs-payment race is *the* probe). **Trade-off:** temporarily blocked inventory + sweeper machinery for a humane checkout UX without oversell.
- **Recurs in:** seat booking, e-commerce cart reservation, Uber driver-offer window, hotel checkout, limited-edition drops, calendar room holds.
- **Killer follow-ups:** "payment succeeds at T+601s and the hold expired at T+600?" (conversion CAS fails → refund path via saga — never resurrect an expired hold); "sweeper dies?" (lazy expiry on read as backstop); "user games it by re-holding?" (per-user hold quota).

## P11 — Waiting Room / Admission Control

- **Trigger:** demand is 10–1000× supply for a *brief window* (on-sale, flash sale, results day) — protecting the contention core from the herd.
- **Shape:** an edge queue admits users in batches (token issued, position shown); only admitted users reach the inventory tier, sized to what P9 can serve. Fairness = randomized or FIFO admission; bots filtered before queueing. **Trade-off:** explicit user-visible queueing instead of implicit collapse — degraded honestly.
- **Recurs in:** Ticketmaster on-sales, Flipkart Big Billion Day, IRCTC tatkal opening, sneaker drops, exam-result portals, Hotstar match start.
- **Killer follow-ups:** "how is the queue itself not the bottleneck?" (it's a counter + signed tokens, trivially shardable); "fairness vs bots?" (signed tokens, rate limits, proof-of-work/captcha); "what admission rate?" (inventory tier's measured safe QPS — close the loop with load tests).

## P12 — Exactly-Once Money Trifecta

- **Trigger:** the words *payment, charge, transfer, wallet, refund* — anywhere retries + money coexist.
- **Shape:** (1) **idempotency keys** end-to-end (client-generated, stored with result, passed to the PSP); (2) **append-only double-entry ledger** as source of truth (balances are derived, never UPDATEd in place); (3) **async reconciliation** against the external party's records as the safety net. On timeout: *query status, never blind-retry*. State machine per payment; strong consistency on the ledger only. **Trade-off:** latency + engineering ceremony for "we can prove where every paisa went."
- **Recurs in:** payment systems, UPI/PhonePe/Razorpay, wallets, Splitwise settle-up, refunds, billing/metering, in-app purchases, payouts.
- **Killer follow-ups:** "PSP timed out — outcome unknown?" (record intent → query → reconcile; the trifecta's whole point); "why a ledger, not a balance column?" (audit, replay, concurrent-update correctness); "exactly-once is impossible, no?" (delivery yes — *effect* via dedup is what we engineer).

## P13 — Saga (distributed workflow with compensation)

- **Trigger:** one business action spans multiple services/owners ("order = charge + reserve stock + notify + ship") and 2PC is off the table.
- **Shape:** sequence of local transactions, each with a **compensating action**; orchestrated (a state-machine service drives it — debuggable) or choreographed (event-driven — decoupled). Every step idempotent; every failure path is a *defined* compensation, not an exception log. **Trade-off:** intermediate visible states (eventual consistency) for availability and no global locks.
- **Recurs in:** checkout flows, trip lifecycle (Uber), order fulfillment (Swiggy/Amazon), travel booking (flight+hotel), KYC onboarding, subscription lifecycle.
- **Killer follow-ups:** "compensation fails too?" (retry queue + manual-ops escalation queue — name it); "user sees the half-done state?" (design the pending UX explicitly); "orchestrator dies mid-saga?" (durable saga state + resume from log).

## P14 — Outbox / CDC (atomic dual-write)

- **Trigger:** "update the DB **and** publish an event" — any sentence with *and* joining two systems.
- **Shape:** write the event to an **outbox table in the same local transaction** as the state change; a relay (or Debezium-style CDC on the WAL) publishes to the log; consumers dedup by event id. **Trade-off:** small publish lag for atomicity without 2PC.
- **Recurs in:** every event-driven design's write path: order-placed events, cache invalidation streams, search-index updates, notification triggers, ledger→analytics.
- **Killer follow-ups:** "why not publish then write, or write then publish?" (either order loses one side on a crash — show both failure interleavings); "relay double-publishes?" (at-least-once + consumer dedup is the contract); "outbox table grows?" (delete/archive after ack).

## P15 — Geo-Sharded Proximity Index

- **Trigger:** "near me", radius queries, moving objects (drivers, riders, couriers), location features.
- **Shape:** encode location into hierarchical cells (geohash prefix / H3 hexagons / S2); index entities per cell **in memory** (current position is ephemeral — don't OLTP-write every ping; archive the stream separately via P4); query = rider's cell + neighbor ring (handles the geohash border problem; hexagons make neighbors uniform). Shard by geography so matching stays local. **Trade-off:** approximate cell-granularity distance for O(1)-ish lookup at massive update rates.
- **Recurs in:** Uber/Ola matching, Swiggy/Zomato/DoorDash courier dispatch, Google Maps "nearby", Tinder, Yelp, hyperlocal delivery, snap-to-road.
- **Killer follow-ups:** "airport surge = hot cell?" (finer cell splitting + replicate that shard + admission control); "why not lat/long B-tree?" (2D range ≠ 1D index; space-filling curves/cells fix locality); "ETA too?" (separate routing graph service — don't conflate).

## P16 — Persistent-Connection Push

- **Trigger:** server must initiate delivery: chat, presence, live scores, collaborative cursors, notifications — "instantly" without polling.
- **Shape:** clients hold WebSockets to a **connection-server fleet** (~50–100K conns/box — compute the fleet size); a **session registry** (Redis) maps user → connection server; senders look up and route; offline users fall back to an **inbox + mobile push** (APNs/FCM). Heartbeats detect death; reconnect = resync from the inbox using a per-conversation sequence (P17). **Trade-off:** a stateful tier (the connection map) in an otherwise stateless world — contained to one layer.
- **Recurs in:** WhatsApp/Messenger/Slack, presence/typing indicators, Google Docs cursors, live sports/stock tickers, multiplayer games, notification push.
- **Killer follow-ups:** "connection server dies with 100K sockets?" (clients reconnect anywhere; registry updates; inbox replays the gap — *design for reconnect, not for never-dying*); "10M users in one channel?" (flip to pull/poll for huge audiences — push has a cardinality ceiling, see P8); "battery on mobile?" (system push channels, not raw sockets).

## P17 — Per-Entity Sequencer (single-writer ordering)

- **Trigger:** "order matters" within an entity: messages in a chat, ops on a doc, trades on a symbol, events of an order — *and* global ordering is (correctly) not required.
- **Shape:** route everything for entity X through one ordered path — same Kafka partition (key by entity), one actor/queue, or a per-entity sequence counter; the single writer assigns monotonic sequence numbers; consumers/readers order by them. At the extreme (exchange), the *entire* matching engine for a symbol is one thread over an event-sourced input log: determinism = correctness + replayability. **Trade-off:** per-entity throughput ceiling (one writer) for free ordering without distributed consensus per op.
- **Recurs in:** chat conversation ordering, Google Docs OT sequencing, stock-exchange matching engine, order-state machines, wallet ledgers per account, game-match event streams.
- **Killer follow-ups:** "the one entity that's too hot for one writer?" (almost never real — measure; then shard the entity itself, accepting cross-shard ordering loss); "sequencer crashes?" (recover by replaying its input log — event sourcing is the natural pair); "why not timestamps?" (clock skew — Class 05; sequence > time).

## P18 — Stream Pre-Aggregation (counting at scale)

- **Trigger:** counts/sums/rates over massive event volumes (views, clicks, likes, metrics) where per-event OLTP writes are impossible and slight delay is fine.
- **Shape:** events → log (P4) → stream processor aggregates in **event-time windows with watermarks** (late data handled, not ignored) → periodic flush of aggregates to a serving store; dedup by event id for at-least-once input. For billing-grade accuracy, pair the fast path with a batch reconciliation (lambda) or exactly-once streaming (Flink). **Trade-off:** seconds-to-minutes staleness for 1000× write reduction.
- **Recurs in:** YouTube view counts, ad click aggregation, like counters, metrics platforms (Datadog), trending topics, API usage metering, fraud features.
- **Killer follow-ups:** "late events after the window closed?" (watermarks + allowed lateness + side-output corrections); "exact for billing?" (reconcile via batch or transactional sinks); "hot counter?" (pre-aggregate per partition, then merge — the combiner trick).

## P19 — Top-K / Heavy Hitters

- **Trigger:** "trending", "most popular", "top 10", leaderboards — ranking under high update rates.
- **Shape:** exact top-K for bounded sets via **Redis sorted sets** (ZINCRBY/ZRANGE, skiplist O(log n)); at unbounded cardinality, **Count-Min Sketch + a K-sized heap** per window for approximate heavy hitters, merged across shards; time-decay or sliding windows for "trending now". **Trade-off:** approximation (sketches) or memory (exact) — choose by whether the product needs exact ranks.
- **Recurs in:** trending hashtags, game leaderboards, top sellers, most-watched, rate-limit offender lists, hot-key detection itself (P3's sensor).
- **Killer follow-ups:** "global rank of an arbitrary user among 100M?" (exact global rank is expensive — bucket/percentile approximation, or sharded ZRANK with merge); "leaderboard ties?" (composite score with bounded tiebreak field — mind the bit budget); "top-K across shards?" (per-shard top-K → merge; correct because count(top-K global) ⊆ union of shard top-Ks only approximately — say so).

## P20 — Inverted-Index Scatter-Gather

- **Trigger:** full-text search, filtering by terms/attributes over large corpora.
- **Shape:** documents → analyzers → **term → postings** index, sharded **by document** (local indexes); query fans out to all shards, each returns its top-K with *globally comparable scores* (BM25 needs global IDF — broadcast corpus stats), coordinator merges; two-stage ranking (cheap retrieval → expensive re-rank on the top ~1000). NRT via immutable segments + refresh. **Trade-off:** scatter-gather tail latency (mitigate: hedged requests, partial results) for write-cheap doc-sharding.
- **Recurs in:** Google/product search, Twitter search, log search (ELK), e-commerce filters (Flipkart/Myntra), app-store search, email search.
- **Killer follow-ups:** "why doc-sharded not term-sharded?" (writes touch one shard; hot terms don't hotspot; multi-term queries stay local); "p99 = slowest shard?" (hedge + return-at-quorum); "are shard-local BM25 scores comparable?" (only with global stats — the L7 trap).

## P21 — Trie Precompute (typeahead)

- **Trigger:** prefix queries with <100 ms budget; suggestions ranked by popularity.
- **Shape:** offline pipeline aggregates query logs → builds a trie with **top-K completions cached at every node** (query = walk + read, no subtree scan), sharded by prefix, served from RAM, rebuilt periodically; a small real-time overlay layer catches trending terms between rebuilds. **Trade-off:** index freshness lag + build cost for O(prefix) reads.
- **Recurs in:** search autocomplete, address/contact pickers, hashtag/mention suggestions, IDE/code completion, e-commerce search-as-you-type.
- **Killer follow-ups:** "personalized suggestions?" (blend a tiny per-user layer at read; don't fork the trie); "trending within minutes?" (overlay index merged at read — same move as P8's hybrid); "multi-language/unicode?" (normalize at build, per-locale tries).

## P22 — Sharded Scheduler (cron at scale)

- **Trigger:** "run X at time T / every interval" for millions of jobs; delayed actions; retries with backoff; workflow timers.
- **Shape:** durable job store partitioned by time bucket + shard; each shard owned by exactly one worker via **leases + fencing tokens** (P23); due jobs polled per shard (or a time-wheel in memory); execution is **at-least-once + idempotent**, with misfire policy (run-once-now / skip / catch-up) made explicit; DAG dependencies = a state machine over completed nodes. **Trade-off:** at-least-once semantics (duplicates possible) for no-lost-jobs.
- **Recurs in:** cron services, delayed notifications/reminders, retry schedulers, payment-retry/dunning, Airflow-class workflow engines, TTL sweepers (P10's engine), report generation.
- **Killer follow-ups:** "worker fires a job then dies before ack?" (re-fire after lease expiry → idempotent jobs absorb it); "clock skew between workers?" (DB/log time is authoritative, workers poll); "thundering herd at the top of the hour?" (jitter scheduled times; shard by hash not by minute).

## P23 — Coordination + Fencing (locks, leaders, membership)

- **Trigger:** "exactly one node may…", leader election, partition ownership, config/membership.
- **Shape:** delegate to a consensus-backed store (ZooKeeper/etcd): leases with TTL for locks/leadership, **fencing tokens** (monotonic epoch numbers checked by the downstream resource) to neutralize the paused-holder problem, watches for change notification, ephemeral nodes for membership. *The lock alone is never enough — the resource must verify the token.* **Trade-off:** an extra consensus dependency for provable mutual exclusion.
- **Recurs in:** scheduler shard ownership (P22), Kafka controller, primary election for DB failover, distributed cron, exactly-one-emailer, partition rebalancing, GFS-style master leases.
- **Killer follow-ups:** "GC pause longer than the lease?" (the canonical Kleppmann scenario — fencing token rejected downstream, walk it through); "why is Redlock controversial?" (timing assumptions; majorities always intersect, but *safety needs fencing*, which Redlock lacks); "herd on lock release?" (sequential ephemeral nodes — watch only your predecessor).

## P24 — Multi-Region Split (active-active where cheap, single-writer where correct)

- **Trigger:** global latency targets, region-failure survival (RTO/RPO numbers), data residency law.
- **Shape:** stateless tiers active-active everywhere behind GeoDNS/anycast; then split data by need: (a) read-mostly → replicate everywhere, async; (b) per-user/per-entity → **home-region the writes** (single-writer per entity, P17 at region scale) with async cross-region replication; (c) truly global strong → consensus across regions (Spanner-class, pay the latency); (d) conflict-tolerant → CRDTs/LWW with explicit merge. State RPO/RTO per class. **Trade-off matrix is the answer** — refusing a single global choice *is* the principal signal.
- **Recurs in:** any "make it global" follow-up: global feed, multi-region payments, GDPR/data-residency (India data localization), DR design, WhatsApp/Uber internationally.
- **Killer follow-ups:** "region dies — what's lost?" (async lag = RPO; quantify it); "user flies Mumbai→US?" (home-region stickiness + re-homing flow); "why not Spanner everywhere?" (write latency = consensus RTT across regions; cost).

## P25 — Consistency Split (per-data-type guarantees)

- **Trigger:** every system with more than one kind of data — which is all of them. The interviewer asks "strong or eventual?" and the answer is "*per data class*."
- **Shape:** classify each datum: **linearizable** (money, inventory, auth/permissions, uniqueness), **read-your-writes/session** (user's own posts/settings), **eventual** (counts, feeds, recommendations, presence). Implement each at its cheapest sufficient level: consensus/transactions only where classified; caches and async replication elsewhere. **Trade-off:** taxonomy discipline instead of one expensive global guarantee.
- **Recurs in:** every design's data-model section; explicitly probed in payments-vs-feed, booking-vs-browse, profile-vs-timeline splits.
- **Killer follow-ups:** "user posts then refreshes and it's gone?" (read-your-writes via leader-read window or session pinning — name the mechanism); "why not strong everywhere?" (PACELC: you pay latency *always*, not just under partition); "who enforces the taxonomy?" (the design review — make it explicit in the API contract).

## P26 — Distributed ID Generation

- **Trigger:** sharded writes needing unique, roughly time-ordered IDs; "no central bottleneck."
- **Shape:** Snowflake layout (41-bit ms timestamp + worker id + sequence) minted locally per node — time-sortable, coordination only at boot (worker-id lease); or DB-leased **counter blocks** per node when the ID must fit a smaller space (7-char base62 = ~2^41.7 — a full 64-bit Snowflake does *not* fit); UUIDv7 when sortable-but-uncoordinated is enough. Handle clock regression (refuse to mint backward). **Trade-off:** rough (not strict) global ordering for zero hot-path coordination.
- **Recurs in:** tweet/order/message IDs, TinyURL codes, payment references, event ids for dedup (P12/P14's prerequisite).
- **Killer follow-ups:** "NTP steps the clock back?" (hold sequence/wait; never emit a smaller timestamp); "why are sortable IDs nice?" (B-tree/LSM locality + cursor pagination for free); "collision math for truncated hashes?" (birthday bound — show it).

## P27 — Cell Isolation / Shuffle Sharding (blast-radius control)

- **Trigger:** multi-tenant platforms; "one bad tenant/poison request takes down everyone"; the ops follow-up to any big design.
- **Shape:** partition the fleet into independent **cells** (full stacks serving a tenant subset); route each tenant to a cell; a failure cooks one cell, not the service. **Shuffle sharding** refines it: each tenant gets a random *subset* of nodes — two tenants rarely share their full set, so a poison tenant degrades almost no one else fully. Pair with per-tenant quotas + load shedding. **Trade-off:** capacity fragmentation + routing complexity for bounded blast radius.
- **Recurs in:** API gateways, SaaS/multi-tenant platforms, AWS-style services, payment processors, the reliability deep-dive of *any* design.
- **Killer follow-ups:** "how much does shuffle sharding actually help?" (C(n,k) combinatorics — overlap probability collapses; sketch the numbers); "cells vs AZs?" (orthogonal: cells cut *logical* blast radius, AZs cut *physical*); "noisy neighbor within a cell?" (per-tenant rate limits — the inner defense).

---

## Composition recipes (worked examples of pattern algebra)

- **"Design Swiggy/DoorDash"** = P15 (courier proximity) + P13 (order saga: pay→assign→pickup→deliver) + P16 (live tracking push) + P12 (payments) + P18 (analytics) + P3 (lunch-rush hot zones) + P11 (festival-day admission).
- **"Design Hotstar live streaming for 50M concurrent"** = P6 (segmented video in object store + CDN) + P16 (score/event push at bounded fan-out — or pull at the edge) + P3 (the match IS a hot key: pre-position at edge) + P11 (entry shaping at match start) + P27 (cell-isolate tenants/regions).
- **"Design UPI/PhonePe"** = P12 (trifecta, non-negotiable) + P13 (debit→credit saga via NPCI rails) + P17 (per-account ordering) + P22 (retry/dunning scheduler) + P24 (data residency: home-region India) + P27 (bank-partner isolation — one bank's outage must not cook the app).
- **"Design a metrics platform (Datadog)"** = P4 (ingestion funnel) + P18 (windowed pre-aggregation, rollups) + P19 (top-K alerting on cardinality offenders) + P6 (cold storage of raw) + P25 (alerts strong-ish, dashboards eventual).
- **"Design IRCTC tatkal"** = P11 (waiting room — the defining component) + P9 (atomic seat decrement) + P10 (hold during payment) + P12 (payment trifecta) + P3 (one train = hot partition; shard by coach/quota).
- **"Design Google Docs"** = P17 (per-doc sequencer for OT) + P16 (cursor/edit push) + P5 (op log as source of truth + snapshots) + P6 (attachments) + P25 (doc ops strong-per-doc, presence eventual).

> If a question seems to fit no pattern, you've misread the requirements — re-extract the triggers. If it genuinely composes none of these, it's a research problem, and saying *that* (with what you'd prototype) is the principal answer.
