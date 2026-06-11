# Interview Self-Assessment Scorecard

Use this after every timed mock. Score harshly. A principal-level answer with a great diagram but no trade-off defense is not a strong answer.

| Dimension | 0 | 1 | 2 | 3 |
|-----------|---|---|---|---|
| Framing | No scope | Some requirements | Clear scope/non-goals | Drives ambiguity and confirms assumptions |
| Estimation / complexity | None | Hand-wavy | Reasonable numbers | Numbers change design decisions |
| API / class contract | Missing | Vague | Concrete | Handles errors, idempotency, and extension |
| Data model / ownership | Missing | Generic DB choice | Clear schema/objects | Names invariants, partitions, and ownership |
| Core design | Box list | Plausible flow | Coherent architecture | Minimal design tied to bottlenecks |
| Trade-off defense | None | Generic pros/cons | Specific choice | Defends under pushback with reversal criteria |
| Failure modes | None | One failure | Multiple realistic failures | Mitigation, replay, reconciliation, and degraded mode |
| Operability | "Add monitoring" | Some metrics | SLOs/dashboards/alerts | Burn-rate, runbook, incident/rollback plan |
| Security / privacy | Missing | Mentions auth | Concrete controls | Threat model, audit, abuse, retention |
| Cost / migration | Missing | Mentions cost | Rough cost/rollout | TCO, migration stages, rollback thresholds |
| Communication | Rambling | Understandable | Structured | Time-boxed, concise, adapts to interviewer |
| Recovery | Cannot recover | Minor correction | Repairs shallow answer | Names invariant and re-anchors design cleanly |

## Interpretation

| Total | Meaning |
|-------|---------|
| 0-15 | Not ready for this prompt. Re-read lecture and do flawed-answer drills. |
| 16-25 | Senior-level partial answer. Needs sharper trade-offs and failure handling. |
| 26-32 | Solid senior/staff answer. Practice pushback and time-boxing. |
| 33-40 | Staff-ready. Add cost/security/migration polish. |
| 41-48 | Principal-caliber for this prompt. Keep answer concise under pressure. |

## Required Reflection

After scoring, write:

1. The first moment the answer became vague.
2. The highest-risk invariant.
3. The trade-off you defended.
4. The failure mode you missed.
5. The sentence you will use next time to recover.

## Strong Recovery Sentence

```text
Let me tighten that. The invariant is [X]. My design preserves it by [Y]. The trade-off is [Z], and I would know it is working by watching [metric].
```
