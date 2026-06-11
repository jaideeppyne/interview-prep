# RAPID-FIRE Q&A — LLD Case Studies II
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

Flashcard bank for FAANG Principal/Staff LLD interviews. Cover the model, the trade-offs, and the failure modes. Read the **Q**, answer aloud, then check the **A**.

---

## Games

**Q [must]:** What are the core entities in a chess/board-game design?
**A:** `Game`, `Board`, `Cell` (or `Square`), `Piece` (abstract), concrete pieces, `Player`, `Move`, and a `GameState`/status. The `Game` orchestrates turns; `Board` holds the 2D grid of `Cell`s; each `Cell` optionally references a `Piece`.

**Q [must]:** Why model `Piece` as an abstract base class rather than an enum with a `type` field?
**A:** Movement rules differ per piece; an enum forces a giant `switch` that violates OCP. Polymorphic subclasses (`King`, `Knight`, …) localize each rule and let you add a piece without touching existing code.

**Q [must]:** What is the single method every `Piece` subclass must implement?
**A:** Something like `boolean canMove(Board board, Cell from, Cell to)` (and often `List<Cell> getValidMoves(...)`). It encapsulates that piece's geometry plus path/occupancy validation.

**Q [must]:** How does the Open/Closed Principle show up concretely here?
**A:** Adding a fairy-chess piece = new subclass implementing `canMove`; the `Board`, `Game`, and validation pipeline stay untouched. Closed for modification, open for extension.

**Q [must]:** Where does "is the path blocked?" logic live for sliding pieces?
**A:** In the piece's `canMove` (Rook/Bishop/Queen iterate intermediate cells), or factored into a shared helper/mixin so Queen reuses Rook+Bishop logic instead of duplicating it.

**Q [must]:** Knight movement differs from sliding pieces — what design insight does that surface?
**A:** Knight needs no path-clear check (it jumps), so a one-size `canMove` interface with per-piece bodies beats a shared "walk the line" algorithm forced on everyone. Behavior varies, interface stays uniform.

**Q [must]:** How do you model the game lifecycle (waiting → in-progress → checkmate/stalemate/resign)?
**A:** The **State pattern**: a `GameState` interface with states like `ActiveState`, `CheckState`, `CheckmateState`, `StalemateState`. Each state defines which moves/actions are legal and transitions.

**Q [must]:** Why State pattern instead of an `if/else` status flag?
**A:** Legal actions depend on status (you can't move after checkmate; in check you must escape). State objects encapsulate "what's allowed now" and the transition rules, removing scattered status conditionals.

**Q [must]:** Who validates a move end-to-end and in what order?
**A:** `Game.makeMove` checks: correct player's turn → piece belongs to player → `piece.canMove` (geometry/path) → move doesn't leave own king in check (simulate + revert) → apply → update state.

**Q [must]:** How do you detect check?
**A:** After a hypothetical move, ask whether any enemy piece `canMove` to the king's cell. Check = king's square is attacked by ≥1 opponent piece.

**Q [must]:** How do you detect checkmate vs. stalemate?
**A:** Generate all legal moves for the side to move (filtering out moves that leave own king in check). No legal moves + in check = checkmate; no legal moves + not in check = stalemate.

**Q [must]:** How do you handle "simulate a move, test for check, then undo"?
**A:** Apply move to a cloned board or apply-then-revert with a recorded `Move` (captured piece, from/to). Command-style `Move` objects make undo trivial and also enable move history / takeback.

**Q [must]:** What pattern fits move history, undo/redo, and replay?
**A:** **Command** pattern: each `Move` is a command with `execute()`/`undo()`. A stack of executed commands gives undo; a redo stack gives redo; the full list gives replay/PGN export.

**Q [must]:** How does tic-tac-toe reuse the same abstractions?
**A:** Same `Board`/`Cell`/`Player`/`Game`, just a 3×3 grid and a trivial piece (mark). Win-check replaces check/checkmate. Demonstrates the design generalizes across board games.

**Q [must]:** What's an efficient tic-tac-toe win check at scale (N×N)?
**A:** Maintain per-row, per-column, and two diagonal counters incremented (+1/−1 per player) on each move; a counter hitting ±N means a win. O(1) per move instead of O(N²) board scans.

**Q [must]:** Where does a computer/AI player plug in?
**A:** Behind a `Player` interface with a `Strategy` (`HumanStrategy` reads input, `AIStrategy` runs minimax/alpha-beta). The `Game` calls `player.makeMove()` agnostic of human vs. AI — **Strategy** pattern.

**Q [must]:** How do you keep `Game` from becoming a god class?
**A:** Delegate: `Board` owns geometry/occupancy, `Piece` owns movement rules, `GameState` owns legality-by-phase, a `Rules`/`MoveValidator` owns cross-cutting checks (check/castling). `Game` only coordinates.

**Q [must]:** How would you model special moves (castling, en passant, promotion)?
**A:** As `Move` subtypes (`CastleMove`, `EnPassantMove`, `PromotionMove`) each with their own `execute`/`undo` and preconditions, validated by the king/rook/pawn rules — keeps the generic move loop clean.

**Q [must]:** How do you represent a `Cell`/position to keep equality and hashing clean?
**A:** Immutable value object `Position(row, col)` with proper `equals`/`hashCode`. Immutability avoids aliasing bugs when storing positions in sets/maps for attack maps.

**Q [must]:** Could you replace polymorphic pieces with a data-driven rules table?
**A:** Yes — movement vectors + flags (slides? jumps?) in config. Trade-off: more flexible/serializable, but complex rules (castling, check) still need code, so most designs keep polymorphism with small data tables.

**Q [must]:** How do you make the engine testable?
**A:** Pure functions for move generation and check detection over an immutable board snapshot; no I/O in core logic. Inject players/clock so you can unit-test mate-in-one positions deterministically.

---

## Splitwise

**Q [must]:** What are the core entities in Splitwise?
**A:** `User`, `Group`, `Expense`, `Split` (per-user share), a `SplitStrategy`, and a balance ledger (`BalanceSheet` / debt map). An `Expense` has a payer(s), total amount, and a list of `Split`s summing to the total.

**Q [must]:** What does the balance model look like?
**A:** A directed balance map: `balances[A][B] = x` means A owes B x. Equivalently a net-balance per user (sum of what they owe minus what's owed to them), which must sum to zero across the group.

**Q [must]:** Why is `SplitStrategy` a Strategy pattern?
**A:** Splits come in flavors — equal, exact amounts, percentage, shares — each computing per-user amounts differently. A `SplitStrategy.calculateSplits(amount, participants)` interface lets you add a type without changing `Expense`.

**Q [must]:** Name the common split strategies and their invariants.
**A:** EQUAL (split evenly), EXACT (given amounts must sum to total), PERCENT (percentages must sum to 100), SHARES (ratio-weighted). Each validates its invariant before producing `Split`s.

**Q [must]:** How do you handle the rounding problem in EQUAL splits (e.g., $10 / 3)?
**A:** Compute floor cents per person, then distribute the leftover cents (1¢ each) to the first k participants deterministically so the splits sum exactly to the total. Never let rounding lose or create money.

**Q [must]:** Why use integer cents / `BigDecimal` instead of `double`?
**A:** Floating point can't represent 0.10 exactly, causing drift and balances that don't net to zero. Use minor units (long cents) or `BigDecimal` with explicit rounding mode for monetary correctness.

**Q [must]:** How is a new expense applied to balances?
**A:** For each participant's share, increment what they owe the payer (and decrement symmetrically). Update is O(participants). Net balances are derived or maintained incrementally.

**Q [must]:** What is debt simplification and why do users want it?
**A:** Minimizing the number of transactions needed to settle all debts. If A→B and B→C, you net it so fewer/smaller payments occur. Reduces "everyone Venmos everyone" noise.

**Q [must]:** What's the standard greedy algorithm for debt simplification?
**A:** Compute each person's net balance; separate into creditors (+) and debtors (−). Repeatedly match the max debtor with the max creditor (often via two heaps), settle min(|debt|, credit), push the remainder back. Continue until all nets are zero.

**Q [must]:** What does the greedy algorithm guarantee?
**A:** It produces at most n−1 transactions for n non-zero participants, and conserves money exactly. It does **not** guarantee the global minimum number of transactions.

**Q [must]:** Why is minimum-transaction debt settlement NP-hard?
**A:** It reduces to a subset-sum/partition problem — finding zero-sum subsets that can settle independently is equivalent to the NP-hard subset-sum. So exact minimization is exponential; greedy/heuristics are used in practice.

**Q [must]:** How do you phrase the NP-hard caveat in an interview?
**A:** "Optimal minimization is NP-hard (subset-sum reduction). The heap-based greedy gives a near-optimal ≤ n−1 solution in O(n log n) per match, which is what production systems ship."

**Q [must]:** Does simplification change who-owes-whom semantically — any objection?
**A:** It can route a debt through a third party who was never involved in the expense, which some users dislike. That's why Splitwise makes simplification opt-in per group.

**Q [must]:** How do you keep balances consistent when an expense is edited or deleted?
**A:** Treat balance updates as reversible: store the expense's contribution and apply the inverse on edit/delete, or recompute group balances from the immutable expense log (event-sourcing style) for auditability.

**Q [must]:** Event-sourcing vs. maintained-balance — trade-off?
**A:** Maintained balances are O(1) to read but risk drift and hard edits. Recompute-from-log is always correct and auditable but O(expenses); hybrid: keep cached balances + immutable expense log as source of truth.

**Q [must]:** How do you support multi-currency expenses?
**A:** Store amount + currency on each expense; keep per-currency balances, or normalize to a base currency at a recorded FX rate (store the rate so historical balances don't shift). Never silently mix currencies.

**Q [must]:** How do you model "multiple payers" on one expense?
**A:** Generalize payer to a list of (user, paidAmount) entries summing to total, independent of the split shares. Net effect per user = paid − owed.

**Q [must]:** What validation must every expense pass before it touches balances?
**A:** Splits sum exactly to the total (in minor units), participants are group members, amount > 0, and strategy-specific invariants (percents = 100, etc.). Reject atomically — no partial application.

**Q [must]:** How do you ensure thread-safety on concurrent expense additions in a group?
**A:** Serialize balance mutations per group (per-group lock or single-writer queue), or use atomic/transactional updates on the balance store. Group is the natural concurrency boundary.

**Q [must]:** How do "settle up" payments fit the model?
**A:** A settlement is just a special expense/transaction: a direct transfer that reduces the recorded debt between two users. It flows through the same ledger so balances stay consistent.

**Q [must]:** How would you shard Splitwise data?
**A:** By group ID (most reads/writes are group-scoped). Friendships/1:1 balances can be keyed by an ordered user-pair. Cross-group user views fan out and aggregate.

**Q [must]:** How do you guarantee idempotency of expense submission (double-tap)?
**A:** Client-supplied idempotency key per expense; server dedupes so a retried "add expense" doesn't double-charge balances.

---

## BookMyShow

**Q [must]:** What are the core entities in BookMyShow?
**A:** `Movie`, `Cinema`, `Screen/Hall`, `Show` (movie×screen×time), `Seat`, `SeatInventory` (per-show seat status), `Booking`, `Payment`, `User`. A `Show` owns the seat map being booked.

**Q [must]:** What is the central hard problem to call out first?
**A:** Concurrent seat booking: many users compete for the same seat; the system must guarantee exactly one wins (no double-booking) while keeping latency low and avoiding deadlocks.

**Q [must]:** What are the seat states in the booking lifecycle?
**A:** `AVAILABLE → HELD (blocked, TTL) → BOOKED`, plus release back to `AVAILABLE` if the hold expires or payment fails. State per (show, seat).

**Q [must]:** Why introduce a HOLD/BLOCK state instead of booking directly?
**A:** Payment takes seconds; you must reserve the seat during checkout so no one else takes it, but you can't mark it permanently sold before payment confirms. HOLD with a TTL bridges that gap.

**Q [must]:** How do you implement an atomic seat grab?
**A:** Compare-and-set: transition AVAILABLE→HELD only if currently AVAILABLE, in one atomic operation (DB `UPDATE ... WHERE status='AVAILABLE'` checking affected-rows = 1, or Redis atomic op / Lua). The loser sees affected-rows = 0 and is rejected.

**Q [must]:** Optimistic vs. pessimistic locking for seats — which and why?
**A:** Optimistic (version/CAS) is preferred: holds are short, contention is per-seat, and you avoid long-held locks. Use `SELECT ... FOR UPDATE` (pessimistic) only for very hot seats or strong-serialization needs.

**Q [must]:** How does optimistic concurrency control work here?
**A:** Each seat row has a `version`. Booking reads version, then `UPDATE ... SET status, version+1 WHERE id=? AND version=?`. If 0 rows updated, someone else won — retry or fail the request.

**Q [must]:** What is the role of the hold TTL?
**A:** Auto-expiry: if the user abandons checkout, the hold must release so the seat returns to the pool. Implemented via expiry timestamp + reaper job, or Redis key TTL, or a delayed-message/scheduler.

**Q [must]:** How do you reliably expire holds at scale?
**A:** Don't rely solely on a background sweeper. Store `hold_expires_at`; on every read treat past-expiry holds as available (lazy expiry), and run a reaper for cleanup. Belt-and-suspenders avoids a missed-job leaving seats stuck.

**Q [must]:** What is the lock-granularity decision and what do you pick?
**A:** Lock per-seat (or per (show,seat)), NOT per-show. Per-show locking serializes the whole hall and kills throughput; per-seat lets disjoint seat selections proceed in parallel.

**Q [must]:** When booking multiple seats, how do you avoid deadlock?
**A:** Acquire seat locks in a canonical global order (e.g., sorted seat ID) so two concurrent multi-seat bookings can't hold-and-wait in a cycle. All-or-nothing: if any seat fails, release the rest.

**Q [must]:** How do you make a multi-seat booking atomic?
**A:** Wrap all seat CAS updates in a single DB transaction (all rows AVAILABLE→HELD or rollback), or acquire all distributed locks before committing. Partial holds are released on failure.

**Q [must]:** What is fencing and why do you need it with distributed locks?
**A:** A fencing token is a monotonically increasing number issued with each lock grant. The resource rejects writes carrying a stale token. It prevents a paused/GC'd client whose lock expired from later corrupting state — the classic Redlock safety gap.

**Q [must]:** Give the concrete fencing failure it prevents.
**A:** Client A acquires a hold lock, stalls (GC pause), lock TTL expires, client B acquires it and books. A wakes and tries to write its booking. Fencing: A's token < B's token, so the store rejects A's stale write.

**Q [must]:** Single-node Redis lock vs. Redlock vs. DB row lock — trade-off?
**A:** DB row lock/CAS: simplest, strongly consistent, bounded by DB throughput. Single Redis lock: fast but a failover can drop the lock. Redlock: more robust but still needs fencing and has debated safety; for money/seats many teams just use the DB transaction as the lock.

**Q [must]:** Why is the database often the best "lock" for seats?
**A:** The booking write must hit the DB anyway; a conditional `UPDATE` gives atomicity, durability, and the lock in one round-trip with no separate lock service to keep consistent.

**Q [must]:** What is a waiting room / virtual queue and when do you use it?
**A:** For high-demand drops (blockbuster first-day, concerts), a queue admits users in a controlled rate to the seat-selection page so the inventory service isn't stampeded. Users get a position/token and are let in in waves.

**Q [must]:** How does the waiting room protect the system?
**A:** It shifts load from synchronous contention on hot seats to a fair, rate-limited admission. Combined with per-seat CAS, it smooths spikes and prevents thundering-herd retries from melting the DB.

**Q [must]:** What happens to the hold if payment fails or times out?
**A:** The hold is released (status→AVAILABLE) and the seat returns to inventory. On success the saga marks it BOOKED. Payment and seat state are coordinated so they never disagree.

**Q [must]:** How do you coordinate seat hold + payment + ticket issuance across services?
**A:** A **Saga**/orchestration: hold seat → charge payment → confirm booking; on any failure, run compensations (refund, release hold). Avoids a distributed 2PC while keeping eventual consistency.

**Q [must]:** How do you guarantee a payment isn't charged twice on retry?
**A:** Idempotency key on the payment request keyed to the booking/hold; the payment gateway and your service dedupe so retries return the original result.

**Q [must]:** How do you prevent a confirmed booking on an expired hold (race at the boundary)?
**A:** The confirm step does a conditional update: HELD→BOOKED only if still HELD and not past `hold_expires_at`, atomically. If the reaper already flipped it, confirm fails and payment is refunded.

**Q [must]:** How do you scale reads (browsing shows/seat maps) vs. writes (booking)?
**A:** Reads are cache-heavy and can be slightly stale (CDN/Redis for show listings and the seat map). Writes go to the strongly-consistent inventory store. Never serve "available" from a stale cache as ground truth — re-validate on hold.

**Q [must]:** How do you partition booking data?
**A:** Shard by show ID (or cinema/city) so a show's seat inventory lives on one shard — keeps the hot CAS path single-shard and avoids cross-shard transactions for a booking.

**Q [must]:** How do you model the seat map for a screen efficiently?
**A:** A `SeatInventory` per show holds seat status (often a compact structure / bitmap or row of seat records). Seat metadata (row, type, price tier) lives on the screen template; per-show inventory only tracks dynamic status.

**Q [must]:** How is dynamic/tiered pricing modeled cleanly?
**A:** A `PricingStrategy` per show/seat-type (Strategy pattern): base, premium, recliner, surge for demand. Decouples price computation from booking flow.

**Q [must]:** What does "exactly-once seat sale" require end to end?
**A:** Atomic CAS on the hold, idempotent confirm, idempotent payment, and a fencing/conditional confirm so neither concurrency nor retries nor expiry races can sell one seat twice.

---

## Cross-cutting

**Q [curveball]:** Which GoF patterns recur across these three designs and where?
**A:** **Strategy** (piece-AI / SplitStrategy / PricingStrategy), **State** (game phase / seat lifecycle), **Command** (chess moves, undo), **Factory** (creating pieces/expenses/strategies), **Observer** (notify on booking/game events).

**Q [curveball]:** How do you decide between Strategy and inheritance for varying behavior?
**A:** Strategy when the varying behavior is orthogonal/swappable at runtime (split type, pricing) and you want composition over inheritance; subclassing when the type *is* the entity with intrinsic behavior (a Knight). Both honor OCP.

**Q [curveball]:** What's the OCP litmus test you apply while designing?
**A:** "To add the next variant (new piece / new split type / new seat tier), do I edit existing classes or just add one?" If you must edit a `switch`, refactor to polymorphism/Strategy.

**Q [curveball]:** Optimistic vs. pessimistic concurrency — general rule of thumb?
**A:** Optimistic when conflicts are rare and operations short (most seats, expense edits) — cheap, no held locks. Pessimistic when contention is high and retries are costly. Seats lean optimistic/CAS; you upgrade only the hottest paths.

**Q [curveball]:** Where does idempotency matter across all three and why?
**A:** Anywhere a client retry could duplicate an effect: expense submission (double-charge), seat booking, payment. Idempotency keys make at-least-once delivery safe.

**Q [curveball]:** When do you reach for event-sourcing vs. mutable state?
**A:** When auditability, reversible edits, or exact recomputation matter (Splitwise balances, chess move history). Keep an immutable log as source of truth and cache derived state for fast reads.

**Q [curveball]:** How do you keep money/state correct under concurrency, in one sentence each?
**A:** Make the critical transition atomic (CAS/transaction), make it idempotent (keys), make it reversible (compensation/undo), and make staleness safe (fencing tokens / conditional updates).

**Q [curveball]:** What's the difference between a hold TTL and a fencing token's job?
**A:** TTL bounds how long a reservation survives (liveness — seats don't leak). Fencing bounds whether a *stale* lock holder can still write (safety — no double-write after expiry). You need both.

**Q [curveball]:** How do you talk about NP-hardness without derailing the interview?
**A:** State the reduction in one line, confirm the optimum is intractable, then immediately give the polynomial greedy/heuristic you'll actually ship and its bound. Shows depth + pragmatism.

**Q [curveball]:** How do you keep the top-level orchestrator (`Game`/`ExpenseService`/`BookingService`) thin?
**A:** Push rules into focused collaborators (validators, strategies, state objects, ledgers). The orchestrator sequences steps and handles transactions/compensation only — Single Responsibility at the service layer.

**Q [curveball]:** What concurrency boundary do you pick per system and why?
**A:** Games: per-game (turn-based, naturally serial). Splitwise: per-group (balance mutations serialize there). BookMyShow: per-seat within a show (max parallelism, no double-book). Pick the smallest correct unit.

**Q [curveball]:** What's your closing one-liner on choosing locking strategy?
**A:** "Lock at the finest granularity that still guarantees correctness, prefer the DB's conditional write as the lock, keep holds short with TTLs, and add fencing the moment a lock can outlive its holder."
