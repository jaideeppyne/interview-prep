# Principal Deep-Dive IX — Data Products, Ranking & Fraud

## The 60-Second Whiteboard Script

For data-product systems, I start with the decision being made: rank, recommend, assign experiment, or block fraud. Then I split offline pipelines from online serving, define evaluation metrics and guardrails, and make training-serving consistency explicit.

## Killer Follow-Up Questions

**Q: Why not rank all items online?**  
A: Too expensive. Use candidate generation to reduce corpus, then rank a smaller candidate set.

**Q: Why log exposures?**  
A: Without exposure logs, you do not know who actually saw the experiment/treatment, so metrics and attribution are wrong.

**Q: What is point-in-time correctness?**  
A: Training features must only use data that would have been available at the prediction time.

**Q: What makes fraud different from normal ranking?**  
A: Fraud is adversarial; attackers adapt. You need rules, ML, review, feedback loops, drift monitoring, and appeal handling.

## L5 vs L7 Deltas

| Area | L5 | L7 |
|------|----|----|
| Recommendations | ML model | candidate gen + ranker + features + eval |
| Experiments | random split | stable bucketing, exposure logs, guardrails |
| Feature store | store features | online/offline parity, lineage, freshness |
| Fraud | block risky events | false positives, review, feedback loop, adversarial drift |
| Ranking | sort by score | diversity, policy, guardrails, explainability |

## Instant Red Flags

- No offline/online split.
- No exposure logging.
- CTR-only optimization.
- Training features leak future data.
- No false-positive cost in fraud.
- No rollback for model/rule changes.

## Memorize-Cold Cheat Sheet

- Candidate generation then ranking.
- Stable experiment assignment.
- Exposure logs are the denominator.
- Point-in-time joins prevent leakage.
- Fraud needs human review and adversarial monitoring.
- Model changes need rollout/rollback just like code.
