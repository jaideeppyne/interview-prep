# Gold-Standard Mock Interview — Kafka at 1M Events/sec

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** 1M events/s ingestion, 3 consumer groups, ordering per user_id, partition sizing, EOS boundaries.

---

## 0. Framing & Scope

**Interviewer:** You're building an event platform for a fintech — transaction events, fraud scoring, analytics, and audit. Target **1M events/sec sustained ingestion**. Three consumer groups need different processing. Ordering per `user_id` is required. Design it.

**Candidate:** Before I size partitions, I want to nail the **ordering contract** and **delivery semantics** — those two decisions constrain everything else in Kafka. Let me clarify, estimate, design topics/partitions, walk the three consumer groups, and be explicit about where exactly-once ends.

Clarifiers:

1. **Event schema?** Avro/Protobuf, ~500 bytes average per event (transaction metadata, no PII blobs).
2. **Ordering scope?** **Per `user_id`** — all events for user X must be processed in order by fraud; cross-user ordering irrelevant.
3. **Consumer groups?** **(A) Fraud scoring** — sync-ish, p99 < 200 ms. **(B) Analytics** — batch aggregates, minutes late OK. **(C) Audit ledger** — append-only, no loss, no dupes.
4. **Retention?** 7 days hot in Kafka, then S3 archive. Audit reads from both.
5. **Multi-datacenter?** Single primary DC for now; DR replica async.

**Interviewer:** Per-user ordering, three groups, 1M/sec. Go.

---

## 1. Estimation

**Candidate:**

**Ingestion:**
- **1M events/sec** sustained, **2M/sec** burst (market open).
- Payload: 500 bytes + 200 bytes headers ≈ **700 bytes/event**.
- Ingest bandwidth: `1M × 700B ≈ 700 MB/s ≈ 5.6 Gbps` — well within a 3-broker cluster on 25 Gbps NICs, but I won't run 3 brokers at 1M/sec. More below.

**Storage (7-day retention):**
- `1M × 700B × 86,400 × 7 ≈ 420 TB` raw.
- RF=3: **~1.26 PB** on disk. At $0.02/GB/month (cloud SSD) ≈ **$25K/month** storage — acceptable for fintech.

**Partition count (first-principles):**
- Target: **max 5–10 MB/sec per partition** (Kafka community rule-of-thumb for stable p99 produce latency).
- `1M events × 700B = 700 MB/sec` → `700 / 5 ≈ **140 partitions minimum**`, `700 / 10 = 70`. I'll start at **200 partitions** for headroom.
- **Consumer parallelism:** each consumer in a group processes at most **one partition per thread**. Fraud needs 200 ms p99 at ~500 events/sec/partition → 200 partitions supports 200 parallel fraud workers. Good.

**Key choice:**
- `key = user_id` → all events for a user land on **one partition** → **per-user ordering guaranteed** within a partition. This is the Kafka ordering contract: ordering is per-partition, so the key must encode your ordering scope.

---

## 2. Topic & Partition Design

**Candidate:**

```
Topic: transactions.raw
  Partitions: 200
  Key: user_id (murmur2 hash → partition)
  RF: 3, min.insync.replicas: 2
  retention.ms: 604800000 (7 days)
  compression: zstd (≈ 2× ratio → saves 210 TB)
```

**Why one topic, not three:**
- Three consumer groups reading the **same topic** is Kafka's native fan-out model — each group tracks its own offset per partition. Separate topics per consumer means **triple produce** (1M → 3M writes/sec) for the same data. One topic, three groups.

**Partition sizing rationale:**

| Factor | Calculation | Decision |
|--------|-------------|----------|
| Producer throughput/partition | 700 MB/s ÷ 200 = 3.5 MB/s | ✓ under 5 MB/s cap |
| Events/sec/partition | 1M ÷ 200 = 5K/sec | Manageable for consumer |
| Consumer lag recovery | 200 parallel consumers per group | Reprocess 1h backlog in minutes |
| Rebalance blast radius | 200 partitions / 20 brokers = 10 each | Small rebalance scope |

**Broker count:**
- 1M events/sec with RF=3, 700 MB/s ingest: **20 brokers** (each handles ~50 MB/s write + replication fan-out).
- 3 controllers (KRaft), dedicated — not co-located with heavy data brokers at this scale.

**Hot partition risk:**
- Power law: top 1% of users generate 50% of events. `user_id` hashing helps — hot users spread across partitions **only if user_ids are uniformly distributed**. They are (UUID/snowflake IDs).
- If a single user could generate 100K events/sec (market maker), that **one partition** caps at ~5K/sec → lag. Mitigation: **sub-key partitioning** for outlier users (route to a dedicated high-throughput partition with async aggregation). Edge case, not default.

**Interviewer:** Three consumer groups. Walk me through each and their semantics.

---

## 3. Three Consumer Groups

**Candidate:**

```
                    ┌─── Group A: fraud-scoring (200 consumers)
                    │
transactions.raw ───┼─── Group B: analytics-agg (50 consumers)
  (200 partitions)  │
                    └─── Group C: audit-ledger (100 consumers)
```

### Group A — Fraud Scoring (latency-sensitive, per-user order)

- **Processing:** stateful stream processing (Flink or Kafka Streams). Per-user fraud model requires **strict ordering** — event N must be processed before N+1 for the same user.
- **Parallelism:** 200 consumers = 1:1 with partitions. **Never over-provision consumers beyond partition count** — extras sit idle.
- **State:**rocksdb state store per user (running balance, velocity counters). Checkpointed every 30 s.
- **Latency:** p99 < 200 ms end-to-end (event time → fraud decision). At 5K events/sec/partition and 200 ms budget, each event gets **40 μs average compute** — tight but feasible for a model lookup.
- **Semantics:** **at-least-once** processing + **idempotent sink** (fraud decision keyed by `event_id`, dedup on write). True EOS below.

### Group B — Analytics Aggregation (throughput, delay-tolerant)

- **Processing:** windowed aggregates (1-min tumbling windows, transactions per merchant, volume per region).
- **Parallelism:** 50 consumers — each handles **4 partitions** (200/50). Ordering per user **less critical**; approximate counts OK within a window.
- **Sink:** ClickHouse / BigQuery via batch writes every 30 s.
- **Semantics:** **at-least-once** — duplicate events in a window slightly inflate counts. Mitigation: **dedup by event_id in the sink** (ClickHouse `ReplacingMergeTree`) or idempotent reduce. Analytics tolerates ±0.01% error; dedup gets to exact.
- **Lag acceptable:** up to **5 minutes** — alerts at 2 min.

### Group C — Audit Ledger (no loss, no duplicates)

- **Processing:** append each event to an **immutable audit log** (S3 + index in Postgres).
- **Parallelism:** 100 consumers, 2 partitions each.
- **Semantics:** **exactly-once** — audit is the one group where duplicates are legally unacceptable.
- **Implementation:** Kafka **transactional producer** (idempotent) + **read_committed** consumer isolation for Kafka→Kafka steps; **idempotent sinks** to external stores (`event_id` upsert to Postgres, content-keyed S3 PUT) — external systems are not Kafka transaction participants.

**Interviewer:** Exactly-once. Everyone says it. Where does it actually work and where does it break?

---

## 4. Exactly-Once Semantics (EOS) Boundaries

**Candidate:** I'll be precise because "exactly-once" is the most overclaimed phrase in streaming.

**What Kafka EOS actually guarantees:**
- **Atomic write:** a producer's batch to a topic is written **exactly once** (idempotent producer with `enable.idempotence=true`, PID + sequence numbers).
- **Transactional read-process-write:** a consumer reads from topic A, processes, writes to topic B — all in **one Kafka transaction**. Offsets commit atomically with output. On failure, neither offset nor output is visible.

```
  transactions.raw ──▶ [Flink/Streams app] ──▶ fraud.decisions
                       (transactional)           (EOS within Kafka)
```

**Where EOS works (within Kafka ecosystem):**
- Producer → Kafka topic: **yes** (idempotent producer).
- Kafka → Kafka (read-process-write): **yes** (transactions).
- Kafka → Kafka with Flink checkpointing: **yes** (two-phase checkpoint aligns with Kafka transactions).

**Where EOS breaks (the boundaries I must name):**

| Boundary | Problem | Mitigation |
|----------|---------|------------|
| **Kafka → external DB (Postgres, S3)** | DB is not a Kafka transaction participant | **Idempotent write by event_id** (upsert with unique constraint) — achieves exactly-once *effect*, not true EOS |
| **Kafka → HTTP call (PSP, external API)** | External system has its own idempotency | **Outbox pattern** + idempotency key on the HTTP call (Class 09) |
| **Consumer crash after process, before commit** | Event reprocessed | EOS handles this *within Kafka*; external sinks need idempotent dedup |
| **Cross-topic ordering** | No global order across topics | Design so audit reads from **one topic** with per-user partition ordering |
| **Audit → S3** | S3 PUT is at-least-once | Write to `s3://audit/{event_id}` — key is the dedup. Overwrite is identical. |

**My honest statement for the audit group:**
- **Within Kafka:** true EOS via transactions.
- **Kafka → S3:** exactly-once **effect** via content-addressed keys (`event_id` as object key). A duplicate write overwrites with identical content.
- **Kafka → Postgres audit index:** `INSERT ... ON CONFLICT DO NOTHING` on `event_id`. Duplicate insert is a no-op.

**For fraud group:** I use **at-least-once + idempotent sink** rather than full transactions — the fraud model reprocessing an event is **safe** (same input → same score) and transactions add ~20% latency overhead. Audit gets EOS; fraud gets idempotent-at-least-once. **Different semantics per consumer group is correct engineering.**

**Interviewer:** Partition rebalance. You go from 200 to 300 partitions. What breaks?

---

## 5. Partition Scaling & Rebalance

**Candidate:**

**Adding partitions:**
- **Existing data does NOT redistribute.** Partition 0 stays on broker A. New partitions 200–299 get assigned. **Key→partition mapping changes for new keys only** if I change partition count — actually **`hash(key) mod N` changes for ALL keys when N changes.** This is critical.

**The trap:** going from 200 → 300 partitions **remaps every key**. During transition:
- In-flight events for `user_id=X` might be on old partition 47 and new partition 147.
- **Per-user ordering breaks** during migration.

**Safe expansion procedure:**
1. **Create new topic** `transactions.raw.v2` with 300 partitions.
2. **Dual-write** producers to both topics for a transition window (or use a re-keying job).
3. Consumer groups **reset offsets** on v2 topic after cutover.
4. Decommission v1 after 7-day retention drains.

**Alternatively:** oversize partitions upfront (200 is already sized for 2M/sec burst). **Never change partition count on a topic with ordering requirements** — plan ahead.

**Consumer rebalance (routine):**
- `cooperative-sticky` assignor — revokes minimal partitions per rebalance. A rolling deploy of 200 consumers causes **~1 partition handoff each** — seconds of lag spike, not minutes.
- **Static membership** (`group.instance.id`) — consumer restart doesn't trigger full rebalance. Critical for fraud group's RocksDB state (avoids state rebuild).

---

## 6. Pushback & Failure Modes

### Pushback 1 — "Why not RabbitMQ / Pulsar?"

**Candidate:** At 1M/sec sustained with 3 independent consumer groups and 7-day retention, Kafka's **log-based retention model** is the differentiator:
- RabbitMQ: messages deleted after ack — rebuilding audit from history requires a separate store. At 1M/sec, that's a second write path.
- Pulsar: viable, similar model. I'd pick Kafka because **team expertise + Connect ecosystem + KRaft maturity**. Pulsar's tiered storage is nicer for 420 TB — I'd revisit if storage cost dominates.
- The deciding factor: **replay**. Audit group needs to re-read 7 days of events after a bug. Kafka retention makes that native.

### Pushback 2 — "200 partitions means 200 consumers minimum. That's expensive."

**Candidate:** 200 consumers for fraud is **200 threads/processes**, not 200 machines. A 16-core machine runs ~8 consumer threads (rule: 1 thread per partition, ~2 cores for overhead). 200 partitions / 8 per machine = **25 machines** for fraud. At $500/month = **$12.5K/month** — trivial vs the fraud losses prevented.

Analytics runs 50 consumers (4 partitions each) on **7 machines**. Audit runs 100 on **13 machines**. Total consumer fleet: ~45 machines. Producer+broker fleet: 20 brokers. **~65 machines for 1M events/sec** — I'd validate with a load test but the math is in range.

### Failure: Broker dies

**Candidate:**
1. **RF=3, min ISR=2:** one broker death → writes continue if leader has 1 follower in ISR. **~0 data loss.**
2. **Leader election** for ~10 affected partitions: **~5–10 s** produce latency spike. Producers retry (`retries=Integer.MAX_VALUE`, `acks=all`).
3. **Under-replicated partitions** alert. Rebalance restores RF when broker returns.
4. **If ISR shrinks to 1** (two brokers die): producer with `acks=all` **blocks** — correct behavior. I'd rather stall ingestion than lose audit events.

### Failure: Consumer lag spirals (fraud group)

**Candidate:**
1. **Lag > 60 s:** auto-scale consumers — but capped at **200** (partition count). If all 200 are saturated, the bottleneck is **per-event processing time**, not consumer count.
2. **Mitigation:** shed non-critical enrichment, use **fraud model fast-path** (rules engine) while lag > threshold, backfill with slow model later.
3. **Circuit breaker:** if lag > 5 min, page on-call. Do **not** auto-skip events — ordering would break.

---

## 7. Wrap-Up

**Interviewer:** 60 seconds.

**Candidate:** One topic, **200 partitions**, keyed by `user_id` for per-user ordering. **1M events/sec** at 3.5 MB/s per partition, 20 brokers, RF=3. Three consumer groups fan out natively: **fraud** (200 consumers, at-least-once + idempotent, p99 < 200 ms), **analytics** (50 consumers, delay-tolerant, dedup in sink), **audit** (EOS within Kafka + exactly-once effect to S3 via event_id keys). EOS **stops at the Kafka boundary** — external stores get idempotent writes, and I say that out loud rather than claiming magic. Partition count is **planned once** — changing it breaks ordering. The design optimizes for **replay, ordering, and independent consumer scaling** — the three reasons this is Kafka and not a queue.

**Interviewer:** Strong hire.

---

### Why this reads as STRONG HIRE
- Partition count derived from **MB/sec/partition rule**, not guessed.
- **EOS boundaries** named honestly — Kafka vs external store.
- **Different semantics per consumer group** — not one-size-fits-all.
- Partition expansion trap (`mod N` remapping) — the question that trips seniors.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
