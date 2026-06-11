# Rapid-Fire Q&A — Commerce, Booking & Marketplace

## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

## Commerce Checkout

**Q [must]:** Is cart the source of truth for checkout?  
**A:** No. Cart is convenience state. Checkout revalidates inventory, price, shipping, coupons, and seller eligibility before creating an order.

**Q [must]:** What is the key inventory invariant?  
**A:** `sold + active_reserved <= sellable_available`.

**Q [must]:** Why reserve before payment?  
**A:** Payment takes time and buyers race. Reservation prevents oversell while payment authorization is in progress.

**Q [deep]:** How do you scale a flash-sale SKU?  
**A:** Pre-shard inventory tokens across reservation shards, consume atomically per shard, rebalance unused tokens, and never allocate more tokens than sellable inventory.

**Q [curveball]:** Payment succeeds after reservation expires. What now?  
**A:** Move to unknown/exception state, reconcile PSP and inventory, either confirm if inventory can still be held or void/refund and notify the customer.

## Booking

**Q [must]:** Why is search availability not enough?  
**A:** It is a stale snapshot. Booking must create a supplier hold or revalidate before confirmation.

**Q [must]:** What fields belong in a quote?  
**A:** Supplier/item id, price, terms, availability version if known, and expiry.

**Q [deep]:** What if supplier API times out?  
**A:** Use idempotency key, mark unknown outcome, poll/reconcile supplier, and avoid duplicate booking on retry.

## Food Delivery

**Q [must]:** Why not nearest-driver dispatch?  
**A:** Dispatch must rank by ETA, prep readiness, capacity, direction, fairness, batching, and acceptance probability.

**Q [must]:** What stream powers dispatch?  
**A:** Driver location updates into a geo index plus driver availability/capacity state.

**Q [curveball]:** Driver rejects after restaurant accepts.  
**A:** Re-dispatch with timeout, keep customer informed, and define cancellation/support thresholds.

## Pricing / Coupons

**Q [must]:** How do you avoid charging a different price than shown?  
**A:** Use versioned price quotes with expiry and snapshot price/tax/shipping/coupons at order confirmation.

**Q [deep]:** How do you prevent coupon oversubscription?  
**A:** Atomic redemption budget plus idempotency per user/order/promo; for flash coupons, pre-sharded tokens.

**Q [curveball]:** Coupon applied but payment fails.  
**A:** Keep redemption pending with TTL or release it through compensation/reconciliation.
