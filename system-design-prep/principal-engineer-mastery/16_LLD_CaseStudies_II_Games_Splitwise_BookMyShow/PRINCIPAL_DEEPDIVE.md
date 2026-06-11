# LLD Case Studies II — Games / Splitwise / BookMyShow (Principal Deep-Dive)

> Elite, interview-only LLD. One level above the standard "draw the classes" answer.
> Emphasis: **Strategy pattern** for variation points, and **concurrency** for seat booking.
> The standard answer earns a hire. The deltas below earn the L6/L7 bump.

---

## The 90-Minute Build Order (per system)

Drive every interview with an explicit build order. State it out loud, build the
spine first, then *announce* variation points instead of hardcoding them.

### Games (chess / tic-tac-toe / snake&ladder)
1. **Entities first**: `Player`, `Cell`/`Position`, `Board`, `Move`. Keep `Board`
   dumb — it stores state, it does not know rules.
2. **`Piece` hierarchy** (chess) or generic `Token`. Pieces own *move generation*,
   not the game.
3. **`Game` controller**: holds `Board`, `List<Player>`, `currentTurn`, `status`.
   Exposes `playMove(Move)`.
4. **Rules / validation layer**: separate `MoveValidator` from move *generation*.
5. **Lifecycle as State**: `WAITING → IN_PROGRESS → CHECK → CHECKMATE/STALEMATE/WIN/DRAW`.
6. **Variation points (announce, don't build all)**: `MoveStrategy` (human vs AI),
   `WinStrategy` (3-in-row / checkmate / reach-100), board representation.

### Splitwise
1. **Entities**: `User`, `Group`, `Expense`, `Split` (abstract), `Balance` ledger.
2. **`SplitStrategy`**: EQUAL / EXACT / PERCENT — each validates its own shares.
3. **Balance model decision**: net-balance map vs pairwise edges (call it out — §below).
4. **`ExpenseService.addExpense`** → mutate balances atomically.
5. **`SettlementService`**: `simplifyDebts(group)` greedy min-cash-flow.
6. **Variation points**: multi-currency, recurring expenses, comments/attachments.

### BookMyShow
1. **Entities**: `Movie`, `Cinema`, `Screen`, `Show`, `Seat`, `SeatStatus`, `Booking`.
2. **Search/discovery**: `City → Cinema → Show` (read-heavy, cacheable). Mention but
   don't over-invest — the interview is about **booking**.
3. **The booking core**: `SeatStatus` state machine `AVAILABLE → HELD → BOOKED`.
4. **Concurrency**: atomic CAS on per-seat status; hold TTL; expiry sweeper.
5. **Payment**: idempotent confirm; HELD→BOOKED only on payment success.
6. **Variation points**: distributed seat lock + fencing, waiting room, surge pricing,
   seat-map types (assigned vs GA).

**Universal rule**: if you can't finish, finish the *concurrency-critical* path
(seat booking, balance mutation) and verbally defer the cosmetic parts.

---

## Killer Follow-Up Questions & Model Answers

**1. Avoid a giant `switch(pieceType)` in move validation. How?**
Polymorphism via OCP. Each `Piece` implements `List<Move> possibleMoves(Board, Pos)`.
The `Game` never branches on type. Adding a `Knight` = new subclass, zero edits to
existing code.
```java
abstract class Piece {
  final Color color;
  abstract boolean canMove(Board b, Cell from, Cell to); // shape legality
}
class Bishop extends Piece {
  boolean canMove(Board b, Cell f, Cell t){
    return Math.abs(f.r-t.r)==Math.abs(f.c-t.c) && pathClear(b,f,t);
  }
}
```
The `switch` smell reappears as deserialization (`type → class`); isolate it in one
factory, not scattered across logic.

**2. Model game lifecycle so illegal transitions are impossible.**
State pattern. `GameState` interface with `playMove` / `next`. `InProgressState`
accepts moves; `CheckmateState.playMove` throws. The `Game` delegates; no `if(status==...)`
ladder. Transitions live inside states → centralized, testable, and you can't
"play a move after checkmate" by accident.

**3. AI opponent with difficulty levels — design without touching `Game`.**
`MoveStrategy` injected into a `Player`. `HumanStrategy` reads input;
`RandomStrategy` (easy); `MinimaxStrategy(depth)` (hard) with alpha-beta pruning.
Difficulty = depth + eval function. `Game` calls `player.strategy.chooseMove(board)`
— it doesn't know or care if it's human or AI.
```java
interface MoveStrategy { Move chooseMove(Board b, Color side); }
class MinimaxStrategy implements MoveStrategy {
  final int depth;
  Move chooseMove(Board b, Color s){ /* alpha-beta over piece.possibleMoves */ }
}
```

**4. Board representation: 2D array vs bitboards — when?**
2D `Piece[8][8]` for interviews: readable, O(1) cell access, trivial to explain.
**Bitboards** (one 64-bit `long` per piece-type) are the L7 flex: move generation
becomes bitwise ops (shifts + masks), attack sets precomputed, ~10–100x faster
for an engine. Trade-off: opaque, harder to debug. Answer: array for correctness/clarity,
bitboards "if this were a real engine doing millions of nodes/sec in search."

**5. Splitwise: how do EQUAL/EXACT/PERCENT splits stay clean and validated?**
`SplitStrategy.computeShares(amount, participants, inputs)` returns `Map<User, Long>`
in **integer cents** (never floats). Each strategy validates:
- EQUAL: amount split N ways, distribute the remainder cents deterministically.
- EXACT: `sum(shares) == amount` else reject.
- PERCENT: `sum(percent) == 100` (or 10000 basis points) else reject.
```java
interface SplitStrategy { Map<User,Long> shares(long cents, List<User> p, Object cfg); }
```
Remainder handling is the detail that separates seniors: 100¢/3 = 34+33+33,
assign the extra cent to the payer or first participant — deterministically.

**6. Net-balance map vs pairwise debt model — which, and why?**
Two models:
- **Pairwise**: `Map<(A,B), amount>` — A owes B directly. Preserves "who owes whom"
  history but explodes to O(N²) edges and double-counts cycles.
- **Net balance**: each user has a single signed balance per group; `sum == 0`.
  O(N) storage, trivial settle-up.
Splitwise uses **net balances per group** for display, but keeps the per-expense
ledger for auditability. State: "net for settle-up math, pairwise edges only if the
product requires showing the exact original obligation." Most interviewers want net.

**7. Debt simplification: minimize the number of transactions.**
Greedy min-cash-flow: compute net balance per person, then repeatedly match the
**biggest creditor** with the **biggest debtor**, settle `min(|cred|,|debt|)`, push
the residual back into the heap. Each settlement zeroes at least one person → ≤ N-1
transactions.
```java
// nets: Map<User,Long>, sum==0
PriorityQueue<E> cred = maxHeapByAmount, debt = maxHeapByAbs;
while(!cred.isEmpty() && !debt.isEmpty()){
  E c=cred.poll(), d=debt.poll();
  long x=Math.min(c.amt, -d.amt);
  record(d.user, c.user, x);
  if(c.amt-x>0) cred.add(c.withAmt(c.amt-x));
  if(d.amt+x<0) debt.add(d.withAmt(d.amt+x));
}
```
**Caveat (say this)**: greedy gives a *valid, near-minimal* set, NOT the proven
minimum. The exact minimum-transaction problem is **NP-hard** (reduces to subset-sum
/ partition — you'd want to find subsets that net to zero first). Greedy is what
Splitwise ships; exactness isn't worth exponential time.

**8. Splitwise concurrency: two expenses hit the same group balance at once.**
The group balance map is shared mutable state. Options, in order:
- Per-group lock (synchronize on group id) — simplest, serializes a group's writes,
  fine since per-group write rate is low.
- Optimistic versioning: `version` column, CAS on update, retry on conflict.
- At scale: append-only expense events + recompute/materialize balances; the ledger
  is the source of truth, balances are a projection. Avoids lost updates entirely.
Never use a single global lock — shard by group.

**9. BookMyShow: guarantee no double-booking.**
Per-seat atomic state machine `AVAILABLE → HELD → BOOKED`, transitioned by CAS.
The winner of `CAS(seat, AVAILABLE, HELD)` proceeds; everyone else fails fast.
```java
enum SeatStatus { AVAILABLE, HELD, BOOKED }
AtomicReference<SeatStatus> st; // per seat
boolean hold(){ return st.compareAndSet(AVAILABLE, HELD); }
```
In a DB this is `UPDATE seat SET status=HELD, hold_id=?, hold_exp=? WHERE id=? AND status=AVAILABLE`
and check `rowsAffected==1`. The `WHERE status=AVAILABLE` is the CAS — it's what
closes the TOCTOU window.

**10. Hold TTL and the expiry-vs-payment race.**
Hold carries `hold_id` + `expiry`. A sweeper releases expired holds
(`status=AVAILABLE WHERE status=HELD AND exp<now`). The race: payment confirms at
the same instant the sweeper expires the hold. Fix: confirm is a guarded CAS too —
`UPDATE ... SET status=BOOKED WHERE id=? AND status=HELD AND hold_id=?`. If the
sweeper already flipped it back, `rowsAffected==0` → reject the payment and refund.
The `hold_id` prevents a *resurrected* hold (someone else re-held it) from being
booked by the stale payment.

**11. Per-seat vs per-show lock granularity.**
Per-show lock = one booking at a time for an entire 300-seat theatre → throughput
death. Per-seat = independent seats book concurrently; contention only on the *same*
seat. **Rule: lock at the granularity of the conflict, not the container.** For
multi-seat bookings, acquire seat locks in a **global order** (by seat id) to avoid
deadlock.

**12. Distributed seat lock with fencing.**
Single-node `AtomicReference` doesn't survive multiple app servers. Use the DB row
CAS (works, DB is the arbiter) or a distributed lock (Redis `SET NX PX`). Distributed
locks can be lost (GC pause, network) → a holder thinks it still owns the lock after
TTL expiry. Defense: **fencing token** — monotonic counter handed out with each lock;
the storage layer rejects any write carrying a token ≤ the last seen. Prevents a
stale holder from corrupting state. Honestly: prefer the DB conditional-update; it's
simpler and the DB is already your serialization point.

**13. Payment idempotency tie-in.**
Client sends an `idempotency_key` (= hold_id or a generated UUID) with confirm.
Server stores `(key → result)`. Retries (double-click, network retry, gateway
webhook re-delivery) return the *same* booking, never create a second. Without this,
a retried confirm after a timeout double-charges or double-books. Idempotency key +
the guarded HELD→BOOKED CAS together make confirm exactly-once-effective.

**14. On-sale herd (Taylor Swift problem) — waiting room.**
Flash demand (100k users, 5k seats) melts the booking DB. Put a **virtual waiting
room** in front: users get a queue token, admitted at a controlled rate matching
backend capacity. Combine with: seat-status cache for browsing (eventually consistent
is fine for *display*), and the authoritative CAS only at hold time. Rate-limit per
user. The booking core stays correct; the waiting room protects it from thundering herd.

**15. Where does eventual consistency hurt, and where is it fine?**
Fine: seat-map *display* (showing a seat as available that just got held — user just
fails the CAS, no harm). Fine: search/discovery. **Not fine**: the hold/book
transition and balance mutation — those must be strongly consistent (single arbiter:
the seat row / the group ledger). State the boundary explicitly; conflating them is a
red flag.

---

## Interviewer Pushback → Your Defense

1. **"Your `Piece.canMove` doesn't handle check/pins."**
   Correct — shape-legality and full-legality are separate concerns. `canMove` =
   geometry; the `Game` filters generated moves by "does this leave my king in check?"
   (simulate move, test king attacked, undo). Two layers, single responsibility.

2. **"Greedy debt simplification isn't optimal."**
   Agreed, and I called that out: exact min-transactions is NP-hard. Greedy yields
   ≤ N-1 transactions, runs in O(N log N), and matches production Splitwise.
   Optimal would need exponential subset-zeroing — not worth it.

3. **"Floats for money?"**
   No — integer cents (or `BigDecimal` with fixed scale) everywhere. Floats lose
   pennies on division; my split strategies distribute the remainder deterministically.

4. **"Per-seat AtomicReference won't scale across servers."**
   Right, that's the single-node teaching version. Production: DB conditional UPDATE
   (the row is the arbiter) or Redis lock with fencing tokens. Same state machine,
   distributed arbiter.

5. **"What if the sweeper releases a hold mid-payment?"**
   Guarded by `hold_id` in the confirm CAS — stale payment gets `rowsAffected==0`
   and is rejected/refunded. No double-book, no lost seat.

6. **"Adding a new game (Connect-4) means rewriting everything?"**
   No — `Board`, `WinStrategy`, `MoveStrategy` are the variation axes. New game =
   new `WinStrategy` (4-in-a-row) + board dims. The `Game` controller is reused.

7. **"Your balance update has a lost-update bug under concurrency."**
   Acknowledged for the naive version. Fix: per-group lock or optimistic version CAS,
   or treat balances as a projection of an append-only expense log (no in-place mutation).

8. **"Requirements changed: expenses can now be in multiple currencies."**
   Localized change: `Expense` gains a `currency`; `Balance` keyed by `(user,currency)`,
   or normalize to a base currency via a `FxRate` provider at expense time. Split
   strategies untouched — they operate on amounts. Strategy + clean entities make this
   additive, not a rewrite.

---

## L5 vs L7 Answer Deltas

| # | L5 (solid hire) | L7 (the bump) |
|---|---|---|
| 1 | `switch(pieceType)` in validator | Polymorphic `Piece`, OCP; isolates the one unavoidable type-switch in a factory |
| 2 | `if(status==CHECKMATE) return` | State pattern; illegal transitions structurally impossible |
| 3 | "Lock the show row while booking" | Per-seat CAS; lock at conflict granularity; ordered acquisition for multi-seat |
| 4 | "Greedy simplifies debts" | Greedy *and* names it as NP-hard, gives the ≤N-1 bound, justifies shipping greedy |
| 5 | "Money is a double" | Integer cents + deterministic remainder distribution |
| 6 | "Use a distributed lock" | Names lock-loss failure mode, adds fencing tokens, *prefers DB CAS* as simpler |
| 7 | Hold = boolean flag | hold_id + TTL + sweeper + guarded confirm CAS handling expiry-vs-payment race |

---

## Concurrency / Algorithm Drills (worked)

### Drill 1 — Seat double-booking under threads, and the CAS fix
**Broken (TOCTOU)**: check-then-act has a window between read and write.
```java
if (seat.status == AVAILABLE) {   // T1 and T2 both read AVAILABLE
    seat.status = HELD;           // both write HELD → both think they won
}
```
Two threads both pass the check, both "succeed" → double-book.
**Fixed (atomic CAS)**: the test and the set are one indivisible operation.
```java
AtomicReference<SeatStatus> status = new AtomicReference<>(AVAILABLE);
boolean hold = status.compareAndSet(AVAILABLE, HELD); // exactly one true
if (!hold) throw new SeatUnavailableException();
```
DB equivalent: `UPDATE seat SET status='HELD',hold_id=:h WHERE id=:s AND status='AVAILABLE'`
→ exactly one row affected wins. The `AND status='AVAILABLE'` *is* the CAS.

### Drill 2 — Debt simplification transaction count vs naive
Group: A paid 60 for dinner (B,C,D owe 20 each); B paid 30 for cab (A,C,D owe 10 each).
**Net balances** (payer credited, participants debited; sums to 0):
A: +60 − 10 = **+50**; B: −20 + 30 = **+10**; C: −20 − 10 = **−30**; D: −20 − 10 = **−30**.
**Naive pairwise** (one txn per owed edge): B→A 20, C→A 20, D→A 20, A→B 10, C→B 10,
D→B 10 = **6 transactions**, and A↔B is a wasteful round-trip.
**Greedy max-creditor↔max-debtor:**
- C(−30) → A(+50): C pays A 30. A now +20.
- D(−30) → A(+20): D pays A 20. A done. D still −10.
- D(−10) → B(+10): D pays B 10. Done.
**3 transactions** (= N−1), zero round-trips. Naive was 6. The cycle A↔B vanished.

### Drill 3 — Chess move validation vs generation separation
Two distinct operations, often conflated:
- **Generation**: "what moves *could* this piece make?" → `Piece.possibleMoves(board)`
  (geometry + path-clear + capture rules). Used by AI/minimax to enumerate.
- **Validation**: "is *this specific* move fully legal?" → generation result ∩
  not-self-check ∩ correct-turn ∩ special rules (castling rights, en passant, promotion).
```java
boolean isLegal(Move m){
  if(m.piece.color != currentTurn) return false;
  if(!m.piece.possibleMoves(board).contains(m.to)) return false; // generation
  Board sim = board.apply(m);
  return !sim.isInCheck(currentTurn);                            // validation
}
```
Separating them: AI reuses generation for search; validation layers safety on top.
Mixing them bloats `Piece` with check-detection it shouldn't own (a Bishop doesn't
know about the King's safety).

---

## Curveballs & "Extend the Design"

1. **Add a new game (Reversi/Connect-4).** New `WinStrategy` + `Board` dims +
   optional `MoveStrategy`. `Game` controller untouched. Demonstrates the variation
   axes were right.

2. **Add a new chess piece (fairy chess, e.g. Chancellor = rook+knight).** New
   `Piece` subclass composing rook + knight move sets. Zero edits elsewhere — pure OCP win.

3. **Recurring expenses (rent every month).** `RecurringExpense` template +
   scheduler that materializes an `Expense` on cadence. Splitting logic reused as-is.

4. **Multi-currency expenses.** `Expense.currency`; balances keyed by currency, or
   normalize via `FxRateProvider` at creation time. Split strategies operate on
   amounts, unaffected.

5. **Group settle-up "settle all".** Run `simplifyDebts(group)`, present the ≤N-1
   suggested payments, mark each as a settlement expense that zeroes the relevant nets.

6. **Different seat-map types (assigned vs general admission).** GA = a counter, not
   per-seat rows; CAS on `available_count` with `WHERE count >= n`. Assigned = per-seat
   CAS. Same state-machine concept, different granularity. Abstract behind an
   `InventoryStrategy`.

7. **Surge pricing.** `PricingStrategy(show, demand, time)` computes price at hold
   time; price locked into the hold so it can't change between hold and pay. Pure
   Strategy injection — booking flow unchanged.

8. **Fully distributed booking (multi-region).** Seat inventory is partitioned by
   show; route each show to a home region/shard (single writer per show → no
   cross-region coordination). The seat row's home shard is the arbiter; CAS stays
   local and fast.

---

## Instant Red Flags

- **Check-then-act on seat status** (`if available: set held`) without atomicity →
  TOCTOU double-book. **Fix**: CAS / conditional UPDATE with `WHERE status=AVAILABLE`.
- **Locking the whole show/screen to book one seat** → throughput collapse.
  **Fix**: per-seat granularity; multi-seat → ordered seat-lock acquisition.
- **Claiming greedy debt simplification gives the *minimum* transactions.**
  It's NP-hard; greedy gives ≤N-1, near-minimal. **Fix**: say "near-minimal, and
  here's why exact is NP-hard."
- **Floats/doubles for money.** Penny drift. **Fix**: integer cents + deterministic
  remainder.
- **`switch(type)` scattered through game/validation logic.** **Fix**: polymorphic
  `Piece`; one factory for deserialization.
- **`if(status==...)` ladders for game lifecycle.** **Fix**: State pattern.
- **Hold as a plain boolean with no TTL/hold_id.** Leaks seats forever on abandoned
  carts; loses the expiry-vs-payment race. **Fix**: hold_id + expiry + sweeper +
  guarded confirm CAS.
- **No idempotency on payment confirm.** Retries double-book/double-charge. **Fix**:
  idempotency key → stored result.

---

## Memorize-Cold Cheat Sheet

**Game skeleton**
```java
class Game {
  Board board; List<Player> players; int turn;
  GameState state;            // State pattern: lifecycle
  WinStrategy winStrategy;    // Strategy: win condition varies per game
  void play(){
    while(state.isActive()){
      Player p = players.get(turn);
      Move m = p.strategy.chooseMove(board, p.color); // MoveStrategy: human/AI
      if(isLegal(m)){ board.apply(m); state = state.next(winStrategy.check(board)); turn^=1; }
    }
  }
}
// Piece: polymorphic possibleMoves() — no switch on type.
```

**SplitStrategy + balance model**
```java
interface SplitStrategy { Map<User,Long> shares(long cents, List<User> p, Object cfg); }
// EQUAL: cents/N + distribute remainder; EXACT: sum==cents; PERCENT: sum==10000bps.
// Balance model: net signed balance per (user, group); invariant sum == 0.
// addExpense: payer += amount; each participant -= their share. Under per-group lock.
```

**Debt-simplify (greedy min-cash-flow, ≤ N-1 txns; exact = NP-hard)**
```
nets = signed balance per user (sum 0)
maxHeap creditors (by amount), maxHeap debtors (by |amount|)
while both nonempty:
  c=poll cred, d=poll debt; x=min(c, |d|)
  emit(d.user → c.user, x); push residuals back
```

**Seat-CAS state machine**
```
AVAILABLE --CAS(hold_id,exp)--> HELD --CAS(WHERE hold_id matches)--> BOOKED
   ^                              |
   +-------- sweeper(exp<now) ----+
confirm: UPDATE ... SET BOOKED WHERE status=HELD AND hold_id=:h  (rows==1 wins)
+ idempotency_key on confirm → exactly-once. Money in integer cents.
```

**Lock granularity rule**
> Lock at the granularity of the *conflict*, not the *container*. Per-seat, not
> per-show. Multi-seat: acquire in global id order to avoid deadlock. Distributed:
> DB conditional-update is the arbiter; if you must use an external lock, add a
> fencing token.
