# Class 03 — Databases, Storage Engines, Indexing, Replication & Sharding

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: the data tier is where almost every system design is won or lost. You must be able to choose a data model, explain the storage engine *internals* (B-tree vs LSM), reason about isolation/MVCC, and design replication + sharding with correct quorum and rebalancing logic — under interviewer pushback.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 25 min | Data models & when each fits |
| B | 35 min | Storage engines: B-tree vs LSM (internals, amplification) |
| C | 30 min | Indexing deep dive |
| D | 40 min | Transactions, ACID, isolation levels, MVCC |
| E | 25 min | Distributed transactions: 2PC, Saga, outbox |
| F | 35 min | Replication |
| G | 35 min | Partitioning / sharding |
| H | 20 min | SQL vs NoSQL vs NewSQL decision framework; OLTP vs OLAP |
| — | 15 min | Exercises |

---

## A. Data models

| Model | Examples | Shines at | Weak at |
|-------|----------|-----------|---------|
| **Relational** | Postgres, MySQL | Joins, transactions, ad-hoc queries, integrity | Horizontal scale of writes, flexible schema |
| **Key-Value** | Redis, DynamoDB, Riak | O(1) lookups, simple access, massive scale | Range/secondary queries, relationships |
| **Document** | MongoDB, Couchbase | Hierarchical/aggregate objects, flexible schema | Cross-document transactions/joins (improving) |
| **Wide-column** | Cassandra, Bigtable, HBase | Huge write volume, time-series, known query patterns | Ad-hoc queries, joins |
| **Graph** | Neo4j, Neptune | Deep relationship traversal (social, fraud) | Aggregate analytics, scale-out |
| **Time-series** | InfluxDB, TimescaleDB, Prometheus | Metrics, append-heavy, time-window queries | General OLTP |
| **Search** | Elasticsearch, Solr | Full-text, relevance, faceting | Source-of-truth, transactions |

**Impedance mismatch:** relational rows vs object graphs require an ORM mapping; document stores reduce it by storing the aggregate. **Design from access patterns**, especially for NoSQL — in Cassandra/DynamoDB you model tables *per query*, denormalizing aggressively, because there are no joins.

---

## B. Storage engines — B-Tree vs LSM-Tree (a guaranteed deep dive)

Both implement an ordered key→value index but optimize opposite directions.

### B-Tree (the default for RDBMS: Postgres, MySQL/InnoDB)

- Balanced tree of fixed-size **pages** (e.g., 4–16 KB). Lookups, range scans, inserts are **O(log n)** page reads.
- **In-place updates**: find the page, modify it. Requires a **Write-Ahead Log (WAL/redo log)** so a crash mid-page-write is recoverable (atomic via redo).
- Reads are great (one path down the tree, leaves hold data or pointers). A **buffer pool** caches hot pages in RAM.
- **Write amplification:** updating one row may rewrite a whole page + WAL entry; page splits on insert. Random writes → more I/O.

### LSM-Tree (Cassandra, RocksDB, LevelDB, HBase, ScyllaDB)

- Writes go to an in-memory **memtable** (sorted, e.g., skiplist) + an append-only **WAL** for durability. Fast **sequential** writes.
- When the memtable fills, it's flushed to an immutable **SSTable** (Sorted String Table) on disk. SSTables are never modified in place.
- Reads check memtable → then SSTables newest→oldest. To avoid scanning all SSTables, each has a **Bloom filter** (probabilistic "definitely not here / maybe here") + sparse index.
- **Compaction** merges SSTables in the background (size-tiered or leveled), discarding overwritten/deleted (**tombstone**) entries — reclaims space and bounds read fan-out.

### Amplification trade-off (the heart of the comparison)

| | B-Tree | LSM-Tree |
|--|--------|----------|
| **Write amplification** | Moderate (page + WAL, in-place) | Higher over time (compaction rewrites data multiple times) but writes are **sequential** → faster on disk |
| **Read amplification** | Low (single tree path) | Higher (check memtable + multiple SSTables; mitigated by Bloom filters) |
| **Space amplification** | Lower (in-place) | Higher (old versions until compaction) but **better compression** (immutable sorted blocks) |
| **Write throughput** | Lower (random I/O) | **Higher** (append-only, sequential) |
| **Read latency** | More predictable | Variable (compaction can cause latency spikes) |
| **Best for** | Read-heavy, transactional, range queries | Write-heavy, high ingest (logs, time-series, feeds) |

> **Principal-level signal:** "Write-heavy ingest at scale (metrics, message store, feed writes) → LSM (Cassandra/RocksDB). Read-heavy transactional with complex queries → B-tree (Postgres). The mechanism is sequential-append + background compaction vs in-place page updates; the cost you pay for LSM's write speed is read/space amplification, bounded by Bloom filters and compaction tuning."

---

## C. Indexing deep dive

- **Primary index / clustered index:** table rows stored *in* primary-key order (InnoDB, clustered). One per table; PK lookups and ranges are fast.
- **Secondary / non-clustered index:** separate structure mapping the indexed column → row locator (PK or row id). Extra lookup ("bookmark lookup") to fetch the row unless...
- **Covering index:** includes all columns a query needs → answered entirely from the index, no table fetch. Big win for hot queries.
- **Composite index** `(a, b, c)`: usable for predicates on a leading prefix (`a`, `a,b`, `a,b,c`) — **left-most prefix rule**. Order matters; put equality columns before range columns.
- **Hash index:** O(1) equality only, no ranges (Redis, some KV). **B-tree index:** equality + range + ordering.
- **Inverted index:** term → list of doc ids; the basis of full-text search (Class 09).
- **Geospatial indexes:** **geohash** (interleave lat/long bits into a sortable string; nearby points share prefixes), **quadtree** (recursive quadrant subdivision), **R-tree** (bounding boxes), **S2/H3** (sphere cells). Used for "nearby" queries (Class 08).
- **Selectivity:** indexes help when they're **selective** (filter to few rows). Indexing a low-cardinality boolean is usually useless. Every index **slows writes** (must be maintained) and uses space — index deliberately.

> **Principal-level signal:** discuss the **write cost** of indexes and the **left-most prefix rule** unprompted, and know when a **covering index** turns two I/Os into one.

---

## D. Transactions, ACID & isolation

**ACID:** **Atomicity** (all-or-nothing), **Consistency** (invariants preserved — app + constraints), **Isolation** (concurrent txns don't corrupt each other), **Durability** (committed = persisted, via WAL/fsync + replication).

### Isolation levels and the anomalies they permit

| Level | Dirty read | Non-repeatable read | Phantom | Write skew |
|-------|:----------:|:-------------------:|:-------:|:----------:|
| Read Uncommitted | ✗ allowed | ✗ | ✗ | ✗ |
| Read Committed | prevented | ✗ allowed | ✗ | ✗ |
| Repeatable Read / Snapshot | prevented | prevented | ✗ (allowed in standard; prevented by MVCC snapshot in many DBs) | ✗ allowed |
| Serializable | prevented | prevented | prevented | prevented |

- **Dirty read:** read another txn's uncommitted write.
- **Non-repeatable read:** same row read twice gives different values (another txn committed in between).
- **Phantom:** a range query returns different *rows* on re-read (insert/delete in range).
- **Write skew:** two txns read an overlapping set, each makes a decision valid alone but together break an invariant (classic: two on-call doctors both "go off shift" because each saw the other on duty). Only **Serializable** prevents it.

### MVCC (Multi-Version Concurrency Control)

Instead of locking reads, keep **multiple versions** of each row tagged with transaction ids. Readers see a **consistent snapshot** as of their start; writers create new versions. → **Readers never block writers and vice-versa** (the Postgres/Oracle/MySQL-InnoDB model). Garbage collection (Postgres VACUUM) reclaims dead versions. **Snapshot Isolation** is MVCC-based; it prevents most anomalies but **not write skew** → use **Serializable Snapshot Isolation (SSI)** (Postgres) which adds conflict detection and aborts.

### Concurrency control families

- **Pessimistic (2-Phase Locking, 2PL):** acquire locks (shared/exclusive), hold to commit, release. Correct but lock contention + deadlocks (detected via wait-for graph, resolved by aborting a victim).
- **Optimistic (OCC):** run without locks, validate at commit (did anyone touch my read/write set?), abort+retry on conflict. Great under **low contention**; wasteful under high.
- **MVCC** combines snapshot reads with one of the above for writes.

> **Principal-level signal:** name the anomaly precisely and the *minimum* isolation level to prevent it, and know that "Serializable" in Postgres = SSI (optimistic, can abort) vs in MySQL = stricter locking — they have different performance characteristics.

---

## E. Distributed transactions

### Two-Phase Commit (2PC)

A **coordinator** asks all participants to **PREPARE** (vote yes/no, durably ready); if all yes → **COMMIT**, else **ABORT**.
- Guarantees atomicity across nodes **but**: **blocking** — if the coordinator crashes after prepare, participants hold locks **indefinitely** (in-doubt). Coordinator is a SPOF. Synchronous, latency-heavy. **3PC** adds a pre-commit phase to reduce blocking but assumes bounded delays (unrealistic) — rarely used.

### Saga pattern (the scalable alternative)

Model a long transaction as a **sequence of local transactions**, each with a **compensating action** to undo it. No global locks.
- **Orchestration:** a central orchestrator tells each service what to do and triggers compensations on failure. Easier to reason about; orchestrator is a focal point.
- **Choreography:** services react to each other's events (no central brain). Decoupled but harder to trace/debug ("where did it stall?").
- Sagas are **eventually consistent**, not atomic — you accept intermediate states and design compensations. Idempotency is mandatory (events may be redelivered).

### Outbox pattern (dual-write problem)

Writing to the DB **and** publishing an event are two systems → they can diverge (one succeeds, one fails). Fix: write the event into an **outbox table in the same DB transaction**, then a **CDC/poller** reads the outbox and publishes to Kafka → exactly the DB's atomicity guarantees the event. Pairs with **idempotent consumers**.

```
 [Order txn] ──atomic──▶ orders table + outbox row
                              │ CDC / poller
                              ▼
                          Kafka topic ──▶ consumers (idempotent)
```

---

## F. Replication

**Why:** availability (survive node loss), read scaling (more replicas serve reads), geo-locality (read near the user), durability.

### Single-leader (primary-replica)

- All **writes** go to the **leader**; replicated to **followers** (sync or async). **Reads** can hit followers.
- **Sync replication:** wait for follower ack before confirming write → no data loss on leader failure, but higher latency and the write blocks if a follower is slow. Usually **semi-sync**: one sync follower, rest async.
- **Async:** fast writes, but a leader crash can **lose unreplicated writes** (RPO > 0).
- **Replication lag** causes read anomalies on followers:
  - **Read-your-writes:** user doesn't see their own just-made comment → route their reads to the leader for a window, or read from a replica known to be caught up.
  - **Monotonic reads:** user sees a comment then it "disappears" (different lagging replica) → pin a user to one replica.
- **Failover:** detect leader death → elect/promote a follower → reroute. Risks: **split-brain** (two leaders accept writes) → fence the old leader; **lost writes** (async); choosing the most up-to-date follower.

### Multi-leader

- Multiple leaders accept writes (e.g., one per region), replicate to each other. Good for multi-region write latency / offline clients.
- **Conflict resolution** is the hard part (same row edited in two regions): LWW (lose data), version vectors, app-defined merge, CRDTs (Class 05).

### Leaderless (Dynamo-style quorums)

- Client (or coordinator) writes to **N** replicas, waits for **W** acks; reads from **R**. **R + W > N** guarantees a read overlaps the latest write → strong-ish consistency without a leader.
- Examples: N=3, W=2, R=2 (balanced); W=3,R=1 (fast reads, slow/strict writes); W=1,R=1 (fast, weak — **forfeits R+W>N overlap guarantee**, not safe for read-your-writes).
- **Read repair** (fix stale replicas during reads) + **anti-entropy** (background Merkle-tree sync) keep replicas converging. **Sloppy quorum + hinted handoff** keep writes available during partitions (a temporary node holds writes for an unreachable one).

> **Principal-level signal:** state the quorum inequality and *pick W/R deliberately* based on read-heavy vs write-heavy and the consistency need — and note that quorums alone don't give linearizability (concurrent writes, read-repair races) without extra care.

---

## G. Partitioning / sharding

When data or write volume exceeds one node, **partition** (shard) it.

### Strategies

- **Range partitioning:** by key ranges (A–F, G–M…). Good for **range scans**; risk of **hot ranges** (e.g., sequential timestamps all hit the newest shard).
- **Hash partitioning:** `hash(key)` → shard. Even distribution; **kills range queries** (adjacent keys scattered). Use **consistent hashing** (Class 02) so resharding moves ~1/N of data.
- **Directory/lookup-based:** a lookup service maps key → shard. Flexible (move individual keys), but the directory is a dependency/SPOF to make HA.

### Choosing the partition key

The key decision. A good key: **high cardinality, even access, aligns with the most common query**. Bad keys create **hotspots** (e.g., partition by `country` → one giant shard; partition tweets by `celebrity_id` → one hot shard). Mitigate hot keys by **adding a random/compound suffix** (`userId#bucket`) or splitting hot keys.

### Secondary indexes when sharded

- **Local (document-partitioned) index:** each shard indexes its own data. Writes are cheap (one shard) but a query by the secondary attribute must **scatter-gather** across all shards.
- **Global (term-partitioned) index:** the index itself is partitioned by the indexed term. Reads hit one shard; **writes touch multiple** shards (and need cross-shard consistency). Trade write cost for read efficiency.

### Cross-shard queries, joins, rebalancing

- **Cross-shard joins** are expensive → denormalize, or do app-side joins, or keep related data co-located (shard by the same key, e.g., all of a user's data on one shard — "entity groups").
- **Rebalancing:** avoid `hash % N` (mass movement). Use **consistent hashing with vnodes** or **fixed large partition count** (e.g., 4096 partitions mapped to nodes — move whole partitions, never rehash keys; Vitess/Citus/Cassandra do variants). Rebalance **incrementally**, throttled, without downtime.
- **Resharding live**: dual-write + backfill + verify + cutover, or use the DB's built-in (Vitess `MoveTables`).

```
        client
          │ shard key = hash(user_id) → ring
   ┌──────┼───────┬──────────┐
 Shard0  Shard1  Shard2 ...  (each replicated leader+followers)
   │       │       │
 part of   ...    (4096 logical partitions mapped onto N physical nodes)
```

---

## H. SQL vs NoSQL vs NewSQL — a real framework (not dogma)

| Need | Lean | Why |
|------|------|-----|
| Complex queries, joins, strong txns, integrity, moderate scale | **SQL (Postgres/MySQL)** | ACID, mature, flexible queries |
| Massive write throughput, simple access patterns, horizontal scale, flexible schema | **NoSQL** (Cassandra/Dynamo/Mongo) | Built to scale out; model per query |
| Global horizontal scale **and** SQL/strong transactions | **NewSQL** (Spanner, CockroachDB, YugabyteDB, Vitess) | Distributed SQL with consensus-backed txns |

- **Spanner:** globally distributed, externally consistent (linearizable) using **TrueTime** (GPS+atomic clocks bound clock uncertainty; commit waits out the uncertainty). Proof that CAP doesn't forbid strong consistency at scale — you pay latency.
- **CockroachDB/Yugabyte:** Spanner-like via Raft per range, no atomic clocks (use HLCs).
- **Vitess:** horizontal sharding layer over MySQL (powers YouTube/Slack).

**OLTP vs OLAP:** OLTP = many small, low-latency transactional ops (row-oriented). **OLAP** = few huge analytical scans/aggregations → **columnar storage** (Parquet, Redshift, BigQuery, ClickHouse) reads only needed columns, compresses well. Keep them separate: stream OLTP changes via **CDC** into a **warehouse/lake**; don't run analytics on your OLTP primary.

> **Principal-level signal:** refuse the false binary. "I'd keep the source-of-truth ledger in Postgres for transactions, denormalize the read-heavy feed into Cassandra, index search in Elasticsearch, and pipe everything to BigQuery via CDC for analytics." Polyglot persistence, justified per access pattern.

---

## Common pitfalls

1. "Just use NoSQL because it scales" — without access-pattern modeling, you get worse results than a tuned Postgres.
2. Forgetting indexes slow writes / picking non-selective indexes.
3. Choosing a partition key that creates hotspots.
4. Using 2PC across microservices on the hot path (blocking, SPOF) — prefer Saga/outbox.
5. Ignoring replication lag → read-your-writes bugs.
6. Assuming quorum (R+W>N) gives linearizability for free.
7. Running analytics on the OLTP primary and tanking latency.
8. `hash % N` sharding → can't add capacity without massive movement.

---

## Interview drill-down Q&A

1. **"B-tree vs LSM — which for a write-heavy time-series store and why?"** LSM: sequential appends + compaction give high write throughput; reads bounded by Bloom filters; time-series is append-heavy and range-by-time queried (leveled compaction helps).
2. **"What's write amplification and where does it bite?"** Bytes written to disk ÷ bytes of logical data. LSM amplifies via repeated compaction; B-tree via page rewrites + WAL. Matters for SSD wear and write throughput.
3. **"Explain write skew and how to prevent it."** Two txns read overlapping data, each individually valid, together break an invariant. Prevent with Serializable (SSI) or explicit locking (`SELECT ... FOR UPDATE`)/materializing the conflict.
4. **"How does MVCC let readers not block writers?"** Each write creates a new version; readers see a snapshot as of their start. No shared read locks. GC reclaims dead versions.
5. **"R+W>N — give a config for read-heavy with decent consistency."** N=3, W=2, R=2 overlaps; or for very read-heavy, W=3/R=1 (writes pay, reads are fast and consistent). Note availability cost of higher W.
6. **"Why is 2PC dangerous in microservices?"** Blocking on coordinator failure (held locks/in-doubt), SPOF, latency. Use Saga + compensations + outbox for atomic-ish cross-service flows.
7. **"How do you pick a shard key for a chat app?"** By conversation_id (co-locate a conversation's messages, ordered) — supports the dominant query; watch for hot group chats and split if needed.
8. **"Local vs global secondary index on a sharded DB?"** Local = cheap writes, scatter-gather reads; global = single-shard reads, multi-shard writes. Choose by read/write ratio.
9. **"How does Spanner get global strong consistency?"** TrueTime bounds clock uncertainty; transactions commit-wait out the uncertainty interval so timestamps are externally consistent; Paxos/Raft per shard. Cost: commit latency.
10. **"Read-your-writes after a write to the leader — how?"** Read from leader for a short window, or track the write's log position and read a replica only if it's caught up to that position.
11. **"How do you reshard a live, hot dataset without downtime?"** Fixed large partition count or consistent hashing; dual-write + backfill + verify + throttled cutover; or use a built-in online resharder (Vitess).
12. **"When would you put data in three different databases?"** Polyglot persistence: Postgres for transactional source-of-truth, Cassandra for high-write denormalized reads, Elasticsearch for search, warehouse via CDC for analytics — each matched to its access pattern.

---

## Practice exercises

1. Design the storage for a metrics platform ingesting 5 M data points/s with 30-day retention and time-range queries. Pick engine, partition key, compaction strategy, and compute storage.
2. You're seeing read-your-writes bugs after enabling read replicas. Diagnose and propose three fixes with trade-offs.
3. Model a Cassandra schema for an inbox (messages by user, newest first, paginated). Specify the partition key, clustering columns, and the hot-partition risk + mitigation.
4. A money-transfer flow spans Account, Ledger, and Notification services. Design it with Saga + outbox; specify each step's compensating action and the idempotency keys.
5. Choose isolation levels for: (a) inventory decrement at checkout, (b) generating a report, (c) liking a post. Justify, and name the anomaly each guards against.

---

## Further reading

- DDIA, Kleppmann — Ch. 3 (storage/retrieval), 5 (replication), 6 (partitioning), 7 (transactions), 9 (consistency). The core of this class.
- *Database Internals*, Petrov — B-tree & LSM mechanics, distributed parts.
- Papers: **Dynamo** (Amazon), **Bigtable** & **Spanner** (Google), **Cassandra**, **Aurora** (Amazon — log-as-database).
- Postgres docs on MVCC/VACUUM and SSI; Jepsen analyses (jepsen.io) for real consistency failures.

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
