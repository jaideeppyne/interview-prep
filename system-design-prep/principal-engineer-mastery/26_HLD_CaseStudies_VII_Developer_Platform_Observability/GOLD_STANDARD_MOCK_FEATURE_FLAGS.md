# Gold-Standard Mock Interview — Design Feature Flags / Dynamic Config

> **Level:** Staff / Principal HLD  
> **Duration:** 45 minutes

---

**Interviewer:** Design a feature flag platform like LaunchDarkly.

**Candidate:** The main principle is that flag evaluation must not add a network dependency to every request. Control plane manages flag changes; data plane evaluates locally in SDKs.

Architecture:

```text
Admin UI -> API -> Flag Store -> Audit Log
                    -> Change Stream -> SDK Relay/Streaming
Service Request -> Local SDK Cache -> Deterministic Evaluation
```

Flag model:

```text
flag_key
variations
rules
percentage_rollout
targets
prerequisites
version
updated_by
```

Percentage rollout:

```text
hash(flag_key + user_key) % 100 < rollout_percentage
```

This keeps users stable across requests.

Failure mode:
- If control plane is down, SDK uses last known good config.
- If flag is a kill switch, define fail-safe behavior explicitly.
- Every change is audited and versioned.

**Interviewer:** How fast can kill switch propagate?

**Candidate:** Use streaming or pub/sub to SDK relays for seconds-level propagation. For extreme cases, services can poll more aggressively for critical kill-switch flags, but I would not put the control plane synchronously on request path.

**Candidate recap:** Control plane changes flags; SDK caches and evaluates locally. The design gives low latency, deterministic rollout, audit, versioning, and safe degraded behavior.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Local SDK evaluation.
- Control plane / data plane split.
- Deterministic percentage rollout.
- Audit/versioning.
- Last-known-good behavior.

Strong-hire signals:
- Kill switch propagation strategy.
- Tenant/project environments.
- Rule evaluation cost and caching.
- Safe defaults by flag type.

### Time-Boxed Versions

30-minute version: control/data plane, SDK cache, deterministic rollout.  
45-minute version: audit, versioning, failure modes.  
60-minute version: multi-tenant isolation, approvals, flag debt cleanup, experimentation integration.
