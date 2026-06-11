# Flawed to Strong — Databases, Storage, Indexing, Replication & Sharding

Use these drills after reading the mock. Each weak answer is a quote interviewers actually hear; the pushback is what they say next.

---

## Drill 1: Confusing write skew with write hot-spotting

**Weak answer:**

> We have write skew on the celebrity shard — too many fan-out writes landing on one partition.

**Why it fails:**

**Write skew** is a **transaction-isolation anomaly**: two txns read overlapping state, each writes disjoint rows, both commit, and together violate an invariant (classic: two on-call doctors both go off duty). **Hot-spotting** is uneven key distribution. Different problems, different fixes.

**Interviewer pushback:**

> Two transactions each check "at least one doctor on call," both see the other on duty, both go off shift. Is that a hot shard or an isolation bug?

**Strong repair:**

Name the anomaly correctly. Write skew → **Serializable** (SSI in Postgres) or `SELECT … FOR UPDATE` to materialize the conflict. Hot shard → salt/split partition key, dedicated celebrity shards, caching for read-hot, async fan-out with per-shard backpressure.

**One-sentence lesson:**

Write skew is an isolation bug; hot-spotting is a partition-key bug — mixing the terms sends you to the wrong fix.

---

## Drill 2: Celebrity storage math — 8 TB from 100M rows

**Weak answer:**

> 100M timeline rows at 40 bytes each is about 8 TB.

**Why it fails:**

100M × 40 B = **4 GB**, not 8 TB — off by **~2000×**. Bad arithmetic on the whiteboard destroys credibility and leads to wrong shard/replication sizing.

**Interviewer pushback:**

> Show the multiplication. Now add 3× replication and 90-day retention. How many nodes at 2TB each?

**Strong repair:**

Write units explicitly: 10⁸ rows × 40 B = 4×10⁹ B = **4 GB**. Layer factors separately: ×3 replication = 12 GB; ×90 days (if daily partition) = different formula depending on retention model. Sanity-check against known references (a laptop holds 4 GB).

**One-sentence lesson:**

Carry units through every step — a silent 10³ error on the whiteboard invalidates everything downstream.

---

## Drill 3: Kafka throughput — per-partition vs cluster

**Weak answer:**

> Kafka handles 1M msgs/sec per partition, so 10 partitions is plenty for 6M writes/sec peak.

**Why it fails:**

**~10⁵ msgs/sec per partition** is a generous planning ceiling; **1M/s is cluster-class throughput**, not per-partition. 6M/s ÷ 10 partitions = 600K/s per partition — orders of magnitude over limit.

**Interviewer pushback:**

> Your fan-out peak is 6M timeline writes/sec. You have 200 partitions. What's the per-partition rate, and is that safe?

**Strong repair:**

6M / 200 = **30K msgs/sec/partition** — within headroom. Size partitions for **throughput and ordering key** (partition by `user_id` so per-user order holds). Monitor consumer lag per partition; add partitions before broker CPU saturates.

**One-sentence lesson:**

Partition Kafka by the ordering key and size partitions against per-partition ceilings (~10⁵/s), not cluster marketing numbers.

---

## Drill 4: LSM for read-heavy transactional workloads

**Weak answer:**

> This is a complex checkout flow with joins and range queries — I'd use Cassandra because it scales.

**Why it fails:**

**LSM** (Cassandra/RocksDB) excels at **append-heavy writes** and simple access patterns; it pays **read amplification** and weak secondary-index story. **B-tree** (Postgres) wins for multi-table transactions, ad-hoc queries, and predictable point-read latency.

**Interviewer pushback:**

> Your hottest query is a 5-table join on `order_id` with serializable isolation. Still Cassandra?

**Strong repair:**

Map engine to access pattern: checkout/ledger → **B-tree + strong isolation**; timeline fan-out ingest → **LSM + wide-column (user_id, time)**. Polyglot persistence with explicit boundaries; don't force one engine on both.

**One-sentence lesson:**

LSM buys write throughput; B-tree buys query flexibility — pick per access pattern, not per hype.

---

## Drill 5: B-tree for write-amplified fan-out ingest

**Weak answer:**

> Fan-out is 600K writes/sec — Postgres with a B-tree handles anything if we shard it.

**Why it fails:**

B-tree random page updates cap around **~10–50K rows/sec/node** with heavy write amplification (WAL + page rewrites). Fan-out is **append-only, partition-keyed, write-burst** — the LSM sweet spot (~100–200K rows/sec/node sequential append).

**Interviewer pushback:**

> Citus-sharded Postgres, B-tree, 600K append inserts/sec, p99 write < 10ms. What's your compaction/vacuum story?

**Strong repair:**

LSM for timeline store: memtable → SSTable flush, leveled compaction on celebrity shards only. Postgres for **social graph** (follows, blocks) where transactional edges matter. Quantify: fan-out 6M peak → Kafka buffer → batch consumers → LSM.

**One-sentence lesson:**

Write-burst append workloads belong on LSM; relational invariants belong on B-tree — the Instagram feed is both, so split the tiers.

---

## Drill 6: Snapshot isolation for cross-row invariants

**Weak answer:**

> Repeatable read / snapshot isolation prevents all anomalies — we're safe.

**Why it fails:**

**Snapshot isolation prevents non-repeatable reads** but **not write skew** or lost updates without extra protection. "At least one row matching predicate X" is a cross-row invariant SI doesn't track.

**Interviewer pushback:**

> Two cart workers both read inventory = 1, both decide to sell the last unit, both commit. Which isolation level actually stops that?

**Strong repair:**

For inventory/ledger: **Serializable** (SSI) or explicit row locks on the predicate. For feed timeline: eventual consistency is fine. State the invariant first, then pick isolation — not the reverse.

**One-sentence lesson:**

SI is not serializable — if your invariant spans a read predicate, you need SSI or locking.

---

## Drill 7: "Shard by user_id and we're done"

**Weak answer:**

> Shard by user_id — even distribution, problem solved.

**Why it fails:**

`user_id` is even **only if access is even**. Celebrities concentrate writes (author hot spot) and reads (follower merge). Naive hash sharding puts one celebrity's 100M-follower fan-out on one shard's write path.

**Interviewer pushback:**

> A user with 100M followers posts. Your shard key is `author_id`. What happens to that shard's write IOPS?

**Strong repair:**

Hybrid fan-out: write for normal users (<10K followers), read-merge for celebrities. **Dedicated shard pinning** for top-N celebrities. Distinguish **write-hot** (salt/split, async queue) from **read-hot** (cache + read replicas). Instrument per-partition heat maps.

**One-sentence lesson:**

The partition key must match the hottest access pattern — even user IDs don't help when one user is 0.01% of traffic.

---

## Drill 8: Distributed transactions everywhere

**Weak answer:**

> Use 2PC across all services for correctness.

**Why it fails:**

Distributed transactions on every path add **latency, availability coupling, and coordinator SPOF**. Most workflows tolerate eventual consistency with **idempotency, outbox, saga**.

**Interviewer pushback:**

> Checkout calls inventory, payments, and notifications. 2PC across three regions — what's p99 write latency and what happens when the coordinator partition is in the minority?

**Strong repair:**

Strong transactions only for **load-bearing invariants** (ledger in one region). Cross-service: **outbox pattern** (same local txn as business write → CDC to Kafka), idempotent consumers, saga with compensating actions. Reserve 2PC for the narrowest possible boundary.

**One-sentence lesson:**

Distributed transactions are a scalpel — use outbox/saga for workflow boundaries, SQL transactions for invariants inside one store.