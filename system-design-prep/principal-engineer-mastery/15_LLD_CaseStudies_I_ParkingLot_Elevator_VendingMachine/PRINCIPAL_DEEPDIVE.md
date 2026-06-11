# LLD Case Studies I — Parking Lot, Elevator, Vending Machine (Principal Deep-Dive)

> Interview-only material for L6/L7. Assumes you already know the textbook class diagram. This is the layer above: where the **concurrency**, **State**, and **Strategy** decisions actually win or lose the loop. The differentiator at Staff/Principal is never "did you draw the classes" — it's "did you make the mutation atomic and the policy pluggable."

---

## The 90-Minute Build Order (per system)

The trap is gold-plating the class diagram and never reaching the hard part. Build a *running, extensible* core fast, then spend the back half on concurrency + Strategy/State. Narrate variation points out loud — that's the Staff signal.

### Parking Lot
1. **Clarify (3 min):** multi-floor? multi-gate (concurrency!)? vehicle/spot size matching? pricing model? EV? Lock in: "multi-gate concurrent entry, size-matched spots, pluggable fee." The word "multi-gate" tells the interviewer you'll handle races.
2. **Entities (10):** `ParkingLot` → `Floor` → `ParkingSpot{id, SpotType, Vehicle holder}`; `Vehicle{plate, VehicleType}`; `Ticket{id, spotId, entryTs}`. Enums `SpotType{COMPACT,LARGE,EV,HANDICAP}`, `VehicleType`.
3. **Core flow (15):** `park(vehicle) -> Ticket`, `unpark(ticket) -> Fee`. Spot lookup by compatible type.
4. **Concurrency (15):** the assignment must be atomic — `AtomicReference<Vehicle>` per spot with CAS, or a free-spot queue. This is THE point of the problem (see Drill 1).
5. **Strategy seams (10):** `FeeStrategy` (flat/hourly/surge), `SpotAssignmentStrategy` (nearest/first-fit/EV-aware).
6. **Leave open:** pricing, assignment policy, spot taxonomy, reservation/EV as decorators on assignment.

### Elevator
1. **Clarify (3):** N cars? floors? capacity? express? optimize throughput or wait-time? Lock in: "multi-car, pluggable dispatch, no starvation."
2. **Entities (10):** `ElevatorSystem` (owns dispatcher + cars), `ElevatorCar{id, currentFloor, Direction, CarState, TreeSet<Integer> stops}`, `Request{floor, Direction, source(EXTERNAL/INTERNAL)}`.
3. **Request model (10):** external (hall, has direction) vs internal (car, destination only). Both normalize into stop targets.
4. **Scheduling (20):** `DispatchStrategy.selectCar(request, cars)` + per-car `nextStop()` via SCAN/LOOK. This is the heart — don't hard-code FCFS.
5. **State machine (10):** `CarState{IDLE,MOVING_UP,MOVING_DOWN,DOORS_OPEN}` — **doors can't open while moving**. State pattern enforces it.
6. **Leave open:** dispatch cost function, SCAN vs LOOK, express zones, capacity-aware skip.

### Vending Machine
1. **Clarify (3):** payment types? change-making? concurrent buyers? Lock in: "State pattern, atomic dispense, exact-change handling."
2. **Entities (8):** `VendingMachine` (context + state), `Slot{code, Product, AtomicInteger qty}`, `Inventory`, `CoinBank`.
3. **State machine (20):** `IDLE → ITEM_SELECTED → HAS_MONEY → DISPENSING → IDLE`, plus `OUT_OF_SERVICE`. Each state is a class; illegal transitions throw — **no `if(status==...)` sprawl**.
4. **Payment (10):** `PaymentStrategy{coin, card, UPI}`.
5. **Dispense atomicity (15):** decrement inventory + vend in one critical section so two buyers can't oversell the last item (Drill 2).
6. **Leave open:** payment methods, change algorithm, telemetry/restock hooks.

**Universal rule:** the first 45 min is a working skeleton; the second 45 is concurrency + the two patterns. If you're still naming getters at minute 60, you've failed the level.

---

## Killer Follow-Up Questions & Model Answers

**Q1. Two cars arrive at two gates simultaneously and both get assigned the same last spot. Fix it.**
This is the #1 bug. Read-then-write (`if spot.isFree() { spot.assign() }`) is a TOCTOU race. Make assignment atomic: per-spot `AtomicReference<Vehicle>` and `compareAndSet(null, vehicle)`; the loser's CAS fails and retries the next candidate. Or pull spots from a `ConcurrentLinkedQueue<Spot>` of free spots — `poll()` is atomic; only one thread gets each spot. No coarse `synchronized(lot)` — that serializes every gate and kills throughput.
```java
Spot tryAssign(Vehicle v, List<Spot> candidates){
  for (Spot s: candidates)
    if (s.holder.compareAndSet(null, v)) return s; // atomic claim
  return null; // full
}
```

**Q2. Change pricing from flat to dynamic surge.** Don't touch `ParkingLot`. `FeeStrategy.calculate(Ticket, Instant exit)` with `FlatFee`, `HourlyFee`, `SurgeFee(occupancy)`. Inject at construction or per-request. OCP: new pricing = new class, zero edits to existing code. Surge reads live occupancy ratio from the lot.

**Q3. Add EV charging spots with charger allocation.** `SpotType.EV` plus a `Charger` association on the spot. EV vehicles need an EV spot *with a free charger* — extend `SpotAssignmentStrategy` to `EvAwareAssignment` that filters compatible-and-charger-free. Charger state is itself concurrency-guarded (CAS like the spot). Keep non-EV path untouched — composition over a flag.

**Q4. Multiple entry gates — how do you stay correct and fast?** Gates are independent threads sharing the spot pool. Correctness from atomic per-spot claim (Q1), not a global lock. Throughput stays near-linear in gates because contention is only on the small set of contended spots. Ticket IDs from an `AtomicLong` or per-gate prefix to avoid coordination.

**Q5. How does the elevator decide which floor to serve next?** SCAN/LOOK (the "elevator algorithm"). Keep a sorted `TreeSet` of pending stops; while moving up, serve the next-higher stop; reverse at the top of pending requests (LOOK reverses at the last request, SCAN runs to the physical end). This bounds wait time and avoids the thrashing of FCFS.

**Q6. Make the dispatch policy swappable.** `DispatchStrategy.selectCar(Request, List<ElevatorCar>)`. Implementations: `NearestCar`, `LeastBusy`, `DirectionalScan`. The car's internal motion is SCAN/LOOK; the *system* picks which car via the strategy. Two seams, two responsibilities — don't conflate "which car" with "which floor next."

**Q7. External vs internal requests — model the difference.** External (hall button) carries a **direction** and a floor; it's a claim any car can satisfy. Internal (in-car) carries only a **destination** and binds to that specific car. Dispatcher routes external requests to a car; internal requests go straight into that car's stop set. Modeling them identically is an L5 tell.

**Q8. Avoid starvation in the elevator.** Pure SCAN can starve a request the car keeps passing in the wrong phase. Add aging: timestamp each request; if wait > threshold, boost priority / force a direction commitment. Or cap reversals so a long-waiting opposite-direction request gets honored. State the SLA: "no request waits more than K sweeps."

**Q9. Coordinate multiple cars — what's the objective?** A cost function per (car, request): `cost = distance + directionPenalty + loadPenalty + waitAging`. Assign the request to `argmin cost`. This generalizes nearest-car and prevents two cars converging on the same hall call (assign once, mark claimed). Cost function = the Staff-level answer to "how do you scale to N cars."

**Q10. Why a State machine for the car instead of booleans?** Invariants: you **cannot open doors while `MOVING_*`**, cannot move while `DOORS_OPEN`. Encoding as `CarState` classes makes illegal transitions unrepresentable — `MovingState.openDoors()` throws; `DoorsOpenState.move()` throws. Boolean flags (`isMoving && !doorsOpen`) drift out of sync and let bugs through.

**Q11. Vending: State pattern vs a status field + conditionals.** Status conditionals metastasize: every method gets `if(status==IDLE)...else if(HAS_MONEY)...`. State pattern puts behavior *in* the state — `IdleState.selectItem()`, `HasMoneyState.dispense()`. Adding `OUT_OF_SERVICE` is one new class, not edits to ten methods. Transitions are explicit `machine.setState(next)`.

**Q12. Ensure dispense and inventory decrement are atomic.** Two buyers must never both get the last can. Guard the slot: `synchronized(slot)` or `AtomicInteger.decrementAndGet()` with a check, or `compareAndSet(expected, expected-1)`. Dispense only if decrement succeeds; on hardware fail, **roll back** the decrement. Money capture and inventory decrement should commit together (see Drill 2).
```java
boolean reserve(Slot s){ // atomic, no oversell
  int q;
  do { q = s.qty.get(); if (q==0) return false; }
  while(!s.qty.compareAndSet(q, q-1));
  return true;
}
```

**Q13. Can't make exact change — what happens?** Before accepting, check `CoinBank.canDispense(changeDue)` (greedy/DP over denominations). If not, *reject before taking money* and show "exact change only," or refund the full tender. Never take money you can't make change for. Update coin inventory atomically with the sale.

**Q14. Add card and UPI payments.** `PaymentStrategy.pay(amount) -> PaymentResult`. `CoinPayment`, `CardPayment`, `UpiPayment`. The `HasMoneyState` is payment-agnostic; it holds a strategy and an accumulated balance. Refund path is part of the interface (`refund()`), since cards need reversal not coin return.

**Q15. Two buyers hit the same slot concurrently.** Both call `reserve(slot)` (Q12 CAS loop). Exactly one wins the last unit; the other gets `false` and the State machine returns them to `ITEM_SELECTED` / refunds. No lock on the whole machine — only the contended slot — so other slots stay fully concurrent.

---

## Interviewer Pushback → Your Defense

1. **"Why not just `synchronized` the whole lot?"** → Correct but serializes all gates; throughput collapses under load. Per-spot CAS gives correctness with contention only on contended spots.
2. **"Your fee logic is a big switch."** → That's exactly why it's a `FeeStrategy` — switch on type is the smell; polymorphic strategy is the fix. New pricing adds a class, edits nothing.
3. **"FCFS elevator is simpler, ship it."** → Simpler but pathological wait times and thrashing. SCAN/LOOK is the same code complexity with bounded waits; I'd ship SCAN with aging.
4. **"Doors-open check with a boolean is fine."** → Until a third flag appears and they desync. State classes make the illegal transition a compile/throw, not a latent bug. Worth it once invariants exist.
5. **"State pattern is over-engineering for a vending machine."** → It's the canonical fit: finite states, illegal transitions, behavior varying by state. The conditional version is what becomes unmaintainable after the 3rd payment type.
6. **"Just retry the whole transaction on a race."** → Retrying a *money-taking* transaction risks double-charge. I make the inventory claim atomic and idempotent first, then money commits with it.
7. **"You're adding too many strategies up front."** → I add seams, not implementations — one default strategy each. The seam is free; it's where every follow-up ("now do surge / express / EV") plugs in without rewrites.
8. **"How does this survive a requirement change to reservations?"** → Reservation is a pre-claimed spot: same atomic holder, claimed by a reservation id at booking time. Assignment strategy skips reserved spots for walk-ins. No core change — that's the point of the seam.

---

## L5 vs L7 Answer Deltas

| # | L5 answer | L7 answer |
|---|-----------|-----------|
| 1 | `if(spot.isFree()) spot.assign()` | `compareAndSet(null, vehicle)`; loser retries — names the TOCTOU race unprompted |
| 2 | Fee computed in `ParkingLot.unpark()` | `FeeStrategy` injected; surge reads live occupancy; OCP defended |
| 3 | One `Elevator` class, FCFS queue | `DispatchStrategy` (which car) + SCAN/LOOK (which floor) + aging for starvation |
| 4 | `boolean isMoving, doorsOpen` | `CarState` classes; illegal transitions throw; invariants unrepresentable |
| 5 | `switch(status)` in every vending method | State pattern; new state = one class; transitions explicit |
| 6 | "I'd add a lock" (where unspecified) | Specifies *granularity*: per-spot/per-slot, not global; cites throughput |
| 7 | Takes money then checks change | Checks `canDispense(change)` and inventory *before* capturing payment; rollback path defined |

The delta is always: **names the race, scopes the lock, makes policy a strategy, makes states unrepresentable-when-illegal.**

---

## Concurrency Drills (worked)

### Drill 1 — Parking double-assignment under N threads
**Bug:** check-then-act on a shared spot.
```java
// BROKEN: two gate threads both see holder==null
if (spot.holder == null) { spot.holder = vehicle; } // race
```
Under N threads at two gates competing for the last spot, both pass the null check, both write — one vehicle silently evicted, ticket points to a spot holding the wrong car.
**Fix:** atomic claim.
```java
class Spot { final AtomicReference<Vehicle> holder = new AtomicReference<>(); }
boolean claim(Spot s, Vehicle v){ return s.holder.compareAndSet(null, v); }
void release(Spot s){ s.holder.set(null); }
```
Assignment loops candidates and takes the first successful CAS. Verify with a stress test: N threads, M spots, assert `assignedCount == min(N, M)` and no spot holds two vehicles.

### Drill 2 — Vending oversell of the last unit
**Bug:** non-atomic read-modify-write on quantity.
```java
if (slot.qty > 0) { dispense(); slot.qty--; } // two buyers both see qty==1
```
**Fix:** atomic reserve, then dispense, then commit money; roll back on hardware failure.
```java
boolean buy(Slot s, Payment p){
  if (!reserve(s)) return false;            // CAS loop, atomic (see Q12)
  if (!p.capture(s.price)) { s.qty.incrementAndGet(); return false; } // refund-safe
  if (!hardwareDispense(s)) { p.refund(s.price); s.qty.incrementAndGet(); return false; }
  return true; // inventory + money committed together
}
```
Invariant: `qty` never goes negative; money is only kept when a unit is physically vended.

### Drill 3 — Elevator request queue thread-safety
Hall calls arrive from many floors concurrently while the car loop consumes stops.
**Bug:** plain `TreeSet` mutated by producers and the car thread → `ConcurrentModificationException` / lost stops.
**Fix:** guard the per-car stop set; dispatcher enqueues, car loop drains under the same lock. A `ReentrantLock` (or a concurrent skip-list set) around `stops` plus a condition the car waits on when idle.
```java
private final NavigableSet<Integer> stops = new TreeSet<>();
private final ReentrantLock lock = new ReentrantLock();
void addStop(int f){ lock.lock(); try { stops.add(f); notIdle.signal(); } finally { lock.unlock(); } }
Integer nextStop(int cur, Direction d){           // SCAN/LOOK
  lock.lock();
  try {
    Integer up = stops.ceiling(cur), down = stops.floor(cur);
    return d==Direction.UP ? (up!=null?up:down) : (down!=null?down:up);
  } finally { lock.unlock(); }
}
```
Dispatcher assignment of a hall call to a car is itself a claim — mark the request claimed (CAS) so two cars don't both serve it.

---

## Curveballs & "Extend the Design"

1. **Reservations:** spot pre-claimed by reservation id at booking; same atomic `holder`, assignment strategy skips reserved spots for walk-ins; expiry releases via a timer/sweeper.
2. **EV charging:** `EvAwareAssignment` filters spots with a free `Charger`; charger claimed by CAS; non-EV path untouched. Charging fee = a `FeeStrategy` decorator adding kWh cost.
3. **Multi-lot central availability:** each lot publishes occupancy to a central `AvailabilityService`; eventual consistency is fine for "spots free" signage, but the actual claim stays local + atomic (don't distribute the CAS). Routing strategy picks a lot.
4. **Express elevators:** zone the floors; `DispatchStrategy` filters cars by serviceable zone; express car's stop set excludes skipped floors. Cost function adds a zone penalty.
5. **Restocking vending:** `OUT_OF_SERVICE` / `MAINTENANCE` state; restock op resets `qty` and coin bank atomically; State pattern blocks purchases during restock cleanly.
6. **Telemetry:** observer hooks on transitions (`onAssign`, `onDispense`, `onStop`) emit events; keep them off the critical path (async queue) so logging never blocks the atomic claim.
7. **Handicap/priority spots & priority calls:** priority is an assignment-strategy filter (parking) or an aging-boost / dedicated dispatch (elevator) — pluggable, not a special case in the core.

---

## Instant Red Flags (+ fixes)

- **`switch(type)` / `switch(status)` sprawl** in core methods → replace with Strategy (fee, assignment, payment) or State (car, vending). New behavior must be a new class, not a new case.
- **Check-then-act on shared mutable state** (`if free then assign`, `if qty>0 then qty--`) → atomic CAS / atomic decrement; name the TOCTOU window.
- **One giant `synchronized(machine)`** → over-serializes; scope the lock to the contended unit (spot/slot/car stop set).
- **Hard-coded policy** (fee formula, FCFS dispatch, fixed denominations) → inject a strategy; defaults are fine, hard-coding is not.
- **Booleans for state** (`isMoving`, `doorsOpen`) → State classes so illegal transitions are unrepresentable.
- **Taking payment before securing inventory/change** → reserve unit + verify change *first*, capture money last, define rollback.
- **Modeling internal == external elevator requests** → external has direction & is car-agnostic; internal binds to one car.
- **No starvation story** for the elevator → SCAN/LOOK + aging with a stated SLA.

---

## Memorize-Cold Cheat Sheet

**Parking Lot**
- Entities: `ParkingLot → Floor → Spot{SpotType, AtomicRef<Vehicle> holder}`, `Vehicle{type}`, `Ticket{spotId, entryTs}`.
- Strategy: `FeeStrategy`, `SpotAssignmentStrategy`. State: minimal.
- Atomic rule: claim spot via `holder.compareAndSet(null, v)`; never global lock.

**Elevator**
- Entities: `ElevatorSystem(dispatcher, cars)`, `ElevatorCar{floor, Direction, CarState, TreeSet stops}`, `Request{floor, dir, EXTERNAL|INTERNAL}`.
- Strategy: `DispatchStrategy` = *which car* (cost = distance + dirPenalty + load + aging). State: `CarState{IDLE, MOVING_UP, MOVING_DOWN, DOORS_OPEN}` — doors↔motion mutually exclusive.
- SCAN/LOOK = *which floor next*: keep going one direction serving sorted stops, reverse at the last (LOOK) / end (SCAN) request; add aging to kill starvation.

**Vending Machine**
- Entities: `VendingMachine(state)`, `Slot{Product, AtomicInteger qty, price}`, `Inventory`, `CoinBank`.
- State: `IDLE → ITEM_SELECTED → HAS_MONEY → DISPENSING → IDLE` (+ `OUT_OF_SERVICE`). Strategy: `PaymentStrategy`.
- Atomic rule: `reserve()` (CAS decrement) → capture money → dispense → rollback on any failure. Check change *before* taking money.

**State vs Strategy placement**
- **State** = behavior changes because the *object's lifecycle phase* changes (car motion/doors, vending flow). Transitions are first-class.
- **Strategy** = behavior changes because a *pluggable policy* changes (fee, dispatch, assignment, payment). Selected by configuration/request, not lifecycle.

**The atomic-mutation rule (the one-liner that passes the loop):** *Any state shared across gates/buyers/cars must be mutated with a CAS or a narrowly-scoped lock — never check-then-act, never a global lock — and money is captured only after the inventory/spot claim succeeds, with a defined rollback.*
