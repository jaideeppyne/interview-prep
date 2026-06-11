# Mechanism Internals — Reliability, Observability, Scale & Security

## Why This Matters In The Room

Principal-level reliability answers must go past "add monitoring" and "use multi-region." You need to show the math, alert mechanics, incident operating model, and security controls that turn a diagram into an operable production system.

## SLO Math

### Availability budget

For an SLO of `99.9%` monthly availability:

```text
Monthly minutes = 30 * 24 * 60 = 43,200
Allowed bad minutes = 43,200 * (1 - 0.999) = 43.2 minutes
```

For `99.99%`, allowed bad time is `4.32 minutes/month`.

Principal signal: say the budget in minutes. "Four nines" sounds abstract; "4.3 minutes/month" forces a real operating decision.

### Error-budget burn rate

If a service has a `99.9%` SLO, the allowed error rate is `0.1%`.

```text
burn_rate = observed_error_rate / allowed_error_rate
```

If observed error rate is `2%`:

```text
burn_rate = 2.0 / 0.1 = 20x
```

At 20x, one month of error budget is consumed in:

```text
30 days / 20 = 1.5 days
```

## Multi-Window Burn-Rate Alerts

Use at least two alert classes:

| Alert | Window pair | Example threshold | Meaning |
|-------|-------------|-------------------|---------|
| Page | 5 min + 1 hour | both > 14x | Fast severe burn; wake someone |
| Ticket | 30 min + 6 hours | both > 6x | Slow sustained burn; investigate during work |
| Review | 2 hours + 1 day | both > 3x | Chronic reliability issue |

Why two windows:
- Short window catches fast incidents.
- Long window suppresses brief spikes and noisy pages.

## Latency SLOs

Do not alert on averages. Use percentiles and request classes.

| Metric | Bad answer | Better answer |
|--------|------------|---------------|
| API latency | avg < 200ms | p50/p95/p99 by endpoint and region |
| Queue delay | consumer lag | age of oldest unprocessed message |
| Batch freshness | job succeeded | data freshness lag and missed deadline count |
| Dependency health | DB up | error rate, saturation, latency, failover state |

## Observability Cardinality

High-cardinality labels can break metrics systems.

Safe labels:
- service
- endpoint route template
- status class
- region
- dependency
- tenant tier

Dangerous labels:
- user id
- request id
- raw URL
- document id
- order id
- arbitrary exception message

Principal answer: use metrics for bounded dimensions, traces/logs for per-request detail, and sampling/redaction for sensitive fields.

## Tracing Internals

A trace needs:
- stable trace id propagated across services,
- span id per operation,
- parent-child relationships,
- start/end timestamp,
- status/error tags,
- baggage only for tiny safe context.

Failure mode: sampling can hide rare tail-latency paths. Fix with tail-based sampling for errors, slow requests, and high-value transactions.

## Incident Timeline Mechanics

Strong incident command loop:

1. Declare severity and incident commander.
2. State customer impact in one sentence.
3. Freeze unrelated deploys if blast radius is unclear.
4. Assign roles: commander, comms, scribe, diagnostics, mitigation.
5. Prefer mitigation over root cause during active impact.
6. Keep a timestamped log.
7. Close only after impact is resolved and rollback/forward path is understood.
8. Run blameless review with action items that change systems, not just vigilance.

## Action Item Quality Bar

Weak:
- "Be more careful."
- "Add more monitoring."
- "Update docs."

Strong:
- "Add burn-rate page on 5m/1h 14x for checkout 5xx by region."
- "Make migration job idempotent and add duplicate-key contract test."
- "Block deploy if schema version skew exceeds 1 version."
- "Add circuit breaker with max 30s open interval and dashboard panel."

## Multi-Region Trade-Offs

| Mode | RTO | RPO | Complexity | Use when |
|------|-----|-----|------------|----------|
| Backup/restore | Hours | Minutes-hours | Low | Low-criticality systems |
| Active-passive | Minutes | Seconds-minutes | Medium | Many SaaS apps |
| Active-active eventually consistent | Seconds-minutes | Usually low but conflict-prone | High | User-facing global apps with mergeable state |
| Active-active strongly consistent | Seconds | Near-zero | Very high + latency cost | Ledger, inventory, correctness-critical state |

Do not say "active-active" without naming conflict resolution, data ownership, routing, and failover semantics.

## Security Mechanism Checklist

For any system design, cover:

- Authentication: who is the caller?
- Authorization: what can they access?
- Data classification: public, internal, confidential, regulated.
- Encryption: in transit and at rest.
- Secret management: rotation and least privilege.
- Abuse: rate limits, bot detection, WAF, fraud checks.
- Audit: who changed what, when, and why.
- Deletion/retention: GDPR/CCPA-like requests if user data exists.
- Dependency risk: third-party SDK/API failure and compromise.

## Threat Modeling Fast Path

Use this 90-second STRIDE-like pass:

| Threat | Question |
|--------|----------|
| Spoofing | Can callers impersonate another user/service? |
| Tampering | Can request or stored state be modified undetected? |
| Repudiation | Can an actor deny a critical action? |
| Information disclosure | Can private data leak through logs, APIs, caches, or analytics? |
| Denial of service | Can one tenant/user exhaust shared resources? |
| Elevation of privilege | Can a low-privilege actor perform privileged actions? |

## Memorize-Cold Cheat Sheet

- `99.9%` monthly budget is about `43 minutes`.
- `99.99%` monthly budget is about `4.3 minutes`.
- Burn rate = observed error rate / allowed error rate.
- Page on fast + sustained burn, not one noisy spike.
- Metrics need bounded labels; traces/logs carry high-cardinality detail.
- Incident action items must change systems.
- Multi-region without conflict/failover semantics is hand-waving.
- Security answer must include authn, authz, data classification, audit, abuse, and retention.
