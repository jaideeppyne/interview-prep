# Gold-Standard Mock Interview — Design a Metrics / Monitoring System

> **Level:** Staff / Principal HLD  
> **Duration:** 45-60 minutes

---

**Interviewer:** Design a metrics and monitoring system like Datadog or Prometheus at cloud scale.

**Candidate:** I will focus on metrics, not logs/traces first. The hardest parts are ingestion volume, label cardinality, query efficiency, and alert correctness.

Assumptions:

```text
100K hosts
1K active series/host
1 sample every 10s
=> 10M samples/sec
```

Architecture:

```text
SDK/Agent -> local buffer -> Ingestion Gateway -> Kafka/Pulsar
          -> Series Registry -> TSDB Writer -> Hot TSDB
                                      -> Downsampled Object Storage
Query API -> Query Planner -> TSDB / long-term store
Alert Evaluator -> Notification/Pager
```

Data model:

```text
metric_name + labels -> series_id
sample(series_id, timestamp, value)
```

Cardinality control:
- block unbounded labels,
- enforce per-tenant series quotas,
- aggregate at agent where possible,
- use histograms for latency instead of raw request ids.

Storage:
- append chunks by series/time,
- compress timestamps and values,
- downsample old data,
- shard by tenant + time + series hash.

Alerts:
- alert on SLO burn rate, not raw CPU alone,
- multi-window burn alerts reduce noise,
- route alerts by service ownership.

**Interviewer:** What if a team adds `user_id` as a label?

**Candidate:** The ingestion gateway or agent should reject/quarantine it by cardinality policy. I would expose cardinality dashboards and budgets by tenant/service so the team sees cost and blast radius.

**Candidate recap:** The design handles 10M samples/sec with buffered ingestion, series registry, compressed TSDB chunks, long-term downsampling, cardinality budgets, and SLO-oriented alerting.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Samples/second estimate.
- Series identity from metric + labels.
- Cardinality risk.
- Ingestion buffering.
- Query/alert path.

Strong-hire signals:
- Downsampling/retention tiers.
- Per-tenant quotas.
- Burn-rate alerting.
- Agent-side aggregation and backpressure.

### Time-Boxed Versions

30-minute version: ingestion, TSDB, cardinality.  
45-minute version: add query and alerts.  
60-minute version: add multi-tenant quotas, downsampling, cost, federation, and migration.
