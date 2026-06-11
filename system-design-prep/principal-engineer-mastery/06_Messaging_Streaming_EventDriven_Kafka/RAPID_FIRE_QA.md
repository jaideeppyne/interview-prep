# Rapid-Fire Q&A: Messaging, Streaming & Event-Driven Architecture
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

FAANG Principal/Staff (L6/L7) flashcard bank. Above-standard-interview depth. Each answer is 1-3 tight sentences.

---

## Queue vs Log Fundamentals

**Q [must]:** What is the core data-structure difference between a traditional queue (RabbitMQ/SQS) and a log (Kafka)?
**A:** A queue deletes a message once acknowledged by a consumer, so it's destructive-read; a log is an append-only, immutable, ordered sequence where consumers track their own offset and reads are non-destructive.

**Q [must]:** Why can a log support many independent consumer groups but a classic queue struggles?
**A:** In a log each consumer group maintains its own offset over the same retained data, so N groups read the same records independently; a queue's destructive-read means a message goes to one consumer, requiring fan-out exchanges or per-subscriber copies.

**Q [must]:** What is "competing consumers" and which model uses it natively?
**A:** Multiple consumers pull from the same queue and each message is delivered to exactly one of them for load sharing; it's native to queues (SQS/RabbitMQ) and emulated in Kafka via partitions within a consumer group.

**Q [must]:** When would you pick a queue over a log?
**A:** When you need per-message fine-grained ack/nack with redelivery, priority queues, arbitrary message TTL, or competing-consumer parallelism beyond a fixed partition count without strict ordering needs.

**Q [must]:** Why is replay trivial in a log but hard in a queue?
**A:** A log retains messages independent of consumption, so you reset the offset to re-read history; a queue deletes on ack, so replay requires a separate archive or dead-letter capture.

**Q [must]:** What is the throughput advantage of a log's sequential I/O?
**A:** Append-only writes and sequential reads exploit OS page cache and zero-copy (sendfile), giving disk performance near sequential bandwidth rather than random-seek limited, enabling millions of msgs/sec per broker.

**Q [must]:** What does "smart broker / dumb consumer" vs "dumb broker / smart consumer" mean?
**A:** RabbitMQ is a smart broker (routing, filtering, per-message state, push) with simple consumers; Kafka is a dumb broker (just an ordered log) with smart consumers that track offsets and pull.

---

## Kafka Internals: Partitions & Topics

**Q [deep]:** What is a partition and why is it the unit of parallelism?
**A:** A partition is an ordered, immutable append-only log segment; consumer parallelism within a group is capped at the partition count because each partition is consumed by at most one consumer in the group.

**Q [deep]:** Why can't you decrease the partition count of a Kafka topic?
**A:** Reducing partitions would require relocating/merging existing records and would break keyed-ordering guarantees and offset continuity, so Kafka only allows increasing partitions.

**Q [deep]:** What breaks when you increase partition count on a keyed topic?
**A:** The hash-to-partition mapping (`hash(key) % numPartitions`) changes for existing keys, so a key's messages can route to a different partition than its history, breaking per-key ordering across the boundary.

**Q [deep]:** How does Kafka decide a record's partition without an explicit partition number?
**A:** With a key it uses murmur2 hash of the key modulo partitions; without a key, modern clients use the sticky partitioner to batch to one partition per batch for efficiency (older clients used round-robin).

**Q [deep]:** What is a segment file and why does Kafka use them?
**A:** A partition is split into fixed-size segment files plus index files; segments let Kafka delete/compact old data by dropping whole files and bound index sizes, making retention cheap.

**Q [deep]:** What is the relationship between offset, partition, and topic?
**A:** A record is uniquely addressed by (topic, partition, offset); offsets are monotonically increasing per partition and are NOT globally ordered across partitions.

**Q [deep]:** What ordering guarantee does Kafka actually provide?
**A:** Strict ordering only within a single partition; there is no cross-partition ordering, so to order by an entity you must route all its events to the same partition via a key.

**Q [deep]:** Why does choosing a key with low cardinality hurt you?
**A:** Low-cardinality or skewed keys create hot partitions (one partition gets most traffic), causing a single consumer/broker to bottleneck while others idle.

---

## Replication, ISR & Leader Election

**Q [must]:** What is the ISR (in-sync replica) set?
**A:** The set of replicas (including the leader) that are fully caught up to the leader within `replica.lag.time.max.ms`; only ISR members are eligible for leader election under normal config.

**Q [must]:** What makes a follower fall out of the ISR?
**A:** It stops fetching or lags behind the leader's log-end offset for longer than `replica.lag.time.max.ms`, e.g. due to GC pauses, slow disk, or network issues.

**Q [must]:** What is `min.insync.replicas` and how does it interact with acks=all?
**A:** It's the minimum ISR size required for a produce with acks=all to succeed; if ISR shrinks below it, producers get NotEnoughReplicas and writes are rejected to preserve durability.

**Q [must]:** With RF=3 and min.insync.replicas=2, how many broker failures can you tolerate while still writing?
**A:** You can lose 1 broker and keep writing (ISR=2 meets the minimum); losing a 2nd makes ISR=1 < 2, so producers are blocked but committed data is still readable.

**Q [must]:** What is unclean leader election and its tradeoff?
**A:** Allowing an out-of-sync replica to become leader when no ISR replica is available; it restores availability but discards already-acknowledged records, trading durability for uptime (`unclean.leader.election.enable`).

**Q [must]:** What is the high-watermark and why can't consumers read past it?
**A:** The high-watermark is the highest offset replicated to all ISR members; consumers can only read up to it so they never see records that could be lost if the leader fails before replication completes.

**Q [must]:** Pre-KRaft, what role did ZooKeeper play and what replaced it?
**A:** ZooKeeper stored cluster metadata, controller election, and ISR/config state; KRaft replaces it with an internal Raft-based metadata quorum (controllers) for faster failover and larger partition counts.

**Q [must]:** What is the epoch/leader-epoch and why does it matter for correctness?
**A:** A monotonically increasing number per leadership term used to detect stale leaders and truncate divergent logs correctly during failover, preventing log divergence from zombie leaders.

---

## Producer Acks & Durability

**Q [must]:** Contrast acks=0, acks=1, and acks=all.
**A:** acks=0 is fire-and-forget (no durability, lowest latency); acks=1 waits for leader write only (lost if leader fails before replication); acks=all waits for all ISR replicas (strongest durability).

**Q [must]:** Why is acks=1 dangerous despite seeming durable?
**A:** The leader can acknowledge then crash before followers replicate, so the record is silently lost even though the producer got success; only acks=all with min.insync.replicas≥2 avoids this.

**Q [must]:** What does `enable.idempotence=true` guarantee and how?
**A:** Exactly-once delivery to a single partition by attaching a producer ID and per-partition sequence number so the broker dedupes retried records, preventing duplicates from producer retries.

**Q [must]:** Why can retries cause reordering and how is it prevented?
**A:** A failed batch retried after a later batch succeeded reorders records; idempotent producers enforce sequence numbers, and `max.in.flight.requests.per.connection<=5` with idempotence preserves order.

**Q [must]:** What is `linger.ms` and the batching/latency tradeoff?
**A:** It's how long the producer waits to accumulate a batch before sending; higher linger improves throughput/compression at the cost of added latency.

**Q [must]:** What's the risk of a very large `batch.size` with low `buffer.memory`?
**A:** The producer can block or throw when buffer fills (back-pressure via `max.block.ms`), stalling the application thread under load.

---

## Delivery Semantics

**Q [must]:** Define at-most-once, at-least-once, and exactly-once.
**A:** At-most-once: messages may be lost but never duplicated (commit offset before processing); at-least-once: never lost but may duplicate (process then commit); exactly-once: each effect applied once.

**Q [must]:** Why is at-least-once the practical default?
**A:** Because losing data is usually worse than duplicating it, and at-least-once is cheap; you then make consumers idempotent to neutralize duplicates.

**Q [must]:** What ordering of "process" vs "commit offset" gives at-least-once vs at-most-once?
**A:** Process-then-commit yields at-least-once (crash after processing before commit reprocesses); commit-then-process yields at-most-once (crash after commit before processing loses the message).

**Q [must]:** Why is true end-to-end exactly-once across heterogeneous systems generally impossible?
**A:** Because it requires atomic coordination between the message broker and arbitrary external side effects (emails, payments, third-party APIs) that don't participate in the same transaction; you approximate it with idempotency.

**Q [must]:** What is the most robust way to achieve effective exactly-once with at-least-once delivery?
**A:** Make consumers idempotent: dedupe by a business/message key, use idempotency keys in downstream APIs, or upsert by primary key so reprocessing is a no-op.

---

## Kafka Exactly-Once Semantics (EOS)

**Q [must]:** What does Kafka's exactly-once-semantics actually cover and not cover?
**A:** It guarantees exactly-once for the read-process-write cycle within Kafka (consume from topic, transform, produce to topic, commit offsets atomically); it does NOT extend exactly-once to external sinks outside the transaction.

**Q [must]:** What are the two ingredients of Kafka EOS?
**A:** Idempotent producers (dedupe retries per partition) plus transactions (atomically write to multiple partitions and commit consumer offsets together via the transaction coordinator).

**Q [must]:** What is `read_committed` isolation level for consumers?
**A:** Consumers with `isolation.level=read_committed` only see records from committed transactions, skipping aborted/uncommitted ones, which is required for transactional EOS correctness.

**Q [must]:** What is the `transactional.id` and why is fencing important?
**A:** A stable producer identity enabling cross-session transaction recovery; the coordinator fences (epoch-bumps) older instances with the same id so a zombie producer can't commit, preventing duplicate writes.

**Q [must]:** Why doesn't Kafka EOS solve the dual-write problem to a database?
**A:** Because the database isn't part of Kafka's transaction; writing to Kafka and a DB atomically requires a different pattern like the transactional outbox or CDC, not EOS.

**Q [must]:** What latency cost does Kafka transactions add?
**A:** Transaction begin/commit markers, two-phase coordination, and read_committed buffering add latency and reduce throughput, so EOS is ~20-50% slower than plain at-least-once depending on commit frequency.

---

## Consumer Groups & Rebalancing

**Q [must]:** What triggers a consumer group rebalance?
**A:** Membership change (consumer join/leave/crash), subscription change, or partition count increase; the group coordinator reassigns partitions among current members.

**Q [must]:** What is the "stop-the-world" problem with eager rebalancing?
**A:** The default eager protocol revokes ALL partitions from ALL consumers before reassigning, halting processing across the whole group during every rebalance.

**Q [must]:** How does cooperative (incremental) rebalancing improve this?
**A:** `CooperativeStickyAssignor` only revokes the partitions that must move, letting consumers keep processing their unaffected partitions, drastically cutting rebalance pauses.

**Q [must]:** What is the difference between session.timeout.ms and max.poll.interval.ms?
**A:** session.timeout.ms detects a dead consumer via missed heartbeats (background thread); max.poll.interval.ms detects a live-but-stuck consumer that takes too long between poll() calls (slow processing).

**Q [must]:** A consumer doing slow per-message processing keeps getting kicked from the group. Likely cause?
**A:** Processing a poll batch exceeds max.poll.interval.ms, so the coordinator considers it dead and rebalances; fix by lowering max.poll.records, raising the interval, or moving work off the poll loop.

**Q [must]:** What are static group memberships (group.instance.id)?
**A:** Assigning a stable instance id so a restarting consumer rejoins with its previous assignment without triggering a rebalance, avoiding churn during rolling deploys.

**Q [must]:** Why might over-provisioning consumers beyond partition count be wasteful?
**A:** Extra consumers sit idle because each partition is consumed by only one consumer per group; you can't parallelize a single partition further within a group.

**Q [must]:** What is a rebalance storm and how do you mitigate it?
**A:** Repeated rebalances from flapping members (GC, timeouts) that stall throughput; mitigate with static membership, cooperative assignor, tuned timeouts, and stable consumer pods.

---

## Consumer Lag & Backpressure

**Q [must]:** Define consumer lag precisely.
**A:** Lag = log-end-offset (latest produced offset) minus committed/consumed offset for a partition, i.e. how many records behind the consumer is on that partition.

**Q [must]:** Why is monitoring max lag per partition better than aggregate lag?
**A:** Aggregate lag can look fine while one hot/stuck partition has massive lag; per-partition (or max) lag surfaces the slow partition that aggregate hides.

**Q [must]:** How does Kafka apply backpressure when consumers are slow?
**A:** Kafka doesn't push; slow consumers simply have growing lag and pull at their own pace, so backpressure is implicit—the buffer is the retained log, bounded by retention.

**Q [must]:** What happens if a consumer's lag exceeds retention?
**A:** Records get deleted before consumption, causing OffsetOutOfRange; the consumer jumps to auto.offset.reset (earliest/latest), silently skipping or re-reading data—data loss in the earliest-unread sense.

**Q [must]:** How do you scale out to reduce lag, and what's the hard ceiling?
**A:** Add consumers up to the partition count; beyond that you must increase partitions or speed up per-record processing, since one partition can't be split among consumers.

**Q [must]:** Contrast push vs pull for backpressure handling.
**A:** Pull (Kafka) lets consumers self-pace, naturally absorbing bursts in the log; push (RabbitMQ) needs prefetch/credit limits (QoS) to avoid overwhelming consumers.

**Q [must]:** What is the danger of committing offsets asynchronously?
**A:** A failed async commit may be silently overwritten by a later successful one or lost on crash, causing reprocessing or, with bad ordering, skipped records.

---

## Stream Processing: Time & Windows

**Q [must]:** Distinguish event-time, ingestion-time, and processing-time.
**A:** Event-time is when the event occurred (in payload); ingestion-time is when it entered the system/broker; processing-time is when the operator processes it—event-time gives correct, deterministic results despite delays.

**Q [must]:** Why is processing-time windowing non-deterministic?
**A:** Results depend on machine speed, load, and arrival timing, so a replay or retry produces different window assignments; event-time replays deterministically.

**Q [must]:** Define tumbling, sliding/hopping, and session windows.
**A:** Tumbling: fixed, non-overlapping, contiguous; hopping/sliding: fixed-size windows that overlap by a slide interval; session: dynamic windows bounded by inactivity gaps grouping bursts of activity.

**Q [must]:** What's the difference between hopping and sliding windows in Kafka Streams vs Flink terminology?
**A:** In Kafka Streams "hopping" = overlapping fixed windows by advance interval and "sliding" = windows defined by record pairs within a span; Flink's "sliding" equals Kafka's "hopping"—terminology differs, clarify in interviews.

**Q [must]:** What problem do watermarks solve?
**A:** They estimate event-time progress in the presence of out-of-order/late data, telling the system "no events earlier than T are expected anymore" so it can safely fire/close windows.

**Q [must]:** What is the fundamental tradeoff a watermark encodes?
**A:** Latency vs completeness: a more aggressive watermark fires windows sooner but risks dropping late events; a conservative watermark waits longer for completeness at higher latency.

**Q [must]:** What is "allowed lateness" and how does it relate to watermarks?
**A:** A grace period after the watermark passes a window's end during which late events still update the (already-emitted) result before the window state is finally purged.

**Q [must]:** How are late events beyond allowed lateness handled?
**A:** They're dropped or routed to a side-output/dead-letter for separate handling; you can't silently fold them into a purged window.

**Q [must]:** Why is choosing a perfect watermark impossible in unbounded out-of-order streams?
**A:** You can never be certain no later event will arrive (network partitions, mobile offline), so any watermark is a heuristic trading off latency against the risk of late data.

---

## Stream Processing: State & Joins

**Q [must]:** What is a stateful stream operator and where is state stored?
**A:** An operator (aggregation, join, dedup) that retains data across records; in Flink/Kafka Streams it's a local state store (RocksDB) backed by changelog topics or checkpoints for fault tolerance.

**Q [must]:** How does Flink achieve exactly-once stateful processing?
**A:** Asynchronous barrier (Chandy-Lamport) checkpointing snapshots operator state and offsets consistently; on failure it restores the last checkpoint and replays from the recorded source offsets.

**Q [must]:** What is a changelog topic in Kafka Streams?
**A:** A compacted Kafka topic that records every update to a local state store so the store can be rebuilt on another instance after failure, providing fault-tolerant state.

**Q [must]:** Difference between KStream, KTable, and GlobalKTable?
**A:** KStream is an unbounded record stream (inserts); KTable is a changelog-interpreted table (upserts by key, partitioned); GlobalKTable replicates full state to every instance for non-co-partitioned lookup joins.

**Q [must]:** What is the co-partitioning requirement for stream-table joins?
**A:** Both inputs must have the same partition count and key-partitioning so matching keys land on the same task; otherwise the join can't find the corresponding state locally.

**Q [must]:** Why are stream-stream joins windowed?
**A:** Because both sides are unbounded, you must bound the join with a time window to limit retained state; without a window, state grows infinitely.

**Q [must]:** What is interactive queries / queryable state?
**A:** Exposing the local state stores of a stream processor for direct point lookups, turning the streaming app into a low-latency read store without an external DB.

---

## CQRS & Event Sourcing

**Q [must]:** What is CQRS in one sentence?
**A:** Command Query Responsibility Segregation separates the write model (commands that mutate state) from one or more read models (queries) optimized independently, often updated asynchronously.

**Q [must]:** What is event sourcing?
**A:** Persisting state as an immutable, ordered sequence of domain events (the source of truth) and deriving current state by replaying them, rather than storing current state directly.

**Q [must]:** How do CQRS and event sourcing relate—are they the same?
**A:** No; they're often combined but independent. Event sourcing is a persistence strategy; CQRS is a read/write separation pattern. You can do CQRS with a normal CRUD store.

**Q [must]:** What is a snapshot in event sourcing and why use it?
**A:** A periodically persisted materialized state at a given version so you replay only events after the snapshot instead of the entire history, bounding rebuild/load time.

**Q [must]:** What is a projection?
**A:** A read model built by consuming the event stream and materializing a query-optimized view (e.g., a denormalized table or search index), rebuildable by replaying events.

**Q [must]:** What is the main consistency challenge in CQRS read models?
**A:** Eventual consistency: read models lag the write side, so a user may not immediately see their own write ("read-your-writes" anomaly), requiring UI handling or session-level routing.

**Q [must]:** Why is schema/event evolution especially hard in event sourcing?
**A:** Events are immutable and stored forever, so old event versions must remain replayable; you need upcasting, versioned schemas, and backward-compatible deserialization indefinitely.

**Q [must]:** What is a downside of event sourcing people underestimate?
**A:** Querying current state requires replay or projections (no simple SQL on state), debugging is harder, GDPR "right to erasure" conflicts with immutability, and event-schema migration is perpetual.

**Q [must]:** How do you handle GDPR deletion in an immutable event log?
**A:** Crypto-shredding: encrypt personal data per-subject and delete the key to render events unreadable, or use external tombstoning/compaction—since you can't truly mutate the log.

---

## Outbox & Dual-Write

**Q [must]:** What is the dual-write problem?
**A:** Needing to atomically update a database AND publish a message, but with two separate systems a crash between them leaves them inconsistent (DB updated, message lost, or vice versa).

**Q [must]:** How does the transactional outbox pattern solve it?
**A:** Write the business change and an "outbox" event row in the SAME local DB transaction (atomic), then a separate relay/CDC process reads the outbox and publishes to the broker, guaranteeing at-least-once.

**Q [must]:** What is the role of CDC (e.g., Debezium) in the outbox pattern?
**A:** Debezium tails the DB transaction log (WAL/binlog) to capture committed outbox inserts and publish them to Kafka, avoiding a polling relay and providing low-latency, ordered, at-least-once delivery.

**Q [must]:** Why does the outbox pattern give at-least-once, not exactly-once?
**A:** The relay/CDC can crash after publishing but before marking the outbox row processed, so it may republish on restart; consumers must be idempotent.

**Q [must]:** What is the "listen to yourself" / polling-publisher alternative to CDC?
**A:** A scheduled poller queries unsent outbox rows and publishes them, marking them sent; simpler than CDC but adds polling latency and DB load.

**Q [must]:** Why not just publish to Kafka first and then write the DB?
**A:** If the DB write fails after publishing, downstream consumers act on an event that never became durable state—an inconsistency; outbox avoids this by making the event part of the DB transaction.

---

## Dead Letter Queues & Error Handling

**Q [must]:** What is a dead-letter queue (DLQ)?
**A:** A separate destination for messages that repeatedly fail processing (poison messages), removing them from the main flow so one bad message doesn't block progress, for later inspection/replay.

**Q [must]:** What is a poison message?
**A:** A message that always fails processing (malformed, unhandled schema, referential gap), which without a DLQ can cause infinite redelivery loops and head-of-line blocking.

**Q [must]:** How does head-of-line blocking manifest in Kafka without a DLQ?
**A:** Since a partition is strictly ordered and offset-based, a failing record can stall all records behind it on that partition until it succeeds or is skipped.

**Q [must]:** What metadata should a DLQ message carry?
**A:** Original topic/partition/offset, failure reason/stack, retry count, timestamps, and original headers/key so you can diagnose and replay correctly.

**Q [must]:** What is a retry topic / tiered-retry pattern in Kafka?
**A:** Failed records are routed to retry topics with increasing delays (e.g., 5s, 1m, 10m) consumed by delayed consumers, then to a DLQ after max attempts—non-blocking retry without stalling the main partition.

**Q [must]:** Why must DLQ replay be done carefully?
**A:** Blindly replaying can re-trigger the same failure, reorder events relative to newer state, or duplicate side effects; replay needs idempotency and often code/data fixes first.

**Q [must]:** What's the difference between RabbitMQ's DLX and a Kafka DLQ?
**A:** RabbitMQ has native Dead-Letter-Exchange routing on reject/TTL/nack; Kafka has no built-in DLQ—you implement it in the consumer/connector (e.g., Kafka Connect `errors.deadletterqueue`).

---

## Saga & Distributed Transactions

**Q [must]:** What is a saga and why use it instead of 2PC?
**A:** A saga is a sequence of local transactions across services with compensating actions on failure; it avoids the availability/locking cost and coordinator coupling of two-phase commit in distributed systems.

**Q [must]:** Contrast choreography vs orchestration sagas.
**A:** Choreography: services react to each other's events with no central coordinator (decoupled but hard to trace); orchestration: a central orchestrator commands each step (clearer, but a coupling/SPOF point).

**Q [must]:** What is a compensating transaction?
**A:** A semantically-reversing action (refund, release inventory) executed to undo a completed step when a later step fails, since you can't roll back already-committed local transactions.

**Q [must]:** What consistency model do sagas provide?
**A:** Eventual consistency with no isolation between steps, so intermediate states are visible; you mitigate with semantic locks, commutative updates, or reservation patterns.

---

## Schema & Evolution

**Q [must]:** What is a schema registry and why is it essential?
**A:** A central service (e.g., Confluent Schema Registry) storing Avro/Protobuf/JSON schemas and enforcing compatibility, so producers/consumers evolve independently without breaking deserialization.

**Q [must]:** Differentiate backward, forward, and full compatibility.
**A:** Backward: new schema reads old data (safe to upgrade consumers first); forward: old schema reads new data (upgrade producers first); full: both directions hold.

**Q [must]:** Why does adding a required field without a default break compatibility?
**A:** Old data lacks the field, so consumers using the new schema can't deserialize it (no default to fill)—breaking backward compatibility; always add optional fields with defaults.

**Q [must]:** Why prefer Avro/Protobuf over JSON for high-throughput topics?
**A:** Compact binary encoding plus registry-managed schemas reduce payload size and enforce contracts, cutting bandwidth/storage and catching breaking changes at deploy time.

---

## Log Compaction & Retention

**Q [must]:** What is log compaction and when do you use it?
**A:** Compaction retains the latest value per key (deleting superseded records) instead of time-based deletion, ideal for changelog/snapshot topics where you only need current state per key.

**Q [must]:** What is a tombstone in a compacted topic?
**A:** A record with a key and null value signaling deletion; after compaction (and delete.retention.ms) it removes the key entirely, propagating deletes to consumers/stores.

**Q [must]:** Contrast time/size retention vs compaction—can you combine them?
**A:** Time/size retention deletes old data regardless of key; compaction keeps latest-per-key; `cleanup.policy=compact,delete` combines them to compact while still bounding total age.

**Q [must]:** Why can a consumer still briefly see old values in a compacted topic?
**A:** Compaction is asynchronous and only operates on inactive segments, so duplicate/old keys persist until the cleaner runs; consumers must tolerate seeing pre-compaction history.

---

## Broker Selection & Tradeoffs

**Q [must]:** When would you choose RabbitMQ over Kafka?
**A:** For complex routing (topic/header/fanout exchanges), per-message priority, request-reply RPC, low-volume task queues with per-message ack/nack, and when you don't need long retention or replay.

**Q [must]:** When does Kafka clearly win?
**A:** High-throughput event streaming, log/event sourcing, replayable history, many independent consumers, stream processing, and ordered partitioned data at scale.

**Q [must]:** Where does Pulsar differentiate from Kafka?
**A:** Pulsar separates compute (brokers) from storage (BookKeeper) for independent scaling, has native multi-tenancy, tiered storage, and supports both streaming and queue semantics with per-message ack.

**Q [must]:** What does AWS SQS standard vs FIFO offer?
**A:** Standard: at-least-once, best-effort ordering, near-unlimited throughput; FIFO: exactly-once processing (dedup) and strict ordering within a message group, with per-message-group throughput limits (~300 msg/s per group; higher with batching — verify current AWS quotas). Don't memorize forever; check docs at interview time if citing exact numbers.

**Q [must]:** What is AWS Kinesis and how does it map to Kafka concepts?
**A:** A managed log stream; shards ≈ partitions, sequence numbers ≈ offsets, with enhanced fan-out ≈ dedicated consumer throughput; managed but with shard-level throughput limits and 1MB/s write per shard.

**Q [must]:** When would you pick NATS / NATS JetStream?
**A:** NATS core for ultra-low-latency fire-and-forget pub/sub and request-reply at the edge; JetStream adds persistence/streaming when you need at-least-once and replay with a lighter footprint than Kafka.

**Q [must]:** What's the operational cost argument for managed (MSK/Confluent Cloud) vs self-hosted Kafka?
**A:** Self-hosting Kafka demands deep expertise in partitions, ISR, rebalancing, and storage ops; managed offloads that for higher per-GB cost—justified unless you have a dedicated streaming platform team.

**Q [must]:** How do you choose partition count up front given it's hard to reduce?
**A:** Size for peak target throughput and max future consumer parallelism (target_throughput / per_partition_throughput), erring slightly high but not so high that per-partition overhead and rebalance time explode.

---

## Ordering, Idempotency & Edge Cases

**Q [curveball]:** A payment service requires per-account ordering at scale. How do you partition?
**A:** Key by account_id so all events for an account land on one partition (ordered), accepting that a hot account becomes a hot partition; shard further only if necessary with sub-keys.

**Q [curveball]:** How do you preserve global ordering across partitions if truly required?
**A:** You generally can't at scale—global ordering forces a single partition (no parallelism). Instead redesign to need only per-entity ordering, or add sequence numbers and reorder downstream.

**Q [curveball]:** What's a robust idempotency strategy for an at-least-once consumer writing to a DB?
**A:** Use a unique business/message id as a dedup key with an INSERT … ON CONFLICT DO NOTHING (or processed-ids table within the same transaction as the side effect) so reprocessing is a no-op.

**Q [curveball]:** Why can offset auto-commit cause data loss with multi-threaded processing?
**A:** Auto-commit advances offsets on poll timing regardless of whether async worker threads finished; a crash loses in-flight work whose offset was already committed—use manual commit after completion.

**Q [curveball]:** What is the "zombie" producer/consumer problem and the fix?
**A:** A network-partitioned old instance resumes and writes/commits stale data; Kafka fences zombies via producer epochs (transactional.id) and consumer generation ids during rebalance.

**Q [curveball]:** How do you handle exactly-once when the sink is an external non-transactional API?
**A:** You can't get true exactly-once; pass an idempotency key to the API (most payment/email APIs support this) so duplicate at-least-once deliveries are deduplicated server-side.

**Q [curveball]:** Two consumers in different groups vs same group reading a topic—behavior?
**A:** Different groups each get ALL messages (broadcast/fan-out); same group splits partitions among members (load-balanced), each message processed by one member.

**Q [curveball]:** What happens to offsets when you change consumer group.id?
**A:** A new group.id has no committed offsets, so it starts at auto.offset.reset (earliest or latest)—effectively a fresh consumer that may replay all or skip to the tip.

---

## Performance, Scaling & Operations

**Q [must]:** How does Kafka achieve zero-copy and why does it matter?
**A:** It uses the OS `sendfile` syscall to transfer data from page cache directly to the socket without copying into user space, slashing CPU/latency for high-throughput fan-out.

**Q [must]:** Why does Kafka rely on the OS page cache rather than a JVM cache?
**A:** Sequential writes/reads keep hot data in page cache managed by the OS, avoiding GC pressure from a large JVM heap and surviving broker process restarts.

**Q [must]:** What is producer compression's tradeoff and best practice?
**A:** Compression (lz4/zstd/snappy) cuts network/storage at CPU cost; compress at the producer per-batch (bigger batches compress better) and store compressed end-to-end to avoid re-compression.

**Q [must]:** How do you rebalance data after adding brokers?
**A:** Partition reassignment (kafka-reassign-partitions / Cruise Control) moves replicas to new brokers; it's I/O heavy and throttled to avoid starving live traffic.

**Q [must]:** What is Cruise Control used for?
**A:** Automated cluster balancing—monitors load and generates/executes partition reassignment plans to even out disk, network, and CPU across brokers, and to drain brokers safely.

**Q [must]:** What is tiered storage in modern Kafka (KIP-405) and why care?
**A:** It offloads older log segments to object storage (S3) while keeping recent data local, decoupling storage from compute so you retain long history cheaply without huge local disks.

**Q [must]:** How do you size replication factor for durability vs cost?
**A:** RF=3 is the standard for production (tolerate 1 failure while writing with min.insync=2); RF=2 saves cost but offers no headroom; RF>3 rarely justified except for critical cross-AZ durability.

**Q [must]:** How do you spread replicas across failure domains?
**A:** Rack-aware placement (`broker.rack`) ensures a partition's replicas land in different racks/AZs so a single AZ failure can't take all replicas of a partition.

---

## Event-Driven Architecture Patterns

**Q [must]:** Contrast event notification vs event-carried state transfer.
**A:** Event notification carries a minimal "something happened" (consumer calls back for data, more coupling/latency); event-carried state transfer embeds the full state so consumers act without callbacks (more autonomy, larger events, staleness risk).

**Q [must]:** What is the difference between an event and a command?
**A:** An event states an immutable fact about the past ("OrderPlaced", no expectation), addressed to anyone; a command is an imperative request to a specific handler to do something ("PlaceOrder"), which may be rejected.

**Q [must]:** What is the thin-event vs fat-event tradeoff?
**A:** Thin events (id only) keep payloads small but force lookups and risk consuming stale data after the lookup; fat events are self-contained but bloat the bus and can leak/duplicate data.

**Q [must]:** What is the main risk of event-driven choreography at scale?
**A:** Emergent, hard-to-trace workflows ("event spaghetti") with no single place to see the end-to-end flow; mitigate with distributed tracing, event catalogs, and selective orchestration.

**Q [must]:** How does event-driven architecture improve resilience and coupling?
**A:** Async events decouple producers from consumers temporally and spatially, so a down consumer doesn't fail the producer; the broker buffers, enabling independent scaling and deployment.

**Q [must]:** What is a key downside of asynchronous event-driven systems for UX?
**A:** Eventual consistency and lack of an immediate synchronous response complicate request-reply UX, error reporting, and debugging compared to synchronous calls.

**Q [must]:** How do you trace a request across an event-driven system?
**A:** Propagate a correlation/trace id in message headers across hops (W3C traceparent) and aggregate in a tracing backend (Jaeger/Zipkin/OpenTelemetry) to reconstruct causal flow.

**Q [must]:** What is back-pressure propagation in a multi-stage event pipeline?
**A:** Slowness in a downstream stage must signal upstream to slow production (credit-based flow control or growing lag) so buffers don't overflow; Kafka does this implicitly via lag, reactive systems via demand signaling.

---

## Hard Edge Cases & Gotchas

**Q [curveball]:** You see duplicate side effects despite enabling Kafka idempotent producer. Why?
**A:** Idempotence only dedupes producer retries to Kafka within a producer session/partition—it doesn't dedupe consumer reprocessing or external side effects; you still need consumer-side idempotency.

**Q [curveball]:** Why might exactly-once Kafka Streams still produce duplicates to an external DB sink?
**A:** EOS covers Kafka-to-Kafka; a sink connector/external write isn't in the Kafka transaction, so a crash between commit and external write reprocesses—needs idempotent upserts in the sink.

**Q [curveball]:** A windowed aggregation shows numbers that keep changing after the window "closed." Why?
**A:** Allowed lateness/grace lets late events update an already-emitted result, and updates emit revised aggregates; downstream must handle retractions/updates, not treat the first emission as final.

**Q [curveball]:** After increasing partitions, per-key ordering broke for in-flight keys. Why and fix?
**A:** Hash-mod mapping changed so existing keys may move partitions, interleaving with old-partition history; avoid by over-provisioning partitions initially or using a stable custom partitioner that preserves mappings.

**Q [curveball]:** Consumer lag is zero but downstream data is stale. Possible cause?
**A:** Offsets were committed before processing completed (commit-then-process or auto-commit), so lag looks caught up while actual work lagged or was lost—decouple commit from processing.

**Q [curveball]:** Why can acks=all still lose data?
**A:** If min.insync.replicas=1 (or ISR shrank to 1) acks=all only waits for the leader; that leader can fail before any follower replicates—set min.insync.replicas≥2 to truly require replication.

**Q [curveball]:** A rebalance caused a record to be processed twice. Why?
**A:** A consumer processed records but the partition was revoked/reassigned before its offset commit, so the new owner reprocessed from the last committed offset—at-least-once requires idempotency.

**Q [curveball]:** Why does a single slow partition consumer create unbounded memory growth upstream?
**A:** In a log, the broker buffers via retention so it's bounded there; but in push systems or in-memory stream operators with keyed state on a hot key, unbounded state growth (no TTL) causes OOM.

**Q [curveball]:** Watermark stalls and no windows fire despite incoming data. Likely cause?
**A:** An idle source partition stops advancing event-time, holding the global watermark back (watermark = min across partitions); fix with idle-partition detection/withIdleness to let it advance.

**Q [curveball]:** What happens if two producers use the same transactional.id concurrently?
**A:** The coordinator fences the older one via epoch bump, so its in-flight transaction is aborted and subsequent writes fail with ProducerFenced—only the latest instance can commit.

**Q [curveball]:** Why is "just add more partitions later" a risky plan for ordered keyed topics?
**A:** It permanently rehashes key→partition mapping, breaking per-key ordering at the change boundary and complicating stateful consumers; partition count is effectively a one-way, hard-to-reverse decision.

**Q [curveball]:** How do compacted topics interact with consumers that need full history?
**A:** Compaction discards superseded values, so a late consumer can't reconstruct the full change history—only the latest per key (plus retained tail); use a non-compacted topic if full history matters.

**Q [curveball]:** Why might exactly-once still violate end-to-end if the consumer is non-deterministic?
**A:** EOS guarantees each input is processed once, but if processing has non-deterministic outputs (random, wall-clock, external calls), replays/restores from checkpoint can produce different results—keep processing deterministic.

**Q [curveball]:** What's the subtle risk of `auto.offset.reset=latest` on a brand-new consumer group?
**A:** It skips all existing backlog and starts at the tip, silently dropping unprocessed history—dangerous for a new consumer expected to process everything; use earliest when full processing is required.

**Q [curveball]:** Why can a DLQ become a silent reliability black hole?
**A:** Messages routed to a DLQ are out of the main flow; without alerting, dashboards, and a replay process, failures accumulate unnoticed—monitor DLQ depth and age as first-class SLIs.

**Q [curveball]:** In an outbox with CDC, why can event ordering still differ from intent?
**A:** CDC publishes in commit order, but if outbox rows lack a per-aggregate ordering key/partition, related events can land on different partitions and be consumed out of order—partition by aggregate id.

**Q [curveball]:** When does increasing consumer threads NOT increase throughput?
**A:** When you've hit the partition count ceiling (extra threads idle), when the bottleneck is a downstream sync dependency, or when rebalances from churn negate the gains.
