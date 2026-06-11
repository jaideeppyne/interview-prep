# Rapid-Fire Q&A — Data Products, Ranking & Fraud

## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

## Recommendations / Ranking

**Q [must]:** Why candidate generation before ranking?  
**A:** Ranking the whole corpus online is too expensive; candidate generation narrows to hundreds/thousands first.

**Q [must]:** What should recommendations log?  
**A:** Impressions/exposures, candidates, scores/model version, user context, clicks/conversions, and guardrail events.

**Q [deep]:** What are ranking guardrails?  
**A:** Metrics like hides, reports, diversity, latency, retention, fairness, and policy violations that prevent optimizing only CTR.

## Experimentation

**Q [must]:** How do you assign users to variants?  
**A:** Deterministic hash of experiment id plus assignment unit into buckets.

**Q [must]:** Why exposure logs?  
**A:** They define who actually saw treatment and form the correct denominator for metrics.

**Q [curveball]:** Why not randomize every request?  
**A:** It breaks user consistency and contaminates measurement.

## Feature Store

**Q [must]:** What is training-serving skew?  
**A:** Training features differ from online-serving features, so offline performance does not match production.

**Q [deep]:** What is point-in-time correctness?  
**A:** Training data only uses information available at the prediction time.

## Fraud

**Q [must]:** Why is fraud different from normal classification?  
**A:** It is adversarial; attackers adapt, so you need feedback loops, drift monitoring, and human review.

**Q [deep]:** What is the false-positive trade-off?  
**A:** Blocking good users hurts revenue/trust, so use allow/challenge/block/review based on confidence and value.

**Q [curveball]:** Model says high risk but VIP user.  
**A:** Use policy tiers, step-up challenge, review path, and audit; do not silently bypass all controls.
