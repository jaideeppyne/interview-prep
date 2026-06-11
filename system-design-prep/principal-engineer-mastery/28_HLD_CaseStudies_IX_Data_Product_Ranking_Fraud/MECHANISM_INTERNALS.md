# Mechanism Internals — Data Products, Ranking & Fraud

## Training-Serving Skew

Skew occurs when training features differ from online serving features.

Example:

```text
Training uses "total purchases in next 7 days" by accident.
Serving cannot know the future.
Model looks great offline and fails online.
```

Fix:
- point-in-time joins,
- feature registry,
- offline/online feature parity tests,
- backfills with event time,
- freshness monitoring.

## Experiment Bucketing

Stable assignment:

```text
bucket = hash(experiment_id + unit_id) % total_buckets
```

Why include experiment id:
- user can be in treatment for one experiment and control for another,
- assignment remains stable for the same experiment.

## Exposure Logging

Log exposure when the user could be affected, not only when they click.

Fields:

```text
experiment_id, variant, unit_id, timestamp, surface, request_id
```

Without exposure logs, metric denominators are wrong.

## Feature Store Freshness

Track:
- event time,
- processing time,
- feature generation time,
- online write time.

A "fresh" feature must be fresh relative to product SLA, not just successfully computed.

## Fraud Feedback Loop

Fraud systems require:
- decision logs,
- manual review outcomes,
- chargebacks/disputes,
- appeal results,
- model/rule version,
- false positive and false negative monitoring.

Adversaries adapt, so stale models/rules become liabilities.

## Ranking Guardrails

Do not optimize only clicks.

Guardrails:
- hides/reports,
- retention,
- diversity,
- creator/user fairness,
- policy violations,
- latency,
- revenue/customer trust,
- long-term satisfaction.

## Memorize-Cold Cheat Sheet

- Candidate generation narrows; ranking orders.
- Log exposures, not just clicks.
- Stable bucketing uses deterministic hash.
- Point-in-time correctness prevents feature leakage.
- Fraud is adversarial and needs feedback loops.
- Ranking needs guardrails beyond CTR.
