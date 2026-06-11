# Class 26 — HLD Case Studies VII: Developer Platform, Observability & Control Planes

**Track:** HLD  
**Duration:** ~4 hours  
**Level:** Staff / Principal  

Frequently asked prompts covered:

- Design metrics/monitoring system.
- Design centralized logging.
- Design distributed tracing.
- Design feature flag / dynamic configuration platform.
- Design CI/CD or build pipeline.

## 0. Session Plan

| Block | Time | System |
|-------|------|--------|
| A | 45 min | Metrics / monitoring |
| B | 40 min | Logging platform |
| C | 40 min | Distributed tracing |
| D | 45 min | Feature flags / config |
| E | 45 min | CI/CD build pipeline |
| F | 25 min | Cross-cutting scale and safety |

## A. Metrics / Monitoring System

### Requirements

- Ingest counters, gauges, histograms from services.
- Query dashboards and alerts.
- Support labels/tags.
- Downsample and retain.
- Page on SLO burn.

### Estimation

```text
100K hosts
1K time series/host
1 sample/10 sec
=> 10M samples/sec
```

Cardinality is the killer, not raw samples alone.

### Architecture

```text
Agents / SDKs
  -> local buffer
  -> ingestion gateway
  -> stream / queue
  -> time-series writer
  -> hot TSDB + long-term object storage
  -> query engine
  -> alert evaluator
```

### Data Model

```text
metric_name + sorted labels -> series_id
timestamp -> value/histogram bucket
```

Principal signal: restrict high-cardinality labels. `user_id`, `request_id`, and raw URL explode series count.

## B. Centralized Logging

### Requirements

- Collect application logs.
- Search by service, time, level, trace id.
- Retain hot/cold tiers.
- Redact sensitive fields.

### Architecture

```text
App -> log agent -> ingest -> parser/redactor -> indexer -> hot search store
                                      -> object storage archive
```

Trade-off:
- Full-text indexing everything is expensive.
- Index useful fields; store raw logs cheaply in object storage.

## C. Distributed Tracing

### Requirements

- Trace a request across services.
- Sample intelligently.
- Correlate with logs/metrics.
- Find tail-latency and dependency issues.

### Trace Model

```text
trace_id
span_id
parent_span_id
service
operation
start_time
duration
status
tags
```

Sampling:
- head-based is cheap but can miss rare slow/error traces,
- tail-based sees outcome before deciding and captures errors/tail latency,
- always sample critical transactions.

## D. Feature Flag / Dynamic Configuration

### Requirements

- Create flags with targeting rules.
- Evaluate flags at low latency.
- Support percentage rollout, kill switch, audit.
- Avoid taking production down if control plane fails.

### Architecture

```text
Admin UI -> Flag Control Plane -> Flag Store -> Publish/Subscribe
                                             -> SDK cache in services
Request -> local SDK evaluation
```

Do not call central flag service on every request. SDKs should evaluate locally using cached rules.

Consistency:
- Control plane can be eventually consistent.
- Kill switches need fast propagation.
- SDK should fail closed or open depending on flag type.

## E. CI/CD Build Pipeline

### Requirements

- Trigger builds on commits.
- Run tests.
- Build artifacts.
- Deploy with approvals/rollbacks.
- Isolate untrusted build code.

### Architecture

```text
Git webhook -> Scheduler -> Build Queue -> Worker Pool
             -> Artifact Store
             -> Test Results DB
             -> Deployment Orchestrator
```

Hard parts:
- multi-tenant isolation,
- cache correctness,
- flaky tests,
- secret handling,
- artifact provenance,
- rollback.

## Cross-Cutting Principal Signals

- Cardinality control is central to observability systems.
- Ingestion and query paths scale differently.
- Use backpressure and sampling before dropping control-plane health.
- Control planes should not sit on every data-plane request.
- Audit every config/flag/deploy change.
- Build systems must isolate untrusted code and secrets.

## Common Pitfalls

- Indexing every log field.
- Allowing user_id/request_id as metric labels.
- Calling feature flag service synchronously on every request.
- No audit trail for config changes.
- No build sandboxing.
- No tail-based trace sampling for rare slow/error requests.

## Practice Exercises

1. Design a metrics system for 10M samples/sec.
2. Design centralized logging for 5 TB/day.
3. Design distributed tracing with tail sampling.
4. Design LaunchDarkly-like feature flags.
5. Design CI/CD pipeline for 10K engineers.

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
