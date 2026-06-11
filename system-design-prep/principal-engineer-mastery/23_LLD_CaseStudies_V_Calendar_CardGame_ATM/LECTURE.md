# CLASS 23 — LLD Case Studies V: Calendar/Meeting Scheduler, Card Game (Deck/Poker), ATM

> FAANG Principal/Staff (L6/L7) LLD prep. ~4 hours. 100% interview-focused. OO design, GRASP, Gang-of-Four patterns. Runnable code lives in `code/Main.java`; here we keep snippets short and load-bearing.
>
> Theme of this class: **state machines, temporal correctness, and atomic consistency**. All three designs hinge on getting *invariants* right under concurrency — double-booking a room, dealing the same card twice, dispensing cash you didn't debit. The model is the easy part at L6/L7; the signal is in how you defend the invariant.

---

## 0. How interviewers grade these (read first)

At L6/L7 the rubric is not "did you draw classes." It is:

1. **Invariant identification** — you name the one thing that must never break (no double-book / no duplicate card / balance == sum(ledger)) in the first 5 minutes.
2. **Boundary discipline** — domain logic does not leak into transport/UI; a clean port/adapter seam.
3. **Concurrency story** — you can articulate *where* the race is and the cheapest correct mechanism (CAS, row lock, single-writer queue) without hand-waving "I'll add a lock."
4. **Extensibility under pressure** — when the interviewer adds a requirement ("now support recurring events / a new poker variant / multi-currency"), your design absorbs it via an existing seam (Strategy/State/Factory), not a rewrite.
5. **Knowing what to defer** — saying "persistence is a repository interface, out of scope for the hour" is a *positive* signal, not a dodge.

Keep a running "invariant ledger" on the whiteboard. Interviewers love it.

---

# PART 1 — CALENDAR / MEETING SCHEDULER

> **Full mock transcript:** [`GOLD_STANDARD_MOCK.md`](GOLD_STANDARD_MOCK.md)

Signature challenge: **recurrence expansion + conflict detection + concurrent room booking with zero double-book.**

## 1.1 Requirements

Functional:
- Create/update/delete **Events** with start/end, organizer, attendees, location/room.
- **Recurrence** via RRULE (DAILY/WEEKLY/MONTHLY, INTERVAL, COUNT/UNTIL, BYDAY), with **EXDATE** (exceptions) and single-instance overrides ("this event only").
- **Conflict detection**: warn/block when an attendee or a room is double-booked.
- **Room/resource booking**: a room is a finite resource; never double-book under concurrency.
- **Free/busy** query per user; **find-common-slot** across N attendees + a room of capacity ≥ k.
- **Time zones**: store canonical UTC; render per-viewer zone; respect DST.
- **Reminders**: N minutes before, delivered via channels (push/email).

Non-functional: strong consistency for booking; recurrence expansion bounded (never materialize an infinite series); read-heavy free/busy.

**Clarifying questions to ask (signal):** "Is a room hard-blocked or soft-warned?" (decides locking model). "Do we need second-by-second precision or minute slots?" (decides interval representation). "Floating events (no tz, like 'lunch 12pm wherever I am') vs zoned?" (RFC 5545 distinction — naming it is L6 signal).

## 1.2 Entities & responsibilities (GRASP)

- `Event` — **Information Expert** over its own time window, attendees, recurrence rule. Holds `RecurrenceRule` (nullable). Does NOT store its expanded instances (that's derived).
- `EventInstance` — a *materialized occurrence* (originalEvent + concrete start/end). Created on demand by expansion. Value-ish, identified by (eventId, occurrenceStart).
- `RecurrenceRule` — encapsulates RRULE; **Pure Fabrication** that knows how to *expand* into instances over a window. Keeps `Event` from bloating.
- `TimeSlot` (Interval) — `[start, end)` half-open. The atomic unit of overlap math.
- `Calendar` — aggregate root per owner; **Controller** for create/query.
- `Room`/`Resource` — finite bookable; owns its own booking ledger → enforces no-double-book.
- `BookingService` — **Coordinator/Creator** that allocates room + persists event atomically.
- `FreeBusyService` — read model: merges busy intervals, finds gaps.
- `ReminderScheduler` — separate concern; consumes events, schedules notifications.

GRASP call: keep **overlap math** on `TimeSlot` (Expert), keep **expansion** on `RecurrenceRule` (Expert), keep **allocation/atomicity** in `BookingService` (Low Coupling — don't make `Event` know about locks).

## 1.3 Class diagram (ASCII)

```
            +----------------+        +-------------------+
            |    Calendar    |<>------|      Event        |
            | ownerId        | 1   *  | id, title         |
            | events: List   |        | organizer         |
            +----------------+        | attendees: Set    |
                                      | slot: TimeSlot    |
                                      | rule: Recurrence? |---+
                                      | roomId?           |   |
                                      | exdates,overrides |   |
                                      +-------------------+   |
                                              | expand(win)   |
                                              v               |
                                      +----------------+      |
                                      | EventInstance  |      |
                                      | eventId, slot  |      |
                                      +----------------+      |
   +-----------------+    uses                                v
   | BookingService  |--------> Room (busy ledger, book(slot) atomic)
   | book(event)     |--------> FreeBusyService.findCommonSlot(...)
   +-----------------+
        ^ Strategy
        |
   RecurrenceRule (interface): Stream<EventInstance> expand(Window w)
     ^         ^         ^
   Daily     Weekly    Monthly    (or one CompositeRRule)
```

## 1.4 Patterns

- **Strategy**: `RecurrenceRule.expand()` — frequency-specific expansion behind one interface.
- **Iterator/Stream**: expansion yields a *lazy* stream bounded by a window; never materialize COUNT=∞.
- **Command** (optional): `BookEventCommand` / `CancelCommand` for undo + audit.
- **Observer**: reminders/notifications subscribe to event lifecycle.
- **Specification**: conflict rules ("attendee busy", "room full") as composable predicates.

## 1.5 Key code sketches

**Interval overlap (the workhorse).** Half-open `[start,end)` so back-to-back meetings (10–11, 11–12) do NOT conflict:
```java
record TimeSlot(Instant start, Instant end, ZoneId zone) { // half-open [start,end)
    boolean overlaps(TimeSlot o) {
        return start.isBefore(o.end) && o.start.isBefore(end);  // strict <, so touching is OK
    }
}
```

**Recurrence as bounded lazy expansion** (always pass a query window — this is the L6 move that prevents the "infinite RRULE" trap). Expand in **local wall-clock** (`ZonedDateTime`), not by stepping UTC `Instant`s — stepping 7×24h in UTC breaks BYDAY and DST ("9am stays 9am"):
```java
interface RecurrenceRule { Stream<TimeSlot> expand(TimeSlot first, Window window); }

final class WeeklyRule implements RecurrenceRule {
    final int interval; final Set<DayOfWeek> byDay; final int count; final Instant until;
    public Stream<TimeSlot> expand(TimeSlot first, Window w) {
        Duration dur = Duration.between(first.start(), first.end());
        ZoneId zone = first.zone();
        ZonedDateTime cursor = first.start().atZone(zone);
        ZonedDateTime windowEnd = w.end().atZone(zone);

        Stream.Builder<TimeSlot> out = Stream.builder();
        int emitted = 0;
        while (!cursor.toInstant().isAfter(w.end())
               && !cursor.toInstant().isAfter(until)
               && (count <= 0 || emitted < count)) {
            if (byDay.isEmpty() || byDay.contains(cursor.getDayOfWeek())) {
                TimeSlot slot = new TimeSlot(cursor.toInstant(), cursor.plus(dur).toInstant(), zone);
                if (slot.overlaps(w.asSlot())) { out.add(slot); emitted++; }
            }
            cursor = cursor.plusWeeks(interval);   // +N weeks in LOCAL time (DST-safe)
        }
        return out.build();
    }
}
// EXDATE + per-instance overrides applied as a post-filter/replace in Event.expand().
```

**Conflict detection** = does any new instance overlap any existing busy interval? Sort + sweep for O(n log n), or interval tree for repeated queries:
```java
boolean conflicts(List<TimeSlot> busySorted, TimeSlot candidate) {
    int i = lowerBound(busySorted, candidate.start());   // binary search by start
    return i < busySorted.size() && busySorted.get(i).overlaps(candidate)
        || (i > 0 && busySorted.get(i-1).overlaps(candidate));
}
```

**Find-common-slot** across attendees (merge all busy intervals → invert to free → intersect → pick first gap ≥ duration). Sweep line:
```java
// merge busy of all attendees+room, then walk gaps
List<TimeSlot> merged = mergeIntervals(allBusy);          // sort by start, coalesce overlaps
Instant cursor = window.start();
for (TimeSlot busy : merged) {
    if (Duration.between(cursor, busy.start()).compareTo(need) >= 0)
        return new TimeSlot(cursor, cursor.plus(need));   // first fit
    cursor = max(cursor, busy.end());
}
// tail gap check after last busy
```

**Concurrent room booking — the real test.** Two requests for room R at 10–11 arrive simultaneously. Naive check-then-insert has a TOCTOU race. Options, cheapest-correct first:
```java
// Option A (single DB): conditional INSERT guarded by an exclusion constraint.
//   Postgres: EXCLUDE USING gist (room_id WITH =, tsrange(start,end) WITH &&)
//   -> the DB itself rejects any overlapping range. Zero app-level lock. BEST.
// Option B: SELECT ... FOR UPDATE on the room row (pessimistic), then check+insert in txn.
// Option C: optimistic — version column on Room booking-set; CAS, retry on conflict.
// Option D (in-memory service): per-room lock + sorted booking list (below).
```
```java
final class Room {
    private final List<TimeSlot> bookings = new ArrayList<>();   // kept sorted
    synchronized boolean tryBook(TimeSlot s) {                   // lock striped PER room
        int i = lowerBound(bookings, s.start());
        if ((i < bookings.size() && bookings.get(i).overlaps(s))
            || (i > 0 && bookings.get(i-1).overlaps(s))) return false;
        bookings.add(i, s);                                      // atomic w.r.t this room
        return true;
    }
}
```
**Principal-level signal:** *don't* take one global lock over all rooms — stripe the lock per room (or per room+day bucket) so booking room A doesn't block room B. State the granularity tradeoff explicitly. Even better, push the constraint into the DB (Option A) so correctness survives multiple app servers — an in-memory lock is worthless across instances.

## 1.6 Edge cases

- **DST transitions**: a 9:00 daily standing meeting must stay 9:00 *local* across the spring-forward gap. Store recurrence in *local* wall-clock + zone, expand, *then* convert to UTC. Storing the series in UTC silently shifts by an hour. (Classic bug; naming it is strong signal.)
- **Non-existent / ambiguous local times** (spring-forward 2:30am doesn't exist; fall-back 1:30am happens twice) — pick a documented resolution policy (`ZonedDateTime` does gap→shift-forward, overlap→earlier offset).
- **Half-open boundaries**: meeting 10–11 and 11–12 must NOT conflict (covered by strict `<`).
- **All-day / floating events**: no zone; never UTC-convert them.
- **Override semantics**: "edit this and following" splits the series at a point (new RRULE with UNTIL on old, new event after).
- **EXDATE**: cancelled single occurrence — must survive re-expansion.
- **Unbounded RRULE** (no COUNT/UNTIL): cap expansion by query window + a hard horizon (e.g. 2 years) to avoid OOM.
- **Cross-midnight / multi-day events** in free/busy merging.
- **Timezone of the room vs attendees** differs.

## 1.7 Extensions & thread-safety

- Materialize recurring instances into a search index for fast free/busy; invalidate on edit.
- Sharding: partition by room/calendar; bookings for a room go to one shard → natural single-writer.
- Soft holds (tentative) with TTL before confirm (two-phase: hold → confirm).
- Reminder delivery via a delay queue / timing wheel keyed on `triggerAt`.
- Idempotency keys on `book()` so client retries don't create duplicates.

---

# PART 2 — CARD GAME (DECK OF CARDS → POKER / BLACKJACK)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_CARD_GAME.md`](GOLD_STANDARD_MOCK_CARD_GAME.md)

Signature challenge: **clean immutable model + polymorphic game rules + pluggable hand evaluator.**

## 2.1 Requirements

- Model `Card` (Suit × Rank), a 52-card `Deck` that can `shuffle()` and `deal()`.
- `Hand` of cards; support evaluating/comparing hands.
- A generic `Game` abstraction that multiple games (Poker, Blackjack) extend.
- **Hand ranking** for poker (High card … Royal flush) with correct tie-breaking (kickers).
- Players, a dealer, turn order, and a game **state machine** (deal → bet → reveal → settle).
- Extensible: adding Blackjack or a new poker variant shouldn't touch `Deck`/`Card`.

**Clarifying:** "How many decks? (Blackjack shoes use 6–8.)" "Jokers / wild cards?" "Do we need RNG fairness/auditability (real-money gaming → cryptographic shuffle + seed log)?" Asking the fairness question at L6/L7 is a differentiator.

## 2.2 Entities & responsibilities (GRASP)

- `Suit`, `Rank` — enums. `Rank` carries `value` for ordering (Ace handling is per-game, so keep raw value + let evaluator decide Ace-high/low).
- `Card` — **immutable value object**; `equals/hashCode` by (suit,rank). Flyweight-able (only 52).
- `Deck` — **Creator** of the 52 cards; owns `shuffle()` and `deal()`. Information Expert over "what's left."
- `Hand` — holds cards; delegates *evaluation* outward (don't bake poker rules into Hand).
- `HandEvaluator` (Strategy) — game-specific ranking. **Polymorphism** + **Low Coupling**.
- `Player`, `Dealer` — participants; dealer often also runs the deck.
- `Game` (abstract) — **Template Method** for the round flow; `GameState` for phases.

**Key GRASP decision:** *Do not* put `evaluate()` on `Hand`. A 5-card hand means different things in Poker vs a trick-taking game. `Hand` is data; `HandEvaluator` is policy. This is the single most common over-coupling mistake here.

## 2.3 Class diagram (ASCII)

```
enum Suit {CLUBS,DIAMONDS,HEARTS,SPADES}
enum Rank {TWO(2)...ACE(14)}     // value used by evaluator

+--------+        +-----------+        +-----------+
|  Card  |<>------|   Deck    |        |   Hand    |
| suit   | 52  1  | cards:[]  |        | cards:[]  |
| rank   |        | shuffle() |        | add()     |
+--------+        | deal(n)   |        +-----------+
                  +-----------+              ^ evaluated by
                                             |
                              +-----------------------------+
                              |  HandEvaluator (Strategy)   |
                              |  HandValue evaluate(Hand)   |
                              +-----------------------------+
                                ^                 ^
                       PokerEvaluator      BlackjackEvaluator

abstract Game {                      GameState (State / enum FSM):
  List<Player>; Deck;                  WAITING -> DEALING -> BETTING
  HandEvaluator eval;                  -> REVEAL -> SETTLED
  abstract void playRound();         }
}
   ^               ^
PokerGame      BlackjackGame
```

## 2.4 Patterns

- **Strategy**: `HandEvaluator` (poker ranking vs blackjack totals vs variants).
- **Template Method**: `Game.playRound()` fixes the skeleton (deal → act → settle); subclasses fill steps.
- **State**: `GameState` FSM controlling legal transitions/actions per phase.
- **Factory**: `DeckFactory.standard()` / `.withJokers()` / `.shoe(6)`; `GameFactory` by type.
- **Comparator**: `HandValue implements Comparable` for ranking + tie-break.
- **Flyweight** (optional): intern the 52 immutable `Card` instances.

## 2.5 Key code sketches

**Immutable card + deck with a *correct* shuffle** (Fisher–Yates; the naive "sort by random" is biased — call this out):
```java
record Card(Suit suit, Rank rank) {}                  // immutable value object

final class Deck {
    private final Deque<Card> cards = new ArrayDeque<>();
    Deck() { for (Suit s: Suit.values()) for (Rank r: Rank.values()) cards.push(new Card(s,r)); }
    void shuffle(Random rng) {                        // inject RNG -> testable/seedable
        Card[] a = cards.toArray(new Card[0]);
        for (int i = a.length - 1; i > 0; i--) {      // Fisher-Yates, unbiased
            int j = rng.nextInt(i + 1);
            Card t = a[i]; a[i] = a[j]; a[j] = t;
        }
        cards.clear(); for (Card c: a) cards.push(c);
    }
    List<Card> deal(int n) {
        if (n > cards.size()) throw new IllegalStateException("deck exhausted");
        List<Card> out = new ArrayList<>();
        for (int i=0;i<n;i++) out.add(cards.pop());
        return out;
    }
}
```
**Signal:** inject `Random` (seedable for tests; swappable for `SecureRandom` in real-money gaming). Mentioning Fisher–Yates unbiasedness and the `Collections.sort(random)` anti-pattern is a Staff-level detail.

**Poker hand evaluation** — return a comparable, kicker-aware value. The trick: encode (category, then ordered tiebreak ranks) so a single `compareTo` resolves everything:
```java
enum Category { HIGH, PAIR, TWO_PAIR, TRIPS, STRAIGHT, FLUSH, FULL_HOUSE, QUADS, STRAIGHT_FLUSH }

record HandValue(Category cat, List<Integer> tiebreak) implements Comparable<HandValue> {
    public int compareTo(HandValue o) {
        int c = cat.compareTo(o.cat); if (c != 0) return c;
        return compareLists(tiebreak, o.tiebreak);   // lexicographic kicker compare
    }
}
final class PokerEvaluator implements HandEvaluator {
    public HandValue evaluate(Hand h) {
        // count ranks, detect flush/straight (handle wheel A-2-3-4-5 with Ace=1),
        // build tiebreak list ordered by (count desc, rank desc): e.g. full house = [tripRank, pairRank]
        ...
    }
}
```
Best-5-of-7 (Texas Hold'em): evaluate all C(7,5)=21 combos, take the max — simple, correct, fast enough.

**Game as Template Method + State:**
```java
abstract class Game {
    protected GameState state = GameState.WAITING;
    final void playRound() {                 // skeleton fixed
        transition(GameState.DEALING); deal();
        transition(GameState.BETTING); bettingRound();
        transition(GameState.REVEAL);  HandValue best = settle();
        transition(GameState.SETTLED);
    }
    abstract void deal(); abstract void bettingRound(); abstract HandValue settle();
    void transition(GameState to) {           // FSM guards illegal jumps
        if (!state.canGoTo(to)) throw new IllegalStateException(state+"->"+to);
        state = to;
    }
}
```

## 2.6 Edge cases

- **Ace-low straight** (wheel A-2-3-4-5) and Ace-high; evaluator must try both.
- **Deck exhaustion** when dealing more than remain.
- **Ties / split pots** — equal `HandValue` → split; kicker logic must be exact.
- **Wild cards / jokers** change category detection.
- **Blackjack**: soft vs hard Ace (1 or 11), bust > 21, dealer hits to 16/stands on 17, blackjack pays 3:2.
- **Burn cards / community cards** in Hold'em.
- **Shuffling a multi-deck shoe** + reshuffle threshold (cut card).

## 2.7 Extensions & thread-safety

- New variant = new `HandEvaluator` + maybe new `Game` subclass; `Card`/`Deck` untouched (open/closed).
- For an online multiplayer server: the `Deck` and `GameState` are mutable shared state → confine each table to a **single-threaded actor / command queue** rather than locking; one writer per table eliminates races and ordering bugs.
- **Fairness/audit**: log shuffle seed + RNG, use `SecureRandom`; commit-reveal for provable fairness.
- Persistence of game state as an event log (replayable rounds).

---

# PART 3 — ATM

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_ATM.md`](GOLD_STANDARD_MOCK_ATM.md)

Signature challenge: **State machine + atomic balance debit + greedy cash dispenser, with strong consistency.**

## 3.1 Requirements

- Insert card → authenticate via **PIN** (limited attempts → capture/lock).
- Transactions: **Withdraw**, **Deposit**, **BalanceInquiry** (extensible).
- **Cash dispenser**: dispense exact amount from available denominations; reject if not makeable.
- **Strong consistency**: never dispense without debiting; never debit without dispensing; no overdraft past limit; no negative cash inventory.
- Hardware ports: card reader, keypad, cash dispenser, deposit slot, screen, printer.

**Clarifying:** "Single ATM or networked to a bank core? Where does the source-of-truth balance live?" (decides whether the hold is local or a remote 2-phase call). "Daily withdrawal limits?" "What happens on dispense hardware failure *after* a hold?" The last one is the question that separates Staff candidates — it forces a release-vs-reconciliation saga story.

## 3.2 Entities & responsibilities (GRASP)

- `ATM` — **Controller / context** holding the current `ATMState`. Delegates all behavior to state.
- `ATMState` (State) — `IdleState`, `CardInsertedState`, `AuthenticatedState`, `TransactionState`. Each defines what's legal now.
- `Card`, `Account` — `Account` is **Information Expert** over its balance; debit/credit are *its* methods and must be atomic.
- `BankService` — port to the core banking system (auth, balance, debit). Source of truth for balance in a networked ATM.
- `CashDispenser` — owns denomination inventory; **Expert** on "can I make X?" via greedy + dispense.
- `Transaction` (Command) — `WithdrawTxn`, `DepositTxn`, `BalanceTxn`; encapsulates execute + audit + (where possible) compensation.
- `Bank` / `AuditLog`, hardware adapters.

GRASP: balance math lives on `Account` (Expert), legal-action gating lives on `ATMState` (don't litter `ATM` with `if (state==...)`), cash math lives on `CashDispenser`. Each invariant has exactly one owner.

## 3.3 Class diagram (ASCII)

```
                 +------------------+        +-------------------------+
                 |       ATM        |<>----->|   ATMState (State)      |
                 | state            | curr   |  insertCard()           |
                 | dispenser        |        |  enterPin(pin)          |
                 | bank: BankService|        |  selectTxn(t)           |
                 | session          |        |  ejectCard()            |
                 +------------------+        +-------------------------+
                        |                       ^   ^      ^        ^
                        |                    Idle  CardInserted  Authenticated  Transaction
                        v
   +----------------+   uses   +----------------------+    +---------------------+
   | CashDispenser  |<---------|   Transaction (Cmd)  |    |     BankService     |
   | inventory:Map  |          |   execute() / undo() |--->| authenticate()      |
   | canDispense()  |          +----------------------+    | debit(acct,amt) ATOM|
   | dispense()     |              ^      ^      ^          | credit(...)         |
   +----------------+          Withdraw Deposit Balance     +---------------------+
```

## 3.4 Patterns

- **State**: `ATMState` — the spine. Each state encapsulates legal transitions; eliminates a giant `switch(currentScreen)`.
- **Command**: `Transaction` objects — uniform execute, queue, audit, and (for deposit) reversal.
- **Strategy/Factory**: `TransactionFactory` builds the right command; dispenser algorithm could be a Strategy (greedy vs DP-exact).
- **Singleton** (pragmatic): one physical ATM context / dispenser.
- **Adapter**: hardware ports (card reader, dispenser) behind interfaces for testability.

## 3.5 Key code sketches

**State machine** — the ATM delegates everything; states reject illegal ops:
```java
interface ATMState {
    default ATMState insertCard(ATM atm, Card c){ throw illegal("insertCard"); }
    default ATMState enterPin(ATM atm, String pin){ throw illegal("enterPin"); }
    default ATMState select(ATM atm, Transaction t){ throw illegal("select"); }
    default ATMState eject(ATM atm){ atm.ejectCard(); return new IdleState(); }
}
final class IdleState implements ATMState {
    public ATMState insertCard(ATM atm, Card c){ atm.setCard(c); return new CardInsertedState(); }
}
final class CardInsertedState implements ATMState {
    private int attempts = 0;
    public ATMState enterPin(ATM atm, String pin){
        if (atm.bank().authenticate(atm.card(), pin)) return new AuthenticatedState();
        if (++attempts >= 3){ atm.captureCard(); return new IdleState(); }  // lockout
        return this;                                                        // stay, retry
    }
}
final class AuthenticatedState implements ATMState {
    public ATMState select(ATM atm, Transaction t){ t.execute(atm); return this; } // back to menu
}
```
**Signal:** PIN-attempt counter belongs in `CardInsertedState`, not `ATM` — keeps the policy with the phase that owns it. Returning the next state from each method makes the FSM explicit and testable.

**Atomic withdraw — the core invariant.** Order matters: **hold → dispense → commit** — never commit the debit before cash leaves the machine:
```java
final class WithdrawTxn implements Transaction {
    final long amount;
    public void execute(ATM atm) {
        CashDispenser d = atm.dispenser();
        if (!d.canDispense(amount)) throw new AtmException("cannot make amount from inventory");

        // 1) authorize/hold at source of truth (reserves funds, no debit yet)
        Hold hold = atm.bank().authorize(atm.card().account(), amount, txnId());
        if (hold == null) throw new AtmException("insufficient funds / limit exceeded");

        try {
            d.dispense(amount);                 // 2) physically dispense (irreversible act)
            atm.bank().commit(hold, txnId());   // 3) commit debit only after dispense OK
        } catch (HardwareException e) {
            atm.bank().release(hold, txnId());  // release hold — customer not debited
            throw new AtmException("dispense failed, hold released", e);
        }
        atm.audit().record(this);
    }
}
```
**Account-level atomicity** (local source of truth case) — CAS / synchronized so two concurrent debits can't both pass the balance check:
```java
final class Account {
    private long balanceCents;                 // money in integer minor units, NEVER double
    synchronized boolean debit(long amt) {     // or DB: UPDATE ... SET bal=bal-? WHERE bal>=?
        if (amt <= 0 || balanceCents < amt) return false;
        balanceCents -= amt; return true;      // check + mutate atomic together
    }
    synchronized void credit(long amt){ balanceCents += amt; }
}
```
In a real networked ATM the debit is a single atomic operation in the bank core (`UPDATE accounts SET bal = bal - :a WHERE id=:id AND bal >= :a`) — the conditional WHERE *is* the concurrency guard; if it updates 0 rows, funds were insufficient. State this; it's cleaner than app locks.

**Cash dispenser — greedy + atomic reservation:**
```java
final class CashDispenser {
    private final TreeMap<Integer,Integer> inv = new TreeMap<>(Comparator.reverseOrder()); // denom->count
    synchronized boolean canDispense(long amt){ return plan(amt) != null; }
    synchronized void dispense(long amt){
        Map<Integer,Integer> plan = plan(amt);
        if (plan == null) throw new AtmException("cannot dispense");
        plan.forEach((denom,cnt) -> inv.merge(denom, -cnt, Integer::sum));  // commit atomically
    }
    private Map<Integer,Integer> plan(long amt){            // greedy works for canonical denom systems
        Map<Integer,Integer> use = new LinkedHashMap<>();
        for (var e : inv.entrySet()){
            int denom=e.getKey(), avail=e.getValue();
            int take=(int)Math.min(amt/denom, avail);
            if (take>0){ use.put(denom,take); amt -= (long)take*denom; }
        }
        return amt==0 ? use : null;                          // null => not makeable from inventory
    }
}
```
**Signal:** greedy is correct only for *canonical* denomination sets (most real currencies). For arbitrary denominations greedy can fail even when a solution exists (e.g. denoms {1,3,4}, amount 6 → greedy 4+1+1=3 bills, optimal 3+3=2; greedy may even give "impossible" when a DP solution exists). Mention that the exact/optimal version is **coin-change DP** and that you'd swap `plan()` to a DP `Strategy` if denominations are non-canonical. **Plan-then-commit** under one lock keeps inventory consistent. And use **integer minor units for money — never floating point** (the single most expensive bug in financial LLD).

## 3.6 Edge cases

- Wrong PIN ×3 → capture/retain card, return to Idle.
- **Insufficient funds** / over daily limit → reject before dispensing.
- **Out of cash / cannot make amount** from inventory → reject before debit (cheaper than compensating).
- **Hardware failure mid-dispense** (hold placed but jam) → release hold; flag for reconciliation if dispense state is ambiguous.
- **Power loss between hold and dispense** → on restart, reconcile from durable transaction log (write-ahead the intent); never auto-commit.
- Concurrent: two transactions on same account (shared accounts, or ATM + online) → atomic conditional debit.
- Non-multiple-of-denomination requested amount.
- Receipt printer out of paper (degrade, don't fail the txn).
- Eject timeout / card left in slot → retract.

## 3.7 Extensions & thread-safety

- Daily/per-txn limits as a `Policy` object checked before debit.
- Deposit verification (envelope vs cash-counting) → deposit funds held until cleared.
- Multi-currency dispenser → dispenser per currency.
- **Crash consistency**: write-ahead log the transaction *intent* before touching hardware; on reboot, replay to a clean state. This is the durability counterpart to the in-memory atomicity above.
- Networked core: debit is a remote call — wrap withdraw as a **saga** (reserve → dispense → confirm / compensate) since you can't hold a distributed lock.

---

# CROSS-CUTTING: PRINCIPAL-LEVEL SIGNALS (callouts)

- **Name the invariant first.** Calendar: no double-book. Cards: each physical card dealt at most once. ATM: balance == initial − Σ(debits) + Σ(credits), and cash_out ⇒ debited. Write them down.
- **Push correctness to the cheapest correct layer.** DB exclusion constraint > app lock (calendar). Conditional UPDATE > app lock (ATM). Single-writer actor > fine-grained locks (card table). Locks are the *last* resort, not the first.
- **Lock granularity is a design decision, not an afterthought.** Per-room, per-table, per-account — never one global mutex. Say the granularity out loud and justify it.
- **Money/time are integer + canonical.** Money in minor units; time in UTC with explicit zone rules and DST awareness.
- **Order operations for safe failure.** Check-feasibility → hold at source-of-truth → irreversible side-effect (dispense cash) → commit bookkeeping. Never commit the debit before dispensing; release the hold if dispense fails.
- **Separate policy from mechanism.** HandEvaluator vs Hand; RecurrenceRule vs Event; Transaction vs Account. New rules = new strategy, not edits to the model.
- **Defer explicitly.** "Persistence is a repo interface; sharding is out of scope for the hour" earns points.

---

# INTERVIEW Q&A (12)

**Q1. Why half-open `[start,end)` intervals for calendar slots?**
So adjacent meetings (10–11, 11–12) don't false-conflict, while genuine overlaps still trip. Closed intervals double-count the boundary; you'd reject legal back-to-back bookings. One strict `<` in `overlaps()` encodes it.

**Q2. How do you prevent two simultaneous bookings of the same room?**
Don't rely on check-then-insert in app code (TOCTOU). Best: a DB exclusion/range constraint (`tsrange && ` overlap) so the database rejects overlaps atomically across all app servers. Alternatives: `SELECT FOR UPDATE` on the room row, optimistic version+retry, or a per-room striped lock for a single-process design. The point is the guard must be atomic and survive multiple instances.

**Q3. How do you expand an RRULE without materializing infinite events?**
Always expand against a bounded query window, lazily (a `Stream`/iterator with `takeWhile` on the window end and on UNTIL/COUNT), plus a hard horizon cap. You never enumerate a COUNT-less weekly rule to infinity; you generate only what the window needs.

**Q4. Where do time zones bite, and how do you store recurrence?**
Store recurring series in local wall-clock + zone, expand, then convert to UTC — so a 9am standing meeting stays 9am local across DST. Storing the series directly in UTC shifts it an hour at the DST boundary. Handle non-existent (spring-forward) and ambiguous (fall-back) local times with a documented policy.

**Q5. Why not put `evaluate()` on `Hand`?**
Because ranking is game policy, not card data. A 5-card set means different things in Poker vs Blackjack vs a trick game. Put evaluation behind a `HandEvaluator` Strategy; `Hand` stays a pure container. This keeps `Card`/`Deck`/`Hand` open/closed when you add a variant.

**Q6. How do you make poker tie-breaking (kickers) clean?**
Encode each hand as `HandValue(category, orderedTiebreakRanks)` and make it `Comparable`: compare category first, then lexicographically compare the tiebreak list (e.g. full house = [tripRank, pairRank], built ordered by count-desc then rank-desc). A single `compareTo` then resolves both ranking and all kicker cases, including split pots on equality.

**Q7. Why Fisher–Yates and why inject the RNG?**
Fisher–Yates is provably uniform in O(n); the common "assign random keys and sort" is biased and slower. Injecting `Random` makes shuffles seedable (deterministic tests) and lets you swap `SecureRandom` for real-money fairness, plus log the seed for audit.

**Q8. Walk the ATM withdraw ordering and the failure case.**
Check dispenser feasibility → place an authorize/hold at the source of truth (conditional reserve, fails on insufficient/over-limit) → physically dispense → commit the debit only after dispense succeeds. On hardware failure, release the hold (customer not debited). Never commit before dispensing; never dispense if you can't make the amount.

**Q9. Why is the State pattern right for the ATM (vs a flag/switch)?**
Each phase (Idle/CardInserted/Authenticated/Transaction) has a different legal action set and different transitions. State objects make illegal actions impossible-by-construction (default methods throw), localize phase policy (PIN attempts live in CardInserted), and make the FSM unit-testable. A `switch(currentScreen)` scatters that logic and rots.

**Q10. When does the greedy cash dispenser break?**
Greedy is optimal only for canonical denomination systems. For arbitrary denominations (e.g. {1,3,4} making 6) greedy can be suboptimal or even report "impossible" when a solution exists. Swap the `plan()` step for coin-change DP behind a Strategy when denominations aren't canonical. Always plan-then-commit under one lock so inventory stays consistent, and reject before debiting if not makeable.

**Q11. How do you keep balance consistent under concurrency?**
Money in integer minor units. The balance check and mutation must be one atomic step: a `synchronized` debit in-memory, or a conditional `UPDATE ... WHERE bal >= :amt` in the DB (0 rows updated ⇒ insufficient). This prevents two concurrent withdrawals from both passing the check and overdrawing.

**Q12. The interviewer adds "support a new poker variant / Blackjack." What changes?**
Add a `HandEvaluator` (and possibly a `Game` subclass overriding the Template-Method steps). `Card`, `Deck`, `Hand`, shuffle, and the table/concurrency machinery are untouched. That the model absorbs the change through an existing seam is the whole point of the Strategy/Template split.

---

# COMMON PITFALLS

- Closed intervals → false conflicts on back-to-back meetings.
- Expanding RRULE eagerly / forgetting the window bound → OOM.
- Storing recurring events in UTC → DST drift of standing meetings.
- Check-then-act room booking (and account debit) → TOCTOU double-book / overdraft.
- One global lock (rooms, tables, accounts) → no concurrency, and worthless across instances.
- Putting poker rules on `Hand` → can't add variants without surgery.
- `Collections.shuffle`-by-random-sort / not injecting RNG → biased + untestable shuffles.
- Forgetting Ace-low straight, split pots, kicker ordering.
- Committing the debit before dispensing; no hold-release on hardware failure.
- Money as `double` / float → rounding loss (cardinal sin in financial LLD).
- Greedy dispenser assumed universally optimal (non-canonical denominations).
- PIN-attempt state on the context instead of the CardInserted state.
- No write-ahead / crash-recovery story for the ATM (hold-placed-but-dispense-unknown on power loss).

---

# EXERCISES (5)

1. **Recurrence + exceptions.** Implement `WeeklyRule` with INTERVAL, BYDAY, UNTIL/COUNT, plus EXDATE and a single-occurrence override ("this event only"). Write tests across a DST boundary proving a 9am meeting stays 9am local.

2. **Find-common-slot at scale.** Given N attendees' busy lists and a required duration + room capacity k, return the earliest common free slot in a window. Use a sweep line; analyze complexity and handle the tail gap. Extend to return the *top 3* candidate slots.

3. **Concurrent room booking.** Build `Room.tryBook` with per-room locking, then write a multi-threaded test hammering the same slot from 100 threads and assert exactly one succeeds. Then re-express the guard as a DB exclusion constraint and discuss why it's superior across instances.

4. **Poker evaluator.** Implement `PokerEvaluator.evaluate` for all 9 categories with correct kickers and the Ace-low wheel, returning a `Comparable HandValue`. Add best-5-of-7 for Hold'em. Property-test: a royal flush beats every other hand; equal hands compare 0 (split).

5. **ATM saga.** Implement withdraw as reserve → dispense → confirm with compensation, using a write-ahead intent log. Simulate a crash between debit and dispense; on restart, reconcile to a consistent state (refund or complete). Add daily-limit `Policy` and a DP-based dispenser Strategy for non-canonical denominations.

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
