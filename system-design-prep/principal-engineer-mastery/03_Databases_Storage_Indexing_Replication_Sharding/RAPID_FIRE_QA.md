# Rapid-Fire Q&A: Databases, Storage, Indexing, Replication & Sharding
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff (L6/L7) flashcard bank. Cover the answer, recall, flip. Above standard interview depth — expect follow-ups on edge cases.

---

## Data Models

**Q [must]:** When does a document model beat a relational model, and what's the killer weakness?
**A:** Document wins when data has a tree-shaped one-to-many locality (e.g. a resume, an order with line items) read/written as a unit — fewer joins, schema flexibility. Weakness: many-to-many and joins are poor; you denormalize and then suffer update anomalies.

**Q [must]:** What is "schema-on-read" vs "schema-on-write" and why does the term "schemaless" mislead?
**A:** Schema-on-write (relational) validates on insert; schema-on-read (document) interprets structure at query time. "Schemaless" is wrong — there's still an implicit schema, just enforced by application code instead of the DB.

**Q [must]:** Why did the network/hierarchical models lose to relational?
**A:** They hard-coded access paths (you navigated pointers), so query patterns were baked into storage. Relational's declarative query optimizer decoupled "what" from "how," letting one schema serve unforeseen queries.

**Q [must]:** When is a graph model the right call over relational with join tables?
**A:** When relationships are the first-class data and traversal depth is variable/unbounded (social graph, fraud rings, recommendations). Recursive joins in SQL are painful; property graphs (Neo4j/Cypher) or triple stores (RDF/SPARQL) express variable-length paths natively.

**Q [must]:** What's the impedance mismatch and how do ORMs partially "solve" it?
**A:** The mismatch between object graphs in app code and flat relational tuples. ORMs (Hibernate, ActiveRecord) auto-map but leak — N+1 queries, lazy-loading surprises, and they hide the cost model from engineers.

**Q [must]:** Why are wide-column stores (Cassandra, HBase, Bigtable) "query-first" designs?
**A:** You model tables around the exact read queries because there are no joins and the partition key + clustering columns dictate physical layout. Denormalize aggressively; one logical entity may live in several tables for different access patterns.

---

## Storage Engines

**Q [must]:** B-tree vs LSM-tree in one sentence each on write path.
**A:** B-tree updates in place — find the leaf page, mutate it (random writes, write-ahead log for crash safety). LSM buffers writes in an in-memory memtable, flushes sorted runs (SSTables) sequentially, and compacts in the background.

**Q [must]:** Why do LSM-trees generally have higher write throughput?
**A:** Writes are sequential appends to the memtable + WAL, then sequential SSTable flushes — no random in-place page writes. This converts random write IO into sequential IO, which is enormously faster on both HDD and SSD.

**Q [must]:** What is write amplification and how does it differ between B-tree and LSM?
**A:** Ratio of bytes written to storage vs bytes written by app. B-trees write each change at least twice (WAL + page, plus full-page writes). LSMs rewrite data repeatedly during compaction — amplification can be 10-30x with leveled compaction.

**Q [must]:** What is read amplification in an LSM and how is it mitigated?
**A:** A read may check the memtable plus multiple SSTables across levels. Mitigated by Bloom filters (skip SSTables that can't contain the key) and by leveled compaction limiting overlap so a key lives in ≤1 SSTable per level.

**Q [must]:** Leveled vs size-tiered compaction — the tradeoff.
**A:** Size-tiered (Cassandra default historically) merges similarly-sized SSTables — better write throughput, worse read/space amplification (duplicates across tiers). Leveled (RocksDB) keeps non-overlapping ranges per level — better reads and space, higher write amplification.

**Q [must]:** Why can a B-tree offer stronger read latency predictability than an LSM?
**A:** A B-tree read touches O(log n) pages with no background-merge interference; each key lives in exactly one place. LSM reads vary with compaction state and can spike during major compactions (latency tail).

**Q [must]:** What is a tombstone in an LSM and why is it dangerous?
**A:** A delete marker written as a new entry (you can't delete in place). It must propagate through compaction before space is reclaimed; mass deletes create "tombstone storms" that slow range scans (e.g. Cassandra reading thousands of tombstones to return zero live rows).

**Q [must]:** Why is a B-tree page typically the same size as or aligned to disk/OS pages?
**A:** Reads and writes happen at page granularity (commonly 4–16KB); aligning to the storage block size minimizes partial writes and torn pages, and matches the unit the buffer pool caches.

**Q [must]:** What is a "torn page" and how do engines protect against it?
**A:** A crash mid-write leaves a page half-old/half-new. Postgres uses full-page writes to the WAL on first modification after a checkpoint; InnoDB uses a doublewrite buffer (write the page twice, recover from the intact copy).

**Q [must]:** Why are SSTables sorted, and what does that buy you?
**A:** Sorted runs enable efficient merge (like merge-sort) during compaction, sparse indexing (one index entry per block), and efficient range scans. Sorting on flush is cheap because the memtable is already a sorted structure (skip list / red-black tree).

**Q [must]:** Fractal tree / B-ε tree — what problem does it solve?
**A:** Buffers messages at internal B-tree nodes to batch writes, getting LSM-like write throughput while keeping B-tree-like range performance (TokuDB). Tunes the read/write amplification tradeoff via the ε parameter.

**Q [must]:** Heap file vs clustered index — where do the actual rows live?
**A:** In a heap-organized table (Postgres, Oracle default), rows live in an unordered heap and every index points to a tuple ID/ctid. In a clustered/index-organized table (InnoDB, SQL Server clustered), the primary key B-tree leaves *are* the rows.

**Q [must]:** Consequence of InnoDB storing rows in the PK B-tree for secondary indexes?
**A:** Secondary indexes store the PK value (not a physical pointer), so a secondary lookup requires a second B-tree traversal on the PK (bookmark lookup). It also means a fat/random PK (UUIDv4) bloats every secondary index and fragments inserts.

---

## Indexing

**Q [must]:** Covering index — what is it and why does it matter?
**A:** An index that contains all columns a query needs (key + INCLUDE columns), so the query is answered from the index alone — an "index-only scan" with no heap/table access. Eliminates the bookmark-lookup random IO.

**Q [must]:** Why might Postgres NOT do an index-only scan even with a covering index?
**A:** Visibility — Postgres must confirm a tuple is visible to your snapshot, which requires the visibility map to show the page as all-visible. If the page has recent writes, it falls back to heap fetches.

**Q [must]:** Composite index (a,b,c): which queries can use it efficiently?
**A:** Leftmost-prefix rule — it serves predicates on a, (a,b), (a,b,c), and range on the last used column. It cannot efficiently serve a query filtering only on b or c (skip scan is a limited exception).

**Q [must]:** Why does a range predicate "stop" further composite-index column usage?
**A:** Once you do `a = 1 AND b > 5`, the index is sorted by b within a=1, so c is not globally ordered for the matching rows — the engine can use a as equality and b as range but must filter c, not seek it.

**Q [must]:** Hash index vs B-tree index — when hash?
**A:** Hash gives O(1) point lookups but supports no range/ordering/prefix queries and degrades on collisions. Use only for equality-heavy workloads (in-memory or specific engines); B-tree is the general default because it also serves ranges and ORDER BY.

**Q [must]:** What is a partial index and a real use case?
**A:** An index with a WHERE clause indexing only a subset of rows (`WHERE status = 'active'`). Smaller, faster, and ideal for skewed boolean/status columns where you only ever query the rare value.

**Q [must]:** Why is indexing a low-cardinality column (e.g. boolean) often useless?
**A:** The optimizer estimates the index would return a large fraction of rows; a sequential scan is cheaper than many random IOs. Indexes pay off when selectivity is high (small fraction matched).

**Q [must]:** GIN vs GiST in Postgres — when each?
**A:** GIN (inverted index) for "value contains many keys" — full-text search, jsonb, arrays; fast reads, slow updates. GiST is a generalized balanced tree for geometric/range/nearest-neighbor and overlap queries.

**Q [must]:** What is index fragmentation and how does it hurt LSM vs B-tree?
**A:** B-trees fragment via page splits and leave half-empty pages (poor fill factor), hurting range-scan locality; REINDEX rebuilds them. LSMs don't fragment the same way but accumulate overlapping/dead data until compaction reclaims it.

**Q [must]:** Why can adding an index slow the whole system, not just writes?
**A:** Every write must update every index (write amplification), increasing lock/latch contention, WAL volume, and buffer-pool pressure (cache eviction of hot data). Unused indexes are pure tax.

**Q [must]:** What is a "concurrent" index build and why does it matter at scale?
**A:** `CREATE INDEX CONCURRENTLY` (Postgres) / online DDL builds the index without an exclusive table lock, so writes proceed. Critical on large prod tables where a blocking build would cause an outage; the cost is a slower, two-pass build.

**Q [must]:** Bitmap index scan — what is it solving?
**A:** Postgres builds an in-memory bitmap of matching tuple locations from one or more indexes, sorts by physical page, then fetches — turning random heap IO into sequential and enabling AND/OR-ing multiple indexes.

**Q [must]:** Fuzzy/secondary search at scale — why offload to Elasticsearch instead of LIKE '%x%'?
**A:** A leading-wildcard LIKE can't use a B-tree (no usable prefix) → full scan. Inverted indexes (Lucene/ES) tokenize and index terms for sublinear text search, ranking, and typo tolerance the RDBMS can't do cheaply.

---

## Transactions & Isolation

**Q [must]:** Define the four ACID properties precisely.
**A:** Atomicity (all-or-nothing on abort), Consistency (txn preserves invariants — really an app property), Isolation (concurrent txns appear serial), Durability (committed data survives crash). C is the odd one out; the DB enforces A/I/D.

**Q [must]:** The standard SQL isolation levels from weakest to strongest.
**A:** Read Uncommitted → Read Committed → Repeatable Read → Serializable. Each prevents more anomalies; the levels were defined by which anomalies they forbid, which is a flawed/leaky taxonomy.

**Q [must]:** Which anomaly does Read Committed prevent and which does it allow?
**A:** Prevents dirty reads (and dirty writes); allows non-repeatable reads, phantoms, lost updates, and write skew. Each statement sees a fresh snapshot of committed data.

**Q [must]:** Non-repeatable read vs phantom read — the distinction.
**A:** Non-repeatable read: re-reading the *same row* yields a changed value. Phantom: re-running the *same query/range* returns a different *set* of rows because another txn inserted/deleted matching rows.

**Q [must]:** What does Repeatable Read / Snapshot Isolation prevent that RC doesn't, and what does it still allow?
**A:** It gives a consistent snapshot for the whole txn (no non-repeatable reads), and most MVCC implementations also avoid phantoms within the snapshot. It still allows write skew and (without protection) lost updates.

**Q [must]:** Define the lost update anomaly and two ways to prevent it.
**A:** Two txns read-modify-write the same value; one overwrites the other's update (read 42, both write 43 instead of 44). Prevent with atomic operations (`SET x = x + 1`), explicit locking (`SELECT ... FOR UPDATE`), or compare-and-set / optimistic concurrency.

**Q [must]:** Write skew — the canonical example and why it's nasty.
**A:** Two doctors each check "≥1 doctor on call," both see 2, both go off-call → 0 on call. Each txn reads a set, writes a *different* row, so no write-write conflict is detected; snapshot isolation can't catch it — needs serializable or explicit predicate locks.

**Q [must]:** Why does Snapshot Isolation NOT prevent write skew?
**A:** SI only detects conflicts on rows actually *written* by both txns (first-committer-wins on the same row). Write skew involves disjoint writes whose conflict is on a *read predicate*, which SI doesn't track.

**Q [must]:** What is Serializable Snapshot Isolation (SSI) and who ships it?
**A:** Optimistic serializable on top of SI: tracks rw-dependencies (read of stale data later modified), aborts a txn if a dangerous structure (two consecutive rw-edges forming a cycle) is detected. Postgres SERIALIZABLE since 9.1 uses SSI.

**Q [must]:** Two-phase locking (2PL) — how does it guarantee serializability and what's the cost?
**A:** Growing phase acquires locks, shrinking phase releases them (no acquire after first release); strict 2PL holds all locks to commit. Guarantees serializability but reduces concurrency and is prone to deadlocks.

**Q [must]:** Optimistic vs pessimistic concurrency control — when to choose which?
**A:** Pessimistic (locking) for high-contention hot rows — avoids wasted work but blocks. Optimistic (validate at commit, e.g. version check / SSI) for low-contention/high-read workloads — no blocking, but aborts and retries under contention.

**Q [must]:** What does `SELECT ... FOR UPDATE` do and a gotcha at isolation level?
**A:** Takes row locks so concurrent txns block until you commit, materializing a lock conflict that prevents lost update/write skew on those rows. Gotcha: under RR/SI in some DBs it locks the *current committed* version, and combining with stale snapshots causes serialization errors.

**Q [must]:** Deadlock — how do databases handle it and what's your app responsibility?
**A:** The DB runs cycle detection in the lock graph and aborts a victim (returns a deadlock error). Apps must catch and retry; reduce deadlocks by acquiring locks in a consistent global order and keeping txns short.

**Q [must]:** Why is "consistency" in ACID different from "consistency" in CAP?
**A:** ACID-C is application invariants preserved by a transaction. CAP-C is linearizability — a single up-to-date copy / total order of reads and writes across replicas. They're unrelated concepts that unfortunately share a word.

---

## MVCC

**Q [must]:** Core idea of MVCC and why it matters for read scalability.
**A:** Keep multiple versions of each row tagged with txn IDs; readers see a consistent snapshot of versions visible to their start, never blocking on writers. "Readers don't block writers and writers don't block readers."

**Q [must]:** How does Postgres MVCC store versions, and what's the maintenance cost?
**A:** Every UPDATE writes a *new* tuple version in the heap (old one marked with xmax); the dead tuples accumulate. VACUUM reclaims dead tuples and updates the visibility map; neglecting it causes table bloat.

**Q [must]:** What is transaction-ID wraparound in Postgres and why is it an existential risk?
**A:** XIDs are 32-bit and compared in a circular space; if old tuples aren't frozen before ~2^31 txns pass, they'd appear to be in the future and "disappear." Autovacuum must freeze in time or Postgres shuts down to protect data.

**Q [must]:** How does InnoDB MVCC differ from Postgres MVCC?
**A:** InnoDB updates rows in place and keeps old versions in the undo log (rollback segments); readers reconstruct old versions from undo. Cleaner heap (no bloat) but the undo log can grow with long-running transactions.

**Q [must]:** Why does a long-running read transaction hurt an MVCC database?
**A:** It pins an old snapshot, so versions/undo needed by that snapshot can't be vacuumed/purged — bloat in Postgres, ballooning undo in InnoDB, plus snapshot-too-old errors. One idle-in-transaction connection can degrade the whole DB.

**Q [must]:** How does MVCC determine tuple visibility?
**A:** A tuple is visible if its creating txn committed before the reader's snapshot and its deleting txn (xmax) did not commit before the snapshot. Snapshots are captured as (xmin, xmax, list-of-in-progress-xids).

**Q [must]:** What's "first-committer-wins" / "first-updater-wins" in MVCC write conflicts?
**A:** When two txns update the same row concurrently, the second to commit is aborted with a serialization failure (Postgres RR) or blocks then re-checks (InnoDB). This is how MVCC prevents lost updates without 2PL on reads.

---

## Distributed Transactions

**Q [must]:** Two-phase commit (2PC) — the protocol in two lines.
**A:** Phase 1 (prepare): coordinator asks all participants to prepare; each durably logs and votes yes/no. Phase 2 (commit/abort): if all voted yes, coordinator tells everyone to commit; otherwise abort. Once a participant votes yes, it must be able to commit.

**Q [must]:** The fatal flaw of 2PC.
**A:** It's a blocking protocol: if the coordinator crashes after participants vote "yes" but before sending the decision, participants hold locks indefinitely (in-doubt), unable to unilaterally commit or abort. Coordinator is a single point of failure.

**Q [must]:** How does 3PC try to fix 2PC, and why isn't it used?
**A:** 3PC adds a pre-commit phase so participants can decide via timeout, removing some blocking. It's not used because it assumes bounded network delay (synchronous model) and fails under network partitions; real systems use Paxos/Raft-based commit instead.

**Q [must]:** What's the modern alternative to a blocking 2PC coordinator?
**A:** Make the commit decision itself fault-tolerant via consensus: replicate the coordinator's log with Paxos/Raft (Spanner's participant leaders, Percolator's notion). The decision survives coordinator failure, removing the indefinite-blocking window.

**Q [must]:** Saga pattern — what it is and the core tradeoff vs 2PC.
**A:** A sequence of local transactions, each with a compensating action; if step N fails, run compensations for steps N-1…1. Gains availability and avoids distributed locks but sacrifices isolation/atomicity — you can observe intermediate states (no rollback, only semantic undo).

**Q [must]:** Orchestration vs choreography sagas.
**A:** Orchestration: a central coordinator service issues commands and tracks state (easier to reason about, single point of logic). Choreography: services react to each other's events with no central brain (looser coupling, harder to trace and reason about cyclic flows).

**Q [must]:** Why are compensating transactions hard to get right?
**A:** They must be semantically correct under concurrency (someone may act on the intermediate state), idempotent, and may themselves fail (need retries/forward recovery). Some actions aren't compensable (a sent email) — you need countermeasures like reserving/pending states.

**Q [must]:** The dual-write problem — what is it?
**A:** Writing to the DB and publishing an event/message in two separate operations: a crash between them leaves the system inconsistent (DB updated, event lost, or vice versa). You can't atomically write two systems without distributed-txn or outbox.

**Q [must]:** Transactional outbox pattern — how it solves the dual write.
**A:** Write the business row and an "outbox" event row in the *same* local DB transaction (atomic). A separate relay polls or tails the outbox and publishes to the broker, marking rows sent — at-least-once delivery with DB-guaranteed durability.

**Q [must]:** How does CDC (e.g. Debezium) relate to the outbox pattern?
**A:** CDC tails the DB's replication log (WAL/binlog) and emits change events, so the relay doesn't poll the outbox table — it reads the log. Pairs with outbox to publish clean domain events rather than raw row changes.

**Q [must]:** Why is exactly-once delivery "impossible" and what do we do instead?
**A:** Across an unreliable network you can't distinguish a lost ack from a lost message, so you must retry → at-least-once. Achieve effectively-once via idempotent consumers (dedup on idempotency key / monotonic offset) so duplicates are harmless.

**Q [must]:** What consistency does a cross-shard 2PC give vs a Saga?
**A:** 2PC gives atomic, isolated commit (ACID) across shards at the cost of blocking and availability. Saga gives eventual consistency with no isolation — appropriate for long-lived business workflows where holding locks across services is untenable.

---

## Replication

**Q [must]:** Single-leader, multi-leader, leaderless — one-line each.
**A:** Single-leader: one node takes writes, replicates to followers (Postgres, MySQL). Multi-leader: multiple write nodes, async replicate, conflict resolution needed (multi-DC). Leaderless: clients write to many replicas, read from many, use quorums (Dynamo, Cassandra).

**Q [must]:** Synchronous vs asynchronous replication tradeoff.
**A:** Synchronous: leader waits for follower ack → no data loss on failover but a slow/dead follower blocks writes. Asynchronous: leader doesn't wait → fast and available, but a failover loses un-replicated writes (data loss window).

**Q [must]:** What is semi-synchronous replication?
**A:** Leader waits for at least one follower (not all) to ack before confirming the commit, balancing durability and availability. Common in MySQL — guarantees the write exists on ≥2 nodes without waiting on the slowest replica.

**Q [must]:** Replication lag — three read anomalies it causes and their fixes.
**A:** (1) Read-your-writes violated → route a user's reads to leader after their write or to a replica known caught-up. (2) Monotonic reads violated (seeing time go backward) → pin a user to one replica. (3) Consistent-prefix violated (causality out of order) → ensure causally-related writes go through one partition/ordering.

**Q [must]:** Statement-based vs row-based replication — why row-based won.
**A:** Statement-based replays SQL on followers but breaks on nondeterminism (NOW(), RAND(), autoincrement order, triggers). Row-based ships the actual changed rows (logical log), which is deterministic; MySQL defaults to row-based for safety.

**Q [must]:** What is the replication log / WAL shipping and its two flavors?
**A:** Physical replication ships the storage-engine WAL byte-for-byte (followers must be identical version/layout — Postgres streaming). Logical replication ships row-level change events (cross-version, selective tables, basis for CDC).

**Q [must]:** Leader failover — the dangers.
**A:** Lost writes (async un-replicated data), split-brain (two leaders accept writes), and choosing a stale follower as new leader. Discarding the old leader's extra writes can violate durability and corrupt downstream systems keyed on those IDs (e.g. autoincrement clashes with Redis cache).

**Q [must]:** Multi-leader conflict resolution strategies.
**A:** Last-write-wins (LWW — lossy, drops data), version vectors to detect concurrency, application-defined merge (CRDTs, sibling values like Riak), or conflict-avoidance (route each record's writes to one home leader).

**Q [must]:** What's a write conflict that only multi-leader/leaderless faces?
**A:** Concurrent writes to the same key on different nodes that neither saw the other (concurrent per the happens-before relation). Single-leader serializes all writes so this can't arise; distributed writes must detect concurrency with version vectors.

**Q [must]:** Quorum formula and the consistency guarantee it's supposed to give.
**A:** With N replicas, if W + R > N, the read and write quorums overlap on ≥1 node, so a read sees the latest write. Common: N=3, W=2, R=2. Tunable: W=N for durability, R=1 for fast reads.

**Q [must]:** Why is a Dynamo-style quorum NOT linearizable even with W+R>N?
**A:** Sloppy quorums (writes accepted by non-home "hinted handoff" nodes during partition) break overlap; concurrent writes resolve by LWW losing data; and the overlap guarantees *a* recent value, not a *total order* — reads can still go backward. Quorum ≠ linearizable.

**Q [must]:** What is read repair and anti-entropy in leaderless systems?
**A:** Read repair: on a read, if replicas disagree, write the newest value back to stale replicas (fixes hot data). Anti-entropy: a background process (Merkle-tree comparison) reconciles all data including cold keys that are never read.

**Q [must]:** Hinted handoff — what it buys and what it costs.
**A:** During a node outage, writes meant for it are stored by another node and forwarded when it returns — boosts write availability. Cost: a quorum may be satisfied by nodes that aren't the real owners, weakening the consistency guarantee (sloppy quorum).

**Q [must]:** How does Raft/Paxos differ from primary-backup replication?
**A:** Consensus replication commits a log entry only once a majority durably acks (built-in leader election, no split-brain, no data loss with majority alive). Primary-backup needs external failover coordination and risks split-brain/lost writes.

**Q [must]:** Chain replication — the idea and its niche.
**A:** Writes flow head→…→tail through a chain; the tail serves reads and acks. Gives strong consistency with high write throughput (work spread along chain) — used in object stores; weakness is latency proportional to chain length and complex reconfiguration.

---

## Partitioning / Sharding

**Q [must]:** Range partitioning vs hash partitioning — core tradeoff.
**A:** Range keeps keys ordered → efficient range scans but risks hot spots (e.g. timestamp key → all writes hit the newest partition). Hash spreads load evenly but destroys ordering → range queries must scatter-gather across all partitions.

**Q [must]:** Hot partition / hot key — causes and mitigations.
**A:** Skewed access (celebrity user, sequential timestamp key, a single trending product). Mitigate by adding a random/bucketed suffix to the key to fan out writes (then fan-in on read), by application-level splitting of the hot key, or by caching the hot read.

**Q [must]:** Why is consistent hashing used and what problem does it solve?
**A:** Plain `hash(key) % N` reshuffles nearly all keys when N changes (adding a node remaps ~everything). Consistent hashing places nodes on a ring so adding/removing a node only moves keys between adjacent nodes (~1/N of data).

**Q [must]:** What are virtual nodes (vnodes) and why do they matter?
**A:** Each physical node owns many points on the hash ring (Cassandra ~256 vnodes/node). This smooths load distribution, speeds rebalancing (many nodes contribute to a recovering node), and avoids large data movement when one node joins/leaves.

**Q [must]:** Choosing a shard/partition key — the criteria.
**A:** High cardinality (enough distinct values to spread), even access distribution (no hot keys), and alignment with the dominant query (so most queries hit one shard, avoiding scatter-gather). Often you co-locate related data (tenant_id) for single-shard transactions.

**Q [must]:** Scatter-gather query — why it's the shard-key designer's enemy.
**A:** A query not constrained by the shard key must hit all shards and merge results — latency = slowest shard (tail amplification), throughput capped, and it doesn't scale (every node touched per query). Pick a key that makes hot queries single-shard.

**Q [must]:** Local (document-partitioned) vs global (term-partitioned) secondary index.
**A:** Local: each shard indexes only its own data → writes are local/fast but reads scatter-gather across all shards. Global: index is partitioned by the indexed term across shards → reads hit one shard but writes must update a remote index partition (distributed write, often async).

**Q [must]:** Why are global secondary indexes usually eventually consistent (DynamoDB GSI)?
**A:** Keeping a term-partitioned index synchronously consistent requires a distributed transaction on every write (update base item + remote index partition). To keep writes fast/available, the index is updated asynchronously, so reads can be momentarily stale.

**Q [must]:** Rebalancing strategies and the one to avoid.
**A:** Avoid `hash mod N` (mass reshuffle). Use a fixed large number of partitions assigned to nodes (Elasticsearch — move whole partitions), dynamic partition splitting (HBase/Bigtable split on size), or consistent hashing with vnodes. Goal: move minimal data, keep serving during rebalance.

**Q [must]:** Request routing — three approaches.
**A:** (1) Client knows the partition map and contacts the right node. (2) A routing tier/proxy forwards (Vitess, mongos). (3) Any node can forward (Cassandra gossip). Routing metadata is kept consistent via ZooKeeper/etcd or gossip.

**Q [must]:** Cross-shard JOIN and cross-shard transaction — why they're avoided.
**A:** Cross-shard joins require shipping data between nodes (network-bound, slow) and cross-shard writes need 2PC (blocking, availability hit). Schema design co-locates joinable/transactional data on the same shard to keep operations single-node.

**Q [must]:** What's the difference between partitioning and replication, and how do they combine?
**A:** Partitioning splits data across nodes for scale; replication copies each partition for availability/read-scaling. Combined: each partition has N replicas (e.g. Cassandra RF=3), so a node hosts several partition-replicas, some leaders, some followers.

**Q [must]:** How does directory-based / lookup-table sharding work and its tradeoff?
**A:** A lookup service maps key→shard explicitly (Slack, many resharding-friendly systems). Maximum flexibility (move any key, rebalance precisely) at the cost of an extra lookup and a critical metadata service that must be highly available and cached.

**Q [must]:** Sequential ID generation across shards — the problem and solutions.
**A:** Auto-increment per shard collides globally. Solutions: UUIDs (random, kills index locality), Snowflake IDs (timestamp + machine + sequence — sortable, 64-bit), or a central ticket server / range-allocation block per shard.

---

## NewSQL / Spanner

**Q [must]:** What does "NewSQL" promise that classic NoSQL gave up?
**A:** Horizontal scalability + high availability of NoSQL *together with* ACID transactions and SQL of relational DBs (Spanner, CockroachDB, TiDB, YugabyteDB). Achieved via consensus-replicated shards plus distributed transaction protocols.

**Q [must]:** How does Google Spanner provide external consistency (linearizable global transactions)?
**A:** TrueTime: GPS + atomic clocks bound clock uncertainty to an interval [earliest, latest]. Spanner assigns commit timestamps and "commit-waits" out the uncertainty (ε, a few ms) so timestamp order matches real-time order globally.

**Q [must]:** What is "commit wait" in Spanner and why is it necessary?
**A:** After picking a commit timestamp, a txn waits until TrueTime guarantees that timestamp is in the past everywhere (wait out ε) before releasing locks/acking. This ensures any later txn gets a strictly greater timestamp → external consistency.

**Q [must]:** How do Spanner/Cockroach replicate each shard and handle leaders?
**A:** Each shard (tablet/range) is a Paxos/Raft group with a leader; writes go through consensus (majority durable). Cross-shard transactions layer 2PC over the per-shard consensus groups so the commit decision is itself fault-tolerant.

**Q [must]:** CockroachDB has no atomic clocks — how does it order transactions?
**A:** Hybrid Logical Clocks (HLC) plus a max-clock-offset assumption (default 500ms). On encountering a value within the uncertainty window, it restarts the txn at a higher timestamp ("uncertainty restart") rather than commit-waiting like Spanner.

**Q [must]:** What's the cost/limit of TrueTime-style consistency?
**A:** Latency floor from commit-wait (∝ clock uncertainty) and cross-region consensus round-trips; tight clock sync is operationally demanding. Geo-distributed writes pay WAN latency — you design for locality (geo-partitioning) to avoid it.

**Q [must]:** Why does Spanner-class consistency not violate CAP?
**A:** Under a partition Spanner chooses consistency over availability (CP) — the minority side stops serving writes. It achieves *high* (not perfect) availability via well-engineered networks; CAP still forces the C-vs-A choice during a true partition.

**Q [must]:** What is a Calvin-style deterministic database (e.g. FaunaDB) and its trick?
**A:** Pre-order all transactions through a replicated sequencing layer, then every replica executes the same ordered batch deterministically — no 2PC needed because all replicas reach the same state. Cost: transactions must declare read/write sets up front.

---

## OLAP / Analytics

**Q [must]:** OLTP vs OLAP — the defining differences.
**A:** OLTP: many small low-latency read/write txns by key, current state, row-oriented (Postgres, MySQL). OLAP: few large aggregating scans over huge history, read-mostly, column-oriented (Redshift, BigQuery, Snowflake, ClickHouse).

**Q [must]:** Why is columnar storage faster for analytics?
**A:** Queries touch few columns of many rows; storing each column contiguously reads only needed columns (less IO), enables extreme compression (similar values together), and vectorized SIMD processing. Row stores must read whole rows.

**Q [must]:** Columnar compression techniques and why they pay off.
**A:** Run-length encoding, dictionary encoding, bit-packing, delta encoding — column values are homogeneous so they compress 10x+; less IO and you can operate directly on compressed/dictionary-encoded data (late materialization) without decompressing.

**Q [must]:** Why is columnar bad for OLTP point writes?
**A:** A single-row insert/update must touch every column's separate storage and disturbs compression/sort order. Columnar engines therefore batch loads or keep a row-oriented write buffer that's periodically merged into compressed column segments.

**Q [must]:** Star schema vs snowflake schema.
**A:** Star: a central fact table referencing denormalized dimension tables (fewer joins, faster). Snowflake: dimensions are further normalized into sub-dimensions (less redundancy, more joins). Analytics favors star for query speed.

**Q [must]:** What is a materialized view / data cube and the tradeoff?
**A:** Precomputed aggregate (e.g. daily revenue by region) stored for fast reads. Tradeoff: stale until refreshed and write/maintenance cost; cubes precompute many aggregation combinations — fast OLAP slicing but expensive to build and store.

**Q [must]:** Lambda vs Kappa architecture in analytics pipelines.
**A:** Lambda runs a batch layer (accurate, slow) plus a speed/streaming layer (fast, approximate), merged at query time — duplicated logic. Kappa uses a single stream-processing path (replay the log to recompute), simplifying to one codebase.

**Q [must]:** What is a data lakehouse and why did it emerge?
**A:** A table format (Delta Lake, Apache Iceberg, Hudi) over object-store files (Parquet) that adds ACID transactions, schema evolution, and time travel to a data lake — combining lake flexibility/cost with warehouse reliability, avoiding a separate warehouse copy.

**Q [must]:** HTAP — what it is and the central challenge.
**A:** Hybrid Transactional/Analytical Processing: serve OLTP and OLAP on one system (TiDB, SingleStore, Spanner). Challenge: row store for txns + column store for analytics must coexist without each hurting the other — often via a column replica of the row data.

**Q [must]:** Why are analytics queries often run on a replica or separate warehouse, not the OLTP primary?
**A:** Long scans hold resources, pollute the buffer pool, hold MVCC snapshots (bloat), and contend with latency-sensitive OLTP. Isolating analytics on a read replica or ETL'd warehouse protects transactional SLAs.

---

## Cross-Cutting Edge Cases & Gotchas

**Q [curveball]:** Why can `SELECT COUNT(*)` be slow in Postgres but fast in MySQL/MyISAM?
**A:** Postgres MVCC must verify each row's visibility (no single true count), so it scans. MyISAM kept an exact row count in metadata (no MVCC); InnoDB, being MVCC, is like Postgres. Approximate counts use pg_class.reltuples.

**Q [curveball]:** UUID v4 vs UUID v7 as a primary key — why v7?
**A:** Random v4 PKs scatter inserts across the B-tree → page splits, poor cache locality, index bloat. UUIDv7 is time-ordered (timestamp prefix), so inserts are near-sequential — preserves locality while staying globally unique.

**Q [curveball]:** What is the "thundering herd" on cache miss and the DB-protecting fix?
**A:** A hot key expires and thousands of requests simultaneously miss and hammer the DB. Fix with request coalescing / single-flight (one request recomputes, others wait), probabilistic early expiration, or locking on the recompute.

**Q [curveball]:** Why does "just add a read replica" not fix write scaling?
**A:** Replicas scale reads only; every write still goes to the single leader and is *replayed* on every replica, so write throughput and replication overhead don't improve. Write scaling requires partitioning/sharding.

**Q [curveball]:** Connection pooling — why is it critical for Postgres specifically?
**A:** Postgres uses a process-per-connection model; thousands of connections exhaust memory and scheduler. A pooler (PgBouncer) multiplexes many clients onto few server connections — essential at scale, especially with serverless/lambda fan-out.

**Q [curveball]:** What's a phantom write / write skew variant in a uniqueness constraint context?
**A:** Two concurrent txns each check "username not taken," both see free, both insert → both succeed under snapshot isolation (no row conflict). A unique index (materializing the constraint) or serializable isolation is required to catch it.

**Q [curveball]:** Why might you denormalize even in a relational DB at FAANG scale?
**A:** To avoid expensive joins on the read path and enable single-shard reads (precompute counts, embed frequently-read fields). Cost: write-time fan-out and consistency maintenance — a deliberate read-vs-write tradeoff.

**Q [curveball]:** What is "read-modify-write" hazard with caching and the correct invalidation order?
**A:** Stale cache after a DB write causes inconsistency. Prefer cache-aside with invalidation-on-write (delete the key, let next read repopulate) over update-on-write to avoid races; even then, a read repopulating with an old value mid-write needs versioning or short TTLs.

**Q [curveball]:** Why is `OFFSET` pagination an anti-pattern at scale, and the fix?
**A:** `LIMIT 20 OFFSET 100000` scans and discards 100k rows (O(offset)) and can skip/dupe rows as data shifts. Use keyset/cursor pagination (`WHERE id > last_seen ORDER BY id LIMIT 20`) — O(limit) via the index.

**Q [curveball]:** What durability does `fsync` give and why might a DB lie about it?
**A:** fsync flushes OS page cache to stable storage; without it a power loss loses "committed" data. Disks/controllers may ack before persisting (volatile write cache), so DBs need correct fsync + battery-backed cache; misconfiguration silently breaks the D in ACID (the "fsyncgate" lesson).

**Q [curveball]:** Skew-aware design: a celebrity write hotspot in a follower-feed system — how do you shard?
**A:** Don't fan-out-on-write for celebrities (millions of feed writes per post); use a hybrid — fan-out for normal users, fan-in (merge celebrity posts at read time) for high-follower accounts. The shard key is the timeline owner, with celebrity posts pulled separately.
