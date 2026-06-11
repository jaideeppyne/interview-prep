# Flawed to Strong — Commerce, Booking & Marketplace

Use these drills after reading the mocks. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: Cart as source of truth

**Weak answer:**

> The cart has the items, so checkout just charges the total.

**Why it fails:**

Cart is stale across devices; prices, inventory, coupons, and shipping change between add-to-cart and pay.

**Interviewer pushback:**

> User added item on phone yesterday, price dropped today — what gets charged?

**Strong repair:**

Cart is convenience state; checkout creates fresh **price quote snapshot**, reserves inventory with TTL, validates coupons/shipping, then runs order state machine with idempotency key.

**One-sentence lesson:**

Cart suggests intent; checkout revalidates reality before money moves.

## Drill 2: Decrement inventory at payment only

**Weak answer:**

> Deduct stock when payment succeeds — simpler, no reservations.

**Why it fails:**

Payment takes seconds; many buyers race the last unit; all pass availability check, all pay, you oversell.

**Interviewer pushback:**

> 500 people checkout the last 50 units simultaneously — walk the timeline.

**Strong repair:**

Short-lived **inventory reservation** at checkout start; invariant `sold + active_reserved ≤ available`; CAS/serializable row update; on payment confirm move `reserved → sold`; sweeper releases expired holds.

**One-sentence lesson:**

Reservation decouples "I'm buying" from "I paid" — without it, checkout latency becomes an oversell window.

## Drill 3: Search availability equals confirmation

**Weak answer:**

> Search showed the room available, so payment confirms the booking.

**Why it fails:**

Search is a stale snapshot; supplier APIs timeout, reject, or return unknown outcome — hotel/flight booking's signature problem.

**Interviewer pushback:**

> Payment cleared but supplier API times out. Did we book the room?

**Strong repair:**

Quote with expiry → supplier hold → payment auth → supplier confirm (async) → explicit **PENDING/CONFIRMED/FAILED** states; idempotent supplier calls; reconciliation job for unknown outcomes; customer-visible pending, not silent failure.

**One-sentence lesson:**

Supplier confirmation is a separate unreliable RPC — design unknown-outcome handling, not assume-sync success.

## Drill 4: Nearest driver wins

**Weak answer:**

> Assign the geographically nearest available driver.

**Why it fails:**

Nearest may be moving away, finishing another delivery, wrong vehicle type, or about to log off — distance ≠ ETA.

**Interviewer pushback:**

> Restaurant needs pickup in 8 min; nearest driver is 2 min away but 15 min from ready. Better pick?

**Strong repair:**

Geo index for candidates → rank by **ETA aligned to prep time**, capacity, batching potential, acceptance probability, fairness → offer with timeout → re-dispatch on reject/no-show; event-sourced order state.

**One-sentence lesson:**

Dispatch is an optimization problem over ETA and constraints, not a distance sort.

## Drill 5: Coupon applied in cart forever

**Weak answer:**

> Store coupon code in cart; honor it at checkout.

**Why it fails:**

10K coupons, 1M users racing — double redemption, expired coupons, and stacking abuse without atomic claim.

**Interviewer pushback:**

> FLASH50 has 10K uses, 50K checkouts in one minute — how?

**Strong repair:**

Atomic coupon claim at checkout (`UPDATE coupons SET remaining = remaining - 1 WHERE code=? AND remaining>0`); snapshot discount into order; per-user limits; fraud rules on velocity; compensate on checkout failure.

**One-sentence lesson:**

Promotions are scarce resources — claim atomically at commit time, not decorate the cart.

## Drill 6: Checkout without idempotency key

**Weak answer:**

> `POST /checkout` creates an order; client retries on timeout.

**Why it fails:**

Retry after timeout may double-charge and double-ship — same failure mode as payments (Class 09).

**Interviewer pushback:**

> App crashes after payment auth, user taps Pay again. Two orders?

**Strong repair:**

Client sends `checkout_attempt_id`; server dedupes `(user_id, cart_version, attempt_id)`; return prior result on replay; tie to payment idempotency key; saga with compensating refund on partial failure.

**One-sentence lesson:**

Checkout is a distributed transaction — idempotency keys are not optional on the write path.

## Drill 7: Price at cart time is final

**Weak answer:**

> Show price in cart; charge that number at checkout.

**Why it fails:**

Violates commerce rules unless explicitly locked; flash sales end, tax changes, dynamic pricing updates between sessions.

**Interviewer pushback:**

> Seller reprices SKU between cart-add and checkout 3 days later — whose fault?

**Strong repair:**

Cart shows **estimated** price; checkout generates **binding quote** with TTL; if quote expires, revalidate or fail gracefully; charge matches quote snapshot stored on order row.

**One-sentence lesson:**

Only a checkout quote with expiry is a price commitment — cart display is informational.

## Drill 8: Marketplace inventory as one global pool

**Weak answer:**

> One `inventory` table row per product; decrement on sale.

**Why it fails:**

Marketplace has per-seller offers; hot SKU from one seller creates row hotspot; fulfillment differs by seller.

**Interviewer pushback:**

> Same product, three sellers, one buyer — what row do you lock?

**Strong repair:**

`inventory(sku_id, seller_id, available, reserved, version)` partitioned by seller; reservation per offer line; order items snapshot seller/price at purchase; browse path cached separately from checkout path.

**One-sentence lesson:**

Marketplace inventory is per-seller, per-offer — not a single global counter per product ID.