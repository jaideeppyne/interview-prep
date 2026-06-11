# Gold-Standard Mock Interview — Design Food Delivery / DoorDash Dispatch

> **Level:** Staff / Principal HLD  
> **Duration:** 45 minutes

---

**Interviewer:** Design a food delivery platform. Focus on ordering and driver dispatch.

**Candidate:** The hard part is not CRUD for restaurants; it is state coordination among customer, restaurant, driver, payment, and ETA under constantly changing location and prep times.

Core architecture:

```text
Customer App -> Order Service -> Payment
             -> Restaurant Service
             -> Dispatch Service
             -> Driver Location Stream
             -> ETA/Ranking Service
             -> Notification Service
```

Order state:

```text
CREATED -> PAYMENT_AUTHORIZED -> SENT_TO_RESTAURANT -> ACCEPTED
        -> DRIVER_ASSIGNED -> PICKED_UP -> DELIVERED
        -> CANCELLED / RESTAURANT_REJECTED / DRIVER_UNAVAILABLE
```

Driver location:
- drivers send location every few seconds,
- location stream updates a geo index,
- dispatch queries nearby candidates,
- ETA service ranks by pickup ETA, dropoff ETA, prep time alignment, driver capacity, fairness, and acceptance probability.

**Interviewer:** Why not choose nearest driver?

**Candidate:** Nearest can be wrong. A driver 300m away moving away or already carrying an order may be worse than a driver 800m away aligned with prep time. Dispatch is a ranking problem, not a pure distance lookup.

**Interviewer:** What if the assigned driver rejects?

**Candidate:** Assignment has a timeout and status. If rejected or expired, dispatch retries with next candidates. The order remains accepted by restaurant but unassigned. If repeated failures exceed threshold, notify customer/support and optionally cancel with refund/credit policy.

**Candidate recap:** The design uses an order state machine, location stream, geo candidate generation, ETA/ranking dispatch, assignment timeout, and re-dispatch. The principal trade-off is dispatch quality versus latency and fairness.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Order state machine.
- Driver location ingestion and geo index.
- Dispatch is ranked, not nearest-only.
- Assignment timeout and re-dispatch.
- Notifications and customer-visible states.

Strong-hire signals:
- Includes batching, fairness, cancellation, fraud/abuse, and restaurant prep-time uncertainty.
- Separates candidate generation from ranking.
- Handles degraded mode when ETA service is down.

### Time-Boxed Versions

30-minute version: order state + location + dispatch ranking.  
45-minute version: add failure modes and re-dispatch.  
60-minute version: add batching, fraud, fairness, support tooling, and regional scaling.
