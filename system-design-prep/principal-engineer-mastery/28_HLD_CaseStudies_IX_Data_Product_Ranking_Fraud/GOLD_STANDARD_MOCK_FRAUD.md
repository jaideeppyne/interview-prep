# Gold-Standard Mock Interview — Design Real-Time Fraud Detection

> **Level:** Staff / Principal HLD  
> **Duration:** 45-60 minutes

---

**Interviewer:** Design a fraud detection system for checkout or login.

**Candidate:** Fraud is adversarial, so I need real-time scoring, rules plus ML, human review, feedback loops, and model/rule versioning. The trade-off is catching bad actors without creating too many false positives.

Architecture:

```text
Checkout/Login Event -> Risk API
  -> Feature Fetch
  -> Rules Engine
  -> ML Model
  -> Decision: allow / challenge / block / review
  -> Audit + Case Management + Feedback Loop
```

Latency:
- online decision should fit checkout/login budget, often <100ms p99.
- use online feature store for recent velocity features.

Features:
- account age,
- device fingerprint,
- IP/geo velocity,
- payment instrument history,
- failed attempts,
- graph/link analysis,
- merchant/user risk.

Decisions:
- allow low risk,
- challenge medium risk,
- block high risk,
- send uncertain cases to review.

Feedback:
- chargebacks,
- manual review,
- appeal results,
- confirmed fraud labels,
- model drift monitoring.

**Interviewer:** What if false positives hurt revenue?

**Candidate:** Track false-positive cost and use challenge/review instead of hard block for medium risk. Segment policies by transaction value, user history, and confidence. Fraud systems need business-calibrated thresholds.

**Candidate recap:** The system combines low-latency risk scoring, online features, rules + ML, audit, human review, feedback loops, and false-positive guardrails.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Real-time Risk API.
- Feature fetch.
- Rules + model.
- Decision actions.
- Feedback loop.

Strong-hire signals:
- False-positive cost.
- Adversarial drift.
- Case management and appeals.
- Model/rule version audit.

### Time-Boxed Versions

30-minute version: risk API + features + allow/challenge/block.  
45-minute version: feedback loop and false positives.  
60-minute version: graph features, privacy, model governance, attack adaptation.
