# Principal/Staff LLD Deep-Dive: Calendar Scheduler, Card Game, ATM

> One level above standard LLD prep. Assumes you already know "make a class for User/Account." This is about correctness invariants, concurrency, and extensibility under interviewer pushback.

---

## The 90-Minute Build Order (per system)

### Calendar / Meeting Scheduler (build order)
1. **Domain core (10m):** `Event{id, title, owner, TimeRange(start,end UTC), List<Attendee>, RecurrenceRule?}`. Always store **UTC instants + originating TZ id** (not local wall-clock alone). `TimeRange` is `[start, end)` half-open — kills off-by-one overlap bugs.
2. **Conflict detection (15m):** per-calendar `IntervalIndex`. Naive = sort by start + scan; production = interval tree / segment-of-sorted-list. `conflicts(range)` returns overlapping events.
3. **Recurrence (15m):** `RecurrenceRule` (RRULE: FREQ, INTERVAL, BYDAY, COUNT/UNTIL). Store the **rule + exception set (EXDATE)** and **overrides (RECURRENCE-ID → modified instance)**, NOT expanded rows. Expand lazily within a query window.
4. **Free/busy + find-slot (15m):** merge busy intervals across N attendees → invert to free → first gap ≥ duration in working hours.
5. **Booking transaction (15m):** room/resource booking = scarce resource → atomic reserve (CAS / unique constraint) to prevent double-book.
6. **Notifications/RSVP (5m):** observer on event change; per-attendee status.

**Variation points:** RRULE complexity (BYSETPOS, BYMONTH), recurring-with-exceptions, multi-resource (room + projector + person), partial availability, fairness across timezones.

### Card Game (Deck / Poker) (build order)
1. **Cards (10m):** `enum Suit`, `enum Rank` (with `value`), immutable `Card`. Deck = `List<Card>` of all 52, built from `Suit × Rank`.
2. **Shuffle (5m):** **Fisher-Yates** (in-place, unbiased). Inject `Random`/RNG seed for testability + `SecureRandom` for real money.
3. **Deal / game flow (15m):** `Dealer` deals to `Player` hands; deck as a stack (deal from top). Model turn flow with **State** (Betting → Dealing → Showdown).
4. **Hand evaluation (20m):** `HandEvaluator` **Strategy** per game (Poker/Blackjack). Poker: classify 5 best of 7 → `HandRank{category, tiebreakers}` comparable.
5. **Comparator / winner (10m):** total order on `HandRank` (category first, then kicker list).
6. **Extensibility (5m):** new game = new `Game` + `HandEvaluator` strategy, reuse Card/Deck.

**Variation points:** 7-card best-5, wild cards/jokers, multi-deck shoe, side pots, RNG audit.

### ATM (build order)
1. **State machine (15m):** `Idle → CardInserted → Authenticated → SelectingTxn → Dispensing/Depositing → Idle`. Each state handles only valid transitions.
2. **Hardware ports (10m):** interfaces `CardReader`, `PinPad`, `CashDispenser`, `Screen`, `Printer`, `BankService`. Code to interfaces (test with fakes).
3. **Auth (5m):** PIN verify via `BankService` (never store PIN); lockout after N tries.
4. **Withdraw transaction (20m):** the crown jewel — **two-phase debit+dispense**, never debit without dispensing (see drill).
5. **Cash inventory / dispenser (15m):** greedy denomination algorithm + "can't make amount" check.
6. **Session/concurrency (10m):** one card per session; account-level locking at bank; idempotent txns.

**Variation points:** multi-currency, deposits with hold, fees, network partition to bank, receipt/audit.

---

## Killer Follow-Up Questions & Model Answers

**1. How do you store recurring events without exploding rows?**
Store the **RRULE + DTSTART** once. Keep a set of **EXDATE** (cancelled instances) and **RECURRENCE-ID overrides** (one instance moved/edited). Expand on read within `[windowStart, windowEnd)` only. "This and following" edit = split: terminate old rule with `UNTIL`, create new series from the change point.

**2. How do you detect a conflict efficiently?**
Half-open intervals overlap iff `a.start < b.end && b.start < a.end`. For one calendar with k events: **sweep line** — sort 2k endpoints, +1 on start / −1 on end; any prefix count >1 = overlap. For repeated queries against a fixed set, build an **interval tree** (`O(log n + m)` per query). Don't do `O(n²)` pairwise.

**3. Find a common free slot across N calendars of duration D.**
Collect all busy intervals from N attendees, **merge overlapping** busy (sort by start, sweep), then **invert** within the search window ∩ working hours → free gaps. Return first gap with `length ≥ D`. Complexity `O(M log M)` for M total busy intervals. (See drill 1.)

**4. Two requests book the last conference room at once — no double-book?**
Resource booking must be **atomic**. Options: (a) DB unique constraint on `(resource_id, time_bucket)` overlap — use exclusion constraint / serializable txn; (b) **CAS**: `slot.compareAndSet(FREE, reservedBy)`; (c) per-resource lock + check-then-set in critical section. Reservation returns success to exactly one. Booking confirmation should be **idempotent** via client token.

**5. Time zones & DST correctness?**
Store instants in **UTC** + the **IANA TZ id** of the rule (e.g., `America/New_York`), never a fixed offset. Recurring "9am daily" means 9am **local wall time**; expand by adding calendar days in the TZ then resolving to UTC, so the UTC instant shifts across DST. Handle **gaps** (skipped 2:30am spring-forward → roll forward) and **overlaps** (fall-back → pick earlier). Use `ZonedDateTime`, not `Instant` arithmetic, for "every day at 9".

**6. Prove your shuffle is unbiased.**
Fisher-Yates: for `i` from n−1 down to 1, swap `a[i]` with `a[rand(0..i)]`. Produces each of n! permutations with equal probability. The **naive** "for each i swap with rand(0..n−1)" gives nⁿ outcomes, not divisible by n! → biased. (See drill 2.)

**7. How is the poker evaluator extensible to new games?**
`HandEvaluator` is a **Strategy** interface: `HandRank evaluate(List<Card> cards)`. Poker, Blackjack, Big-Two each implement it. `HandRank` carries `Category` (enum, ordinal = strength) + ordered `tiebreakers` so it's `Comparable`. A new game adds an evaluator + `Game` subclass; Card/Deck/Dealer untouched (Open/Closed).

**8. Model dealing and turn order.**
Deck is a stack; `deal()` pops from top (fail if empty). Game flow is **State**: each `GameState` exposes legal actions and the next state. Player turn rotation via a circular structure; `State` rejects out-of-turn actions instead of `if` soup.

**9. Walk the ATM state machine.**
`IdleState.insertCard() → CardInserted`; `CardInserted.enterPin() → Authenticated | Locked`; `Authenticated.selectTxn() → Transaction`; on completion or timeout → eject card → `Idle`. Each state implements the `ATMState` interface and only legal transitions; illegal events are no-ops or errors. No global `if (status == ...)`.

**10. Guarantee you never debit without dispensing cash.**
**Two-phase + reservation.** Phase 1: reserve cash in dispenser (check inventory can make amount) AND place a **hold/authorization** on the account. Phase 2: physically dispense; only on confirmed dispense do you **commit** the debit. If dispense fails → **release hold** (no debit). If debit commit fails after dispense → reconciliation/compensating entry; prefer ordering so the irreversible physical act is last and idempotent. (See drill 3.)

**11. Cash dispenser: which notes to give, and "can't make amount"?**
**Greedy** works for canonical denomination sets (e.g., {100,50,20,10}): take largest note ≤ remaining, repeat. If remainder ≠ 0 OR a denomination runs out → reject ("cannot dispense this amount"). For **non-canonical** sets greedy can fail where a solution exists → use **DP / coin-change** to be correct. Always validate against current inventory, then atomically decrement.

**12. ATM concurrency / sessions.**
One physical ATM = one session at a time (single card slot) — local concurrency is low. The real contention is the **account at the bank**: serialize via account-level lock or optimistic version (`balance` with `expectedVersion`), and make the withdraw **idempotent** with a transaction id so retries after timeout don't double-debit.

**13. Handle a network partition mid-withdraw (ATM↔bank)?**
Don't dispense on uncertainty. If the debit request times out: do **not** dispense; query txn status by idempotency key on reconnect. Bank holds authoritative ledger; ATM is a thin client. Stand-in/offline mode (small limit) is a business decision with reconciliation risk — call it out.

**14. RSVP / notify attendees when an event changes — design?**
**Observer**: `Event` publishes change events; subscribers = notification service, attendee calendars. Decouple via an event bus so adding SMS/email channels doesn't touch core. Idempotent delivery + dedup keys.

**15. Two people edit the same event concurrently?**
Optimistic concurrency: each `Event` has a `version`; update is `WHERE version = expected`. Loser gets a conflict and re-merges. For recurring edits, conflict is per-instance via RECURRENCE-ID, so editing instance A and instance B doesn't collide.

---

## Interviewer Pushback → Your Defense

1. **"Why not just store every recurring occurrence as a row?"**
   → Unbounded series (no UNTIL) can't be materialized; storage/write amplification on rule edit. Store rule + EXDATE + overrides; expand lazily. I'll precompute a **materialized window** (e.g., next 90 days) only as a read cache.

2. **"Your overlap check missed adjacent meetings (9–10 and 10–11)."**
   → I use **half-open `[start,end)`** intervals; overlap is strict `<`, so back-to-back don't conflict. That's intentional and documented.

3. **"Greedy dispenser is wrong."**
   → For the canonical denomination set it's provably optimal and O(#denoms). I guard with a feasibility check; if the bank ever uses non-canonical denominations I switch the strategy to DP coin-change behind the same `DispenseStrategy` interface — no caller change.

4. **"Math.random() shuffle is fine."**
   → Two issues: it can be **biased** if implemented as naive swap, and for real-money games it's predictable. Fisher-Yates fixes bias; `SecureRandom` fixes predictability. I keep RNG injectable for deterministic tests + audit.

5. **"You debited then the dispenser jammed."**
   → That's exactly why I never commit the debit before confirmed dispense. Phase-1 places a hold; commit happens only on dispense success. On jam → release hold, no money lost. Reconciliation job catches the rare commit-after-dispense gap.

6. **"State pattern is overkill for an ATM."**
   → A status enum + ifs scatters transition rules and invites illegal transitions (PIN entry while idle). State centralizes legal transitions per state, makes adding a "deposit" flow local. The cost is a few small classes.

7. **"Find-slot across timezones is unfair to one region."**
   → Free/busy is computed on UTC instants so it's correct; **fairness** is a ranking policy on candidate slots (penalize out-of-working-hours per attendee TZ), pluggable as a `SlotScorer`. Correctness and policy are separated.

8. **"Requirements changed: rooms now need approval."**
   → Booking becomes a **state**: `Requested → Approved/Rejected → Confirmed`. The atomic reservation still holds the slot during `Requested` (with TTL) so it isn't double-promised; approval just transitions state. No change to conflict logic.

---

## L5 vs L7 Answer Deltas

1. **Recurrence** — L5: store occurrences / simple "every week." L7: RRULE + EXDATE + RECURRENCE-ID overrides, lazy windowed expansion, "this-and-following" split semantics.

2. **Conflict detection** — L5: nested-loop pairwise overlap. L7: half-open intervals, sweep line / interval tree, complexity stated, chosen per query pattern.

3. **Concurrency** — L5: `synchronized` everywhere. L7: names the *invariant* (no double-book / no debit-without-dispense), picks CAS vs lock vs serializable txn deliberately, idempotency keys.

4. **Time** — L5: stores local time or fixed offsets. L7: UTC + IANA TZ, DST gap/overlap resolution, ZonedDateTime for wall-clock recurrence.

5. **Shuffle** — L5: "shuffle the list." L7: Fisher-Yates, proves unbiased vs naive, SecureRandom + injectable RNG for audit.

6. **Extensibility** — L5: adds `if (game == POKER)`. L7: Strategy/State, Open-Closed, shows new game = new class, no edits to core.

7. **Failure handling** — L5: happy path. L7: partition mid-withdraw, dispenser jam, reconciliation/compensating actions, eventual consistency tradeoffs called out.

---

## Algorithm/Concurrency Drills (worked)

### Drill 1 — Find common free slot across N calendars
```java
record Interval(long start, long end) {}  // epoch millis, [start,end)

Optional<Interval> firstFreeSlot(List<Interval> busyAll, long winStart,
                                 long winEnd, long durationMs) {
    // 1. merge busy
    busyAll.sort(Comparator.comparingLong(Interval::start));
    List<Interval> merged = new ArrayList<>();
    for (Interval iv : busyAll) {
        long s = Math.max(iv.start(), winStart), e = Math.min(iv.end(), winEnd);
        if (s >= e) continue;                       // outside window
        if (!merged.isEmpty() && s <= merged.get(merged.size()-1).end()) {
            Interval last = merged.remove(merged.size()-1);
            merged.add(new Interval(last.start(), Math.max(last.end(), e)));
        } else merged.add(new Interval(s, e));
    }
    // 2. invert -> first gap >= duration
    long cursor = winStart;
    for (Interval b : merged) {
        if (b.start() - cursor >= durationMs)
            return Optional.of(new Interval(cursor, cursor + durationMs));
        cursor = Math.max(cursor, b.end());
    }
    if (winEnd - cursor >= durationMs)
        return Optional.of(new Interval(cursor, cursor + durationMs));
    return Optional.empty();
}
```
`O(M log M)`, M = total busy intervals. Working-hours filter = intersect each attendee's busy + the complement of their working window before merge.

### Drill 2 — Fisher-Yates vs naive bias
```java
// CORRECT: each of n! permutations equally likely
void shuffle(Card[] a, Random rng) {
    for (int i = a.length - 1; i > 0; i--) {
        int j = rng.nextInt(i + 1);   // 0..i inclusive
        Card t = a[i]; a[i] = a[j]; a[j] = t;
    }
}
// BIASED: swap each i with any index 0..n-1
//   -> n^n equally-likely execution paths, but n^n % n! != 0,
//      so some permutations are over-represented (e.g., n=3 -> 27 paths / 6 perms).
```
Proof sketch: at step i, element placed at position i is uniform over the i+1 remaining unplaced → by induction every permutation has probability 1/n!. Real money ⇒ `SecureRandom`; tests ⇒ seeded `Random` for reproducibility.

### Drill 3 — ATM debit+dispense atomicity + rollback
```java
// Invariant: account is debited IFF cash physically left the machine.
void withdraw(Account acct, long amount, String txnId) {
    if (!dispenser.canDispense(amount))            // feasibility first
        throw new CannotDispense(amount);
    Hold hold = bank.authorize(acct, amount, txnId); // phase 1: reserve, no debit
    try {
        DispenseResult r = dispenser.dispense(amount, txnId); // irreversible act
        if (r.success()) {
            bank.commit(hold, txnId);              // phase 2: now debit (idempotent)
        } else {
            bank.release(hold, txnId);             // no debit, no money lost
        }
    } catch (DispenseTimeout e) {
        // unknown physical state: do NOT auto-commit.
        bank.flagForReconciliation(hold, txnId);   // human/async resolves
    }
}
```
Key choices: feasibility check before any account mutation; **physical dispense is the last reversible-ordered step**; `txnId` makes `authorize/commit/release` **idempotent** so retries never double-debit; ambiguous timeout goes to reconciliation rather than guessing.

---

## Curveballs & "Extend the Design"

1. **Recurring meeting, cancel just next Tuesday.** → add date to **EXDATE**; series rule unchanged. Move next Tuesday only → **RECURRENCE-ID override** instance with new time.

2. **Multi-resource booking (room + projector + the VP).** → reservation must atomically acquire **all** resources or none → 2-phase: tentatively hold each with TTL, confirm only if all held, else release (avoid deadlock via ordered acquisition or hold-with-timeout).

3. **Add Blackjack.** → new `BlackjackEvaluator implements HandEvaluator` (bust > 21, ace 1/11), new `BlackjackState` flow; Card/Deck/Dealer reused unchanged.

4. **Multi-currency ATM.** → `Money{amount, Currency}`; per-currency `CashInventory` and `DispenseStrategy`; FX handled by bank, not the dispenser. State machine adds a currency-selection state.

5. **Receipt / audit trail.** → every txn emits an **immutable, append-only** audit record (txnId, before/after balance ref, dispensed denominations, timestamp). Receipt is a render of it; audit log is the source of truth for disputes.

6. **Jokers / wild cards in poker.** → `HandEvaluator` resolves wilds to the best substitution; `Card` gains an `isWild` flag. Evaluator change only.

7. **Calendar "first available slot honoring working hours + travel buffer."** → extend `SlotScorer`/free-slot to subtract per-attendee working windows and add a fixed buffer before/after candidate slots; same merge-then-invert pipeline.

---

## Instant Red Flags (+ fixes)

- **Naive swap shuffle** (`swap i with rand(0..n-1)`) → biased. **Fix:** Fisher-Yates `rand(0..i)`.
- **Predictable RNG for money games** (`Math.random`). **Fix:** `SecureRandom`, audited seed.
- **Debit before dispense** (or no rollback on jam). **Fix:** two-phase authorize→dispense→commit; release on failure; reconciliation on timeout.
- **Double-book** from check-then-act without atomicity. **Fix:** CAS / unique-exclusion constraint / serializable txn; idempotent confirm.
- **Storing every recurrence as rows** (unbounded, write-amplifying). **Fix:** RRULE + EXDATE + overrides, lazy windowed expansion.
- **Local time / fixed offset storage** → DST bugs. **Fix:** UTC instant + IANA TZ id; ZonedDateTime for wall-clock rules.
- **Closed `[start,end]` intervals** → adjacent meetings falsely conflict. **Fix:** half-open `[start,end)`.
- **`if (status==...)` ATM logic** → illegal transitions. **Fix:** State pattern.
- **`O(n²)` pairwise overlap** at scale. **Fix:** sweep line / interval tree.
- **Greedy dispenser on non-canonical denominations.** **Fix:** DP coin-change behind a strategy.

---

## Memorize-Cold Cheat Sheet

**Calendar / recurrence / conflict**
- Store: `Event{UTC range, TZ id, RRULE?, EXDATE set, overrides}`. Expand **lazily** in a window.
- Overlap (half-open): `a.start < b.end && b.start < a.end`.
- Many events: **sweep line** (sort endpoints, +1/−1) or **interval tree** `O(log n + m)`.
- Free slot: merge busy → invert in window∩workhours → first gap ≥ D. `O(M log M)`.
- TZ: UTC instant + IANA id; ZonedDateTime for "9am daily"; handle DST gap/overlap.
- No double-book: atomic CAS / exclusion constraint; idempotent confirm; optimistic `version` for edits.

**Card / deck / hand**
- `Suit × Rank → 52 immutable Cards`; deck = stack, deal from top.
- Shuffle: **Fisher-Yates** `for i=n-1..1: swap(i, rand(0..i))`; `SecureRandom` for money; inject RNG.
- `HandEvaluator` **Strategy** per game; `HandRank{Category ordinal, tiebreakers}` `Comparable`.
- Flow: **State** (Betting→Dealing→Showdown); new game = new evaluator + state, core untouched.

**ATM**
- States: `Idle→CardInserted→Authenticated→Transaction→(eject)→Idle`; **State pattern**, no status-ifs.
- Ports as interfaces: CardReader/PinPad/Dispenser/BankService (fakes in tests).
- Withdraw invariant: **debited IFF dispensed.** `canDispense → authorize(hold) → dispense → commit | release`; timeout → reconcile. Idempotent via `txnId`.
- Dispenser: **greedy** for canonical denoms + feasibility check; **DP coin-change** for non-canonical; decrement inventory atomically.
- Contention is at the **account** (bank), not the slot: account lock / optimistic version + idempotency.
