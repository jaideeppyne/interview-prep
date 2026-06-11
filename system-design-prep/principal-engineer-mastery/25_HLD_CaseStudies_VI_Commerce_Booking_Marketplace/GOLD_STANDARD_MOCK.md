# Gold-Standard Mock Interview — Design E-Commerce Checkout With Inventory Reservation

> **Level:** Staff / Principal HLD  
> **Duration:** 45-60 minutes

---

**Interviewer:** Design checkout for an Amazon-like marketplace. Focus on cart, inventory, order, and payment.

**Candidate:** I will separate browse/cart convenience from checkout correctness. The invariant I care about is: we never confirm more units than physically or contractually available, and we never double-charge a customer for one checkout attempt.

Assumptions:
- 100M DAU.
- 40M orders/day.
- Peak checkout around 8K QPS.
- Marketplace sellers and warehouses both provide inventory.
- Payment can timeout or return unknown outcome.

Core APIs:

```text
POST /cart/items
POST /checkout/start {cart_id, idempotency_key}
POST /checkout/{id}/confirm-payment
GET  /orders/{order_id}
```

Architecture:

```text
Client -> API Gateway
  -> Cart Service -> Cart Store
  -> Checkout Orchestrator
      -> Pricing Service
      -> Inventory Service
      -> Payment Service
      -> Order Service
      -> Notification/Fulfillment events
```

Cart is not the source of truth. At checkout I revalidate:
- SKU availability,
- seller eligibility,
- price quote,
- shipping,
- coupon eligibility.

Inventory reservation:

```text
inventory(sku_id, available, reserved, sold, version)
reservation(reservation_id, sku_id, qty, checkout_id, expires_at, status)
```

Reservation transaction:

```sql
UPDATE inventory
SET reserved = reserved + :qty,
    version = version + 1
WHERE sku_id = :sku
  AND available - reserved - sold >= :qty
  AND version = :version;
```

Checkout state:

```text
STARTED -> PRICED -> INVENTORY_RESERVED -> PAYMENT_AUTHORIZED -> ORDER_CONFIRMED
        -> EXPIRED / PAYMENT_FAILED / INVENTORY_FAILED / UNKNOWN_PAYMENT
```

If payment succeeds, Order Service confirms reservation and emits fulfillment event. If payment times out, state becomes `UNKNOWN_PAYMENT`; reconciliation polls PSP using idempotency key. If reservation expires before payment, payment authorization is voided or refunded depending on PSP state.

**Interviewer:** Why not just reserve in Redis?

**Candidate:** Redis can work as a hot reservation cache, but the source of truth must be durable and auditable. For scarce/financial inventory, I want a transactional inventory ledger or DB row per SKU/partition. If Redis is used, I still need reconciliation against durable inventory and a recovery story after Redis loss.

**Interviewer:** What about flash sales?

**Candidate:** For flash sales, one SKU becomes a hot partition. I would pre-allocate inventory tokens across shards:

```text
sku_id + shard_id -> token_count
```

Each shard atomically consumes local tokens. A coordinator can rebalance unused tokens. This trades exact single-row simplicity for throughput, while preserving the invariant that total tokens never exceed sellable inventory.

**Interviewer:** What if a coupon also has limited quantity?

**Candidate:** Treat coupon redemption like inventory reservation: atomic budget, idempotency key per user/promo/order, TTL if checkout not completed, and redemption confirmation after order confirmation.

**Candidate recap:** The design separates cart from order, reserves inventory before payment, confirms after payment, uses idempotency for checkout/PSP, handles unknown outcomes through reconciliation, and scales hot SKUs with pre-sharded reservation tokens.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Cart is not order/source of truth.
- Inventory reservation before payment.
- Checkout state machine.
- Idempotency key for checkout and payment.
- Reconciliation for unknown payment outcomes.

Strong-hire signals:
- Handles hot SKU flash sale with token sharding or queueing.
- Snapshots price/coupon/tax/shipping.
- Distinguishes browse eventual consistency from checkout correctness.
- Names fraud/abuse and audit controls.

Possible over-engineering:
- Consensus on every cart mutation.
- Strong consistency for product browse.
- Distributed transactions across every service instead of orchestrated state + idempotency.

### Time-Boxed Versions

30-minute version: cart vs checkout, reservation state machine, payment idempotency, one failure mode.  
45-minute version: add estimates, data model, flash-sale hot SKU, coupon budget.  
60-minute version: add seller inventory feeds, reconciliation dashboards, fraud/refund controls, migration from legacy checkout.

### Recovery Drill

If you start with "cart service + payment service", recover with:

```text
Let me tighten around the invariant: confirmed orders must not exceed sellable inventory, and one checkout attempt must not double-charge. That means reservation, idempotency, and reconciliation are the core, not the cart.
```
