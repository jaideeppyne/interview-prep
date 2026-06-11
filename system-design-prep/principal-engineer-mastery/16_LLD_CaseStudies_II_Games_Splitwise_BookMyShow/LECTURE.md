# Class 16 — LLD Case Studies II: Games, Splitwise & BookMyShow

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff · **Code:** [`code/Main.java`](code/Main.java) (full Splitwise)

> Goal: three richer designs. **Games** (chess/tic-tac-toe/snake-&-ladder) exercise clean domain modeling + State/Strategy (your `chess_lld_java` is the reference). **Splitwise** is a graph/ledger problem (debt simplification). **BookMyShow** is the concurrency crown jewel — concurrent seat booking without double-booking.

---

## 0. Session plan

| Block | Time | System | Featured |
|------|------|--------|----------|
| A | 55 min | Game engines (chess / tic-tac-toe / snake & ladder) | Domain model, State, Strategy, Factory |
| B | 55 min | Splitwise (runnable) | Ledger, balance graph, debt simplification |
| C | 60 min | BookMyShow / ticket booking | Concurrent seat hold, locking, payment |
| — | 30 min | Code + exercises |

---

## A. Game engines

Your `chess_lld_java` already shows the model: **`Game`, `Board`, `Piece`(+subtypes), `Player`, `Move`, `GameState`, services (`MoveGenerator`, `CheckService`, `MoveExecutor`)**. Generalize the pattern.

### Common game design skeleton
- **`Board`** — the grid/state; Information Expert for cell occupancy and validity.
- **`Piece`/`Token`** (polymorphic) — each subtype encodes its own move rules (chess pieces) → **no giant switch on piece type** (your chess does this via `canMove`/move generation). This is **subtype polymorphism = Open/Closed**: a new piece = a new class.
- **`Player`** — identity, turn, color/symbol.
- **`Move`** — from/to (+ promotion/castle metadata); validated then applied (`MoveExecutor`).
- **`GameState`** (**State pattern**) — `InProgress → Check → Checkmate/Stalemate/Draw/Win`. Each state governs legal actions and detects terminal conditions.
- **`Rules`/`MoveStrategy`** (**Strategy**) — pluggable rule sets; AI move selection is a Strategy (random/minimax) → swap difficulty without touching the engine.
- **Turn management** — a `Game` controller alternates players and enforces turn order (your chess enforces turn + resignation).

### Tic-Tac-Toe (the simple warm-up)
- `Board` 3×3; `Player` with a `Symbol` (X/O); `Game` alternates turns; a `WinChecker` scans rows/cols/diagonals after each move; states `InProgress/Win/Draw`. Generalize to N×N + K-in-a-row by parameterizing the win check (count consecutive symbols around the last move — O(K), not O(N²)).

### Snake & Ladder
- `Board` with a `Map<Integer,Integer>` of jumps (snakes negative, ladders positive); `Dice` (**Strategy** for fairness/loaded), `Player` position; `Game` loop advances by dice, applies jumps, checks win. Pure state machine; clean entity model is the point.

### Chess (the deep one — reference your code)
- Pieces hold their own movement logic; a `MoveGenerator` produces legal moves; `CheckService` validates king safety; `MoveExecutor` applies (and special moves: castle/en-passant/promotion); `GameState` tracks check/checkmate/stalemate. **Board representation:** 8×8 array (simple) vs **bitboards** (fast, principal-level extension). 

> **Principal-level signals:** **polymorphic pieces** (each owns its rules → OCP), **State** for game lifecycle, **Strategy** for AI/dice/rules, a thin `Game` **controller** orchestrating turns, and clear **separation of validation vs execution** (generate → validate king safety → execute) — exactly the decomposition in your chess project. Bitboards/minimax are good "go deeper" extensions.

---

## B. Splitwise (expense splitting + debt simplification)

### Requirements
- Users in **groups**; record **expenses** paid by someone and **split** among participants (equal / exact amounts / percentage / shares). Track **who owes whom**; show **balances**; **settle up**; optionally **simplify debts** (minimize the number of transactions). 

### Entities & responsibilities
- `User`, `Group`.
- `Expense` (amount, paidBy, participants, **SplitStrategy**).
- `Split` (user → share); `SplitStrategy` (**Strategy**): `EqualSplit`, `ExactSplit`, `PercentSplit`, `ShareSplit` → validate (exact sums to total; percents sum to 100). Adding a split type = one class (OCP).
- `BalanceSheet` / `ExpenseManager` (Information Expert for balances): a structure `balances[A][B] = how much A owes B`. On each expense, update pairwise balances.
- `DebtSimplifier` — minimize transactions.

### The balance model
Maintain net balance per user (or a pairwise map). For an expense of `T` paid by `P`, split into shares `s_i`: each participant `i ≠ P` owes `P` their share `s_i`. Update `net[i] -= s_i`, `net[P] += s_i`. Positive net = is owed money; negative = owes.

### Debt simplification (the interesting algorithm)
Given net balances (sum = 0), **minimize the number of settling transactions**. Greedy heuristic: repeatedly match the **biggest creditor** with the **biggest debtor**, settle `min(|debtor|, creditor)`, repeat (two heaps). This is a near-optimal greedy (the exact minimum is NP-hard — the subset-sum-ish "minimum cash flow" problem); mention that the greedy is the practical answer and the exactness caveat.

```
nets: A:-30 (owes), B:-10, C:+40 (owed)
greedy: C<-A 30, C<-B 10  -> 2 transactions (optimal here)
```

### Concurrency
Concurrent expense additions in a group → guard the balance sheet (lock per group / atomic updates) so balances stay consistent.

> **Principal-level signals:** **SplitStrategy** (the variation axis), a clean **pairwise/net balance model** owned by an Information Expert, and **greedy debt simplification** with the **NP-hard exactness caveat**. The **full runnable implementation is in [`code/Main.java`](code/Main.java)** — equal/exact/percent splits, net balances, and greedy simplification.

---

## C. BookMyShow / Movie Ticket Booking (concurrency crown jewel)

### Requirements
- Browse **cities → cinemas → shows** (movie + screen + time); see a **seat map**; **select seats**, **hold** them during checkout, **pay**, confirm booking. The hard constraint: **no two users book the same seat** under massive concurrency (popular show on-sale). Strong consistency on seats.

### Entities & responsibilities
- `City`, `Cinema`, `Screen`, `Seat` (row/col/type), `Movie`, `Show` (movie + screen + time + seat availability).
- `ShowSeat` (per-show seat status: `AVAILABLE → HELD(by user, expiry) → BOOKED`) — the contended resource.
- `Booking` (user, show, seats, status, payment).
- `BookingService` — orchestrates select → hold → pay → confirm.
- `PaymentStrategy` (Class 13/15), `SeatLockManager`.

### The signature problem: no double-booking (Class 09 booking, applied at LLD)
The transition `AVAILABLE → HELD` must be **atomic and conditional** (compare-and-set):
- **In a single process:** a lock per seat (or per show) + check-then-set, or an `AtomicReference<SeatStatus>` CAS. Exactly one thread wins; losers get "seat taken."
- **Distributed (multiple servers):** a **distributed lock / conditional DB update** — `UPDATE show_seat SET status='HELD', held_by=?, expiry=? WHERE id=? AND status='AVAILABLE'` (succeeds for exactly one); or a Redis lock with a fencing token (Class 05).
- **Hold + TTL:** holding makes seats unavailable for a window (e.g., 5 min); on payment success → `HELD → BOOKED`; on timeout/cancel → `HELD → AVAILABLE` (a sweeper / TTL expiry). Race between expiry and payment must be handled (the conversion is also a conditional CAS on `held_by` + not-expired).

### Flow
```
 selectSeats → for each seat: CAS available→held(user,TTL)
              all held? → checkout → pay (PaymentStrategy, idempotency key)
              pay ok    → CAS held(user)->booked  → Booking CONFIRMED
              any fail  → release held seats (compensate)
              timeout   → sweeper releases held->available
 hot show    → virtual waiting room admits users in batches (Class 09)
```

### Concurrency design
- **Lock granularity:** per-seat locks maximize concurrency (different seats book in parallel); per-show lock is simpler but serializes the whole show (bad for big screens). Choose per-seat (or striped).
- **Idempotency:** tie booking confirmation to a payment idempotency key so retries don't double-book/double-charge (Class 09).

> **Principal-level signals:** **atomic conditional seat transition (CAS / conditional UPDATE / distributed lock + fencing)**, **hold-with-TTL** decoupling selection from payment, **per-seat lock granularity** for concurrency, **compensation** on payment failure, and a **waiting room** for hot shows. This is the LLD twin of Class 09's Ticketmaster.

---

## Common pitfalls

1. Switch-on-piece-type instead of polymorphic pieces (chess) — fails OCP.
2. Hard-coded split logic instead of a SplitStrategy; not validating exact/percent sums.
3. Claiming "minimum transactions" without noting exact minimization is NP-hard (greedy is the practical answer).
4. Seat booking with read-then-write check (TOCTOU) → double-booking under load.
5. Per-show lock (serializes everyone) instead of per-seat.
6. No hold TTL / no release on payment failure → seats stuck "held" forever.
7. Mixing game validation and execution into one tangled method.

---

## Interview drill-down Q&A

1. **"How do chess pieces avoid a giant type switch?"** Each piece subtype implements its own move/validation logic; the engine calls polymorphically — a new piece is a new class (OCP), exactly as in the reference chess project.
2. **"Model game lifecycle."** State pattern: InProgress/Check/Checkmate/Stalemate/Draw; each state governs legal actions and detects terminal conditions.
3. **"How do you support AI difficulty levels?"** A MoveStrategy (random/greedy/minimax) injected into the game — swap without touching the engine.
4. **"Splitwise: how do you support equal/exact/percent splits cleanly?"** SplitStrategy interface with one implementation each; validate (exact sums to total, percent sums to 100); adding a type is one class.
5. **"How do you track who owes whom?"** A net-balance per user (or pairwise map) updated on each expense: payer's net rises by others' shares, each participant's net falls by their share.
6. **"Minimize settle-up transactions — algorithm and caveat?"** Greedy: match biggest creditor with biggest debtor, settle the min, repeat (two heaps). Exact minimization is NP-hard; greedy is near-optimal and practical.
7. **"BookMyShow: prevent double-booking."** Atomic conditional transition available→held (CAS / `UPDATE ... WHERE status='AVAILABLE'` / distributed lock + fencing); exactly one winner; hold with TTL; convert to booked on payment.
8. **"Lock granularity for seat booking?"** Per-seat (or striped) locks so different seats book concurrently; a per-show lock serializes the whole show and kills throughput.
9. **"What happens if payment fails after holding seats?"** Compensate: release the held seats back to available; the hold TTL is a backstop if the client vanishes.
10. **"Handle the on-sale thundering herd for a blockbuster?"** Virtual waiting room admits users in batches to protect the seat-inventory tier; shard by show; cache read-only availability.
11. **"How do you make booking idempotent?"** Tie confirmation to a payment idempotency key + a dedup check so retries don't create duplicate bookings.
12. **"Snake & ladder / tic-tac-toe — what's the design focus?"** Clean entity model + a parameterized win/jump check; demonstrates responsibility allocation more than fancy patterns.

---

## Practice exercises

1. Implement tic-tac-toe generalized to N×N with K-in-a-row, checking only around the last move (O(K)). Add a State for Win/Draw/InProgress.
2. Extend the runnable Splitwise with percentage and share splits (validate sums), and add group-scoped concurrency safety.
3. Implement debt simplification with two heaps and compare its transaction count to the naive pairwise settle on a 5-person example.
4. Design and implement (single-process) BookMyShow seat holding with per-seat `AtomicReference<Status>` CAS; race 10 threads for 5 seats and prove no double-booking.
5. Add a 5-minute hold TTL + sweeper to the seat booking and handle the expiry-vs-payment race correctly.

---

## Further reading

- Your `chess_lld_java` reference — the model to emulate (polymorphic pieces, services, GameState).
- *Head First Design Patterns* — State & Strategy (games, lifecycle).
- "Minimum cash flow / debt simplification" (greedy + NP-hardness discussion); Splitwise engineering blog.
- BookMyShow / ticket-booking LLD writeups; Class 09 (Ticketmaster) for the distributed twin.
- See [`code/Main.java`](code/Main.java) for the runnable Splitwise (splits + net balances + greedy simplification).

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
