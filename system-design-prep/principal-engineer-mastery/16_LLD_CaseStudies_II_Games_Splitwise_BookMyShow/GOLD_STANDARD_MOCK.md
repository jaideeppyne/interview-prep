# Gold-Standard LLD Mock Interview — Design BookMyShow / Concurrent Movie-Ticket Seat Booking

> **Level:** FAANG Principal / Staff (L6/L7) — target signal: **STRONG HIRE**
> **Signature problem:** No double-booking of a seat under massive concurrency.
> **Format:** Realistic transcript. **Interviewer** probes in bold; **Candidate** responds in first person, narrating the LLD method out loud.

---

## 1. Framing & Clarifying Questions

**Interviewer:** Let's design the seat-booking part of a system like BookMyShow. A user picks a movie, a show, sees a seat map, selects seats, pays, and gets a ticket. I care most about the object model and the concurrency. Where do you start?

**Candidate:** Before I model anything, I want to pin down scope and the invariant that defines correctness, because that invariant is what the whole design has to protect. Let me ask a handful of clarifying questions, then state assumptions so we can move.

Functional questions:
1. Is the core flow: browse cinemas/shows in a city → open a show → see a seat map → select N seats → hold them → pay → ticket? (I'll assume yes.)
2. Do users select *specific* seats (assigned seating, like A12), or just "give me 3 seats anywhere"? The locking model differs. I'll assume **assigned seating** — that's the hard, interesting case.
3. Is there a notion of *temporarily holding* a seat while the user pays, or do we book instantly on click? Real systems hold with a timer. I'll assume **hold-with-TTL** (e.g., 5–10 minutes).
4. Multiple seats per booking — atomic? If I ask for A1,A2,A3 and A2 is taken, do I get a partial booking? I'll assume **all-or-nothing** per booking.

Non-functional / scale questions:
5. What's the concurrency profile? Steady state is light, but blockbuster on-sale is a thundering herd — tens of thousands of users hitting the *same* show in the same second. I'll design for that worst case.
6. Single datacenter or distributed? I'll design the object model assuming a single logical owner per show first, then show how it survives horizontal scaling with a distributed lock.

**The one invariant I will defend the entire interview:** *a seat in a given show is sold to at most one booking — ever, under any interleaving, on any number of servers.* No double-booking. Everything else (latency, UX, holds) is negotiable; that is not.

**Interviewer:** Good. Assume assigned seating, hold-with-TTL of 5 minutes, all-or-nothing multi-seat bookings, and design for the blockbuster on-sale case. Let's see entities.

**Candidate:** Let me also state the non-goals so I don't over-build: I'm not designing search/discovery ranking, the recommendation engine, the payment gateway internals (I'll treat it as an external service with its own idempotency), or dynamic pricing. I'll focus on the booking domain and its concurrency control. I'll call those out and move on.

---

## 2. Entities & Responsibilities

**Candidate:** Here's the domain decomposition. I'll separate the **static catalog** (cinemas, screens, physical seats — rarely changes) from the **per-show mutable state** (which seat is sold for *this* showing). That separation is the single most important modeling decision, so let me make it explicit.

| Entity | Responsibility | Mutability |
|---|---|---|
| **City** | Groups cinemas for browse/search. | Static |
| **Cinema** | A physical venue in a city; owns Screens. | Static |
| **Screen** (auditorium) | A physical room; owns a fixed `List<Seat>` (the layout). | Static |
| **Seat** | A *physical* seat in a screen: row, number, `SeatCategory` (RECLINER/PREMIUM/REGULAR). Has **no booking state**. | Static |
| **Show** | A screening of a Movie on a Screen at a start time. The aggregate root for booking. Owns the `ShowSeat` map. | Static-ish (created when scheduled) |
| **ShowSeat** | The **join of Seat × Show** — the per-show bookable unit. Holds the mutable `SeatState`, the `holderUserId`, the `holdExpiry`. **This is where all concurrency lives.** | Hot mutable |
| **Booking** | A user's transaction over a set of ShowSeats: state, amount, idempotency key, payment ref. | Mutable |
| **Payment** | External-payment interaction tied to a Booking; idempotent. | Mutable |

The key insight: **`Seat` is physical and never changes; `ShowSeat` is the per-show projection that actually gets booked.** If you try to put `state` on `Seat`, you can't run two shows in the same auditorium. `ShowSeat` is the atomic unit of contention. Everything about double-booking reduces to: *the transition on a single `ShowSeat` must be atomic.*

**Booking** is the *consistency boundary* for the all-or-nothing rule — it either holds all its ShowSeats or none.

---

## 3. Class Diagram (ASCII)

**Candidate:** Here's the structure. Arrows are "owns / references."

```
                         ┌──────────┐
                         │   City   │
                         └────┬─────┘
                              │ 1..*
                         ┌────▼─────┐
                         │  Cinema  │
                         └────┬─────┘
                              │ 1..*
                         ┌────▼─────┐        ┌──────────┐
                         │  Screen  │───────▶│   Seat   │  (physical, immutable)
                         └────┬─────┘  1..*  │ id,row,  │
                              │              │ num,cat  │
                              │ hosts        └────▲─────┘
                              │ 1..*               │ references
                         ┌────▼─────┐              │
       ┌──────────┐      │   Show   │              │
       │  Movie   │◀─────┤ id,start │              │
       └──────────┘      │ screenId │              │
                         └────┬─────┘              │
                              │ owns 1..*          │
                         ┌────▼───────────────────┴────┐
                         │          ShowSeat            │  ◀── HOT PATH
                         │  showSeatId, seat(ref),      │
                         │  AtomicReference<SeatStatus> │
                         │  state{status,holder,expiry} │
                         │  + tryHold() tryBook()       │
                         │  + release()                 │
                         └────▲─────────────────────────┘
                              │ holds 1..*
                         ┌────┴─────┐        ┌──────────┐
                         │ Booking  │───────▶│ Payment  │
                         │ id,user, │  1     │ idemKey  │
                         │ status,  │        │ status   │
                         │ idemKey  │        └──────────┘
                         └──────────┘

  Services (stateless, orchestrate):
   ┌──────────────────┐   ┌──────────────────┐   ┌──────────────────┐
   │  BookingService  │──▶│  SeatLockManager │   │  PaymentService  │
   │ orchestrates flow│   │ hold/book/expire │   │ idempotent charge│
   └──────────────────┘   └──────────────────┘   └──────────────────┘
```

I deliberately keep mutable state on `ShowSeat` and make services **stateless orchestrators**. State lives in the domain object (or its persistent row); services coordinate. That keeps the locking reasoning local to one object.

---

## 4. The Seat State Machine

**Candidate:** Each `ShowSeat` is a tiny state machine. Getting the transitions exactly right *is* the design.

```
                    tryHold(user, ttl)            confirm(payment ok)
   ┌───────────┐  ───────────────────▶  ┌────────┐  ─────────────────▶  ┌─────────┐
   │ AVAILABLE │                        │  HELD   │                      │ BOOKED  │
   │           │  ◀───────────────────  │(user,   │                      │ (final) │
   └───────────┘   release / TTL expiry │ expiry) │                      └─────────┘
        ▲                               └────┬────┘
        │                                    │ payment fail / cancel / TTL expiry
        └────────────────────────────────────┘
```

Rules that make this correct:
- **AVAILABLE → HELD** is the *only* contended transition and must be a single atomic compare-and-set. Exactly one thread wins.
- **HELD → BOOKED** must verify the *same holder* still owns the hold and the hold hasn't expired — this is where the expiry-vs-payment race lives.
- **HELD → AVAILABLE** happens on explicit release, cancel, or TTL expiry. The expiry must itself be a guarded CAS so it can't stomp a concurrent confirm.
- **BOOKED is terminal.** There is no transition out of BOOKED in the booking path (refunds are a separate compensating flow, not a state regression on the seat). This terminality is what guarantees a sold seat stays sold.

The whole no-double-booking guarantee collapses to: **AVAILABLE→HELD is an atomic CAS, and BOOKED is terminal.** If I prove those two, I've proven correctness.

---

## 5. The Atomic Conditional Transition (the heart of it)

**Interviewer:** Show me the actual code that prevents two users from holding the same seat.

**Candidate:** The seat's state is a single immutable value swapped via `AtomicReference.compareAndSet`. CAS gives me a lock-free, atomic conditional transition: read-expected, swap-if-unchanged, retry the *decision* (not blindly) on contention. I never mutate fields in place — I swap the whole state object, so there's never a torn read.

```java
public enum SeatStatus { AVAILABLE, HELD, BOOKED }

/** Immutable value object — the entire seat state in one atomic swap. */
public final class SeatState {
    final SeatStatus status;
    final String holderUserId;   // null unless HELD
    final long    holdExpiryMs;  // valid only when HELD
    final String  bookingId;     // set when BOOKED

    private SeatState(SeatStatus s, String holder, long expiry, String bookingId) {
        this.status = s; this.holderUserId = holder;
        this.holdExpiryMs = expiry; this.bookingId = bookingId;
    }
    static SeatState available()                       { return new SeatState(SeatStatus.AVAILABLE, null, 0, null); }
    static SeatState held(String user, long expiry)    { return new SeatState(SeatStatus.HELD, user, expiry, null); }
    static SeatState booked(String user, String bkgId) { return new SeatState(SeatStatus.BOOKED, user, 0, bkgId); }
}

public final class ShowSeat {
    private final String showSeatId;
    private final Seat seat;                                   // physical seat (immutable)
    private final AtomicReference<SeatState> ref =
            new AtomicReference<>(SeatState.available());

    public ShowSeat(String id, Seat seat) { this.showSeatId = id; this.seat = seat; }

    /** AVAILABLE -> HELD. Returns true iff THIS caller won the seat. */
    public boolean tryHold(String userId, long ttlMs, long nowMs) {
        for (;;) {
            SeatState cur = ref.get();
            if (cur.status == SeatStatus.AVAILABLE) {
                SeatState next = SeatState.held(userId, nowMs + ttlMs);
                if (ref.compareAndSet(cur, next)) return true;   // we won
                // CAS failed -> someone changed it; loop & re-read to decide.
                continue;
            }
            // Reclaim a stale hold: HELD but expired -> treat as AVAILABLE, atomically.
            if (cur.status == SeatStatus.HELD && nowMs > cur.holdExpiryMs) {
                SeatState next = SeatState.held(userId, nowMs + ttlMs);
                if (ref.compareAndSet(cur, next)) return true;
                continue;                                        // re-read on contention
            }
            return false;  // BOOKED, or actively HELD by someone else -> we lose
        }
    }

    /** HELD(byUser, not-expired) -> BOOKED. Guards holder identity AND expiry. */
    public boolean tryConfirm(String userId, String bookingId, long nowMs) {
        for (;;) {
            SeatState cur = ref.get();
            boolean stillOwned = cur.status == SeatStatus.HELD
                              && userId.equals(cur.holderUserId)
                              && nowMs <= cur.holdExpiryMs;   // hold must still be live
            if (!stillOwned) return false;                    // lost the hold (expired/stolen)
            SeatState next = SeatState.booked(userId, bookingId);
            if (ref.compareAndSet(cur, next)) return true;
            // else contention (e.g., an expiry sweep raced us) -> re-read & re-check.
        }
    }

    /** HELD(byUser) -> AVAILABLE. Only the holder may release; guarded CAS. */
    public boolean release(String userId) {
        for (;;) {
            SeatState cur = ref.get();
            if (cur.status != SeatStatus.HELD || !userId.equals(cur.holderUserId)) return false;
            if (ref.compareAndSet(cur, SeatState.available())) return true;
        }
    }
}
```

Why this is bullet-proof for the in-memory single-owner case:
- `compareAndSet` is a single atomic CPU instruction (CMPXCHG) — no two threads can both succeed swapping *from the same observed `cur`*. The loser sees its CAS fail, re-reads, and now observes HELD/BOOKED, so it returns `false`.
- `tryConfirm` re-checks *holder identity and expiry inside the CAS loop*, so a confirm can't sneak through on a hold that has lapsed and been reclaimed by another user.
- I swap an **immutable** `SeatState` object, so there is no partially-updated state visible to any reader. Reads are consistent without locks.

**Interviewer:** Why CAS instead of `synchronized`?

**Candidate:** `synchronized` is correct too — I could wrap the same logic in a per-`ShowSeat` monitor and it would be just as safe. I chose CAS for the hot path because under a blockbuster herd, thousands of threads contend on *popular* seats; a monitor serializes them and parks losers (context switches, lock convoy). CAS lets losers fail fast and immediately try a *different* seat. The granularity is the real win, though — see the next point — and that's orthogonal to CAS vs synchronized. If the reviewer preferred `synchronized` for readability, I'd happily use a per-seat lock object; the design's correctness doesn't depend on the choice.

---

## 6. Lock Granularity: per-seat, not per-show

**Interviewer:** Why lock per seat? Wouldn't a single lock per show be simpler?

**Candidate:** A single per-show lock is simpler and *also correct* — but it's a throughput disaster for exactly the case we're designing for. A blockbuster show has, say, 300 seats and 50,000 users hitting it at on-sale. With one show lock, every hold serializes through one mutex: all 50,000 requests queue behind one another even though they mostly want *different* seats. Effective concurrency = 1.

With per-`ShowSeat` CAS, contention only happens on the *same* seat. Two users fighting over A12 contend; a user grabbing A12 and another grabbing Z3 proceed fully in parallel. So the contention domain shrinks from "the whole show" to "one seat," which is the natural granularity of the conflict.

For the all-or-nothing multi-seat booking, I do **not** take a coarse lock to make it atomic. Instead I hold seats one at a time and **compensate on failure** — acquire seats in a deterministic order; if any `tryHold` fails, release the ones I already grabbed and fail the booking:

```java
public final class SeatLockManager {

    /** Hold all-or-nothing. Returns true iff EVERY seat was held by this user. */
    public boolean holdSeats(List<ShowSeat> seats, String userId, long ttlMs) {
        long now = System.currentTimeMillis();
        // Deterministic order across all callers -> avoids A-then-B vs B-then-A deadlock-ish livelock.
        seats.sort(Comparator.comparing(ShowSeat::id));
        List<ShowSeat> acquired = new ArrayList<>(seats.size());
        for (ShowSeat s : seats) {
            if (s.tryHold(userId, ttlMs, now)) {
                acquired.add(s);
            } else {
                acquired.forEach(a -> a.release(userId));   // compensate: roll back partial holds
                return false;                               // all-or-nothing honored
            }
        }
        return true;
    }
}
```

Deterministic seat ordering matters: without it, "hold A then B" vs "hold B then A" can have both bookings fail by each grabbing one of the pair (livelock under retry). Ordering by id means whoever wins the *first* contested seat wins the pair; the loser fails fast and rolls back. CAS is non-blocking so there's no classic deadlock, but ordering still prevents wasted mutual-failure under the all-or-nothing rule.

---

## 7. DEEP DIVE 1 — 10,000 users, 1 seat: exactly one wins

**Interviewer:** Concretely: 10,000 threads call `tryHold` on the *same* seat in the same instant. Prove exactly one succeeds. Show me a test.

**Candidate:** The proof is structural: every `tryHold` reads `cur == AVAILABLE`, then races a `compareAndSet(AVAILABLE_instance, HELD_x)`. CAS hardware guarantees **at most one** thread's swap succeeds *from a given observed reference*. The first winner installs a new `HELD` state object; the reference no longer equals the old `AVAILABLE` instance, so every other CAS fails. The losers loop, re-read, now see `HELD` (not expired), and return `false`. So: exactly one `true`, 9,999 `false`. Here's the test I'd write:

```java
@Test
void exactlyOneWinnerUnderHerd() throws Exception {
    ShowSeat seat = new ShowSeat("S-A12", physicalA12);
    int N = 10_000;
    var success = new AtomicInteger(0);
    var pool = Executors.newFixedThreadPool(64);
    var start = new CountDownLatch(1);          // release all at once -> max contention
    var done  = new CountDownLatch(N);
    long now = System.currentTimeMillis();

    for (int i = 0; i < N; i++) {
        final String user = "u" + i;
        pool.submit(() -> {
            try {
                start.await();
                if (seat.tryHold(user, 300_000, now)) success.incrementAndGet();
            } catch (InterruptedException ignored) {
            } finally { done.countDown(); }
        });
    }
    start.countDown();                          // GO
    done.await();
    pool.shutdown();

    assertEquals(1, success.get());             // <-- the invariant, exactly one winner
    assertEquals(SeatStatus.HELD, seat.snapshot().status);
}
```

This test is the executable form of the invariant. I'd run it with a stress harness (thousands of iterations, randomized scheduling, `-XX:+StressLCM`-style jitter) in CI because concurrency bugs are probabilistic — a single green run proves nothing; thousands do.

---

## 8. DEEP DIVE 2 — Payment fails after hold; expiry-vs-payment race

**Interviewer:** A user holds 3 seats, goes to pay, and payment fails — or they just abandon the tab. Walk me through what happens to those seats, and the nasty race.

**Candidate:** Two sub-cases, plus the race between them.

**(a) Explicit failure / cancel.** Payment returns DECLINED, or the user cancels. `BookingService` calls `release(userId)` on each held seat → HELD→AVAILABLE via guarded CAS → seats are instantly re-sellable. Booking goes to `FAILED`.

**(b) Abandonment (no signal).** The user closes the tab. Nothing calls release. This is what the **TTL** is for: the hold carries `holdExpiryMs`. Two complementary reclaim mechanisms:
1. **Lazy reclaim (already in `tryHold`):** the *next* buyer of that seat sees `HELD && now > expiry` and atomically steals it. Self-healing, zero background cost — the common path.
2. **Active sweeper:** a background job (or a Redis key-expiry callback in the distributed version) periodically reclaims expired holds so seat-map *displays* update even with no buyer, and so abandoned holds free up promptly for blockbusters.

**The nasty race — expiry vs. confirm.** User's hold is at T+4:59. They click Pay. *Simultaneously*, the sweeper sees the hold expire at T+5:00 and the payment callback arrives at T+5:00. Who wins? We must NOT both (a) reclaim the seat for someone else AND (b) confirm this booking — that's a double-book.

I resolve it with **a single source of truth: the seat's CAS**, and an ordering rule — *payment success only matters if the hold is still atomically convertible to BOOKED*:

```java
public final class BookingService {

    public BookingResult confirmAfterPayment(Booking booking, PaymentResult pay, long nowMs) {
        if (!pay.isSuccess()) {                       // (a) failure path
            releaseAll(booking);
            booking.markFailed();
            return BookingResult.failed("payment_declined");
        }
        // Payment succeeded. Try to flip every seat HELD(byUser, live) -> BOOKED, atomically.
        List<ShowSeat> confirmed = new ArrayList<>();
        for (ShowSeat s : booking.seats()) {
            if (s.tryConfirm(booking.userId(), booking.id(), nowMs)) {
                confirmed.add(s);
            } else {
                // Lost the hold: it expired & was reclaimed, or swept. We CANNOT honor it.
                confirmed.forEach(c -> revertToAvailable(c, booking));  // unwind partial confirms
                booking.markFailed();
                refundService.refund(pay);              // money moved but seat gone -> auto-refund
                return BookingResult.failed("hold_expired_refunded");
            }
        }
        booking.markConfirmed(pay.txnId());
        return BookingResult.confirmed(booking);
    }
}
```

The crucial point: **the seat CAS is the arbiter, not the wall clock.** `tryConfirm` checks `now <= holdExpiry` *and* swaps in one atomic step. If the sweeper already flipped the seat to AVAILABLE (and maybe someone else re-held it), `tryConfirm` fails, and we treat the booking as failed and **auto-refund**. The seat is never double-sold; the worst outcome is a rare "your hold expired, here's your money back," which is correct and honest.

And the sweeper itself must use a guarded CAS — it only reclaims `HELD && expired`, swapping `HELD→AVAILABLE` conditionally. If a confirm already swapped to BOOKED, the sweeper's CAS fails and it leaves the booked seat alone. Symmetric guards on both sides; the CAS is the single point of truth. Neither side can win by racing the clock — only by winning the swap.

**Interviewer:** What if payment succeeded but your process crashes before `tryConfirm`?

**Candidate:** Then the seat stays HELD until TTL, the hold lapses, the seat frees, and we have a paid-but-unconfirmed booking. A reconciliation job scans `PENDING` bookings with a successful payment txn and either (a) re-confirms if seats are still holdable — they usually are within TTL — or (b) refunds. This is why payment must be **idempotent and durable** *before* I attempt confirm: the payment record is the durable anchor that lets reconciliation make the seat and the money agree. Money-truth and seat-truth are reconciled asynchronously; the user is never charged for a seat they don't get.

---

## 9. Payment Idempotency Tie-in

**Interviewer:** You keep saying idempotent. Make that concrete.

**Candidate:** Two layers of idempotency, both keyed off the booking.

1. **Booking creation idempotency.** The client sends an `Idempotency-Key` (e.g., a UUID per "Pay" click). `BookingService` upserts on it: a retried request (user double-clicks, network retry) returns the *existing* booking instead of holding a second set of seats. Without this, a retry could grab a second hold or, worse, double-charge.

2. **Charge idempotency.** The booking's id (or a derived key) is the idempotency key passed to the payment provider. If we retry the charge after a timeout, the provider de-dupes and charges once. So "did my charge go through?" is always answerable and never double-applied.

```java
public Booking createBooking(BookingRequest req) {
    // Layer 1: same idempotency key -> same booking, no second hold.
    Booking existing = bookingRepo.findByIdempotencyKey(req.idempotencyKey());
    if (existing != null) return existing;

    Booking b = Booking.pending(req.userId(), req.showSeats(), req.idempotencyKey());
    if (!seatLockManager.holdSeats(req.showSeats(), req.userId(), HOLD_TTL_MS)) {
        b.markFailed();
        throw new SeatsUnavailableException();
    }
    bookingRepo.save(b);   // durable BEFORE payment
    return b;
}

public BookingResult pay(Booking b, PaymentInfo info, long now) {
    // Layer 2: booking id is the charge idempotency key -> provider charges once.
    PaymentResult pay = paymentService.charge(b.id(), b.amount(), info);
    return bookingService.confirmAfterPayment(b, pay, now);
}
```

Idempotency is what makes the whole flow *retry-safe*, which is non-negotiable on flaky mobile networks at on-sale. The seat CAS guarantees no double-*book*; idempotency guarantees no double-*charge* and no double-*hold*. Both invariants, both protected.

---

## 10. DEEP DIVE 3 — Distributed across servers: the lock + fencing

**Interviewer:** Your CAS is in-memory on one JVM. In production this show is served by many app servers behind a load balancer. Two requests for seat A12 land on two different servers. Your `AtomicReference` is useless across processes. Fix it.

**Candidate:** Correct — in-process CAS only protects threads in one JVM. Across servers I need the atomic conditional transition to live in a **shared, linearizable store**, not in app memory. Two standard options:

**Option A — push the CAS into the database (my default for correctness).** The `ShowSeat` row *is* the lock. The hold is a conditional UPDATE; the DB row's atomicity replaces the `AtomicReference`:

```sql
-- AVAILABLE -> HELD, atomic at the row level. Exactly one server's UPDATE affects 1 row.
UPDATE show_seat
   SET status = 'HELD',
       holder_user_id = :userId,
       hold_expiry_ms = :now + :ttl,
       version = version + 1
 WHERE show_seat_id = :seatId
   AND (status = 'AVAILABLE'
        OR (status = 'HELD' AND hold_expiry_ms < :now));   -- reclaim stale hold
-- rowsAffected == 1  -> this server won the seat
-- rowsAffected == 0  -> someone else holds/booked it -> we lose
```

`rowsAffected` is the distributed equivalent of "did my CAS succeed." The `WHERE` clause is the *expected* state; the `SET` is the *new* state; the DB does it atomically under row locks / MVCC. Confirm is the same pattern with `WHERE status='HELD' AND holder_user_id=:userId AND hold_expiry_ms >= :now`. This is the most robust answer because the durable store and the lock are the *same thing* — no possibility of the lock and the data disagreeing.

**Option B — Redis distributed lock with TTL (for speed at the herd), reconciled to the DB.** Hold = `SET seat:{showId}:{seatId} {bookingId} NX PX 300000`. `NX` makes it an atomic conditional set (only if absent) and `PX` gives the hold its TTL for free — Redis expiry *is* the hold timeout. The DB is still the source of truth for the final BOOKED write; Redis just front-runs the contention cheaply.

**The fencing problem — this is the subtle part.** A distributed lock with a TTL can be held by a process that pauses (GC, VM stall) past the TTL. The lock expires, another server acquires it, and then the *first* process wakes up and tries to write "I booked A12" — stale. Classic distributed-lock hazard. The fix is a **fencing token**: every lock acquisition returns a monotonically increasing token, and the durable store *rejects* any write carrying a token lower than the highest it has seen.

```java
// Each acquire returns a monotonic token (e.g., from Redis INCR or a DB sequence).
long token = lockService.acquire(seatKey, ttl);   // 42

// The durable BOOKED write must present a token >= the seat's last-seen token.
// In SQL: ...WHERE show_seat_id=:id AND fence_token <= :token
boolean booked = seatStore.confirmIfFenced(seatId, bookingId, token);
// A paused process that wakes with stale token 42, after server B advanced it to 43,
// fails this guard -> its write is rejected -> NO double-book.
```

```sql
UPDATE show_seat
   SET status='BOOKED', booking_id=:bkg, fence_token=:token
 WHERE show_seat_id=:id
   AND status='HELD'
   AND fence_token <= :token;     -- reject writes from a stale (paused) lock holder
```

So the lock provides *liveness* (don't wait forever), but **fencing provides safety** — the monotonic token ensures a stale lock-holder's write is rejected by the source of truth. That's the principal-level point: *never trust a distributed lock alone for correctness; back it with a fencing token validated at the durable write.* The lock is an optimization for contention; the fenced conditional write is the actual guarantee.

**Interviewer:** Which do you ship?

**Candidate:** Ship **A (DB conditional UPDATE) as the correctness backbone**, optionally fronted by **B (Redis)** as a contention shock-absorber for blockbusters. The DB's fenced conditional write is the invariant's last line of defense; Redis just keeps 50k users from all hitting the DB row at once. I never let Redis be the sole arbiter of "booked."

---

## 11. DEEP DIVE 4 — Blockbuster on-sale thundering herd

**Interviewer:** Avengers tickets drop at 10:00:00 AM. 200,000 people refresh and slam "buy" on a 300-seat show in the first two seconds. What melts, and how do you keep the invariant *and* the site up?

**Candidate:** The invariant is already safe — the fenced conditional UPDATE guarantees no double-book no matter how many hit it. The danger here is **availability and fairness**, not correctness. Several layers:

1. **Virtual waiting room / admission control.** Don't let 200k concurrent users reach the seat-selection at once. A queue (token-bucket admission) admits, say, 2k at a time. This bounds contention so the booking core sees a sane load and everyone gets a fair, ordered shot rather than a stampede.

2. **Don't serialize on one DB row needlessly.** Contention is naturally sharded *by seat* — 300 seats means up to 300 independent hot rows, not one. The Redis `NX` front-line absorbs the first wave per seat so the DB sees roughly one winning UPDATE per seat instead of thousands of failing ones.

3. **Fail fast, retry elsewhere.** A losing `tryHold` returns immediately (non-blocking) with "seat taken," and the client/UI nudges the user to another available seat. No thread parks; the herd drains in milliseconds per attempt instead of forming a lock convoy.

4. **Backpressure & idempotency for the retry storm.** Mobile clients on flaky networks retry aggressively. Idempotency keys (Section 9) make retries safe; rate-limiting and load-shedding at the edge protect the core. A shed request returns 429, not a corrupted booking.

5. **Read path off the write path.** The seat-map *display* (which seats look available) is served from a cache/read-replica and is allowed to be slightly stale — a user might click a seat that just got taken, and the authoritative `tryHold` will reject it. We never block buys to keep the *display* perfectly fresh; the conditional write is the only thing that must be authoritative. Eventually-consistent reads, strongly-consistent writes.

The mental model: **correctness is already guaranteed by the conditional write, so the on-sale problem is purely a load-management problem** — admission control + per-seat sharding + fail-fast + cached reads. I keep the hot, must-be-correct path (the fenced UPDATE) as small and contention-local as possible, and push everything else off it.

---

## 12. PUSHBACK Moments

**Interviewer (pushback 1):** This is over-engineered. Just wrap the whole booking in a database transaction with `SERIALIZABLE` isolation and let the DB sort it out. Why all the CAS and fencing?

**Candidate:** `SERIALIZABLE` is genuinely correct — it *would* prevent double-booking, and for a low-traffic regional cinema chain I'd absolutely just do that; it's less code and fewer moving parts. I'd push back on it only for the **blockbuster on-sale** case, for two reasons. First, `SERIALIZABLE` on a hot show row produces heavy serialization conflicts and transaction *aborts/retries* under the herd — throughput collapses and tail latency spikes exactly when load is highest. Second, the hold-with-TTL spans a *human* think-and-pay time (minutes); I cannot hold a database transaction open across a user's payment — that pins connections and locks for minutes. So I keep the transaction *short* (the conditional UPDATE is a single-statement, single-row commit) and represent the long-lived hold as *data* (status + expiry) rather than as a held DB lock. That's not over-engineering; it's the minimum needed to hold a lock across human time without freezing the database. For everything below blockbuster scale, I agree the plain transaction wins — I'd let scale decide.

**Interviewer (pushback 2):** Your optimistic CAS retry loops will spin and burn CPU under the herd. Pessimistic locking would be calmer.

**Candidate:** Two responses. First, the retry loop only re-iterates on a *failed CAS against the same seat* — and the moment the seat becomes HELD or BOOKED, the loop exits with `false` immediately; it does not spin while another user holds it. So the unbounded-spin fear doesn't materialize: contention resolves in one or two iterations, then losers leave. Second, pessimistic per-seat locking is a legitimate alternative and I'd reach for it if profiling showed CAS thrash — but pessimistic locks *park* losers, and under a 50k herd that's 50k blocked threads and context-switch storms, which is usually *worse* than fail-fast optimistic. The right answer is to bound contention upstream (admission control) so neither strategy is stressed, and to choose CAS for its fail-fast property so a user who loses A12 instantly gets to try B7. I'd validate with a load test before committing either way — but my default for this access pattern is optimistic + fail-fast.

**Interviewer (pushback 3):** You auto-refund when a hold expires after a successful payment. Users will hate paying and not getting the seat. Just extend the hold when payment starts.

**Candidate:** Extending the hold at payment-start is a good UX improvement and I'd add it — when the user enters the payment flow, I bump `holdExpiry` (a guarded CAS that only extends, never shrinks) to cover the payment window. That makes the expire-after-pay race *rare*. But I won't *remove* the auto-refund safety net, because "rare" isn't "never": a process can pause, a callback can be delayed, an extension can fail. The auto-refund is the correctness backstop that preserves the invariant when the optimization doesn't fire. So: extend the hold to make the bad case rare (UX), *and* keep auto-refund to make the bad case safe (correctness). I won't trade away the safety net for the optimization — I'll keep both.

---

## 13. Closing Recap

**Interviewer:** Wrap it up — what did you build and why is it a strong design?

**Candidate:** I designed the seat-booking core around a single defended invariant: **a seat in a show is sold at most once, under any concurrency, on any number of servers.**

- **Model:** I split the immutable physical catalog (City→Cinema→Screen→Seat) from the per-show mutable `ShowSeat`, which is the atomic unit of contention. `Booking` is the all-or-nothing consistency boundary; services are stateless orchestrators.
- **State machine:** AVAILABLE → HELD(user, TTL) → BOOKED, with BOOKED terminal. Correctness reduces to "AVAILABLE→HELD is an atomic conditional transition, and BOOKED is terminal."
- **Concurrency control:** lock-free CAS (`AtomicReference.compareAndSet`) in-process, generalized to a **fenced conditional UPDATE** in the durable store across servers. Per-*seat* granularity, not per-show, so independent seats proceed in parallel.
- **The hard races, all resolved by making the seat's conditional write the single arbiter:** the 10k-users-1-seat herd (exactly one CAS wins, provable + testable), payment-fail/abandon (release + TTL reclaim), and the expiry-vs-confirm race (guarded CAS on both confirm and sweep, plus auto-refund backstop).
- **Distributed safety:** a TTL lock for liveness, a **fencing token** validated at the durable write for safety — never trusting the lock alone.
- **Idempotency:** keyed booking creation (no double-hold) and keyed charge (no double-charge), making the whole flow retry-safe.
- **Scale:** the on-sale herd is a *load* problem, not a correctness problem — admission control, per-seat sharding, fail-fast, cached reads — precisely because the conditional write already guarantees the invariant.

The thread through all of it: **find the one thing that must be atomic (the seat transition), make exactly that atomic at the lowest correct granularity, fence it for distribution, and treat everything else — holds, payments, herds — as orchestration and load-management around that atomic core.** That separation is what keeps the design both correct under 200k concurrent buyers and simple enough to reason about one `ShowSeat` at a time.

**Interviewer:** Good. That's a strong hire.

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
