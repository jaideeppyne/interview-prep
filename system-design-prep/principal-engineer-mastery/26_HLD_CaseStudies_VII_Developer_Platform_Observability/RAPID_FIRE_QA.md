# Rapid-Fire Q&A — Developer Platform & Observability

## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

## Metrics

**Q [must]:** What is the core identity of a time series?  
**A:** Metric name plus normalized label set.

**Q [must]:** What breaks metrics systems first?  
**A:** Unbounded cardinality from labels like user id, request id, raw URL, or document id.

**Q [deep]:** How do you store old metrics cheaply?  
**A:** Downsample and compact older chunks to long-term object storage with lower resolution.

## Logging

**Q [must]:** Why not index every log field?  
**A:** Cost and cardinality explode. Index bounded fields and archive raw logs cheaply.

**Q [curveball]:** Logs contain PII. What now?  
**A:** Redact at agent/parser, block sensitive fields, restrict access, audit queries, and define retention/deletion.

## Tracing

**Q [must]:** What fields define a span?  
**A:** Trace id, span id, parent id, service, operation, start/end/duration, status, tags.

**Q [deep]:** Why use tail sampling?  
**A:** It samples after outcome is known, preserving slow/error traces that head sampling may miss.

## Feature Flags

**Q [must]:** Should services call the flag service on every request?  
**A:** No. SDKs evaluate locally from cached config; control plane streams/publishes updates.

**Q [deep]:** How is percentage rollout stable?  
**A:** Hash flag key plus user key into buckets and compare against rollout percentage.

## CI/CD

**Q [must]:** Why are build workers security-sensitive?  
**A:** They execute untrusted code and may access secrets/artifacts, so they need sandboxing and scoped credentials.

**Q [curveball]:** How do you handle flaky tests?  
**A:** Track flake rate, retry for classification, quarantine with owner/deadline, and do not silently hide failures.
