# ADR-001: Use Kafka for the Order-Events Pipeline

| Field | Value |
|-------|-------|
| **Status** | Accepted |
| **Date** | 2024-03-14 |
| **Deciders** | Payments Platform (Staff), Data Platform (Lead), Fulfillment (Lead), Finance (Sign-off) |
| **Supersedes** | — |
| **Superseded by** | — |

---

## Context

The order platform emits events when orders are created, paid, fulfilled, cancelled, or refunded. Today these events flow through a **single-region RabbitMQ cluster** with per-queue competing consumers.

**Forces at play:**

- **Scale:** ~40k orders/sec peak; ~12k sustained. Event fan-out to **6 independent consumer groups** (fulfillment, fraud, analytics, finance reconciliation, customer-support audit, search indexing). RabbitMQ fan-out requires binding 6 queues per event type — operational overhead grows with each new consumer.
- **Requirements:**
  - Finance: **ordering per `order_id`** for reconciliation; replay capability for audit (last 90 days).
  - Fulfillment: at-least-once delivery acceptable with idempotent consumers; p99 consumer lag < 30s.
  - Analytics: wants **replay** to rebuild warehouse after schema changes.
- **Constraints:**
  - Team has **no dedicated MQ SRE**; Data Platform provides shared infra with 0.2 FTE on-call.
  - 6-week deadline to onboard 2 new consumer teams (fraud, search) without expanding Rabbit ops burden.
  - Multi-region expansion planned in 12 months; events must be consumable in a second region.

**What we know:** RabbitMQ works today at current scale but fan-out + replay are weak fits. Kafka is already operated by Data Platform for analytics ingestion (MSK, 3-AZ, tiered storage enabled).

---

## Decision

**Adopt Apache Kafka (managed MSK) as the canonical order-events backbone**, replacing RabbitMQ for all new order-event producers and consumers. Migrate existing consumers over 8 weeks via a strangler pattern (dual-publish → consumer cutover → decommission Rabbit bindings).

**Key design choices bundled with this decision:**

1. **Topic:** `order.events.v1` — single topic, keyed by `order_id` for partition ordering.
2. **Partition count:** 64 partitions (headroom to ~100k orders/sec per partition at our event size).
3. **Retention:** 90 days (finance audit requirement); tiered storage after 7 days.
4. **Schema:** Avro with Schema Registry; CI contract tests for producers.
5. **Producer SDK:** Paved-road library in the payments repo — idempotent producer, standard headers (`order_id`, `event_type`, `schema_version`).

**Why this option:** Kafka's log model gives **independent consumer groups** (each team reads the full stream at its own offset), **replay** for analytics and finance audit, and **per-partition ordering** on `order_id`. Data Platform already operates MSK — marginal ops cost is lower than expanding Rabbit HA + shovels for cross-region.

---

## Consequences

### Positive

- New consumer teams onboard by **subscribing a consumer group** — no producer changes, no new Rabbit bindings.
- Finance can **replay** the last 90 days for reconciliation audits without a custom archive.
- Ordering per `order_id` is guaranteed within a partition; hot merchants can be isolated via partition-key salting if needed.
- Aligns with planned multi-region (MirrorMaker 2 or cluster linking) — one migration, not two buses.
- Paved-road producer SDK reduces duplicate wiring and enforces schema contracts.

### Negative

- **Ops complexity** for producers: consumers must be **idempotent** (at-least-once delivery); teams that assumed exactly-once on Rabbit need education.
- **Operational learning curve** for teams unfamiliar with Kafka (consumer lag, rebalancing, offset management).
- Kafka is **overkill for task-queue semantics** — misfired events that need per-message ack/visibility-timeout patterns must not use this topic.
- **Migration cost:** 8 weeks dual-publish, reconciliation dashboard, 4 engineer-weeks across payments + data platform.
- Vendor/ops coupling to MSK — mitigated by ADR revisit trigger (see below).

### Follow-ups

- [ ] Ship producer SDK v1 by 2024-04-01.
- [ ] Dual-publish Rabbit + Kafka for 4 weeks; diff job alert on >0.01% event mismatch.
- [ ] Migrate fulfillment → fraud → analytics → finance → support → search (in that order, by risk).
- [ ] Decommission Rabbit `order.*` bindings by 2024-05-15; 30-day soak before cluster teardown.
- [ ] Revisit ADR if MSK cost exceeds $15k/mo or lag SLO breached 3x in a quarter.

---

## Alternatives Considered

### 1. Retain RabbitMQ — expand cluster + add shovels for replay

**Rejected.**

- Fan-out to 6+ queues per event type doesn't scale operationally — each new consumer requires producer-side binding changes.
- **No native replay** — we'd build a custom event archive (S3 + replay job), duplicating what Kafka provides.
- Cross-region requires **shovels/federation** — fragile, not operated by Data Platform today.
- Keeps us on a path where payments team owns more MQ ops than platform differentiators.

### 2. Amazon SQS (+ SNS fan-out)

**Rejected for this use case.**

- SQS is a **task queue** — messages deleted on ack, **no replay** without a separate archive pipeline.
- Ordering only via FIFO queues (300 msg/sec per queue hard limit without batching tricks) — insufficient for 40k/sec with per-`order_id` ordering.
- 6 independent consumers each need their own queue + SNS subscription — workable but **no shared log**, replay is DIY.
- **Good fit** for async job dispatch (email, thumbnail) — we'll continue using SQS there.

### 3. Amazon Kinesis Data Streams

**Considered; not selected.**

- Pros: managed, AWS-native, ordering per partition key.
- Cons: Data Platform doesn't operate Kinesis today (new ops surface); **shard scaling is manual** and less ergonomic than Kafka partition adds; analytics team already standardized on Kafka Connect sinks.
- Marginal benefit over MSK without reducing ops; would fork the event backbone from analytics infra.

### 4. Build an in-house event log (DB table + polling)

**Rejected.**

- 6+ months engineering for retention, compaction, consumer offset tracking, replay API, and multi-region — **opportunity cost** of 2 engineers not building payments differentiation.
- We'd own on-call for a commodity — violates build-vs-buy policy (see platform strategy doc).
- NIH risk; no replay/ordering advantage over Kafka at our scale.

### 5. Kafka — self-hosted on EC2 (not MSK)

**Rejected.**

- Data Platform quoted **0.6 FTE** on-call for self-hosted vs. **0.15 FTE** for MSK at our volume.
- MSK provides managed patching, broker replacement, and tiered storage integration.
- TCO crossover favors MSK until >$50k/mo broker cost — revisit if billing exceeds that.

---

## Dissent / Notes

- **Fulfillment (Lead):** Noted concern about consumer rebalancing during deploys. Mitigation: static membership + cooperative-sticky assignor; deploy runbook added.
- **Data Platform:** Accepted with condition that payments uses paved-road SDK — no bespoke producers.

---

## References

- RFC-042: Order Events Backbone (2024-02-28)
- POC: Kafka vs Rabbit fan-out latency benchmark (p99 publish 4ms vs 6ms — within noise)
- Finance reconciliation SLO: 5-minute window, 90-day audit retention