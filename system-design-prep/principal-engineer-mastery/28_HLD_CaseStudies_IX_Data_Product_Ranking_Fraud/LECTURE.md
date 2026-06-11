# Class 28 — HLD Case Studies IX: Data Products, Ranking, Experimentation & Fraud

**Track:** HLD  
**Duration:** ~4 hours  
**Level:** Staff / Principal  

Frequently asked prompts covered:

- Design recommendation system.
- Design A/B experimentation platform.
- Design feature store.
- Design fraud/risk detection system.
- Design news/ranking pipeline.

## 0. Session Plan

| Block | Time | System |
|-------|------|--------|
| A | 50 min | Recommendations |
| B | 40 min | Experimentation / A/B testing |
| C | 40 min | Feature store |
| D | 45 min | Fraud / risk detection |
| E | 35 min | Ranking pipeline |
| F | 30 min | Evaluation, privacy, governance |

## A. Recommendation System

### Requirements

- Recommend items/users/videos/products.
- Personalize by user context.
- Support candidate generation and ranking.
- Low latency online serving.
- Offline model/data refresh.

### Architecture

```text
Events -> Stream / Lake -> Feature Jobs -> Feature Store
                            -> Candidate Generation
                            -> Model Training / Evaluation
Online Request -> Candidate Service -> Ranker -> Business Rules -> Response
```

### Candidate Generation vs Ranking

Candidate generation narrows millions of items to hundreds/thousands:
- collaborative filtering,
- embeddings/vector search,
- trending/popular,
- followed graph,
- content-based retrieval.

Ranking scores candidates with richer features and business constraints.

Principal signal: do not run an expensive ranker over the whole catalog.

## B. Experimentation / A/B Platform

### Requirements

- Assign users to experiments.
- Keep assignment stable.
- Collect metrics.
- Avoid overlapping experiment contamination.
- Analyze guardrails and success metrics.

### Assignment

```text
bucket = hash(experiment_id + unit_id) % 10000
variant = allocation_lookup(bucket)
```

Assignment unit matters:
- user,
- device,
- session,
- account,
- marketplace/region.

Use stable bucketing and exposure logging.

## C. Feature Store

### Requirements

- Offline training features.
- Online serving features.
- Point-in-time correctness.
- Freshness and lineage.

Architecture:

```text
Raw Events -> Batch/Stream Feature Jobs
           -> Offline Feature Store (training)
           -> Online Feature Store (serving)
           -> Feature Registry / Metadata / Lineage
```

Hard part: training-serving skew. The feature computed for training must match what online serving would have known at that time.

## D. Fraud / Risk Detection

### Requirements

- Score transactions/events in real time.
- Block, challenge, or allow.
- Support rules + ML.
- Investigate and appeal.
- Adapt to adversaries.

Architecture:

```text
Event -> Risk API -> Feature Fetch -> Rules Engine + Model
      -> Decision: allow / challenge / block / review
      -> Case Management / Audit / Feedback Loop
```

Latency budget may be tight: checkout/login risk scoring often needs <100ms p99.

Principal signal: fraud is adversarial. Monitor drift, false positives, and attack adaptation.

## E. News / Ranking Pipeline

This overlaps feeds but focuses on ranking infrastructure.

Pipeline:

```text
Candidate sources -> Dedup/filter -> Feature hydration -> Ranker
                  -> Diversification/business rules -> Explain/audit -> Serve
```

Concerns:
- freshness,
- personalization,
- diversity,
- abuse/spam,
- policy,
- fairness,
- feedback loops.

## Cross-Cutting Principal Signals

- Separate offline training from online serving.
- Define evaluation metrics before architecture.
- Protect against training-serving skew.
- Log exposures, not only clicks.
- Include guardrail metrics and false-positive cost.
- Enforce privacy and data retention.
- Build rollback for model/rule changes.

## Common Pitfalls

- Ranking the entire corpus online.
- No exposure logging for experiments.
- A/B assignment changes between requests.
- Training with features unavailable at serving time.
- Fraud system with no human review or feedback loop.
- Optimizing clicks without guardrails.

## Practice Exercises

1. Design Netflix/YouTube recommendations.
2. Design A/B testing platform for 100M users.
3. Design feature store for fraud models.
4. Design real-time fraud detection for checkout.
5. Design ranking pipeline for a news feed.

---

## Graded Interview Exercise Addendum

Use this after the practice exercises. Treat it as the deliverable for a timed mock, not as extra reading.

### Timed exercise

45 minutes. Produce the smallest complete answer that preserves the core invariant of this module.

### Expected artifacts

- Scope and non-goals.
- Requirements and constraints.
- Back-of-the-envelope estimate or complexity analysis.
- API, class model, or operation contract.
- Data model and ownership boundaries.
- Architecture or object interaction diagram.
- Bottleneck table.
- Failure-mode table.
- Observability, test, or validation plan.
- Trade-off recap with one explicit alternative rejected.

### Passing criteria

- The main invariant is stated explicitly.
- The design handles the happy path and at least two realistic failures.
- The API/data model/class model is concrete enough to implement.
- The answer has one clear trade-off, not a list of technologies.
- The candidate can cut scope if interrupted.

### Strong-hire criteria

- Quantifies the design or complexity before optimizing.
- Defends a decision under pushback.
- Names migration, rollback, cost, security, or operability where relevant.
- Identifies what changes at 10x scale or stricter correctness.
- Includes a recovery plan for a wrong first answer.

### Red flags

- Starts drawing components before clarifying the invariant.
- Uses a tool, pattern, queue, cache, or consensus without explaining why.
- Ignores failure modes, testing, and observability.
- Gives a memorized answer that does not adapt to the prompt.
- Cannot explain what to cut in a shorter interview.

### Model answer outline

1. One-sentence framing.
2. Requirements and non-goals.
3. Estimate or complexity bound.
4. Core design.
5. Deep dive into the hardest mechanism.
6. Failure/operability plan.
7. Trade-off recap and alternative rejected.
