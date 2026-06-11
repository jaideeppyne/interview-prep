# Class 06 — Messaging, Streaming & Event-Driven Architecture

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: asynchronous, log-based systems power nearly every large design (feeds, pipelines, decoupling, exactly-once). You must explain queue vs log semantics, Kafka internals, delivery guarantees, backpressure, and event-driven patterns (CQRS, event sourcing, outbox) with their failure modes.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 25 min | Why async; queue vs log; messaging primitives |
| B | 45 min | Kafka internals (the deep dive) |
| C | 25 min | Delivery semantics & exactly-once in Kafka |
| D | 25 min | Consumer scaling, ordering, backpressure |
| E | 30 min | Stream processing (Flink/Kafka Streams), windows, watermarks |
| F | 30 min | Event-driven patterns: pub/sub, CQRS, event sourcing, outbox, DLQ |
| G | 20 min | Choosing a broker; comparisons |
| — | 20 min | Exercises |

---

## A. Why asynchronous messaging

Synchronous calls couple producer and consumer in **time** (both must be up), **capacity** (fast producer overwhelms slow consumer), and **knowledge** (caller must know callee). A **broker** in between gives:

- **Decoupling** — producers don't know consumers; add consumers without touching producers.
- **Buffering / load leveling** — absorb spikes; consumers drain at their own pace (protects DBs from write bursts).
- **Resilience** — consumer down? messages wait. Producer down? consumers keep draining.
- **Fan-out** — one event, many independent consumers.
- **Async work** — return to the user fast, do slow work (email, thumbnails, indexing) later.

Cost: **eventual consistency**, harder debugging/tracing, duplicate handling, ordering concerns, operational complexity.

### Queue vs Log (the key distinction)

| | **Message Queue** (SQS, RabbitMQ) | **Log / Stream** (Kafka, Pulsar, Kinesis) |
|--|-----------------------------------|--------------------------------------------|
| Model | Message consumed & **deleted** (competing consumers) | Append-only **immutable log**; messages **retained**; consumers track an **offset** |
| Replay | No (gone once acked) | Yes (rewind offset; re-read history) |
| Fan-out | Each message to one consumer (per queue) | Each consumer **group** reads the whole stream independently |
| Ordering | Often weak (FIFO queues exist) | Strong **per partition** |
| Throughput | High | Very high (sequential disk, batching) |
| Use | Task/job queues, RPC-style work distribution | Event streaming, pipelines, event sourcing, multi-consumer |

> **Principal-level signal:** "If I need replay, multiple independent consumers, and ordered high-throughput streams → Kafka (a log). If I need a work queue with per-message ack/retry/visibility timeout and competing workers → SQS/RabbitMQ. They're different tools; I won't force a queue to be a stream."

---

## B. Kafka internals (the deep dive)

Kafka is a **distributed, partitioned, replicated commit log**.

- **Topic:** a named stream, split into **partitions**. The partition is the unit of parallelism, ordering, and storage.
- **Partition:** an ordered, immutable, append-only sequence; each record has a monotonically increasing **offset**. Stored as **segment files** on disk; **sequential writes** → near-disk-bandwidth throughput. Old data aged out by **retention** (time or size) or **log compaction** (keep latest value per key — for changelogs/state).
- **Producer:** chooses a partition by **key hash** (same key → same partition → ordered) or round-robin (no key). Batches + compresses records (throughput). `acks` controls durability (below).
- **Broker:** a server holding partitions. A cluster of brokers; partitions spread across them. Historically coordinated by **ZooKeeper**, now **KRaft** (self-managed Raft metadata quorum).
- **Replication:** each partition has **N replicas**; one is the **leader** (handles all reads/writes), others **followers** replicate it. **ISR (In-Sync Replicas)** = replicas caught up to the leader. With `acks=all`, the leader acks only when **every current ISR member** has the record; `min.insync.replicas` is a **floor on ISR size** — if the ISR shrinks below it, the broker *rejects* writes (NotEnoughReplicas) rather than silently accepting under-replicated ones. (Common misstatement: "acks from min.insync members" — no; it's *all of the ISR*, with min.insync as the safety floor.) On leader failure, a new leader is elected **from the ISR** → no data loss (if configured right).
- **Consumer & consumer group:** consumers in a **group** divide the partitions among themselves — each partition is read by **exactly one consumer in the group** (this caps parallelism at #partitions). Different groups read the same topic **independently** (fan-out). Consumers commit their **offset** (in an internal `__consumer_offsets` topic) to resume after restart.
- **Rebalancing:** when a consumer joins/leaves, partitions are reassigned across the group (cooperative/incremental rebalancing minimizes "stop-the-world").

```
Topic "events" (3 partitions, RF=3)
P0: [o0 o1 o2 o3 ...]  leader=B1  followers=B2,B3  (ISR={B1,B2,B3})
P1: [o0 o1 o2 ...]     leader=B2  followers=B1,B3
P2: [o0 o1 ...]        leader=B3  followers=B1,B2

Producer --key=user42--> hash → P1 (ordered for user42)
Group "indexer": C1←P0  C2←P1  C3←P2   (each partition to one consumer)
Group "analytics": reads all 3 independently (own offsets)
```

**Durability knobs (`acks`):**
- `acks=0`: fire-and-forget (fast, can lose data).
- `acks=1`: leader persisted (loses data if leader dies before replication).
- `acks=all` + `min.insync.replicas=2`: the **entire current ISR** must persist the record, and writes are refused if the ISR drops below 2 → no loss on single-broker failure and no silent under-replication. The principal-level default for important data.

**Why Kafka is fast:** sequential disk I/O, OS page cache, **zero-copy** (`sendfile`) from disk to socket, batching, compression, and no per-message broker bookkeeping (consumers track offsets, not the broker).

---

## C. Delivery semantics & exactly-once

- **At-most-once:** consumer commits offset *before* processing → crash loses the message.
- **At-least-once (default):** process *then* commit offset → crash before commit re-delivers → **duplicates** → consumers must be **idempotent**.
- **Exactly-once *processing* (EOS):** Kafka provides it *within Kafka* via:
  - **Idempotent producer** (sequence numbers + producer id dedupe retries on the broker).
  - **Transactions** — atomically write to multiple partitions **and** commit consumer offsets in one transaction (`read-process-write` is atomic). Consumers set `isolation.level=read_committed` to skip aborted records.
  - Caveat: true end-to-end exactly-once to an **external** system still needs an **idempotent sink** or transactional outbox — Kafka EOS covers Kafka-to-Kafka. Don't oversell it.

> **Principal-level signal:** "I'll use at-least-once + idempotent consumers as the robust default; reserve Kafka transactions/EOS for read-process-write pipelines that stay within Kafka, and make external sinks idempotent (upsert by key / dedup table)."

---

## D. Consumer scaling, ordering, backpressure

- **Parallelism = partition count.** To scale consumers, add partitions (but partitions can't easily be *reduced*, and adding them changes key→partition mapping → can break ordering for in-flight keys). **Over-provision partitions** up front (e.g., 30–50) for headroom.
- **Ordering** is **per-partition only**. Need ordering for an entity → key by that entity (`order_id`) so all its events land in one partition. Global ordering across partitions doesn't exist (and would kill throughput).
- **Backpressure:** the broker buffers, but consumers must keep up or **lag** grows (monitor **consumer lag** = log-end-offset − committed-offset). Mitigate: scale consumers (≤ partitions), batch, parallelize processing within a consumer (careful with ordering), or shed/sample load. A queue (SQS) applies backpressure naturally via visibility timeout + retry.
- **Poison messages / retries:** a message that always fails blocks the partition (in ordered processing). Use **retry topics** with backoff and a **Dead Letter Queue (DLQ)** after N attempts → quarantine, alert, and keep the pipeline flowing.

---

## E. Stream processing

Process unbounded streams in motion (vs batch on data at rest). Engines: **Kafka Streams**, **Apache Flink** (the gold standard), **Spark Structured Streaming**, **ksqlDB**.

- **Stateless ops:** map, filter, enrich.
- **Stateful ops:** aggregations, joins, windows — need **state stores** (local RocksDB + changelog topic for fault tolerance).
- **Windows:**
  - **Tumbling** (fixed, non-overlapping: every 1 min).
  - **Sliding/hopping** (overlapping).
  - **Session** (gap-based, per user activity burst).
- **Event time vs processing time:** events arrive **late/out-of-order**; aggregating by *event time* (when it happened) is correct but requires waiting. **Watermarks** estimate "event time has advanced to T; assume no events older than T−ε arrive" → trigger window results, with **allowed lateness** + side outputs for stragglers.
- **Exactly-once in Flink:** **checkpointing** (Chandy-Lamport distributed snapshots) + transactional sinks → consistent state recovery after failure.
- **Stream-table duality:** a stream of changes ↔ a materialized table (the basis of CQRS/event sourcing and Kafka log compaction).

> **Principal-level signal:** raise **event-time vs processing-time** and **watermarks** for any "real-time aggregation" question (ad clicks, metrics) — it shows you understand that real streams are late and out-of-order, not tidy.

---

## F. Event-driven patterns

- **Pub/Sub:** publishers emit events to topics; subscribers react. Decoupled fan-out. (Kafka, Google Pub/Sub, SNS+SQS).
- **Event notification vs event-carried state transfer:** thin event ("order 5 changed" → consumer calls back to fetch) vs fat event (carries the full new state → consumers self-sufficient, no callback, but bigger/coupling to schema).
- **CQRS (Command Query Responsibility Segregation):** separate the **write model** (commands, normalized, transactional) from one or more **read models** (denormalized, optimized per query), kept in sync via events. Enables independent scaling and tailored read stores (e.g., write to Postgres, project to Elasticsearch + Redis for reads). Cost: eventual consistency between write and read sides; more moving parts.
- **Event Sourcing:** persist **the sequence of events** as the source of truth (not just current state). Current state = fold/replay events. Benefits: full audit log, time-travel, rebuild any projection, temporal queries. Costs: schema/versioning of events, replay cost (use **snapshots**), eventual consistency, query complexity. Pairs naturally with CQRS.
- **Transactional Outbox** (recap from Class 03): write event to an outbox table in the same DB txn, CDC publishes to Kafka → solves the dual-write problem atomically.
- **Saga** (Class 03): long-running cross-service workflow via events + compensations.
- **DLQ:** quarantine for un-processable messages.

```
Command ─▶ [Write model / Postgres] ──outbox/CDC──▶ Kafka ──▶ projectors
                                                       ├─▶ [Read model: Elasticsearch]
                                                       ├─▶ [Read model: Redis]
                                                       └─▶ [Analytics / warehouse]
   Queries ◀── read models (denormalized, fast)        (CQRS + event-driven)
```

> **Principal-level signal:** event sourcing and CQRS are powerful but **expensive** — recommend them where the audit log / multiple read models / temporal queries genuinely pay for the added complexity (banking, order systems), and warn against them for simple CRUD.

---

## G. Choosing a broker

| Broker | Model | Strengths | Watch out |
|--------|-------|-----------|-----------|
| **Kafka** | Partitioned log | Huge throughput, retention/replay, streaming ecosystem, ordering per partition | Operational heft; partition count rigidity; not a task queue |
| **RabbitMQ** | Queues + exchanges (AMQP) | Flexible routing, per-message ack/priority, mature | Lower throughput; not built for replay/streaming |
| **AWS SQS** | Managed queue | Zero-ops, autoscale, visibility timeout, DLQ; FIFO option | No replay; FIFO throughput limits; at-least-once (standard) |
| **AWS SNS** | Pub/sub fan-out | Fan-out to SQS/Lambda/HTTP | Not a durable log |
| **Pulsar** | Log + queue hybrid | Tiered storage, multi-tenancy, separate compute/storage | Younger ecosystem |
| **Kinesis** | Managed log (shards) | AWS-native streaming | Shard limits/cost |

**Rule of thumb:** task/job distribution with competing workers → **SQS/RabbitMQ**; event stream with replay + multiple consumers + ordering + high throughput → **Kafka/Pulsar/Kinesis**.

---

## Common pitfalls

1. Treating Kafka as a task queue (or SQS as an event log) — wrong tool, wrong guarantees.
2. Assuming exactly-once for free; not making consumers idempotent.
3. Expecting global ordering across partitions.
4. Under-provisioning partitions, then discovering you can't easily add them without breaking key ordering.
5. Ignoring consumer lag until the pipeline is hours behind.
6. No DLQ → a single poison message stalls a partition forever.
7. `acks=1` for critical data → silent loss on leader failure.
8. Adopting event sourcing/CQRS for simple CRUD — needless complexity.

---

## Interview drill-down Q&A

1. **"Queue vs log — when each?"** Queue (SQS/RabbitMQ): competing workers, per-message ack/retry, no replay. Log (Kafka): retention/replay, multiple independent consumer groups, per-partition ordering, high throughput.
2. **"How does Kafka guarantee ordering?"** Only within a partition; key by the entity so its events hash to one partition. No cross-partition order.
3. **"How does Kafka scale consumers?"** Consumer group splits partitions among members; parallelism caps at partition count; different groups read independently (fan-out).
4. **"Explain `acks=all` + `min.insync.replicas`."** `acks=all` waits for **every member of the current ISR** to persist the record; `min.insync.replicas` sets the minimum ISR size below which the broker rejects writes entirely. Together: tolerate broker loss without data loss and refuse to accept writes when durability can't be guaranteed; cost is latency and availability under degraded replication.
5. **"Does Kafka give exactly-once?"** Exactly-once *processing* within Kafka via idempotent producer + transactions; end-to-end to external systems still needs idempotent sinks. At-least-once + idempotency is the robust default.
6. **"What is consumer lag and why monitor it?"** log-end-offset − committed-offset; rising lag means consumers can't keep up → staleness/backpressure; alert and scale (≤ partition count).
7. **"Event time vs processing time?"** Event time = when it happened (correct but needs waiting for late events via watermarks); processing time = when observed (simple but wrong under delays). Real-time aggregation must handle out-of-order arrival.
8. **"Poison message handling?"** Retry topic with backoff, then DLQ after N attempts to quarantine and alert, keeping the partition flowing.
9. **"Dual-write problem and fix?"** DB write + event publish can diverge; transactional outbox + CDC makes them atomic via the DB transaction.
10. **"CQRS — benefits and costs?"** Independent, query-optimized read models scaled separately from the write model; cost is eventual consistency and more components.
11. **"Event sourcing trade-offs?"** Full audit/time-travel/rebuildable projections vs event-versioning, replay cost (snapshots), eventual consistency, query complexity.
12. **"Kafka vs RabbitMQ for order processing?"** If you need replay, multiple consumers, and ordered high-throughput per order → Kafka (key by order_id). If you need rich routing + competing workers + per-message control → RabbitMQ.

---

## Practice exercises

1. Design an ingestion pipeline for 1 M events/s with replay, three independent consumers (search index, analytics, notifications), and per-user ordering. Choose broker, partition key, partition count, `acks`, and consumer scaling.
2. Your consumer group lag is climbing during peak. Walk through diagnosis and three remedies, noting how each affects ordering.
3. Design exactly-once-ish payment event processing from Kafka into a downstream ledger DB. Specify idempotency keys, transaction boundaries, and DLQ behavior.
4. Build a real-time "trending hashtags (last 5 min)" feature. Specify the windowing, event-time/watermark handling, and state store.
5. Replace a synchronous order→inventory→email flow with an event-driven design. Show the events, the outbox, compensations on failure, and where eventual consistency is user-visible.

---

## Further reading

- DDIA, Kleppmann — Ch. 11 (stream processing), Ch. 12 (the future of data systems — derived data, CQRS).
- *Kafka: The Definitive Guide* (Confluent); Jay Kreps, **"The Log: What every software engineer should know about real-time data's unifying abstraction."**
- Apache Flink docs — event time, watermarks, checkpointing (Chandy-Lamport).
- Confluent: "Exactly-Once Semantics in Apache Kafka"; Kafka KRaft design.
- Martin Fowler — Event Sourcing, CQRS, Event-Driven Architecture articles.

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
