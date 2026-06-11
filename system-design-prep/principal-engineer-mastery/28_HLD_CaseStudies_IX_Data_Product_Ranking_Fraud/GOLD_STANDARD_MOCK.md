# Gold-Standard Mock Interview — Design a Recommendation System

> **Level:** Staff / Principal HLD  
> **Duration:** 45-60 minutes

---

**Interviewer:** Design a recommendation system for videos or products.

**Candidate:** I will split this into offline data/model pipelines and online serving. Online should not score the entire corpus. It should generate candidates, hydrate features, rank, apply business rules, and return results.

Architecture:

```text
Events -> Stream/Lake -> Feature Jobs -> Feature Store
                           -> Candidate Indexes
                           -> Model Training/Eval
Request -> Candidate Service -> Feature Hydration -> Ranker -> Rules/Diversity -> Response
```

Candidate sources:
- similar users/items,
- embeddings/vector retrieval,
- trending,
- subscriptions/follow graph,
- editorial/business campaigns.

Ranking:
- model scores candidates,
- apply freshness/diversity/policy filters,
- log impressions/exposures.

Evaluation:
- offline: recall@K, NDCG, calibration,
- online: CTR/watch time/conversion plus guardrails,
- guardrails: hides, reports, latency, diversity, long-term retention.

**Interviewer:** What if the model improves clicks but increases reports?

**Candidate:** That should fail guardrails. Principal-level ranking optimizes product health, not one metric. Roll out through experiment platform, monitor reports/hides/diversity, and rollback model version if guardrails regress.

**Candidate recap:** The design uses candidate generation, ranking, feature store, offline/online evaluation, exposure logging, guardrails, and model rollout/rollback.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Candidate generation before ranking.
- Offline pipeline and online serving split.
- Feature store or feature hydration.
- Evaluation metrics.
- Exposure/impression logging.

Strong-hire signals:
- Guardrails beyond CTR.
- Model rollout/rollback.
- Training-serving skew awareness.
- Privacy/data retention controls.

### Time-Boxed Versions

30-minute version: candidate gen + ranker + logging.  
45-minute version: add feature store, eval, guardrails.  
60-minute version: add model lifecycle, cold start, privacy, experimentation.
