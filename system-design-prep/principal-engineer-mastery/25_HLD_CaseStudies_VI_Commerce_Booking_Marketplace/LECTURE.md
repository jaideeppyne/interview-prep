# Class 25 — HLD Case Studies VI: Commerce, Booking & Marketplace Systems

**Track:** HLD  
**Duration:** ~4 hours  
**Level:** Staff / Principal  

Frequently asked prompts covered:

- Design Amazon / e-commerce marketplace.
- Design shopping cart + inventory reservation.
- Design food delivery / DoorDash.
- Design hotel / flight booking.
- Design coupons, pricing, and promotions.

## 0. Session Plan

| Block | Time | System |
|-------|------|--------|
| A | 45 min | E-commerce marketplace |
| B | 45 min | Cart, inventory reservation, checkout |
| C | 45 min | Food delivery / dispatch |
| D | 45 min | Hotel / flight booking |
| E | 30 min | Pricing, coupons, promotions |
| F | 30 min | Cross-cutting correctness, fraud, observability |

## A. E-Commerce Marketplace

### Requirements

Core:
- Browse/search catalog.
- Product detail page.
- Add to cart.
- Checkout and payment.
- Order tracking.
- Seller inventory and fulfillment.

Non-goals unless asked:
- Warehouse robotics.
- Full ad marketplace.
- Recommendation model internals.

### Estimation

Example assumptions:

```text
100M DAU
20 product page views/user/day => 2B PDP views/day => ~20K avg QPS, 200K peak QPS
5% add-to-cart conversion => 100M cart writes/day
2% purchase conversion => 40M orders/day
Catalog: 500M SKUs, average metadata 2KB => 1TB raw metadata, much larger with search indexes/images
```

Read path dominates catalog/PDP. Correctness path dominates inventory/checkout.

### Architecture

```text
Client
  -> API Gateway
  -> Catalog Service -> Search Index / Catalog DB / CDN images
  -> Cart Service -> Cart Store
  -> Pricing Service -> Promotion rules / tax / shipping estimates
  -> Inventory Service -> Reservation store
  -> Order Service -> Order DB / event log
  -> Payment Service -> PSP / ledger / reconciliation
  -> Fulfillment Service -> warehouse/seller integration
```

Principal signal: split browse path from checkout path. Browse can be eventually consistent and aggressively cached. Checkout is correctness-critical.

### Data Model

```text
product(product_id, seller_id, title, description, category, status)
offer(offer_id, product_id, seller_id, price, condition, shipping_profile)
inventory(sku_id, seller_id, available, reserved, version)
cart(cart_id, user_id, items[], updated_at)
order(order_id, user_id, status, total, idempotency_key)
order_item(order_id, sku_id, seller_id, qty, price_snapshot)
```

### Signature Deep Dive — Inventory Reservation

Do not decrement inventory only after payment. Payment can take seconds and many buyers can race.

Flow:

1. User starts checkout.
2. Inventory service creates short-lived reservation with TTL.
3. Pricing service snapshots price/tax/shipping.
4. Payment authorization happens.
5. Order service confirms reservation.
6. Inventory moves `reserved -> sold`.
7. Expired reservations are released by sweeper/reconciliation.

Invariant:

```text
sold + active_reserved <= physical_available
```

Use compare-and-set or a serializable transaction around the SKU row/partition.

## B. Shopping Cart + Checkout

Cart is user-convenience state; order is financial/legal state. Do not over-strengthen cart consistency unless product requires it.

### Cart Storage

Options:

| Store | Pros | Cons |
|-------|------|------|
| Redis | low latency | memory cost, persistence nuance |
| Dynamo/Cassandra | scalable, durable | eventual consistency unless designed |
| SQL | simple transactions | scaling/hot users may need sharding |

Cart merge rule matters:
- anonymous cart + logged-in cart,
- multi-device edits,
- stale price/inventory at checkout.

Principal answer: cart may be eventually consistent; checkout revalidates every item.

### Checkout State Machine

```text
CREATED -> INVENTORY_RESERVED -> PAYMENT_AUTHORIZED -> ORDER_CONFIRMED -> FULFILLMENT_REQUESTED
       -> FAILED / EXPIRED / CANCELLED
```

Use idempotency key:

```text
user_id + cart_version + checkout_attempt_id
```

## C. Food Delivery / DoorDash

### Requirements

- Customer browses restaurants.
- Places order.
- Restaurant accepts/prepares.
- Driver is assigned.
- Live tracking.
- Payment, refunds, support.

### Architecture

```text
Customer App -> Order Service -> Payment
             -> Restaurant Service
             -> Dispatch Service -> Driver Location Stream
             -> ETA Service
             -> Notification Service
```

### Dispatch Deep Dive

Inputs:
- restaurant prep time,
- driver location,
- driver capacity,
- traffic/ETA,
- batching potential,
- driver fairness,
- cancellation risk.

Naive nearest-driver fails because nearest may be moving away, already overloaded, or a poor match for prep time.

Use:
- geospatial index for candidate drivers,
- ETA/ranking service,
- assignment with timeout,
- re-dispatch on rejection/no-show,
- event log for order state.

## D. Hotel / Flight Booking

### Requirements

- Search availability.
- Quote price.
- Hold inventory.
- Collect payment.
- Confirm booking with supplier.
- Handle cancellation/refund.

### Signature Problem — Stale Availability

Search results are snapshots. Availability can disappear before payment.

Flow:

1. Search returns availability with quote id and expiry.
2. User selects.
3. Booking service creates supplier hold.
4. Payment authorized.
5. Supplier confirm.
6. Booking finalizes.

State:

```text
QUOTED -> HELD -> PAYMENT_AUTHORIZED -> CONFIRMED
       -> HOLD_EXPIRED / PAYMENT_FAILED / SUPPLIER_REJECTED / CANCELLED
```

Principal signal: supplier APIs are unreliable and may have unknown outcomes. Use idempotency, reconciliation, and customer-visible pending states.

## E. Coupons, Pricing, Promotions

Pricing is not just arithmetic. It is policy.

Inputs:
- base price,
- seller price,
- tax,
- shipping,
- promotions,
- coupons,
- loyalty,
- regional rules,
- inventory/fulfillment constraints.

Design:

```text
Pricing API
  -> Rule Engine / Promotion Evaluator
  -> Coupon Service
  -> Tax Service
  -> Shipping Estimate
  -> Price Snapshot
```

Invariants:
- price shown at checkout must match charged price unless quote expired,
- coupon redemption must be atomic,
- promotion changes must be versioned,
- audit every price decision.

## Cross-Cutting Principal Signals

- Separate browse/search eventual consistency from checkout correctness.
- Use state machines for orders/bookings.
- Use idempotency keys for checkout and supplier/payment calls.
- Snapshot price, tax, inventory, and terms at confirmation.
- Reconcile with PSP/supplier/warehouse systems.
- Explicitly handle expired holds and unknown outcomes.
- Add fraud/abuse controls around coupons, payments, returns, and driver/customer behavior.

## Common Pitfalls

- Treating cart as the source of truth.
- Charging payment before reserving inventory.
- Assuming supplier confirmation is synchronous and reliable.
- Ignoring price changes between browse and checkout.
- No idempotency key on checkout.
- No reconciliation for payment/supplier unknown outcomes.
- Dispatching only by nearest driver.

## Practice Exercises

1. Design Amazon checkout for 10M orders/day.
2. Design a hotel booking system with supplier failures and overbooking risk.
3. Design DoorDash driver dispatch for 100K concurrent drivers.
4. Design coupon redemption with 1M users racing for 10K coupons.
5. Design cart merge across guest, mobile, and web sessions.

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
