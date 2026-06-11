# Gold-Standard Mock Interview — Design Ticketmaster (Seat Booking)

> **Level:** FAANG Principal / Staff (L6/L7) System Design
> **Verdict modeled:** STRONG HIRE
> **Format:** Realistic transcript. **Interviewer** drives prompts and probes; **Candidate** responds in the first person as the ideal performer — structured, opinionated, trade-off-driven.
> **Focus:** 100K demand / 10K seats, waiting room, seat hold CAS, payment race.

---

**Interviewer:** Design a ticket booking system like Ticketmaster. Users browse events, select seats, pay, and get confirmed tickets. I'll pull on concurrency hard.

**Candidate:** This is a **contention + correctness** problem wearing a CRUD costume. The signature failure is **overselling** — two users in the same seat — and the signature race is **hold expiry vs. payment confirmation**. Let me scope, size, then design around atomic seat state machines and an on-sale waiting room, because without those the rest is decoration.

**Interviewer:** Go.

**Candidate:** Functional:

1. **Browse events** — search, seat map, availability display.
2. **Select and hold seats** — temporary reservation while user pays.
3. **Purchase** — payment integration, ticket issuance.
4. **Release** — hold expires if payment not completed.

Non-functional:

5. **No double-booking** — hard invariant, not "usually works."
6. **On-sale spikes** — demand dwarfs supply; system must stay up when 100× more users arrive than seats exist.
7. **Hold duration** — ~5 minutes for checkout.

**Interviewer:** Size the on-sale. **100,000 users** want tickets; the venue has **10,000 seats**. Walk me through it.

**Candidate:** That 10:1 demand ratio is the defining constraint. Let me size and then design specifically for it.

---

## Estimation

**Candidate:**

**On-sale spike:**
- **100K concurrent users**, **10K seats** → 90K users will leave empty-handed. The system must be **fast at saying "sold out"** and **correct for the 10K winners** — not fair to all 100K (that's the waiting room's job).
- If each user attempts 3 seat selections before giving up: **300K hold attempts** in the first few minutes.
- Peak hold QPS: **~5K–10K/sec** concentrated on one event's seat rows.

**Seat data:**
- 10K seats × ~100 bytes (seat_id, section, row, state, holder, expiry) = **~1 MB per event**. Entire seat map fits in memory on one node. The bottleneck is **write contention on hot rows**, not storage.

**Payment:**
- 10K successful bookings × 1 payment each. Payment is **slow** (500ms–3s PSP round-trip) but **low QPS** (~100–500/sec peak). Only users with active holds pay.

**Key insight:** 90% of the engineering is **managing the 90K losers** without letting them DDoS the seat database, and **correctly serializing the 10K winners** without double-booking.

---

## Architecture

**Interviewer:** Draw it.

**Candidate:**

```
  100K users
      |
      v
  +-------------------+
  |  Waiting Room     |  admit ~N users/sec to shop
  |  (virtual queue)  |  90K wait; 10K shop at a time
  +---------+---------+
            |
            v
  +-------------------+       +------------------+
  |  API / Seat Service|◀─────▶|  Seat Store      |
  |  (hold, book, view)|       |  (per-event shard)|
  +---------+---------+       |  CAS state machine|
            |                 +------------------+
            v
  +-------------------+
  |  Payment Service  |  (idempotent, separate resource)
  +---------+---------+
            |
            v
  +-------------------+
  |  Ticket Issuance  |  QR code, email, immutable record
  +-------------------+
```

**Seat state machine (per seat):**
```
  AVAILABLE ──hold──▶ HELD ──pay+confirm──▶ BOOKED
     ▲                  |
     └──expire/sweep────┘
```

Mutations **only via compare-and-swap** — never blind UPDATE.

---

## Waiting room — 100K demand, 10K seats

**Interviewer:** 100K users hammer your site. What happens before they touch a seat?

**Candidate:** A **virtual waiting room** — Ticketmaster's actual pattern. Without it, 100K users hit the seat map simultaneously, generating 100K × 3 = 300K CAS attempts against a 10K-row table. The database melts; *nobody* gets tickets.

**How it works:**

1. User clicks "Buy" → redirected to **waiting room** endpoint.
2. Server assigns a **queue position** (e.g., via a Redis sorted set: `ZADD event:123:queue timestamp user_id`). User sees "You are #47,382 in line."
3. **Admission controller** admits users at a controlled rate — say **500 users/minute** to the actual seat map. At that rate, 10K shopping slots fill over ~20 minutes. Brutal but honest.
4. Admitted users get a **shop token** (short-lived JWT, 10-min TTL) required for hold/book APIs. Non-admitted users can't touch seats.
5. As users complete or abandon, new queue positions are admitted.

**Why not skip the queue and let everyone shop?**
- 100K concurrent seat-map polls at 1 req/5s = **20K read QPS** — manageable with caching.
- But hold attempts on popular sections: **5K+ write QPS on overlapping rows** — one row per seat, CAS on each. Redis can handle this; a single Postgres row cannot survive 5K concurrent CAS on the same seat.

The waiting room converts **100K simultaneous writers** into **~500/minute admitted shoppers** — a 200× reduction in peak seat contention.

**Interviewer:** **Pushback:** Users hate waiting rooms. Can't you just scale the database?

**Candidate:** I can scale reads horizontally forever — seat map is read-mostly and cacheable. I **cannot** scale writes to the *same seat row* — two users wanting seat A1 still serialize on one CAS. No amount of DB replicas fixes same-row contention. The waiting room isn't UX cruelty; it's **backpressure** that protects correctness. I'd also add **optimistic UX**: show the seat map read-only to everyone (cached), but only admitted users can *click* to hold. That way 100K users browse; only hundreds write at a time.

---

## Seat hold — atomic CAS

**Interviewer:** User selects seat A1. Walk me through the hold. Prove no double-book.

**Candidate:** The entire correctness guarantee is one atomic operation:

```sql
UPDATE seats
SET state = 'HELD',
    holder_id = :user_id,
    hold_expires_at = NOW() + INTERVAL '5 minutes'
WHERE event_id = :event
  AND seat_id = 'A1'
  AND state = 'AVAILABLE';

-- rows_affected == 1 → hold succeeded
-- rows_affected == 0 → seat taken, tell user immediately
```

In Redis (faster for hot events):
```lua
-- KEYS[1] = seat:A1
if redis.call('HGET', KEYS[1], 'state') == 'AVAILABLE' then
  redis.call('HMSET', KEYS[1], 'state', 'HELD', 'holder', ARGV[1], 'expiry', ARGV[2])
  return 1
else
  return 0
end
```

**Proof:** Two concurrent requests for A1 both execute the CAS. Database/Redis serializes them. **Exactly one** sees `state=AVAILABLE` and succeeds. The other sees `state=HELD` and fails. No lock held across the user's think-time — the state column *is* the lock.

**Hold rules:**
- One user can hold up to **4 seats** (configurable) — enforced by counting active holds.
- Hold TTL = **5 minutes**. No background timer per hold — lazy expiry on next access + sweeper.

**Interviewer:** Why not `SELECT FOR UPDATE` and hold a row lock during checkout?

**Candidate:** Checkout includes **human think-time + external payment** — 30 seconds to 5 minutes. Holding a DB row lock for minutes:
- Exhausts the connection pool (10K users × 1 connection = pool death).
- Creates lock-manager contention on hot shows.
- Risks deadlock on multi-seat holds.

CAS with TTL is a **lock that doesn't need an open transaction**. The millisecond CAS is the only synchronous DB touch; the 5-minute "lock" is just a state value that self-heals on expiry.

---

## Payment race — hold expires as payment confirms

**Interviewer:** This is the classic trap. Hold expires at T+5:00. Payment confirms at T+5:01. Walk me through both paths.

**Candidate:** Payment and seat are **separate resources** that can diverge. The design must handle both outcomes cleanly.

**Booking confirmation is also a CAS:**
```sql
UPDATE seats
SET state = 'BOOKED',
    payment_id = :payment_id
WHERE seat_id = 'A1'
  AND state = 'HELD'
  AND holder_id = :user_id
  AND hold_expires_at > NOW();   -- still valid

-- rows_affected == 0 → booking failed despite payment
```

**Expiry sweeper (runs every 30s):**
```sql
UPDATE seats
SET state = 'AVAILABLE', holder_id = NULL
WHERE state = 'HELD'
  AND hold_expires_at < NOW();
-- CAS: only transitions HELD→AVAILABLE, never touches BOOKED
```

**Race at T+5:00:**

| Order | Payment CAS | Sweeper CAS | Result |
|---|---|---|---|
| Payment wins | HELD→BOOKED (rows=1) | state already BOOKED (rows=0) | **User gets ticket** |
| Sweeper wins | state now AVAILABLE (rows=0) | HELD→AVAILABLE (rows=1) | **Payment succeeds but booking fails → refund** |

**Critical rule:** If payment CAS returns 0, **refund immediately** via payment service (idempotent refund keyed to payment_id). Never issue a ticket without a successful seat CAS.

**Grace buffer:** Track `payment_in_flight` flag on the hold when payment starts. Sweeper skips holds with `payment_in_flight=true` for an extra 60s. Buys time for slow PSP without opening an indefinite hole. Flag cleared on booking success or payment failure.

**Interviewer:** **Pushback:** Just extend the hold when payment starts. Simpler.

**Candidate:** I'd do that as the *first* defense — `payment_started` extends hold by 2 minutes. But I can't extend indefinitely; a abandoned checkout with a stuck payment flag would lock seats forever. The CAS-at-confirmation + refund-on-failure is the **correctness backstop** that works even if the extension logic has a bug. Defense in depth: extend on payment start (happy path), CAS check at confirm (correctness path), refund on CAS miss (compensation).

---

## Payment integration — idempotency

**Interviewer:** Quick — how does payment interact without double-charging?

**Candidate:** Standard payment idempotency (separate design, but hooks matter here):

- Client sends `Idempotency-Key` per checkout attempt.
- Payment service: atomic insert on key, drive auth+capture, store response.
- **Payment success ≠ seat booked.** Two-phase:
  1. Payment succeeds → money captured.
  2. Seat CAS succeeds → ticket issued.
  3. Seat CAS fails → refund (compensation).

This is a **Saga**: hold seat → pay → confirm seat. Compensation: release hold (automatic on expiry) or refund (on CAS miss after payment). Each step idempotent; coordinator state persisted in DB.

---

## Read path, caching, sold-out fast path

**Interviewer:** How does a user see the seat map without hammering the DB?

**Candidate:** Seat map for an event is **1 MB, changes infrequently** (only on hold/book, not on browse).

- **CDN + in-memory cache** of the seat map snapshot, refreshed every 2–5 seconds (eventual consistency for display).
- User sees "Seat A1: available" that's 3 seconds stale — acceptable. The CAS on hold is the source of truth, not the cached view.
- **Sold-out detection:** When available count hits 0, set a flag in cache. Waiting room stops admitting. Browsing users see "Sold Out" without touching DB.
- Read:write ratio during on-sale is ~20:1 (browsing vs holding). Cache handles reads; CAS handles the 10K writes that matter.

---

## "Best available" — multi-seat selection

**Interviewer:** User wants 4 adjacent seats, not pick-one. How?

**Candidate:** Harder than single-seat CAS. Options:

1. **Greedy scan:** Find 4 consecutive available seats in a section, attempt **multi-row CAS in one transaction** — `UPDATE ... WHERE seat_id IN (...) AND all states = AVAILABLE`. If any seat taken, whole transaction fails, try next block. Risk: **deadlock** if two users target overlapping blocks.

2. **Ordered lock acquisition:** Always lock seats in `seat_id` order to prevent deadlock. Postgres: `SELECT ... FOR UPDATE ORDER BY seat_id`.

3. **Section-level allocator (preferred for on-sale):** Per-section service maintains an **availability bitmap**. "Give me 4 adjacent" → allocator finds a block, atomically marks all 4 HELD in one Lua script. Contention is per-section, not per-seat — fewer races.

For the 100K/10K on-sale, most users want "best available" not pick-your-seat. I'd offer **best-available first** (fast path, allocator), with pick-your-seat as a slower UX for users who pass the waiting room and want specific seats.

---

## Anti-bot and fairness

**Interviewer:** Bots buy all 10K tickets in 30 seconds and resell. What do you do?

**Candidate:** Waiting room helps but isn't sufficient. Layers:

1. **Shop token bound to authenticated user + device fingerprint.** One active shop session per account.
2. **CAPTCHA at admission** from waiting room → seat map transition. Bots solve slowly; humans pass.
3. **Rate limit hold attempts** — max 10 holds/minute per user. Prevents automated seat-scanning.
4. **Purchase limit** — 4 tickets per account per event. Enforced at hold and at payment.
5. **Behavioral signals** — hold-to-purchase time <2s consistently → flag for review.

I won't claim perfect bot defense — Ticketmaster itself struggles — but the **waiting room + shop token + per-account limits** raise the cost enough that casual bots fail, and sophisticated ones hit fraud review.

**Interviewer:** **Pushback:** Per-account limits hurt families buying 6 tickets.

**Candidate:** Configurable per event by the promoter. Default 4, override to 6 for family shows. The limit is a **business rule**, not an architectural constant — stored in event config, enforced at hold API. Architecture supports any limit; product sets the number.

---

## Inventory model — DB vs Redis for hot events

**Interviewer:** You showed both SQL and Redis CAS. Which for the Taylor Swift on-sale?

**Candidate:** **Redis for the hot path, Postgres as source of truth.**

- **During on-sale:** Entire 10K-seat map loaded into Redis hash on sale start. All CAS via Lua scripts — **sub-ms, 100K+ ops/sec per key**.
- **Async write-behind to Postgres** — every state transition publishes to Kafka; consumer updates Postgres for durability and reporting.
- **After on-sale:** Redis can be torn down; Postgres is authoritative for ticket fulfillment, refunds, transfers.

**Why not Postgres only?** 5K CAS/sec on overlapping rows pushes Postgres to its limit with connection overhead. Redis handles this natively. The risk: Redis crash loses in-flight state → mitigated by write-behind + periodic snapshot to Postgres every 30s during sale. On crash, replay from last snapshot + Kafka log.

---

## Closing recap

**Interviewer:** Wrap it up.

**Candidate:** **One breath:** Ticket booking with a **virtual waiting room** absorbing 100K→10K demand mismatch, **per-seat CAS state machine** (`AVAILABLE→HELD→BOOKED`) as the sole correctness mechanism, **TTL holds without row locks**, **payment-confirm CAS** that checks hold validity at confirmation time, and **automatic refund** when payment and seat diverge.

**Three trade-offs:**
1. **Waiting room vs. open access:** I sacrifice instant gratification for 90K users to protect seat CAS correctness for 10K. No alternative at 10:1 oversubscription.
2. **CAS vs. row locks:** I accept eventual-expiry edge cases (sweeper vs. payment race) solvable by refund, rather than connection-pool exhaustion from held locks.
3. **Stale seat map vs. DB load:** I show 3-second-stale availability for browsing; CAS is authoritative on click. Users might click a seat that just sold — they get a clean "taken" error, not a double-book.

**Interviewer:** That's the complete answer. Thanks.

**Candidate:** Thank you. With more time: **"best available" multi-seat allocation** (graph matching vs. greedy), **secondary market transfers**, and the **anti-bot** layer in the waiting room.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
