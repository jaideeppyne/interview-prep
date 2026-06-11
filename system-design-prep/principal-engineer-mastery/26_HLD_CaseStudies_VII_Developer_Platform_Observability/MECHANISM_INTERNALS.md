# Mechanism Internals — Observability & Developer Platform

## Metrics Cardinality Math

Series count:

```text
series = metric_names * combinations(label values)
```

If:

```text
http_requests_total{service=100, endpoint=200, status=5, region=10}
=> 100 * 200 * 5 * 10 = 1,000,000 series
```

Add `user_id=10M` and the system breaks.

## Time-Series Storage

Typical layout:

- series id dictionary,
- append-only chunks by time,
- compression via delta-of-delta timestamps and value compression,
- inverted index for labels,
- compaction/downsampling for old data.

Query pain:
- high-cardinality selectors,
- wide time ranges,
- high fanout aggregations.

## Logging Index Strategy

Index:
- service,
- level,
- timestamp,
- environment,
- trace id,
- error code,
- tenant tier if bounded.

Do not index:
- full request bodies,
- arbitrary JSON keys,
- PII,
- raw high-cardinality IDs unless explicitly sampled/controlled.

## Trace Sampling

Head-based sampling:
- cheap,
- decided at request start,
- can miss rare failures.

Tail-based sampling:
- buffers spans,
- decides after status/duration known,
- captures slow/error traces,
- higher memory/latency cost.

Hybrid answer is strongest:
- low default head sample,
- always keep errors and slow traces,
- force sample high-value workflows.

## Feature Flag Evaluation

Data plane should be local:

```text
request -> SDK cache -> evaluate rules -> return variation
```

Control plane:

```text
admin change -> flag store -> event stream -> SDK update
```

Evaluation must be deterministic for percentage rollout:

```text
hash(flag_key + user_key) % 100 < rollout_percentage
```

## CI/CD Safety

Build worker isolation:
- container/VM sandbox,
- no shared writable workspace across tenants,
- scoped secrets,
- artifact signing,
- provenance metadata,
- network egress policy.

Deployment safety:
- canary,
- health checks,
- automated rollback,
- config/schema compatibility checks,
- manual approval for high-risk services.

## Memorize-Cold Cheat Sheet

- Observability systems fail first from cardinality, not just QPS.
- Metrics are aggregates; logs are event detail; traces are causal path.
- Index selectively; archive raw cheaply.
- Feature flags evaluate locally; control plane updates asynchronously.
- CI/CD workers run untrusted code and must be isolated.
