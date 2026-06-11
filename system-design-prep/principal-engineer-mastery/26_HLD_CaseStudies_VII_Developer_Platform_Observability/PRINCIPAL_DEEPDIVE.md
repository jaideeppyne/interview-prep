# Principal Deep-Dive VII — Developer Platform & Observability

## The 60-Second Whiteboard Script

For observability and platform systems, I split data plane from control plane. Ingestion must survive bursts and apply backpressure. Query/control paths must protect the system from cardinality, expensive scans, unsafe config changes, and untrusted build workloads. The principal-level theme is blast-radius control.

## Killer Follow-Up Questions

**Q: What breaks metrics systems first?**  
A: Cardinality. A few unbounded labels can create millions or billions of series.

**Q: Why not index every log field?**  
A: Cost and ingestion/query pressure explode. Index bounded fields and archive raw logs cheaply.

**Q: Why should feature flag evaluation be local?**  
A: A central network call on every request adds latency and makes the flag service a global dependency. SDK cache gives low latency and degraded-mode behavior.

**Q: Why is CI/CD a security problem?**  
A: Build workers execute untrusted code with potential access to secrets and artifacts. Isolation, scoped secrets, provenance, and audit are mandatory.

## L5 vs L7 Deltas

| Area | L5 | L7 |
|------|----|----|
| Metrics | store samples | cardinality budgets, downsampling, alert burn rates |
| Logging | send to Elasticsearch | parse/redact/index selectively/archive raw |
| Tracing | add trace ids | tail sampling, span model, log/metric correlation |
| Feature flags | DB lookup | local SDK evaluation with streaming updates |
| CI/CD | run jobs | sandbox untrusted code, artifact provenance, rollback |

## Instant Red Flags

- Metric labels include user id.
- Feature flag service is called synchronously for every request.
- Logs contain raw PII/payment data.
- Build workers share mutable state or broad secrets.
- No audit trail for config or deploy changes.

## Memorize-Cold Cheat Sheet

- Metrics: low-cardinality aggregates.
- Logs: searchable event detail with redaction.
- Traces: causal path across services.
- Feature flags: local deterministic evaluation.
- CI/CD: isolation, provenance, rollback.
