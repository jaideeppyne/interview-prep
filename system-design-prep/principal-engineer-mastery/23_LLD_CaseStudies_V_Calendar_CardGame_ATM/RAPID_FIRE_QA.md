# RAPID-FIRE Q&A — Calendar/Scheduler, Card Game, ATM (FAANG Principal/Staff LLD)
## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

Flashcard bank. Cover the answer, recall, flip. Each answer is interview-tight.

---

## Calendar / Meeting Scheduler

**Q [must]:** What are the core entities in a meeting scheduler?
**A:** `User`, `Event`/`Meeting`, `Calendar` (per-user collection), `Room`/`Resource`, `RecurrenceRule`, and `Invitation`/`Attendee` with RSVP status. An `Event` references organizer, attendees, time range, location/room, and an optional recurrence.

**Q [must]:** How do you model a time interval to make overlap logic clean?
**A:** Store `[start, end)` half-open instants in UTC; half-open means back-to-back meetings (9–10, 10–11) don't falsely overlap. Keep the original timezone ID separately for display and DST-correct recurrence.

**Q [must]:** What is the overlap predicate for two intervals?
**A:** Two intervals `[s1,e1)` and `[s2,e2)` overlap iff `s1 < e2 && s2 < e1`. With half-open ranges, equality at the boundary correctly does not count as overlap.

**Q [must]:** How do you detect conflicts among N events efficiently in a single calendar?
**A:** Sort by start, sweep keeping the last end; a conflict exists when `current.start < prevMax.end`. O(N log N). For "find all overlapping pairs," use a sweep line with an active-set ordered by end time.

**Q [must]:** When do you reach for an interval tree instead of a sweep?
**A:** When the event set is dynamic and you repeatedly query "what overlaps [s,e)?" — an augmented balanced BST (each node stores subtree max-end) gives O(log N) insert/delete and O(log N + k) stabbing/overlap queries.

**Q [deep]:** How does the interval tree's max-end augmentation prune the search?
**A:** At each node, if the left subtree's `maxEnd <= query.start`, no left interval can overlap, so you skip left entirely; otherwise recurse left, then check the node, then conditionally recurse right. This yields the logarithmic bound.

**Q [must]:** What's an alternative to an interval tree for booking queries?
**A:** A segment tree over discretized time, or a simple ordered map (TreeMap) of start→event for range scans. For room booking specifically, a per-room `TreeMap<start, interval>` plus `floorKey`/`ceilingKey` checks is often enough and simpler.

**Q [must]:** Walk through find-common-free-slot for K attendees.
**A:** Merge every attendee's busy intervals into one sorted busy list, sweep to union them (busy timeline), then the gaps between merged busy blocks within the working-hours window that are ≥ meeting duration are the candidate slots. O(M log M) where M = total busy intervals.

**Q [must]:** How do you union overlapping busy intervals?
**A:** Sort by start; iterate maintaining a current merged block; if next.start ≤ current.end, extend current.end = max(current.end, next.end), else emit current and start a new block. The complement within working hours is the free time.

**Q [must]:** How do you incorporate per-attendee working hours and time zones into slot finding?
**A:** Convert each attendee's working-hours mask into UTC busy intervals (so off-hours are "busy"), then intersect the free sets. The common free set is the intersection of all attendees' free intervals, computed by a multi-list sweep with a counter of "how many are free."

**Q [must]:** Earliest-slot vs all-slots — how do the algorithms differ?
**A:** Earliest: stop the sweep at the first gap ≥ duration. All-slots: emit every qualifying gap. Both share the same merged-busy-timeline; only the termination/collection differs.

**Q [must]:** How do you store a recurring event compactly?
**A:** Store the series as a single master event plus an RRULE (iCalendar RFC 5545), not as materialized instances. Materialize occurrences lazily within the queried window via expansion.

**Q [must]:** What does an RRULE express?
**A:** FREQ (DAILY/WEEKLY/MONTHLY/YEARLY), INTERVAL, plus refinements BYDAY, BYMONTHDAY, BYMONTH, BYSETPOS, and a stop condition COUNT or UNTIL. Example: `FREQ=WEEKLY;BYDAY=MO,WE;INTERVAL=1;COUNT=10`.

**Q [must]:** How do you expand an RRULE into occurrences for a date window?
**A:** Generate candidate start instants from DTSTART by stepping FREQ×INTERVAL, apply BY* filters, clip to [windowStart, windowEnd], and stop at COUNT/UNTIL. Compute in the event's local timezone, then convert to UTC so DST is handled correctly.

**Q [deep]:** Why expand recurrence in local time, not UTC?
**A:** A "9 AM daily" meeting should stay 9 AM local across DST transitions; if you step by fixed UTC durations you drift by an hour. So step in local wall-clock, then localize→UTC per occurrence.

**Q [must]:** How do you represent a modified or deleted single occurrence (exception)?
**A:** Store EXDATE for cancellations and override/exception events (RECURRENCE-ID pointing at the original instant) for modified ones. During expansion, remove EXDATEs and replace matching instants with their overrides.

**Q [must]:** What is RECURRENCE-ID and why is it needed?
**A:** It identifies which occurrence of a series an override applies to (the original start instant of that instance). It lets "this and only this Tuesday moved to 3 PM" coexist with the unchanged series.

**Q [must]:** "This and following" edits — how are they modeled?
**A:** Split the series: set UNTIL on the original RRULE just before the edit point, and create a new series starting at the edit point with the modified rule. This avoids per-instance overrides for forward changes.

**Q [must]:** How do you handle an RRULE that generates an invalid date (e.g., BYMONTHDAY=31 in February)?
**A:** Per RFC 5545, invalid dates are skipped (not clamped) unless you intentionally use rules like BYMONTHDAY=-1 (last day). Document the chosen semantics; most calendars skip.

**Q [must]:** How do you store timezones correctly?
**A:** Store the IANA timezone ID (e.g., `America/New_York`), not a fixed UTC offset, because offsets change with DST. Persist event instants as UTC + the originating tz ID for recurrence and display.

**Q [must]:** What's the danger of storing only a UTC offset?
**A:** Offsets are point-in-time; `-05:00` becomes `-04:00` under DST. Future recurring events computed from a frozen offset will be wrong after the next transition. Always keep the zone ID.

**Q [must]:** How do you handle the DST "spring forward" gap (a wall-clock time that doesn't exist)?
**A:** Define a policy: shift forward to the next valid instant (common) or reject. Use a library (`ZonedDateTime`) that surfaces the gap rather than silently producing a wrong instant.

**Q [must]:** How do you handle the DST "fall back" overlap (a wall-clock time that occurs twice)?
**A:** Pick the earlier or later offset by policy (java.time defaults to the earlier/pre-transition offset). Be explicit so reminders fire exactly once.

**Q [must]:** Two users in different time zones — how do you show a shared meeting?
**A:** Store one canonical UTC instant; render per viewer by converting to their local zone. The single source of truth means no ambiguity even across DST boundaries.

**Q [deep]:** How do you guarantee a room is never double-booked under concurrency?
**A:** Make the conflict-check-and-insert atomic: a DB transaction with `SERIALIZABLE` isolation, or a unique-exclusion constraint (Postgres `EXCLUDE USING gist (room WITH =, tsrange(start,end) WITH &&)`), so overlapping inserts fail at the DB level.

**Q [must]:** Why isn't "check then insert" in application code safe?
**A:** It's a TOCTOU race: two requests both read "free," both pass the check, both insert → double-book. You need DB-enforced mutual exclusion or a lock on the resource for the time window.

**Q [deep]:** What locking strategy avoids double-booking without serializable isolation?
**A:** Pessimistic: `SELECT ... FOR UPDATE` on the room row (or a per-room advisory lock) before the overlap check + insert in the same transaction. Serializes bookings per room while allowing different rooms to proceed in parallel.

**Q [must]:** How would optimistic concurrency handle booking?
**A:** Read with a version/timestamp, attempt insert, and rely on the unique-exclusion constraint to reject conflicts; on failure, return 409 and let the client retry or pick another slot. Good when contention is low.

**Q [must]:** How do you scale room booking horizontally while keeping atomicity?
**A:** Shard/partition the lock by room ID so each room serializes independently; the exclusion constraint lives in the room's partition. Different rooms never contend, so throughput scales with room count.

**Q [must]:** How do you send reminders/notifications reliably?
**A:** Compute next-fire instants, enqueue into a delay queue / timer-wheel keyed by UTC time; on fire, deliver via a notification service with idempotency keys so retries don't double-notify. Recompute on event edits.

**Q [must]:** How do you avoid sending duplicate reminders after a server restart or retry?
**A:** Idempotency key = (eventId, occurrenceInstant, channel); persist "sent" markers and check-before-send. At-least-once delivery + dedup gives effectively-once.

**Q [must]:** How do you query "my agenda for next week" with recurring events efficiently?
**A:** Fetch non-recurring events by indexed time range, plus all series whose [DTSTART, UNTIL] overlaps the window, expand each series only within the window, apply EXDATE/overrides, then merge-sort. Bounded expansion keeps it cheap.

**Q [must]:** What index supports time-range agenda queries?
**A:** A B-tree on `start` (and a composite on `(calendar_id, start)`), or for overlap queries a GiST index on a range type. Range partitioning by month helps prune old data.

**Q [must]:** How do you handle attendee RSVP and partial acceptance?
**A:** Each `Attendee` has a status enum (NEEDS_ACTION/ACCEPTED/DECLINED/TENTATIVE) independent of the master event; TENTATIVE may count as soft-busy in free/busy. The organizer view aggregates statuses.

**Q [must]:** Free/busy privacy — how do you expose availability without leaking details?
**A:** Return only opaque busy intervals (no title/attendees) from a free/busy endpoint; honor per-event visibility flags so private events still mark busy but reveal nothing. This separates scheduling from content access.

**Q [must]:** What design pattern fits notification delivery across channels (email/push/SMS)?
**A:** Strategy per channel behind a `NotificationChannel` interface, selected by user preference; optionally Observer so the event-change publisher notifies subscribed channels. Keeps adding a channel open/closed-compliant.

**Q [must]:** How do you keep event-edit logic from becoming a god method?
**A:** Use Command objects for edit operations (MoveEvent, ChangeRecurrence, AddAttendee) enabling undo/audit, and a small state/scope enum (THIS / THIS_AND_FOLLOWING / ALL) that routes to the right expansion mutation.

**Q [must]:** How do you handle very long or infinite recurrences (no COUNT/UNTIL)?
**A:** Never materialize; always expand lazily within a bounded query window and cap expansion (e.g., max horizon). Store the rule, compute on read. Guard against pathological rules with an occurrence cap.

---

## Card Game (Deck / Poker)

**Q [must]:** What are the core entities for a card game engine?
**A:** `Card` (rank+suit, ideally immutable), `Deck` (ordered list with shuffle/deal), `Hand`, `Player`, and a `Game`/`Round` controller. Keep `Card` value-typed and comparable.

**Q [must]:** How do you model rank and suit cleanly?
**A:** Enums `Suit{CLUBS,DIAMONDS,HEARTS,SPADES}` and `Rank{TWO..ACE}` with an intrinsic ordinal/value; `Card` is an immutable `(Rank, Suit)` with `equals`/`hashCode`. Enums prevent invalid cards by construction.

**Q [must]:** Why make `Card` immutable?
**A:** Cards are shared across hands, discard piles, and evaluators; immutability avoids aliasing bugs and makes them safe as map keys and across threads. Construct once, reuse.

**Q [must]:** How do you build a standard 52-card deck?
**A:** Nested loop over `Suit × Rank` producing 52 immutable cards into a list. A 52-card deck is the Cartesian product; jokers or multi-deck shoes are variations of the factory.

**Q [must]:** What's the correct shuffle algorithm and why?
**A:** Fisher-Yates (Knuth): for i from n−1 down to 1, swap a[i] with a[random(0..i)] inclusive. It produces each of n! permutations with equal probability in O(n) time and O(1) extra space.

**Q [deep]:** Why is `sort(cards, key=random())` or naive swap-with-any-index biased?
**A:** Swapping each i with a random index in [0, n−1] yields n^n equally likely execution paths, which is not divisible by n!, so some permutations are over-represented. Fisher-Yates restricts the range to [0, i] to give exactly n! outcomes.

**Q [deep]:** State the off-by-one bug interviewers look for in Fisher-Yates.
**A:** The random bound must be inclusive of i (`random(0..i)`), allowing an element to stay in place. Excluding i (`random(0..i-1)`) makes it Sattolo's algorithm, which generates only cyclic permutations — biased for shuffling.

**Q [must]:** How do you make a shuffle fair and unpredictable for real-money play?
**A:** Use a CSPRNG (e.g., `SecureRandom`), seed from a high-entropy source, and avoid modulo bias by rejection-sampling the random index. Predictable PRNGs (Mersenne, `Random(seed)`) are exploitable.

**Q [must]:** What is modulo bias and how do you avoid it?
**A:** Taking `rand() % (i+1)` skews toward lower indices when the RNG range isn't a multiple of (i+1). Use a bounded uniform generator (`nextInt(bound)`) or rejection sampling to keep it uniform.

**Q [must]:** How do you make a shuffle reproducible for testing?
**A:** Inject the RNG (dependency injection) so tests pass a seeded `Random`; production passes `SecureRandom`. The algorithm stays identical; only the source of randomness changes.

**Q [must]:** How do you deal cards and prevent dealing the same card twice?
**A:** Deal from the shuffled deck by advancing a deal index/pointer (or popping the top), never by random access. Single source of truth (the deck) guarantees no duplicates.

**Q [must]:** Design the poker hand evaluator's class structure.
**A:** A `HandEvaluator` returns a `HandRank` (category enum: HIGH_CARD..STRAIGHT_FLUSH) plus tiebreak kickers. Use the Strategy pattern: one evaluator per category, or a chain that tests strongest-first and returns the first match.

**Q [must]:** Why Strategy/Chain-of-Responsibility for hand evaluation?
**A:** Each ranking rule (flush, straight, full house) is an independent strategy; testing strongest-first and short-circuiting keeps the controller open for new variants (e.g., five-card draw vs. Texas Hold'em) without a giant if-else. Open/closed compliant.

**Q [must]:** How do you compare two hands of the same category?
**A:** Produce a comparable tiebreak vector: a category ordinal followed by ranks in significance order (e.g., for full house: trip rank then pair rank). Compare vectors lexicographically. This collapses ties to a single comparator.

**Q [must]:** How do you evaluate the best 5-card hand from 7 cards (Hold'em)?
**A:** Either enumerate all C(7,5)=21 combinations and take the max by the comparator, or use frequency/bitmask tricks: count rank multiplicities and suit counts to detect flush/straight directly. 21 combos is trivially fast and simplest to get correct.

**Q [must]:** How do you detect a straight, including the wheel (A-2-3-4-5)?
**A:** Map ranks to a set/bitmask and scan for 5 consecutive bits; additionally test the special low-Ace straight by treating Ace as 1. The wheel is the classic edge case interviewers probe.

**Q [must]:** How do you detect flush and full house succinctly?
**A:** Flush: any suit appears ≥5 times (suit-count array). Full house / quads / trips / pairs: build a rank→count histogram and inspect the multiset of counts (e.g., {3,2} = full house). Histograms make category detection O(n).

**Q [must]:** How do you keep the game loop testable and rules swappable?
**A:** Model game flow as a State machine (e.g., Hold'em: PREFLOP→FLOP→TURN→RIVER→SHOWDOWN) and inject the evaluator/deck via interfaces. State transitions are explicit and unit-testable.

**Q [must]:** Where does randomness live so the engine stays deterministic in tests?
**A:** Behind a `Shuffler`/`RandomSource` interface injected into the deck. Tests stub a deterministic sequence; production uses CSPRNG. The rest of the engine is pure and deterministic.

**Q [must]:** How would you support multiple card games on one engine?
**A:** Extract a `Game` interface plus a `RulesEngine`/`HandEvaluator` strategy and a configurable deck factory (52, with jokers, multi-deck). Game-specific logic lives in its own strategy; shared deck/shuffle/deal is reused.

**Q [must]:** How do you prevent cheating via predictable deck state on a server?
**A:** Keep the deck order server-side only, never send unrevealed cards to clients, use a CSPRNG, and optionally commit-reveal (publish a hash of the shuffled deck pre-deal, reveal seed post-hand) for provable fairness. Clients see only what the rules permit.

**Q [must]:** Concurrency concern in a multiplayer card game?
**A:** Player actions on shared game state must be serialized — use a per-table single-threaded actor/queue or a lock around the game's mutable state, so two actions can't both consume the same card or both act out of turn.

---

## ATM

**Q [must]:** What are the ATM's core components?
**A:** `CardReader`, `Keypad`, `Screen`, `CashDispenser`, `DepositSlot`, a `BankService` gateway, and an `ATM`/`ATMController` orchestrating a session. The controller is driven by a state machine.

**Q [must]:** Why model the ATM as a State machine?
**A:** ATM behavior is mode-dependent: the same "insert card" or "enter PIN" event means different things per state. States (Idle, CardInserted, Authenticated, SelectingTransaction, Dispensing) encapsulate allowed transitions, eliminating sprawling conditionals.

**Q [must]:** List the typical ATM states and transitions.
**A:** IDLE →(insert card)→ CARD_INSERTED →(valid PIN)→ AUTHENTICATED →(select op)→ TRANSACTION → DISPENSING/PRINTING → (eject card) → IDLE. Failures route back (e.g., bad PIN → CARD_INSERTED or eject after N tries).

**Q [must]:** How does the State pattern map to code here?
**A:** An `ATMState` interface with methods like `insertCard()`, `enterPin()`, `selectOperation()`, `dispenseCash()`; each concrete state implements only valid actions and returns the next state. The context delegates the current event to the current state.

**Q [must]:** What's the single most important invariant in withdrawal?
**A:** Never debit the account without dispensing cash, and never dispense without debiting. The two must be atomic or compensatable — a partial outcome that loses customer money or bank money is unacceptable.

**Q [must]:** How do you order debit and dispense, and why?
**A:** Reserve/authorize and debit at the bank first, then dispense; if dispensing fails (jam, insufficient cash), immediately issue a compensating reversal/credit. Debiting first prevents handing out cash you can't recover; the reversal protects the customer.

**Q [must]:** Why not dispense first, then debit?
**A:** If the debit fails after cash is out (network drop, insufficient funds discovered late), the bank loses money with no recourse. Authorize-then-debit-then-dispense-then-compensate keeps the bank safe and the customer made whole.

**Q [must]:** How do you make debit-then-dispense reliable across a flaky network?
**A:** Treat it as a saga: debit (with idempotency key), attempt dispense, and on dispense failure run a compensating credit. Persist each step's outcome so a crash mid-flow can be reconciled, not lost.

**Q [must]:** Why are idempotency keys essential for the debit call?
**A:** A timeout doesn't tell you if the debit succeeded; retrying without an idempotency key could double-charge. The key lets the bank dedupe so retries are safe (exactly-once effect).

**Q [must]:** How do you handle a dispense failure after a successful debit?
**A:** Detect the jam/short-count from the dispenser, halt, and submit a reversal transaction (same idempotency lineage) to credit the account back, then log for reconciliation. The customer's balance is restored.

**Q [must]:** What if the reversal itself fails?
**A:** Persist a pending-reversal record and retry asynchronously with backoff; surface to a reconciliation/settlement process so it's never silently dropped. Durability of the compensation intent is the safety net.

**Q [must]:** Describe the cash-dispensing (denomination) algorithm.
**A:** Greedy from largest denomination down: take as many of each bill as fit while inventory allows, subtract, continue. Fast and correct for canonical currency systems (each denom is a multiple-friendly superset of smaller ones).

**Q [must]:** When does greedy denomination dispensing fail, and what's the fix?
**A:** Greedy can fail when a denomination is out of stock or for non-canonical sets (e.g., {1,3,4} making 6). Fall back to a DP / bounded-knapsack that respects per-denomination inventory to find a valid combination or report "can't dispense."

**Q [must]:** How do you incorporate limited bill inventory into dispensing?
**A:** Bound each denomination by its available count: at each step take `min(amount/denom, inventoryCount)`. If the remainder can't be made exactly, reject the amount before any debit — fail fast.

**Q [must]:** Why must dispensability be checked before debiting?
**A:** To honor the never-debit-without-dispense invariant, validate that the exact amount can be assembled from current inventory first; only then authorize/debit and physically dispense. Avoids a debit you'd have to reverse.

**Q [must]:** How do you keep the cash inventory consistent with actual dispensing?
**A:** Decrement inventory only after the dispenser confirms bills released, within the same atomic transaction/record; on jam, reconcile counts from the dispenser's reported actual count. Inventory mirrors physical reality, not intent.

**Q [must]:** How do you handle PIN verification securely?
**A:** Never store or verify PINs on the ATM; send an encrypted PIN block to the bank's HSM-backed auth service. The ATM enforces a retry limit and captures/locks the card after N failures.

**Q [must]:** How do you handle concurrent ATM sessions on the same account?
**A:** Concurrency control is at the bank: balance updates use row locking or atomic conditional updates (`UPDATE ... WHERE balance >= amount`) so two simultaneous withdrawals can't overdraw. The ATM itself is single-session.

**Q [deep]:** How do you prevent overdraft under a race of two withdrawals?
**A:** Use a conditional atomic debit at the DB (`UPDATE accounts SET balance=balance-? WHERE id=? AND balance>=?`) and check rows-affected; zero rows means insufficient funds. This makes the check-and-debit a single atomic operation.

**Q [deep]:** What design pattern coordinates a withdrawal's multiple steps with undo?
**A:** Command pattern: each transaction (Withdraw, Deposit, BalanceInquiry) is a command with `execute`/`rollback`, enabling the saga's compensation and an audit log. The controller invokes commands per state.

**Q [must]:** How do you support different transaction types extensibly?
**A:** A `Transaction` interface (Withdrawal, Deposit, Transfer, BalanceInquiry) each implementing `execute`; the controller dispatches by selected type. Adding a transaction is open/closed — no controller surgery.

**Q [must]:** How do you ensure auditability and reconciliation?
**A:** Append-only transaction log with correlation/idempotency IDs for every debit, dispense, and reversal; nightly settlement reconciles ATM dispensed totals vs. bank-side debits. Every cent is traceable.

**Q [must]:** How do you handle a card stuck or power loss mid-transaction?
**A:** Persist transaction state at each step so on reboot the ATM resumes/cancels safely; pending debits without confirmed dispense trigger reversal during recovery. Crash-consistency via durable step logging.

**Q [must]:** What does the ATM do on bank network timeout during a withdrawal?
**A:** Do not dispense (can't confirm the debit), inform the customer, and queue a status check/reversal so any debit that did go through is reversed. Default to the safe outcome: no cash, no orphaned debit.

**Q [must]:** How do you enforce per-transaction and daily withdrawal limits?
**A:** The bank tracks cumulative daily withdrawals server-side and rejects requests exceeding the limit; the ATM enforces a per-transaction cap and validates the amount is a dispensable multiple of the smallest bill. Limits live where the balance lives.

---

## Cross-cutting (Design Patterns, Concurrency, Trade-offs)

**Q [curveball]:** Which design patterns recur across these three case studies?
**A:** State (ATM flow, game phases, event edit scope), Strategy (poker evaluator, notification channel, dispensing policy), Command (event edits, ATM transactions with undo), Factory (deck/event creation), and Observer (notifications). Name the pattern and justify it, don't just list.

**Q [curveball]:** What's the recurring concurrency theme?
**A:** Replace application-level "check then act" with an atomic operation: DB exclusion constraints (room booking), conditional updates (ATM debit), or per-entity locks/actors (game table). TOCTOU races are the failure mode in all three.

**Q [curveball]:** How do you keep value objects safe across all three designs?
**A:** Make Card, time Interval, and Money immutable value objects with `equals`/`hashCode`; immutability removes aliasing bugs and makes them safe map keys and thread-safe by default. Mutability is opt-in only where lifecycle demands it.

**Q [curveball]:** Why represent Money as integer minor units rather than floats?
**A:** Floating point can't represent 0.10 exactly, causing rounding errors in balances and dispensing math. Use long cents (or BigDecimal) so arithmetic is exact — critical for the never-lose-money ATM invariant.

**Q [curveball]:** How do you generalize "atomic two-step with compensation"?
**A:** It's the saga pattern: when a single ACID transaction can't span both effects (debit at bank + physical dispense, or booking + external notify), do step 1 idempotently, attempt step 2, and compensate step 1 on failure with durable intent. ATM withdrawal is the canonical example.

**Q [curveball]:** How do you decide between pessimistic and optimistic locking?
**A:** High contention on the same resource (popular room, hot account) → pessimistic locks to avoid retry storms; low contention → optimistic with a uniqueness/version check and retry. Match the strategy to the conflict rate.

**Q [curveball]:** What testing strategy proves these invariants?
**A:** Property-based tests (shuffle uniformity via chi-square, overlap symmetry), deterministic injected RNG/clock, and fault-injection for the ATM saga (kill between debit and dispense, assert reversal). Test the invariant, not just the happy path.

**Q [curveball]:** How do you inject and control "now" for time-dependent logic?
**A:** Inject a `Clock` interface instead of calling `System.now()` / `LocalDateTime.now()` directly; tests supply a fixed or steppable clock. Essential for recurrence expansion, reminders, and daily-limit logic.

**Q [curveball]:** What's the one-line summary of each system's hardest correctness point?
**A:** Calendar = atomic no-double-book + DST-correct recurrence; Card Game = unbiased Fisher-Yates shuffle (inclusive bound); ATM = debit and dispense are atomic-or-compensated so money is never lost. Lead your interview with these.
