# Databases, Storage, Indexing, Replication & Sharding — Principal/Staff Deep Dive

> Elite, interview-only material. One level above standard prep. Assumes you already know B-tree vs LSM mechanics, ACID, basic replication, and consistent hashing. This is about the judgment, the failure modes, and the numbers a L6/L7 is expected to produce on demand.

---

## The 60-Second Whiteboard Script

Drive the data tier in this exact order — interviewers grade you on whether you *lead* or get led:

1. **State the access pattern in numbers first.** "Read:write ratio, point vs range, working-set size, p99 latency SLO, durability/RPO target." Without these, every storage decision is a coin flip. Say it out loud: "I won't pick an engine until I know if this is 50:1 read-heavy point lookups or write-heavy time-series."
2. **Derive the engine from the workload, not vice versa.** Write-heavy + range scans + high ingest → LSM (RocksDB/Cassandra/ScyllaDB). Read-heavy + point lookups + in-place update + strong txn → B-tree (Postgres/InnoDB). Say *why*: write amplification budget vs read amplification budget.
3. **Pick the consistency model before the topology.** "Do we need linearizable reads, or is read-your-writes + bounded staleness enough?" This single answer determines single-leader vs leaderless quorum vs consensus (Raft/Paxos).
4. **Choose the partition key and prove it doesn't create hotspots.** Name the highest-cardinality, most-uniformly-accessed dimension. Immediately stress-test it: "What's the hottest key on Black Friday? Celebrity user? Single tenant = 40% of traffic?"
5. **Place the failure boundary.** Where does a partition/leader loss lose data (RPO) and for how long is it unavailable (RTO)? Tie to sync vs async vs semi-sync replication.
6. **Name the one thing that will page someone at 3am** — hot partition, MVCC bloat, replication lag breaking read-your-writes, cross-shard 2PC stalls — and pre-empt it.

Close with the trade-off you're consciously accepting: "I'm trading write amplification for read latency, and I'll budget compaction IO at 30% of disk bandwidth." Principals name the cost they're paying; juniors pretend there isn't one.

---

## Killer Follow-Up Questions & Model Answers

**1. "Walk me through write/read/space amplification trade-offs and how you'd tune LSM compaction."**
The RUM conjecture: you can optimize at most 2 of Read, Update, Memory(space) overhead. LSM with **leveled compaction** (RocksDB default for lower levels) gives low space amp (~1.1x, ≤10% wasted) and good read amp but high write amp (10–30x: each key rewritten once per level, ~10 levels). **Size-tiered / universal compaction** (Cassandra default) gives low write amp (~4–6x) but space amp up to 2x (needs free headroom = largest sorted run, can transiently 2x disk) and worse read amp (more overlapping runs to check). Tuning levers: bump `max_bytes_for_level_multiplier` (default 10) to trade level count vs file size; size L0→L1 to avoid write stalls; use **tiered for the hot ingest tier, leveled for cold** (RocksDB's hybrid). Bloom filters cut read amp to ~1 SSTable touch for absent keys. The real interview signal: "write amp directly burns SSD endurance — at 30x amp a 1GB/s logical write rate is 30GB/s physical, which on a 3 DWPD enterprise SSD is your endurance budget."

**2. "MVCC creates version bloat. How does VACUUM actually work and when does it fail to keep up?"**
Postgres MVCC keeps old row versions in the heap (not a separate undo log like InnoDB/Oracle). `xmin/xmax` mark visibility. Dead tuples accumulate; **autovacuum** reclaims them and crucially advances the **frozen XID** to prevent transaction-ID wraparound (the 2-billion XID horizon — hit it and the DB shuts down to protect data). It fails when: (a) a **long-running transaction or idle-in-transaction** holds the xmin horizon, so VACUUM can't remove any tuple newer than that snapshot — bloat grows unbounded regardless of how often you vacuum; (b) high churn tables outrun autovacuum's cost-limit throttling. Symptoms: table 10x its live size, index bloat, plans degrade. Fixes: kill long txns, tune `autovacuum_vacuum_cost_limit`, `HOT` updates (heap-only tuples, update non-indexed columns to avoid index writes), and in PG14+ `vacuum` no longer blocked by `vacuum_defer_cleanup_age`. InnoDB's contrast: undo logs in a rollback segment, purge thread — same long-txn problem manifests as **history list length** growth.

**3. "Define write skew and explain why only serializable/SSI prevents it. Give the exact mechanism."**
Write skew: two txns read an overlapping set, each writes a *disjoint* item, and the combination violates an invariant that each alone preserves. Classic: two doctors both on-call, each reads "≥1 other on call → I can go off-call," both write their own off-call row → zero on-call. **Snapshot Isolation does NOT prevent it** because there's no write-write conflict (disjoint writes) and SI only aborts on write-write conflicts (first-committer-wins). The reads were against a stale snapshot. **Serializable Snapshot Isolation (SSI, Postgres SERIALIZABLE since 9.1)** tracks **rw-dependencies** (read-write antidependencies): T1 reads a version that T2 later overwrites. SSI detects a "dangerous structure" — two consecutive rw-antidependency edges forming a cycle pivot — and aborts one txn. The mechanism is **SIREAD predicate locks** (lightweight, non-blocking, track what was read) plus conflict-graph cycle detection. Two-phase locking also prevents it but blocks; SSI is optimistic and aborts.

**4. "Phantom reads — how do predicate locks differ from row locks?"**
A phantom: T1 runs `SELECT ... WHERE age>50`, T2 inserts a matching row, T1 reruns and sees a new row. Row locks can't prevent it — the row didn't exist to lock. **Predicate locks** lock the *condition* (the range/predicate), so any insert matching it conflicts. In practice DBs approximate with **next-key locking** (InnoDB: gap lock + record lock over the index range) or **index-range locks**. Postgres SSI uses SIREAD locks at page/tuple granularity that escalate to relation granularity under memory pressure (causing false-positive aborts — a real tuning concern). Serializable prevents phantoms; Repeatable Read in standard SQL does not, though InnoDB's RR uses gap locks so it mostly does (a famous source of confusion).

**5. "R+W>N gives you quorum overlap. Why is that NOT linearizability, and what's missing?"**
R+W>N guarantees a read quorum intersects a write quorum, so a read *sees at least one* node with the latest write. But: (a) **concurrent writes** with no total order → siblings/last-write-wins clobbers; (b) **read-repair and hinted handoff are async** — a sloppy quorum may have written to the *wrong* nodes; (c) no recency guarantee across reads — a later read can return an *older* value than an earlier read (no monotonicity) if it hits nodes that haven't been repaired. Linearizability needs a **single total order with real-time recency**: achieved via consensus (Raft/Paxos) electing a leader that orders all writes, or **ABD-style** read-then-write-back (read must write back the max value it saw before returning — Dynamo doesn't do this synchronously). Quorum alone is "eventually consistent with a freshness floor," not linearizable.

**6. "How do you detect a hot partition and mitigate it without downtime?"**
Detect: per-partition QPS/bytes metrics, heat maps (DynamoDB CloudWatch per-partition, Cassandra `nodetool tablehistograms`), tail-latency-by-shard. The signal: one partition at 10x median throughput. Mitigations, in order of preference: (a) **key salting** — prefix key with `hash(key) % N` to spread a single hot key across N partitions; cost: reads must scatter-gather across N (fine for writes, painful for point reads — only salt write-hot keys). (b) **Split the partition** — DynamoDB adaptive capacity auto-splits a hot partition; Cassandra/HBase region split. (c) **Caching** in front for read-hot (celebrity problem). (d) **Write sharding by time bucket** for append-heavy. Anti-pattern: salting a read-hot key — you've turned 1 lookup into N. The principal-level nuance: distinguish **write-hot** (salt/split) from **read-hot** (cache/replica fanout).

**7. "Local vs global secondary index — what breaks at write scale?"**
**Local SI (partition-local, e.g. DynamoDB LSI, Cassandra)**: index lives with the base data on the same partition → writes are single-partition atomic, cheap. But queries that don't include the partition key must **scatter-gather across all partitions** (read amplification = N partitions). **Global SI (DynamoDB GSI, Elasticsearch-style)**: index partitioned by the index key → reads hit one partition, but every base write must **propagate to a different partition** = cross-partition write, async (eventually consistent GSI in DynamoDB), and you can't do a transactional base+index write without 2PC. At write scale GSI is the bottleneck: a single base write fans out to K index updates across K partitions; if index keys are skewed (low cardinality status field) the GSI itself becomes a hot partition. Rule: GSI for high-cardinality, read-pattern-driving keys; never index a boolean.

**8. "How do you choose a shard key when the natural key is skewed?"**
Don't shard on the skewed dimension. Decompose: if `tenant_id` is skewed (one tenant = 40%), shard on **`(tenant_id, sub_key)` composite** so the whale tenant spreads across shards, or give large tenants **dedicated shards** (hybrid: pooled shards for the long tail, isolated shards for whales — this is how Slack, Notion, Salesforce do multi-tenancy). For monotonic keys (timestamps, auto-increment IDs) → **hash prefix** to avoid the hot "last shard" problem, accepting loss of range-scan locality. Always validate against the **top-1% key by traffic**, not the average. State the trade-off: composite key kills cross-tenant range queries; dedicated shards add operational complexity (per-shard capacity management).

**9. "Spanner's TrueTime gives external consistency — what does commit-wait cost you?"**
TrueTime returns an interval `[earliest, latest]` with bounded uncertainty ε (Google: ~1–7ms, driven by GPS+atomic clocks and the polling interval). To guarantee external consistency, a write commits at timestamp `s` then **waits out the uncertainty**: it blocks until `TT.now().earliest > s`, i.e. waits ~2ε before releasing locks/acking. So every read-write txn pays **~2ε ≈ 5–14ms of added commit latency** purely to make timestamps monotonic across the fleet. The win: lock-free **snapshot reads at a timestamp** with no coordination, and globally consistent backups. The cost a principal must name: commit-wait serializes throughput on contended rows (locks held an extra 2ε) and adds WAN-floor latency. Smaller ε = better; that's why Google invests in clock hardware.

**10. "Async vs semi-sync replication — quantify the RPO difference."**
**Async**: leader acks the client immediately, ships WAL to replicas in the background. RPO = replication lag at failure = however many ms/seconds of writes were in flight (can be MBs of un-shipped WAL under load — RPO > 0, data loss on failover). **Semi-sync** (MySQL `rpl_semi_sync`, the default-since-5.7 with `AFTER_SYNC`): leader waits for *at least one* replica to **acknowledge receipt** (not apply) of the log before acking the client. RPO ≈ 0 for a single-node failure (the ack'd replica has the data), at the cost of one network RTT added to every write (~0.5–2ms intra-region, brutal cross-region). **Fully sync** (wait for apply on all): RPO=0 but a single slow replica stalls all writes — almost never used. The trap: semi-sync degrades to async after `rpl_semi_sync_master_timeout` — if all replicas are slow, MySQL silently falls back to async and your RPO guarantee evaporates. Monitor that fallback.

**11. "Split-brain on leader failover — how does fencing actually work?"**
Split-brain: network partition, old leader still thinks it's leader, new leader elected → two leaders accept writes → divergence. **Fencing token**: the consensus/lock service (ZooKeeper, etcd) issues a **monotonically increasing token** on each leadership grant. Every write to the shared resource (storage, DB) includes the token; the resource **rejects any write with a token ≤ the highest seen**. So the old leader's writes (lower token) are rejected even if it hasn't noticed it's deposed. This is the only correct fix — heartbeats/leases alone don't prevent a paused-then-resumed (GC pause, VM freeze) old leader from acting. STONITH (shoot-the-other-node-in-the-head) is the brute-force alternative. The interview signal: "leases reduce the window but a long GC pause defeats them; fencing tokens make correctness independent of timing."

**12. "Reshard a live, hot dataset from 8 to 16 shards with zero downtime — design it."**
Phases: (1) **Pre-split with consistent hashing + virtual nodes** so resharding moves only 1/N of keys, not everything (vs modulo which remaps ~all keys). (2) **Dual-write / backfill**: start writing to both old and new topology, backfill historical data via snapshot, track a high-water mark. (3) **Shadow reads** to validate new shards match. (4) **Cutover read traffic** gradually (1% → 100%) with a feature flag, per-key consistent. (5) Drop old. For the **hot subset**, throttle the backfill so it doesn't starve live traffic (rate-limit copy IO). Vitess does this with `MoveTables`/`Reshard` + VReplication; the key correctness piece is **idempotent backfill + capturing in-flight writes via the binlog** so no write is lost between snapshot and cutover. Name the risk: a hot key being split mid-cutover can serve stale reads — pin it to one side until cutover completes.

**13. "When is 2PC actually acceptable vs when must you use Saga?"**
2PC is acceptable when: (a) participants are **few and within one trust/latency domain** (same datacenter, your own services), (b) transactions are **short** (locks held only ~2 RTTs), (c) you can tolerate **coordinator-failure blocking** (a participant holding locks until the coordinator recovers — the fundamental 2PC liveness flaw) or you have a recoverable coordinator (Spanner uses Paxos-replicated coordinator to remove the SPOF). Use **Saga** when: long-lived, across service/team boundaries, or across heterogeneous systems where you can't hold locks. Saga = sequence of local txns + **compensating actions**; gives you no isolation (intermediate states visible — must design for it with semantic locks / `PENDING` states) and only **eventual** consistency. The L7 answer: "2PC trades availability for atomicity; in a microservice mesh that's usually the wrong trade, so Saga + idempotency + the outbox pattern. But for a single sharded DB's cross-shard write, 2PC over Paxos groups (Spanner-style) is correct."

**14. "CDC / outbox pattern — how do you get exactly-once across the boundary?"**
True exactly-once delivery is impossible across a network; you get **at-least-once delivery + idempotent processing = effectively-once**. The **outbox pattern**: in the *same local DB transaction* as the business write, insert a row into an `outbox` table. A separate relay (or CDC reading the WAL/binlog via Debezium) publishes outbox rows to Kafka and marks them sent. This solves the **dual-write problem** (you can't atomically write to DB and Kafka). Exactly-once on the *consume* side: dedupe via the outbox row's unique ID (consumer tracks processed IDs) or use Kafka transactions + idempotent producer for exactly-once *within* Kafka. CDC-from-WAL is preferred over polling the outbox table (lower latency, no table bloat, captures ordering). The subtle bug: ordering — CDC preserves per-partition order; if your business invariant needs cross-key ordering you must partition the topic by the ordering key.

**15. "Your read replicas are 500ms behind. A user posts then refreshes and their post is gone. Fix it."**
This is **read-your-writes (monotonic) consistency** broken by replica lag. Fixes, escalating: (a) **Route reads to the leader for a short window** after a user's write (sticky-to-leader for N seconds keyed on user). (b) **Read-your-writes via timestamp/LSN token**: client gets the write's LSN, sends it with subsequent reads; replica blocks/redirects until it has applied ≥ that LSN (DynamoDB/Aurora support consistent reads; Postgres via `pg_wal_lsn`). (c) **Session stickiness** to a replica that's caught up. (d) Cache the user's own write client-side and merge. The principal nuance: don't make *all* reads go to the leader (defeats the replica's purpose) — only the writing user's reads need RYW; everyone else tolerates staleness.

---

## Interviewer Pushback → Your Defense

**1. Pushback: "Cassandra/LSM is web-scale, just use it everywhere."**
Defense: LSM is wrong for read-heavy point lookups with low write rate — you pay compaction CPU/IO and read amplification for write throughput you don't need. And Cassandra has no multi-partition transactions and weak secondary indexing. For a strongly-consistent transactional OLTP workload, Postgres/Spanner is correct. Engine choice follows workload, not hype.

**2. Pushback: "Just add more read replicas to scale writes."**
Defense: replicas scale *reads*, not writes — every write still hits the single leader and every replica replays it. Write scaling requires **partitioning/sharding**. Replicas also worsen the leader's write fanout. The fix for write load is horizontal sharding, possibly with multi-leader/leaderless if cross-region writes are needed.

**3. Pushback: "Make everything serializable, then we never have anomalies."**
Defense: serializable has real cost — SSI aborts under contention (retry storms on hot rows), 2PL blocks. On a hot counter, serializable can collapse throughput. The right move is **per-transaction isolation**: serializable only for the invariant-critical txns (write-skew-prone), Read Committed for the rest. Correctness where needed, throughput everywhere else.

**4. Pushback: "Spanner gives you global ACID, so just use Spanner."**
Defense: TrueTime commit-wait adds ~5–14ms to every write and contended rows serialize on that wait; cross-region txns pay WAN RTT. Spanner is excellent for globally-consistent moderate-write workloads, but for a 1M-writes/sec single-region firehose it's expensive and slower than a sharded local store. Also vendor lock-in. Use it where global consistency is the actual requirement.

**5. Pushback: "Your shard key is fine, the hash spreads it evenly."**
Defense (graceful change): "You're right that hashing spreads *keys* evenly — but it doesn't spread *load* if one key is hot (celebrity). Even distribution of keys ≠ even distribution of traffic. Let me add: hash handles cardinality skew, but I still need salting/splitting for per-key hotspots. Good catch — let me revise to handle both."

**6. Pushback: "Why not just use quorum reads/writes for strong consistency?"**
Defense: R+W>N gives freshness overlap but not linearizability — concurrent writes create siblings, reads aren't monotonic, sloppy quorums write to wrong nodes. If you need linearizable, you need consensus (leader-ordered) or synchronous read-repair/write-back. Quorum is the right tool for *tunable* consistency, not *strong* consistency.

**7. Pushback: "Outbox table will bloat and slow you down."**
Defense (graceful change): "Fair — polling an outbox table does bloat. Let me change the design to CDC-from-WAL via Debezium so we never store-and-poll; we read the log the DB already writes. We keep the same atomicity (the outbox row is still in the business txn) but the relay reads the binlog, not the table, and we partition-prune old rows. Better call."

**8. Pushback: "2PC is fine, databases use it internally all the time."**
Defense: internal 2PC works because the coordinator is co-located, recoverable, and txns are sub-millisecond. Across independent services over a WAN with autonomous failure domains, 2PC's coordinator-failure-blocks-participants flaw means one slow/dead service freezes others holding locks. That's an availability landmine in a mesh. Saga trades isolation for availability there.

**9. Pushback: "Just retry the failed distributed transaction until it succeeds."**
Defense: blind retries on a non-idempotent operation double-charge / double-ship. Retries require **idempotency keys** and dedup. And retrying a 2PC that's stuck in-doubt can violate atomicity if you don't first resolve the coordinator's decision. Retry is correct only with idempotency + a resolution protocol, not on its own.

---

## L5 vs L7 Answer Deltas

**1. Engine choice.**
L5: "Use Postgres, it's reliable." L7: "Read:write ratio and access pattern dictate B-tree vs LSM; here's my write-amplification budget and how it burns SSD endurance at our ingest rate."

**2. Consistency.**
L5: "We'll use strong consistency." L7: "We need read-your-writes for the author and bounded staleness for everyone else — I won't pay for linearizability we don't need; here's the per-operation consistency map."

**3. Sharding.**
L5: "Shard by user_id with consistent hashing." L7: "Consistent hashing handles cardinality skew but not per-key load skew; whale tenants get dedicated shards, long tail gets pooled, and I validate against the top-1% key, not the mean."

**4. Replication.**
L5: "Add replicas for HA." L7: "Semi-sync gives RPO≈0 at +1 RTT/write but silently degrades to async on timeout — so I monitor the fallback and define RPO under that degraded mode, plus fencing tokens to prevent split-brain on failover."

**5. Transactions.**
L5: "Wrap it in a transaction." L7: "Across service boundaries that's a distributed-txn problem; 2PC blocks on coordinator failure, so Saga + outbox + idempotency, and I'll design the visible intermediate states explicitly since Saga has no isolation."

**6. Hot partitions.**
L5: "Add caching." L7: "Caching fixes read-hot, not write-hot. I distinguish the two: write-hot → salt/split, read-hot → replica fanout/cache, and I instrument per-partition heat maps to detect it before it pages us."

**7. Isolation anomalies.**
L5: "Use the highest isolation level." L7: "Write skew specifically needs SSI's rw-antidependency tracking, not just SI — but I apply serializable only to the invariant-critical txns to avoid abort storms on hot rows."

**8. Failure analysis.**
L5: "If a node dies, we fail over." L7: "Failover loses RPO=lag of un-shipped WAL under async; the old leader can split-brain during a GC pause, so I gate all writes on a monotonic fencing token at the storage layer — correctness independent of clock/timing assumptions."

---

## Numerical Drills (worked)

**1. Storage + IOPS for a write-heavy LSM store.**
Workload: 200K writes/sec, avg record 500 bytes, retention 90 days, LSM leveled write-amp = 15x.
- Logical ingest: 200K × 500B = **100 MB/s** = 8.64 TB/day → 90 days ≈ **778 TB** logical (before replication).
- With RF=3: **~2.3 PB** raw. Plus ~10% leveled space-amp overhead → ~2.5 PB provisioned.
- Physical write bandwidth (compaction): 100 MB/s × 15 = **1.5 GB/s** sustained write IO per logical stream → per node if 30 nodes, 50 MB/s logical → 750 MB/s physical/node. A NVMe SSD doing ~2–3 GB/s sequential handles it, but **endurance**: 750 MB/s × 86400 = 65 TB/day/node; on a 4TB drive that's ~16 DWPD — exceeds 3 DWPD enterprise endurance by 5x → need either more nodes (lower per-node write amp pressure) or tiered compaction to cut amp. **Conclusion: write-amp, not capacity, is the binding constraint.**

**2. Quorum config selection.**
N=5 replicas. Want: tolerate 1 node down for writes AND strong-ish reads.
- W=3, R=3 → R+W=6 > N=5 ✓ overlap. Tolerates 2 failures for read (R=3 of 5), 2 for write.
- Want lower write latency, read-heavy: W=4, R=2 → R+W=6>5, but now writes tolerate only 1 failure, reads are fast (2 of 5). Choose if reads ≫ writes.
- Want fast writes: W=2, R=4. Choose if writes ≫ reads.
- **Note:** even with R+W>N, not linearizable (see Q5). For strict, use N=3 with a Raft leader, not quorum. The drill answer: "W=3,R=3 for balanced fault tolerance; shift the split toward the heavier read/write side, knowing overlap ≠ linearizability."

**3. Shard count from write throughput.**
Target: 500K writes/sec. Per-shard sustainable write rate (single-leader Postgres, ~10K write-txn/sec safe with headroom) = 10K/sec.
- Min shards = 500K / 10K = **50 shards** for throughput alone.
- Add 2x headroom for growth + skew (hot shards run hotter than mean) → **~100 shards**.
- If the top shard runs 3x the mean due to skew, the constraining shard needs 30K/sec → either that shard alone can't take it (split the whale tenant) or provision all shards for 30K (3x waste). **Answer: 50 from raw throughput, round to 64 (power of 2 for clean rehashing), provision for the hottest shard's load, isolate whales.**

**4. Replication lag impact on reads.**
Leader at 50K writes/sec, replica applies single-threaded at 40K/sec (replay can't keep up).
- Lag grows at (50K−40K)=10K writes/sec → after 10s, 100K writes behind = **2 seconds of staleness** and rising — unbounded; replica never catches up under sustained load. Reads off it are arbitrarily stale.
- Fixes: **parallel replay** (logical replication with multiple appliers, MySQL multi-threaded slaves by schema/LOGICAL_CLOCK), shard the write load so per-replica replay rate < apply capacity, or accept the replica is for backup/analytics not real-time reads.
- For read-your-writes under this lag: route the writing user to the leader (LSN token), since the replica is 2s+ behind. **Drill point: a replica that applies slower than the leader writes has *unbounded* lag — this is a capacity bug, not a tuning knob.**

---

## Curveballs & "Extend the Design"

**1. "Now make it multi-region active-active."** → Multi-leader or CRDTs; conflict resolution becomes the core problem (LWW loses data, vectors/CRDTs preserve it). Cross-region write conflicts; no global linearizability without Spanner-class commit-wait. Define per-region write ownership (geo-partitioning) to avoid conflicts entirely.

**2. "A single tenant is now 60% of all traffic."** → Dedicated shard(s) for the whale, pooled shards for the tail. Re-examine the shard key. May need per-tenant rate limiting to protect the platform (noisy neighbor).

**3. "Add full-text search over the same data."** → Don't bolt it onto the OLTP DB; CDC to a search index (Elasticsearch) — separate engine for the inverted-index access pattern. Accept eventual consistency on search; outbox/CDC keeps it in sync.

**4. "We need point-in-time recovery to any second in the last 30 days."** → WAL/binlog archiving + periodic base backups → replay WAL to target LSN/timestamp. Storage cost of retaining 30 days of WAL; RTO = base-restore + replay time. Test restores.

**5. "Make reads globally <50ms."** → Read replicas in each region (async, bounded staleness) + edge caching. Writes still centralized or geo-partitioned. RYW handled per-user via leader routing. Trade strong consistency for latency, explicitly.

**6. "The schema needs to change on a 5TB live table."** → Online DDL: shadow table + triggers/CDC backfill + atomic rename (gh-ost, pt-online-schema-change, Postgres `ADD COLUMN` with no default is instant in PG11+). Never a blocking `ALTER` on a hot table. Expand-migrate-contract for breaking changes.

**7. "Build idempotency for an at-least-once payment pipeline."** → Idempotency key per request, stored with the result in the same txn as the side effect; on retry, return the stored result instead of re-executing. Outbox for downstream. The key's TTL and uniqueness scope are the design subtleties.

**8. "Counter on a single hot row is the bottleneck."** → Sharded counters: N sub-counters, write to `hash(req)%N`, read = sum of all N. Trades read cost (sum N rows) for write parallelism. Or approximate counts (HLL) if exactness isn't required. Serializable on a single counter row = abort storm; this sidesteps it.

---

## Instant Red Flags (and fixes)

- **"Just use MongoDB/Cassandra, it scales."** → Fix: derive engine from access pattern + consistency need, not buzzword. Name the workload.
- **"Add replicas to handle more writes."** → Fix: replicas scale reads; shard for writes.
- **"R+W>N means strong consistency."** → Fix: it's quorum overlap, not linearizability; name what's missing (recency/total order).
- **"Highest isolation level everywhere."** → Fix: per-txn isolation; serializable only for write-skew-prone invariants.
- **"Hash the key, distribution is even."** → Fix: even key distribution ≠ even load; handle per-key hotspots (celebrity/whale).
- **"Wrap the cross-service call in a transaction / 2PC everything."** → Fix: 2PC blocks on coordinator failure across services; Saga + outbox + idempotency.
- **"We'll just retry on failure."** → Fix: requires idempotency keys + dedup, else double-execution.
- **"Failover and we're fine."** → Fix: quantify RPO (un-shipped WAL) and prevent split-brain with fencing tokens, not just leases.
- **"VACUUM/compaction is automatic, ignore it."** → Fix: long txns block VACUUM (unbounded bloat, XID wraparound); write-amp burns SSD endurance — both must be budgeted.
- **"Secondary index is free."** → Fix: GSI = cross-partition async write fanout; LSI = scatter-gather reads. Index high-cardinality read-driving keys only.
- **"Global linearizable, fast, available — all three."** → Fix: CAP/PACELC; under partition pick C or A, and even without partition you trade latency for consistency.

---

## Memorize-Cold Cheat Sheet

**Isolation / Anomaly Matrix** (✓ = prevented)

| Isolation Level | Dirty Read | Non-repeatable Read | Phantom | Lost Update | Write Skew |
|---|---|---|---|---|---|
| Read Uncommitted | ✗ | ✗ | ✗ | ✗ | ✗ |
| Read Committed | ✓ | ✗ | ✗ | ✗ | ✗ |
| Repeatable Read (SI) | ✓ | ✓ | ✗ (✓ in InnoDB gap-lock) | ✓ | ✗ |
| Snapshot Isolation | ✓ | ✓ | ✓ | ✓ (first-committer-wins) | ✗ |
| Serializable (SSI/2PL) | ✓ | ✓ | ✓ | ✓ | ✓ |

Key: only **Serializable** stops **write skew** (needs rw-antidependency tracking / predicate locks). SI stops lost update but NOT write skew.

**B-tree vs LSM**

| Dimension | B-tree (InnoDB, Postgres) | LSM (RocksDB, Cassandra) |
|---|---|---|
| Write path | In-place, random IO, WAL | Append memtable → flush → compact |
| Write amp | Lower (~2–3x, but random) | Higher (leveled 10–30x, tiered ~4–6x) |
| Read amp | Low (1 tree traversal) | Higher (check memtable + SSTables; bloom filters help) |
| Space amp | Fragmentation, fill-factor | Leveled ~1.1x; tiered up to 2x |
| Best for | Read-heavy, point + range, strong txn | Write-heavy, high ingest, range scans |
| Concurrency | Page latches, MVCC | Immutable SSTables (easy MVCC) |
| RUM trade | Optimizes Read | Optimizes Update/write |

**Quorum Math**
- Strong overlap: `R + W > N` (read sees ≥1 latest) AND `W > N/2` (no concurrent write quorums) for write-write conflict detection.
- Common: N=3, W=2, R=2. Tolerate 1 failure with overlap.
- Fast writes: low W. Fast reads: low R. R+W>N is freshness, NOT linearizability.

**Replication Modes**
| Mode | RPO | Write latency cost | Failure behavior |
|---|---|---|---|
| Async | >0 (lag of un-shipped log) | None | Data loss on failover |
| Semi-sync (AFTER_SYNC) | ≈0 (1 replica has it) | +1 RTT | Degrades to async on timeout — monitor! |
| Sync (all apply) | 0 | +slowest replica | One slow replica stalls all writes |
| Consensus (Raft/Paxos) | 0 (majority) | +1 RTT to majority | Tolerates minority loss, auto-elect |

**Partition Strategies**
- **Range**: ordered, good for range scans, risks hot "last" partition (monotonic keys). Used: HBase, Bigtable.
- **Hash**: even key spread, loses range locality. Used: Cassandra, DynamoDB.
- **Consistent hashing + vnodes**: minimal reshuffle on add/remove (1/N moved), avoids modulo full remap.
- **Geo / directory**: explicit mapping (Vitess vindexes), flexible, needs lookup service.
- **Composite / hybrid**: `(tenant, sub)` for whale spreading; dedicated shards for whales + pooled for tail.

**Distributed Txn Patterns**
- **2PC**: atomic, blocks on coordinator failure, holds locks ~2 RTT. OK intra-DC, short txns, recoverable coordinator (Spanner Paxos).
- **Saga**: local txns + compensations, no isolation (design visible intermediate states), eventual consistency. OK cross-service.
- **Outbox + CDC**: solves dual-write; at-least-once + idempotent consume = effectively-once. Debezium reads WAL, not table.

**Fencing**: monotonic token from consensus service; resource rejects token ≤ max seen. Defeats GC-pause split-brain that leases can't.

**Numbers to know cold**: TrueTime ε ~1–7ms (commit-wait ~2ε). Postgres XID wraparound at ~2^31. SSD enterprise endurance ~3 DWPD. Intra-region RTT ~0.5ms, cross-region 50–150ms. Single Postgres leader ~10K write-txn/s safe. Leveled write-amp ~10–30x.
