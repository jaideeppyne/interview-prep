# Cost, Security, Migration Checklist

Use this checklist for every HLD mock and any LLD problem that touches real money, user data, concurrency, or persistence.

## Cost / TCO

Ask:

- What is the dominant cost: compute, memory, disk, network egress, model/API calls, people/on-call, or vendor license?
- What grows with QPS?
- What grows with stored data?
- What grows with number of tenants/users?
- What grows with replication factor or retention?
- What is the cheapest acceptable degraded mode?

Say:

```text
The main cost driver is [X]. I would control it by [cache/retention/routing/compression/batching/tiered storage], and I would measure cost per [request/user/successful action].
```

## Security / Privacy

Minimum pass:

- Authn: who is calling?
- Authz: what can they access?
- Tenant/user isolation.
- Data classification.
- Encryption in transit and at rest.
- Secret storage and rotation.
- Audit trail for sensitive actions.
- Abuse/rate limiting.
- Retention and deletion policy.

Principal upgrade:

- Threat model one misuse case.
- Name blast-radius controls.
- Explain what is logged and what must never be logged.
- Define break-glass/admin access.
- Add compliance boundary if payments, health, children, employee, or regulated data exists.

## Migration / Rollout

Minimum safe rollout:

1. Ship dark path.
2. Dual-write or replay through CDC/outbox.
3. Backfill idempotently with checkpoints.
4. Shadow-read and compare.
5. Cut over by cohort/tenant/region.
6. Watch mismatch, latency, error, lag, and cost.
7. Keep rollback path until confidence window ends.
8. Remove old path deliberately.

Say:

```text
I would not big-bang this. I would run the new path in parallel, shadow-compare, gradually shift traffic, and define rollback thresholds before launch.
```

## Red Flags

- "We will just migrate the data."
- "Security can be added later."
- "Active-active" without conflict handling.
- "Exactly once" without idempotency/reconciliation.
- "Use cache" without invalidation and stale-read semantics.
- "Use vendor" without failure/exit plan.
