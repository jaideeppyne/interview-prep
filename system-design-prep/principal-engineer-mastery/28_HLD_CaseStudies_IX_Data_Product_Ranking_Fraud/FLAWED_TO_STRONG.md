# Flawed to Strong — Data Products, Ranking & Fraud

Use these drills after reading the mocks. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: Rank the full catalog online

**Weak answer:**

> Run the ML model over every item and return the best ones.

**Why it fails:**

Corpus is 10M–1B items; sub-100 ms serving budget cannot score everything with rich features.

**Interviewer pushback:**

> You have 50 ms — how many items does the ranker actually touch?

**Strong repair:**

**Candidate generation** narrows to hundreds/thousands (embeddings, CF, trending, graph); hydrate features from online store; **rank** small set; apply business rules and diversity; log impressions.

**One-sentence lesson:**

Recommendation is retrieve-then-rank — the ranker's job is precision on a funnel, not search over the universe.

## Drill 2: A/B test without exposure logs

**Weak answer:**

> Split users 50/50 randomly and compare click rates.

**Why it fails:**

Without **exposure logs**, you don't know who saw the treatment — clicks from non-exposed users poison metrics; attribution is wrong.

**Interviewer pushback:**

> Variant B loaded slowly — half the "B" users never saw it. Your click rate?

**Strong repair:**

Stable deterministic bucketing `hash(experiment_id + unit_id)`; log **exposure at render/decision time**; compute metrics over exposed units only; monitor **SRM** (sample ratio mismatch).

**One-sentence lesson:**

Experiments measure exposed populations — assignment without exposure logging is fiction.

## Drill 3: Fraud as train-once static model

**Weak answer:**

> Train a model offline, deploy threshold 0.9, block above it.

**Why it fails:**

Fraud is adversarial; false positives cost revenue; attack patterns drift; no feedback loop means silent degradation.

**Interviewer pushback:**

> Chargeback rate drops but legitimate checkout declines rise 40% — what broke?

**Strong repair:**

Rules + model ensemble; actions **allow/challenge/block/review**; decision audit trail; human review feedback retrains; drift monitoring; calibrated thresholds per segment; rollback path for model version.

**One-sentence lesson:**

Fraud systems are living loops — precision/recall trade-offs need monitoring, not a frozen cutoff.

## Drill 4: Training-serving skew

**Weak answer:**

> Use the same feature names in training and serving — we're consistent.

**Why it fails:**

Training may use future data, different aggregation windows, or batch joins unavailable at request time — **training-serving skew** silently degrades production.

**Interviewer pushback:**

> Feature `user_7d_clicks` in training includes today's clicks for yesterday's label row. Online?

**Strong repair:**

**Point-in-time correct** feature joins offline; feature store serves the same computation logic online; version features; monitor offline/online distribution divergence.

**One-sentence lesson:**

Feature parity means same computation at the same logical time — not the same column name.

## Drill 5: Unstable experiment assignment

**Weak answer:**

> Randomize on each request — fair distribution.

**Why it fails:**

User sees variant A Monday, B Tuesday — contaminated experience, invalid stats, broken product behavior.

**Interviewer pushback:**

> User clears cookies — new assignment. Acceptable?

**Strong repair:**

Stable bucketing on durable **unit_id** (account > device); document assignment unit; handle anonymous→logged-in merge policy; never re-randomize mid-experiment.

**One-sentence lesson:**

Experiment validity requires stable assignment — random per request is noise, not science.

## Drill 6: Optimize CTR without guardrails

**Weak answer:**

> Ship the model with highest click-through rate in offline eval.

**Why it fails:**

Clickbait, filter bubbles, and policy violations win on CTR while harming retention, reports, and diversity — the experimentation mock's guardrail lesson.

**Interviewer pushback:**

> Model boosts CTR 8% but hide-rate doubles — ship it?

**Strong repair:**

Define **guardrail metrics** upfront (hides, reports, latency, diversity, retention); ship via experiment platform; auto-rollback on guardrail regression; ranking optimizes product health, not one proxy.

**One-sentence lesson:**

A ranking launch is a controlled experiment with guardrails — single-metric heroics are a regression waiting to happen.

## Drill 7: Feature store without offline/online split

**Weak answer:**

> One Postgres table serves both training exports and online API.

**Why it fails:**

Batch training needs historical snapshots; online serving needs low-latency fresh values — conflicting access patterns and freshness requirements.

**Interviewer pushback:**

> Data scientist wants 2-year history; serving wants <10 ms — one table?

**Strong repair:**

**Offline store** (warehouse/lake) for training with point-in-time joins; **online store** (Redis/Dynamo) for low-latency serving; registry tracks definitions, lineage, freshness SLA.

**One-sentence lesson:**

Feature stores exist because training and serving are different systems with a shared contract.

## Drill 8: Block-all-high-risk checkout

**Weak answer:**

> Block any transaction the model scores above 0.7.

**Why it fails:**

False positives block good customers; adversaries probe threshold; no challenge path leaves money on the table.

**Interviewer pushback:**

> VIP customer travels abroad, model flags 0.75 — hard block?

**Strong repair:**

Tiered actions: allow / step-up auth (3DS, OTP) / review queue / block; rules override for VIP segments; explainable reason codes; latency budget <100 ms p99 on hot path.

**One-sentence lesson:**

Fraud decisions are graded responses with human appeal — binary block-everything maximizes false positives.