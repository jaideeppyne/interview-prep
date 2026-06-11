# Gold-Standard Mock Interview — Design A/B Experimentation Platform

> **Level:** Staff / Principal HLD  
> **Duration:** 45 minutes

---

**Interviewer:** Design an A/B testing platform.

**Candidate:** The core invariant is stable assignment and correct measurement. Users must consistently see the same variant, and metrics must be computed over exposed users, not accidental traffic.

Architecture:

```text
Experiment Admin -> Experiment Store -> Assignment Service / SDK
                                      -> Exposure Logger
Events -> Metrics Pipeline -> Analysis Store -> Results UI
```

Assignment:

```text
bucket = hash(experiment_id + unit_id) % 10000
variant = allocation_for_bucket(bucket)
```

Important choices:
- assignment unit: user/account/device/session,
- mutually exclusive layers for overlapping experiments,
- exposure logging when treatment is rendered,
- guardrail metrics.

**Interviewer:** Why not randomize every request?

**Candidate:** It breaks user experience and contaminates measurement. Assignment must be deterministic and stable for the experiment/unit.

**Candidate recap:** The platform needs stable bucketing, exposure logs, metric pipelines, guardrails, and overlap/layer management.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Stable deterministic assignment.
- Exposure logging.
- Metrics pipeline.
- Guardrails.
- Experiment config/versioning.

Strong-hire signals:
- Mutual exclusion/layers.
- Assignment unit trade-offs.
- Sample-ratio mismatch checks.
- Ramp/rollback.

### Time-Boxed Versions

30-minute version: assignment + exposure + metrics.  
45-minute version: layers, guardrails, SRM.  
60-minute version: sequential testing caveats, privacy, experiment governance.
