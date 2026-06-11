# Messaging, Streaming & Event-Driven — Principal/Staff Deep Dive (L6/L7)

> Elite interview material. Assumes you already know what a topic, partition, offset, and consumer group are. This is about the judgment calls, the failure modes, and the numbers that separate a Staff answer from a Senior one.

---

## The 60-Second Whiteboard Script

"Before I pick a transport, I separate two questions: do I need a *queue* (work distribution, delete-on-ack, competing consumers) or a *log* (replayable ordered history, multiple independent readers, retention as a feature)? Those are different data structures, and choosing wrong is the #1 mistake I see.

For this design the trigger for going async is that the write path has a fan-out — one user action drives N downstream effects (search index, notifications, analytics, billing) — and I don't want the request latency or availability to be the *sum* of those dependencies. So I put a durable log between the producer of facts and the consumers of those facts. The synchronous path now does one thing: persist the fact and emit an event. Everything else becomes an independent, retryable, horizontally-scalable consumer.

I'll default to a **log** (Kafka/Kinesis/Pulsar) because I want replay, multiple consumer groups, and ordered partitions keyed by entity. I reach for a **queue** (SQS/RabbitMQ) when the workload is task dispatch with per-message visibility timeouts and I don't need replay or ordering. I'll be explicit about delivery semantics — I'm designing for **at-least-once with idempotent consumers** as the default, and I'll only invoke exactly-once where the cost is justified and *achievable*, which it usually isn't end-to-end past the broker. Then I'll talk partition count, keying for ordering, lag monitoring, and the poison-message path, because that's where these systems actually break in production."

Then immediately draw: producer → log (partitioned, keyed) → N consumer groups, with a DLQ branch and a lag/SLO callout. The keying decision and the DLQ are what signal seniority.

---

## Killer Follow-Up Questions & Model Answers

**Q1. Walk me through Kafka exactly-once internals, and tell me where it breaks.**
Two mechanisms. (1) **Idempotent producer** (`enable.idempotence=true`): each producer gets a PID; every (PID, partition) carries a monotonic sequence number; the broker dedupes retries within a 5-request window per partition, killing duplicates from producer retries. (2) **Transactions** (`transactional.id` + `initTransaction`/`beginTransaction`/`sendOffsets`/`commitTransaction`): the producer atomically writes messages to multiple partitions *and* commits consumer offsets to `__consumer_offsets` in one transaction, coordinated by the transaction coordinator with a two-phase commit and markers (commit/abort) written into the partitions. Consumers with `isolation.level=read_committed` skip aborted/uncommitted records. That gives EOS for **read-process-write loops entirely inside Kafka** (this is what Kafka Streams' `processing.guarantee=exactly_once_v2` rides on). **The limit:** the moment your sink is *external* (Postgres, S3, a payment API), Kafka's transaction can't enroll it. You're back to needing an idempotent sink (upsert by event id, dedup table, conditional write) or a sink-side 2PC connector. So "exactly-once to my database" is a lie unless the database write is idempotent or transactionally tied to offset commit. EOS also costs throughput (transaction coordination, markers) and adds latency from the commit cadence.

**Q2. Why is partition count effectively immutable, and how do you plan it?**
You can *increase* partitions but not decrease, and increasing **breaks key→partition affinity**: `hash(key) % N` changes for almost every key when N changes, so all ordering guarantees per key are lost across the resize boundary, and stateful consumers/compacted-topic semantics get corrupted. So treat it as a one-way door and **over-provision modestly**. Plan from throughput: partition = unit of parallelism and unit of ordering. Size `partitions = max(target_throughput / per_partition_throughput, target_consumers)`. Per-partition you can assume ~10 MB/s produce conservatively. Also bound the blast radius: more partitions = more open file handles, more memory on brokers, longer leader-election and rebalance times, and worse end-to-end latency (each partition adds replication overhead). Confluent's rough ceiling guidance is keep it in the low thousands per broker and ~200k per cluster (KRaft pushes this higher than ZooKeeper). I pick a number that covers 2–3x current peak, not 100x.

**Q3. Rebalance storms — what causes them and how does cooperative rebalancing help?**
Classic **eager** rebalancing uses stop-the-world: any membership change (a consumer's `session.timeout.ms` expiring, a deploy rolling pods, GC pause, slow `poll`) revokes *all* partitions from *all* members, then reassigns — so a rolling deploy of 20 pods can trigger 20 full stop-the-world rebalances, each pausing the whole group. Storms cascade when processing is slow enough to miss `max.poll.interval.ms`, causing the member to be evicted, causing another rebalance, repeat. **Cooperative rebalancing** (`CooperativeStickyAssignor`, incremental) only revokes the partitions that actually need to move and lets others keep processing — two-phase: revoke-then-assign-delta, no global stop-the-world. Fixes: use the cooperative assignor, tune `session.timeout.ms`/`heartbeat.interval.ms`, raise `max.poll.interval.ms` or lower `max.poll.records` so slow processing doesn't evict you, and use **static group membership** (`group.instance.id`) so a pod restart within `session.timeout` doesn't trigger reassignment at all.

**Q4. Ordering vs throughput — how do you reconcile them?**
Ordering in Kafka is **only per-partition**. Global ordering means one partition means no parallelism — a non-starter at scale. So you get *partial order by key*: pick a partition key such that all events that must be ordered share a key (e.g., `accountId`, `aggregateId`). Throughput then scales with partition count *as long as the key space is large and uniform*. Watch for **hot keys** (one whale account = one hot partition that bottlenecks regardless of total partitions) — mitigate with composite keys, sub-partitioning the hot key, or moving that key to its own topic. Also: ordering is preserved end-to-end only if you keep `max.in.flight.requests.per.connection ≤ 5` *with* idempotence (otherwise a retried batch can reorder), and consumers process a partition single-threaded (or use key-level sequencing if you parallelize within a partition).

**Q5. `acks=all` + `min.insync.replicas` — what's the actual durability contract?**
`acks=all` means the leader waits for all replicas *in the ISR* to ack. Alone it's not enough: if the ISR shrinks to just the leader, "all" = "the leader," so a single disk loss loses acked data. The real knob is `min.insync.replicas`. With RF=3 and `min.insync.replicas=2`, a produce with `acks=all` only succeeds if ≥2 replicas are in-sync, so you tolerate the loss of any one node with **zero acked-data loss**. The tradeoff: if too many replicas fall out of ISR and you drop below `min.insync.replicas`, producers get `NotEnoughReplicasException` — you've chosen consistency over availability, which is correct for a durable log. Also disable `unclean.leader.election` so an out-of-sync replica can't be elected leader and silently truncate acked data. The canonical durable config: RF=3, min.insync=2, acks=all, unclean.leader.election=false.

**Q6. How do you monitor consumer lag, and what are the remedies by root cause?**
Lag = log-end-offset − committed-offset per partition (Burrow, `kafka-consumer-groups`, or the JMX `records-lag-max`). But raw lag is misleading — track **lag in time** (how far behind in seconds) and **lag derivative** (is it growing or draining). Diagnose by cause: (a) lag rising on *all* partitions evenly → under-provisioned consumers or slow downstream → add consumers up to partition count, or speed up processing; (b) lag on *one* partition → hot key or a poison message blocking the partition; (c) sawtooth lag → rebalance churn; (d) lag steady but high → you're keeping up but with a fixed backlog, maybe fine. Remedies beyond adding consumers: batch the downstream writes, parallelize within a partition with key-ordered queues, increase `fetch.min.bytes`/`max.poll.records`, or shed load. Adding consumers past partition count does nothing — idle consumers.

**Q7. Poison message handling — DLQ vs retry topics, and the trap.**
A message that always fails (bad schema, un-deserializable, triggers a bug) will **block its partition forever** under in-order at-least-once processing, because you can't advance the offset. Two patterns: **DLQ** (after N retries, publish to a dead-letter topic with metadata — original topic/partition/offset, exception, stack — then commit the offset and move on) and **tiered retry topics** (retry-5s, retry-1m, retry-10m topics consumed by delay-aware consumers, à la Uber's design) to get backoff without blocking the main partition. The trap: blindly DLQ-ing **breaks ordering guarantees** — you skipped a message but processed later ones for the same key, which may be incorrect for stateful consumers. So for ordered/stateful streams you may need to *halt the partition and alert* rather than skip. Also: a DLQ with no consumer/alerting is just data loss with extra steps — wire alerting on DLQ depth.

**Q8. Event-time vs processing-time and why watermarks matter.**
**Processing-time** = when the operator sees the event; simple, but windows are non-deterministic and wrong if there's any lag or replay. **Event-time** = when the event actually occurred (embedded timestamp); deterministic and replay-stable, which is what you want for correctness. The problem: events arrive out of order and late (mobile client offline for an hour). **Watermarks** are the engine's assertion "I believe I've seen all events with timestamp ≤ T," letting it close event-time windows and emit results. You trade latency for completeness: a watermark with bounded-out-of-orderness of 30s means windows fire 30s late but tolerate 30s of lateness. For data later than the watermark you choose: drop it (allowed lateness = 0), route to a side output, or allow updates with `allowedLateness` (re-fires the window and emits a retraction/update). Pick based on whether downstream can handle restatements.

**Q9. How does Flink achieve exactly-once, and how is it different from Kafka transactions?**
Flink uses **asynchronous barrier snapshotting** (a variant of Chandy-Lamport). The JobManager injects **checkpoint barriers** into the source stream; each operator, on receiving barriers from all its inputs (barrier alignment), snapshots its state to durable storage (RocksDB → S3/HDFS) and forwards the barrier. When all operators ack, the checkpoint is complete and represents a globally consistent cut. On failure, the whole job rewinds to the last completed checkpoint — operator state *and* source offsets are restored together, so reprocessing is consistent. That's exactly-once **for internal state**. For exactly-once **output to external sinks**, Flink layers a **two-phase commit sink** (`TwoPhaseCommitSinkFunction`): pre-commit on checkpoint, commit on checkpoint-complete (Kafka sink uses transactions, file sinks use staged files made visible atomically). Key contrast with Kafka EOS: Flink coordinates *arbitrary operator state across a DAG*, Kafka transactions coordinate *partition writes + offset commits within Kafka*. Unaligned checkpoints trade some state size for lower latency under backpressure.

**Q10. The dual-write problem and why outbox+CDC is the answer.**
Dual write = your service writes to the DB *and* publishes to Kafka as two separate operations. There's no atomicity: DB commits then the broker publish fails (event lost, DB ahead) or publish succeeds then DB rolls back (phantom event). No amount of retry fixes the non-atomicity. **Transactional outbox**: in the *same* DB transaction as your business write, insert a row into an `outbox` table. The transaction is atomic, so the event is durably staged iff the business state changed. Then a separate relay publishes outbox rows to Kafka — either by **CDC** (Debezium tailing the WAL/binlog → guaranteed, low-latency, no polling load) or a polling publisher. Delivery is at-least-once (relay can crash after publish before marking sent), so consumers must dedup by event id. This is the standard Staff-level answer to "how do you keep your DB and your event stream consistent." The Listen-to-Yourself / event-as-source-of-truth variant inverts it but has its own read-your-writes issues.

**Q11. When is event sourcing actually worth it vs CRUD?**
Event sourcing = the **event log is the source of truth**; current state is a fold over events. Worth it when: you need a full audit/temporal history (finance, ledgers, compliance), you need to reconstruct *why* state is what it is, you want to derive multiple read models from the same facts, or you need to replay to fix a bug retroactively or build a new projection. The costs are real and usually underweighted: **schema/event evolution is forever** (you can never delete an event's meaning; upcasting old events is permanent maintenance), **GDPR "right to be forgotten" fights immutability** (crypto-shredding — encrypt PII per-subject, delete the key), eventual consistency on every read model, and a steep learning curve. Default to CRUD; reach for event sourcing for a *bounded context* (one aggregate) where the history genuinely has business value. Most systems want the outbox pattern (events as a side effect of CRUD), not full event sourcing.

**Q12. CQRS read-model consistency — how do you handle the lag?**
CQRS splits the write model (commands, normalized, consistency-optimized) from read models (denormalized projections built by consuming events). The read model is **eventually consistent** — there's a window after a command where a read returns stale data. Handle it explicitly: (a) **read-your-writes** via the client tracking the last-written version/offset and the read model exposing "as-of" so you can wait or read from the write model for that user; (b) **version stamping** — return the new version on write, have the UI poll/subscribe until the projection catches up; (c) accept staleness where the domain tolerates it (a product catalog, an analytics dashboard). The Staff move is to *quantify the staleness SLO* (p99 projection lag < 500ms) and monitor it, not hand-wave "eventually." Never pretend CQRS read models are strongly consistent.

**Q13. SQS (queue) vs Kafka (log) — how do you actually choose?**
Choose **SQS** when: work-distribution semantics (competing consumers, delete-on-ack), you want zero ops and elastic scale-to-zero, per-message visibility timeout and per-message DLQ are natural, and you do NOT need replay, ordering across the whole stream, or multiple independent consumer groups reading the same data. SQS Standard is at-least-once + best-effort order; SQS FIFO gives ordering + dedup but caps ~300 msg/s (3000 batched) per message-group. Choose **Kafka** when: you need a replayable ordered log, fan-out to many independent consumer groups, high sustained throughput (100k+ msg/s), stream processing / stateful joins, or the event log itself is an asset (event sourcing, analytics, ML features). Heuristic: "Is the message a *task to do once and forget*, or a *fact others may want to read repeatedly and replay*?" Task → queue. Fact → log. Anti-pattern: using Kafka as a task queue with one consumer per task and no replay need (you eat partition rigidity and ordering complexity for nothing).

**Q14. How does backpressure propagate, and what happens when it doesn't?**
In a **pull-based** log (Kafka/Flink), backpressure is natural: slow consumers just fetch less, lag grows, but the broker isn't overwhelmed — the *log absorbs the burst* (that's a key reason to use a log). Flink propagates backpressure through the DAG via bounded network buffers: a slow sink fills its input buffers, which blocks the upstream operator's output, propagating back to the source, which slows its Kafka fetch — end to end, no data loss, just slowdown. In **push-based** systems (naive HTTP fan-out, some RabbitMQ configs) backpressure must be *engineered*: prefetch/credit limits, `basic.qos`, reactive-streams request(n), or you get unbounded queue growth → OOM → cascading failure. The failure mode when backpressure is absent: producer outpaces consumer, buffers grow unbounded, memory exhausts, the node dies, load shifts to peers, they die — a metastable collapse. Always have a bounded buffer and an explicit policy at the boundary (block, drop, sample, or shed).

**Q15. A consumer needs to process 10x faster than one partition allows, but you can't add partitions (ordering). What do you do?**
You're pinned: ordering requires single-threaded per-partition consumption, so you can't just add consumer threads naively. Options: (a) **key-level parallelism within the partition** — hash the message key to one of K in-memory worker queues, each processed single-threaded, preserving per-key order while parallelizing across keys (this is the standard trick; commit offsets carefully — only advance past a message once all earlier offsets are done, using a watermark/sliding-window of completed offsets); (b) make the heavy work itself async/batched so per-message CPU drops; (c) reconsider whether you truly need ordering — often you only need ordering per *entity*, so re-key and re-partition with more partitions (one-time migration). Naive answer ("add more consumers") reveals you don't understand partition = ordering unit.

---

## Interviewer Pushback → Your Defense

**1. "You said exactly-once — prove it survives a DB sink."**
I won't claim end-to-end exactly-once to an external DB; that's overselling. Kafka EOS covers read-process-write *within* Kafka. For the DB I get effectively-once via an **idempotent sink** — upsert keyed by event id, or a dedup table with the offset/id as a unique constraint, so reprocessing after a crash is a no-op. The honest contract is "at-least-once delivery + idempotent application = effectively-once outcome."

**2. "Just use exactly-once everywhere, why not?"**
Because it costs throughput and latency (transaction coordination, markers, commit cadence, barrier alignment in Flink) and it doesn't extend past systems that can't enroll in the transaction. I pay for EOS only on the segments where a duplicate is genuinely harmful and idempotency is hard. Elsewhere, at-least-once + idempotent consumers is cheaper and more robust.

**3. "Add partitions to fix the lag."**
Increasing partitions rehashes keys, breaking per-key ordering and corrupting stateful/compacted consumers — it's a one-way door I won't walk through casually. The lag is on one partition (a hot key), not all, so more partitions won't even help. I'd sub-partition the hot key or parallelize within the partition by key.

**4. "Kafka guarantees ordering, so I'm safe."**
Only *per partition*, and only if `max.in.flight ≤ 5` with idempotence and single-threaded consumption. There is no global ordering at scale. If your correctness assumes total order across the topic, the design is already wrong.

**5. "Set RF=3 and you can't lose data."**
RF=3 with `acks=all` but default `min.insync.replicas=1` still loses acked data if ISR shrinks to the leader. And `unclean.leader.election=true` lets a stale replica become leader and truncate acked writes. Durability needs RF=3 + min.insync=2 + acks=all + unclean election disabled, together.

**6. "Just retry the poison message."**
Infinite retry blocks the partition forever and can hot-loop. I need bounded retries with backoff (tiered retry topics), then DLQ — *and* I have to decide whether skipping breaks ordering for stateful consumers, in which case I halt-and-alert instead of skip.

**7. "Event sourcing for everything, it's the modern way."**
Event sourcing makes schema evolution permanent, fights GDPR, and adds eventual consistency to every read. I scope it to one bounded context where temporal history has real business value (a ledger), and use plain CRUD + outbox elsewhere.

**8. "Your CQRS read is strongly consistent, right?"**
No — read models are eventually consistent by construction. I expose the projection lag as an SLO (p99 < 500ms), offer read-your-writes via version tracking where the UX needs it, and read from the write model for the rare strong-read case.

**9. "Kafka can replace our SQS task queue cleanly."**
It can functionally, but you inherit partition rigidity, rebalance complexity, and no per-message visibility timeout, for a workload that's just fire-and-forget tasks. If you don't need replay, fan-out, or ordering, that's complexity with no payoff — keep SQS.

---

## L5 vs L7 Answer Deltas

**1. Delivery semantics.**
L5: "Kafka gives exactly-once." L7: "Kafka gives EOS for read-process-write inside Kafka; end-to-end I design at-least-once + idempotent sinks and reserve transactions for the segments that need them — here's the cost and the boundary where it stops."

**2. Partition count.**
L5: "Pick a big number." L7: "Partitions are a one-way door because rehashing breaks key ordering; I size from peak throughput × 2–3 headroom, bound by broker file-handle/rebalance cost, and document why."

**3. Ordering.**
L5: "Use a key for ordering." L7: "Per-partition order via keying by aggregate; I name the hot-key risk, the `max.in.flight` constraint, and how I parallelize within a partition while preserving per-key order and advancing offsets safely."

**4. Failure handling.**
L5: "Add a DLQ." L7: "DLQ + tiered retries with backoff, *and* the ordering implication of skipping — for stateful streams I halt-and-alert; I wire DLQ-depth alerting so it isn't silent data loss."

**5. Consistency model.**
L5: "It's eventually consistent." L7: "I quantify it — projection-lag SLO p99 < 500ms, monitored; read-your-writes via version stamping where UX needs it; explicit staleness budget per read path."

**6. Cross-system consistency.**
L5: "Write to DB and publish to Kafka." L7: "That's the dual-write problem — non-atomic. Transactional outbox + Debezium CDC, at-least-once relay, consumer dedup by event id."

**7. Scope and blast radius.**
L5: designs one happy path. L7: names the metastable failure (unbounded buffers → OOM → cascade), the migration cost of a wrong partition count, schema-evolution/GDPR tax of event sourcing, and a rollback/replay story.

---

## Numerical Drills (worked)

**Drill 1 — Partitions from target throughput.**
Target: 600 MB/s sustained produce, 1.2 GB/s aggregate consume (two consumer groups). Per-partition safe produce ≈ 10 MB/s; per consumer-thread consume ≈ 20 MB/s.
- Produce-bound: 600 / 10 = **60 partitions**.
- Consume-bound per group: 600 / 20 = 30 consumer threads → need ≥30 partitions per group; with 60 partitions each group can run up to 60 consumers, fine.
- Add headroom for 2–3x peak and hot-key skew → round to **128 partitions**.
- Sanity: 128 partitions × RF=3 = 384 replicas; spread over, say, 12 brokers = 32 replicas/broker — comfortable. Don't jump to 1000; that inflates rebalance time and file handles for no benefit.

**Drill 2 — Consumer count vs lag.**
Incoming 50,000 msg/s. Each message takes 4 ms to process single-threaded → one consumer thread handles 1000 / 4 = **250 msg/s**. Required threads = 50,000 / 250 = **200 threads**. So you need ≥200 partitions to run 200 consumers (one thread per partition). If you only have 120 partitions: max throughput = 120 × 250 = 30,000 msg/s < 50,000 → lag grows at 20,000 msg/s, i.e., ~1.2M messages/min backlog — unbounded, you will fall over. Fixes: cut per-message time (batch downstream writes from 4 ms → 1 ms gives 1000 msg/s/thread, 120 partitions × 1000 = 120k capacity), or in-partition key-parallel workers, or (one-way-door) repartition to 200+.

**Drill 3 — Retention / storage sizing.**
Avg message 1 KB, 50,000 msg/s, retention 7 days, RF=3.
- Raw/day: 50,000 × 1 KB × 86,400 = 4.32 TB/day (≈ 50 MB/s × 86,400).
- 7-day retention: 4.32 × 7 = **30.2 TB** logical.
- With RF=3: 30.2 × 3 = **90.7 TB** on disk across the cluster.
- Per broker over 12 brokers: ~7.6 TB each → plan ~10 TB disks with headroom + room for index files and a margin before `log.retention.bytes` / disk-full. If you also enable tiered storage (Confluent/Kafka KIP-405), hot data stays local and the bulk offloads to S3 — recompute local disk for just the hot window (e.g., 1 day = ~13 TB cluster-wide with RF=3).

---

## Curveballs & "Extend the Design"

**1. "Now make it multi-region active-active."**
Per-region clusters + async replication (MirrorMaster2 / Confluent Cluster Linking). Accept that cross-region is eventually consistent; offsets differ per cluster (MM2 translates them). Decide conflict resolution for active-active writes (last-writer-wins, CRDTs, or partition ownership by region — region X owns keys in its range). Don't promise synchronous cross-region ordering; latency forbids it.

**2. "A consumer was down 6 hours, now it's catching up and falling further behind."**
It's read-bound and the backlog plus live traffic exceeds capacity → it never catches up. Temporarily scale consumers up to partition count, increase `max.poll.records`/fetch sizes, and if still behind, parallelize in-partition. If the data is stale-tolerant, consider seeking to a recent offset and skipping the backlog (accept loss) — explicitly a product decision.

**3. "Add schema evolution without breaking 40 consumers."**
Schema Registry with **backward-compatible** changes (add optional fields with defaults, never remove/rename required fields), Avro/Protobuf. Producers and consumers upgrade independently. For breaking changes: dual-publish to a v2 topic, migrate consumers, retire v1 — never mutate a field's meaning in place.

**4. "Exactly-once across a Kafka→Flink→Kafka→Postgres pipeline."**
Flink checkpoint+2PC gives EOS Kafka→Flink→Kafka. The Postgres leg can't join the Kafka transaction, so make the Postgres sink idempotent (upsert by event id / dedup table). End-to-end = "effectively once," and I'd say so plainly.

**5. "Reprocess 3 months of history to build a new read model — without disrupting prod."**
Replay is the whole point of a log. Spin up a *new consumer group* reading from offset 0 (or earliest within retention; if older, replay from tiered/cold storage or a compacted snapshot). It reads independently — existing groups are unaffected. Throttle it to not saturate brokers/downstream. This is why we chose a log over a queue.

**6. "Compacted topic for a config/feature-flag stream — gotchas?"**
Log compaction retains the latest value per key, not full history — good for state snapshots, wrong if you need every event. Tombstones (null value) delete a key but only after `delete.retention.ms`. New consumers can rebuild full current state from the compacted topic. Don't compact a topic you also replay event-by-event from.

**7. "Ordering across two topics that must be merged (orders + payments)."**
Cross-topic ordering doesn't exist. Either co-partition both topics by the same key into the same partition count and join in a stream processor with event-time windows + watermarks (buffer one side waiting for the other, with a timeout/late-data policy), or merge into one topic keyed by the shared entity. State + watermarks handle the "payment arrives before order" race.

---

## Instant Red Flags (+ fixes)

- **Using Kafka as a task queue** (one job per message, ack-and-forget, no replay/fan-out). → Use SQS/RabbitMQ; you're paying partition rigidity for nothing.
- **Assuming global ordering** across a topic. → Order is per-partition; key by aggregate and design for partial order.
- **Claiming exactly-once to an external DB.** → At-least-once + idempotent sink = effectively-once; say it correctly.
- **Dual-writing DB + Kafka** and "just retrying on failure." → Non-atomic; use transactional outbox + CDC.
- **RF=3 = safe** with default min.insync=1 and unclean election on. → Need min.insync=2, acks=all, unclean election off.
- **Adding consumers beyond partition count** to fix lag. → They sit idle; fix per-message cost or repartition.
- **Increasing partition count casually** on a keyed/stateful topic. → Rehashes keys, breaks ordering — one-way door.
- **DLQ with no consumer or alerting.** → Silent data loss; alert on DLQ depth and have a reprocessing path.
- **Processing-time windows** on data that can lag/replay. → Use event-time + watermarks for deterministic, replay-safe results.
- **Treating CQRS read models as strongly consistent.** → They're eventually consistent; expose a lag SLO and read-your-writes.
- **No backpressure boundary** in push pipelines. → Bounded buffers + explicit block/drop/shed policy or you get OOM cascades.
- **Reaching for event sourcing by default.** → Permanent schema/GDPR tax; scope to one bounded context with real temporal value.

---

## Memorize-Cold Cheat Sheet

**Queue vs Log**

| Dimension | Queue (SQS/RabbitMQ) | Log (Kafka/Kinesis/Pulsar) |
|---|---|---|
| Semantics | Work distribution, delete-on-ack | Replayable ordered history |
| Consumers | Competing (each msg → one consumer) | Independent groups, each reads all |
| Replay | No (consumed = gone) | Yes (retention-bounded) |
| Ordering | Limited (FIFO group, low TPS) | Per-partition by key |
| Backpressure | Visibility timeout, prefetch | Pull-based; log absorbs burst |
| Throughput | Moderate (FIFO ~300/3000 msg/s) | Very high (100k+ msg/s) |
| Use when | Fire-and-forget tasks | Facts read/replayed by many |

**Delivery semantics**
- At-most-once: ack before processing; lose on crash. Rarely wanted.
- At-least-once: ack after processing; duplicates on retry. **Default** + idempotent consumers.
- Exactly-once: dedup (idempotent producer) + transactions; only within the system; external sinks need idempotency.

**Kafka durability knobs (the durable preset)**
- `acks=all`, `min.insync.replicas=2`, `replication.factor=3`
- `unclean.leader.election.enable=false`
- `enable.idempotence=true`, `max.in.flight.requests.per.connection ≤ 5`
- Consumer `isolation.level=read_committed` for txn reads

**Windowing types**
- Tumbling: fixed, non-overlapping (hourly counts).
- Hopping/Sliding: fixed size, overlapping by a slide (5-min window every 1 min).
- Session: gap-based, dynamic size (user activity bursts).
- Global: one window, custom triggers.
- Always pair event-time windows with **watermarks** + a late-data policy (drop / side-output / allowed-lateness + retraction).

**Broker / transport selection**
- Need replay + fan-out + ordering + high throughput → **Kafka**.
- Fire-and-forget tasks, zero-ops, scale-to-zero → **SQS**.
- Complex routing, per-message TTL, smaller scale → **RabbitMQ**.
- Multi-tenant, geo-replication, queue+stream in one, tiered storage native → **Pulsar**.
- Managed AWS-native streaming, simpler than Kafka → **Kinesis** (shard = partition; resharding ≈ repartition pain).

**Rebalance / lag quick refs**
- Cooperative sticky assignor + static membership (`group.instance.id`) → no stop-the-world on rolling deploys.
- Lag = log-end-offset − committed-offset; track lag-in-*seconds* and its derivative.
- One-way doors: partition count up (rehash), Kinesis reshard, event-schema meaning.

**Cross-system consistency**
- DB ↔ events: transactional outbox + Debezium CDC, consumer dedup by event id.
- Read models: eventually consistent; lag SLO + read-your-writes via version stamping.
- Replay a new model: new consumer group from earliest, throttled — existing groups untouched.
