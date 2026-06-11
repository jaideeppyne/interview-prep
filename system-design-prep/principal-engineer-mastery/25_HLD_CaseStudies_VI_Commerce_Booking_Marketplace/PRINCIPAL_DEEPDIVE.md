# Principal Deep-Dive VI — Commerce, Booking & Marketplace

## The 60-Second Whiteboard Script

For commerce/booking systems, I split the design into two planes: a high-QPS eventually consistent discovery plane and a correctness-critical transaction plane. Search, browse, and recommendations can tolerate stale data. Checkout, inventory holds, payment, and booking confirmation cannot. I will define the inventory/order invariant first, then design state machines, idempotency, reconciliation, and observability around it.

## Killer Follow-Up Questions & Model Answers

**Q: Why not just decrement inventory after payment succeeds?**  
A: Because payment takes time and buyers race. I need a short-lived inventory reservation before payment authorization. Confirmation moves reserved to sold; expiry releases the reservation.

**Q: Is the cart strongly consistent?**  
A: Usually no. Cart is convenience state. Checkout revalidates inventory, price, eligibility, and shipping. Order state is the source of truth.

**Q: How do you prevent coupon oversubscription?**  
A: Atomic redemption using a coupon budget row/partition, idempotency per user/promo, and async reconciliation. For flash promos, pre-shard coupon tokens or use a reservation queue.

**Q: What if the supplier confirms after payment times out?**  
A: Keep a `PENDING_UNKNOWN` state, poll/reconcile with supplier and PSP, and use idempotency keys so retries do not create duplicate bookings or charges.

**Q: Why not nearest-driver dispatch?**  
A: Nearest is not necessarily best. Dispatch should rank by ETA to pickup/dropoff, prep readiness, driver capacity, fairness, acceptance probability, and batching.

## Interviewer Pushback → Your Defense

**Pushback:** "This is too many services."  
**Defense:** The logical boundaries are driven by different invariants. Catalog/search is read-heavy and eventually consistent. Inventory/payment/order require transactional correctness and audit. They may deploy together early, but the boundaries should remain explicit.

**Pushback:** "Can we avoid reservations and just apologize if sold out?"  
**Defense:** For low-value goods maybe. For flights/hotels/tickets or scarce inventory, oversell destroys trust and creates refund/support cost. Reservation TTL is the right trade-off.

**Pushback:** "What if the price changes during checkout?"  
**Defense:** Use a price quote with version and expiry. If it expires, reprice visibly before charge. Never silently charge a different price.

## L5 vs L7 Answer Deltas

| Area | L5 | L7 |
|------|----|----|
| Inventory | decrement stock | reservation state machine with invariant |
| Payment | call PSP | idempotency, ledger, unknown outcome, reconciliation |
| Booking | supplier API | hold/confirm/cancel state and expiry |
| Dispatch | nearest driver | ranked assignment with fairness and re-dispatch |
| Pricing | calculate total | versioned price quote, audit, atomic coupon redemption |

## Numerical Drills

1. 40M orders/day ≈ 400 avg order QPS; with 20x peak ≈ 8K checkout QPS.
2. 2B product views/day ≈ 20K avg QPS; with 10x peak ≈ 200K browse QPS.
3. 1M users racing for 10K coupons means the hot path must reject 990K quickly and atomically.

## Curveballs

- Add preorders where inventory does not physically exist yet.
- Add marketplace sellers with unreliable inventory feeds.
- Add split shipment across warehouses.
- Add driver batching for multiple orders.
- Add partial hotel booking failure after payment authorization.

## Instant Red Flags

- No idempotency key.
- No inventory reservation TTL.
- No payment/supplier reconciliation.
- Treating search availability as guaranteed inventory.
- No fraud/abuse story for coupons, refunds, drivers, or sellers.

## Memorize-Cold Cheat Sheet

- Browse is stale-tolerant; checkout is correctness-critical.
- Cart is not order.
- Reservation before payment; confirmation after payment.
- Every external call needs idempotency and unknown-outcome handling.
- Price quote must be versioned and expire.
- Dispatch ranks by ETA/probability/fairness, not only distance.
