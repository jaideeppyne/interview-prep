# Gold-Standard Mock Interview — Design Hotel / Flight Booking

> **Level:** Staff / Principal HLD  
> **Duration:** 45-60 minutes

---

**Interviewer:** Design a hotel or flight booking system like Booking.com or Expedia.

**Candidate:** The key challenge is that search availability is not a guarantee. Supplier inventory can change between search, hold, payment, and confirmation. I will design around a booking state machine and explicit supplier/payment reconciliation.

Flow:

```text
Search -> Quote -> Hold -> Payment Authorize -> Supplier Confirm -> Booking Confirmed
```

Architecture:

```text
Client -> Search API -> Availability Cache / Supplier Adapters
       -> Booking Service
       -> Payment Service
       -> Supplier Connector
       -> Notification / Support / Reconciliation
```

Data:

```text
quote(quote_id, supplier_id, room_or_flight_id, price, terms, expires_at)
booking(booking_id, user_id, quote_id, status, idempotency_key)
supplier_hold(hold_id, booking_id, supplier_ref, expires_at, status)
payment_authorization(auth_id, booking_id, status)
```

State machine:

```text
QUOTED -> HELD -> PAYMENT_AUTHORIZED -> SUPPLIER_CONFIRMED -> CONFIRMED
       -> HOLD_EXPIRED / PAYMENT_FAILED / SUPPLIER_REJECTED / UNKNOWN_OUTCOME
```

If supplier confirmation times out after payment authorization, I do not immediately show success or failure. I mark `UNKNOWN_OUTCOME`, reconcile with supplier, and either finalize or void/refund payment.

**Interviewer:** How do you prevent overbooking?

**Candidate:** If we own inventory, use atomic reservations. If supplier owns inventory, we rely on supplier hold/confirm semantics and design user experience around pending/failed states. We cannot promise stronger consistency than the supplier provides.

**Interviewer:** How do you cache availability?

**Candidate:** Availability cache is for search only. It must include freshness timestamp and quote expiry. Booking always revalidates with hold/confirm. Cache hit improves browse latency but never guarantees final booking.

**Candidate recap:** The design treats search as stale-tolerant and booking as a state machine with supplier holds, payment auth, idempotent retries, unknown-outcome reconciliation, and explicit customer-visible states.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Search availability is stale.
- Quote has expiry.
- Hold before payment confirmation.
- Booking state machine.
- Supplier/payment unknown outcomes need reconciliation.

Strong-hire signals:
- Distinguishes owned inventory from supplier-owned inventory.
- Handles cancellation/refund policy.
- Uses idempotency with supplier and PSP.
- Defines customer-visible pending state.

### Time-Boxed Versions

30-minute version: quote/hold/confirm flow and stale availability.  
45-minute version: add supplier adapters, payment auth, unknown outcome.  
60-minute version: add cancellation, refunds, overbooking support tooling, reconciliation dashboards.
