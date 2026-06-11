# Class 15 — LLD Case Studies I: Parking Lot, Elevator & Vending Machine

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff · **Code:** [`code/Main.java`](code/Main.java) (full Parking Lot)

> Goal: apply the Class 11 method + Class 12–14 patterns to the three most-asked "machine" LLD problems. Each is a **state-machine + strategy** design. We do Parking Lot in full (runnable), then Elevator and Vending Machine as design + class models with the key code.

Reuse the method every time: **clarify → entities (nouns) → behaviors (verbs) → relationships/UML → patterns/SOLID → code core → extensions/thread-safety.**

---

## 0. Session plan

| Block | Time | System | Patterns featured |
|------|------|--------|-------------------|
| A | 75 min | Parking Lot (full, runnable) | Strategy (fee + allocation), Factory, DI-friendly facade (not a singleton), thread-safety |
| B | 60 min | Elevator system | State, Strategy (scheduling), Observer |
| C | 50 min | Vending Machine | State, Strategy (payment), inventory |
| — | 35 min | Code + exercises |

---

## A. Parking Lot (the canonical LLD)

### Requirements (clarify)
- Multiple **levels/floors**, each with **spots** of types (compact, large, handicapped, motorcycle, EV with charger).
- A **vehicle** (car/bike/truck) enters → system finds a suitable spot → issues a **ticket** (entry time). On exit → compute **fee** (by duration/type) → pay → free the spot.
- Track availability; support multiple entry/exit gates; **thread-safe** (concurrent gates must not double-assign a spot).
- Out of scope (state it): reservations, license-plate recognition, multi-lot.

### Entities (nouns) & responsibilities (GRASP)
- `ParkingLot` (controller/facade; owns levels; orchestrates park/unpark) — coordinator.
- `Level` → holds `ParkingSpot`s; finds a free spot (Information Expert for its spots).
- `ParkingSpot` (id, type, occupied, vehicle) — knows if it fits a vehicle.
- `Vehicle` (abstract) → `Car`, `Bike`, `Truck`, `ElectricCar` (type + size).
- `Ticket` (id, spot, entryTime).
- `FeeStrategy` (Strategy) — pluggable pricing (hourly, flat, vehicle-type tiered).
- `SpotAllocationStrategy` (Strategy) — nearest-first, type-fit, EV-prefers-charger.
- `ParkingService` — atomic assignment under a lock (thread-safety).

### Patterns used
- **Strategy** for `FeeStrategy` and `SpotAllocationStrategy` → change pricing/allocation without touching the lot (Open/Closed). 
- **Factory** for `Vehicle`/`Spot` creation.
- **Enum** for `VehicleType`/`SpotType` (your chess uses enums similarly).
- **Thread-safety:** the find-and-occupy step must be **atomic** (synchronized or CAS on the spot) so two gates never grab the same spot (Class 14). This is the principal-level differentiator most candidates miss.

### Class diagram (key relationships)
```
 ParkingLot ◆── 1..* Level ◆── 1..* ParkingSpot ──> 0..1 Vehicle
 ParkingLot ──> FeeStrategy (strategy)
 ParkingLot ──> SpotAllocationStrategy (strategy)
 Vehicle △── Car, Bike, Truck, ElectricCar
 Ticket ──> ParkingSpot, ──> Vehicle
```

### Hero use case (sequence)
`park(vehicle)` → `allocationStrategy.find(levels, vehicle)` → `spot.assign(vehicle)` (atomic) → create `Ticket`. 
`unpark(ticket)` → `feeStrategy.compute(ticket, exitTime)` → `spot.release()` → return fee.

> **Principal-level signals:** (1) make spot assignment **atomic** for concurrency; (2) pricing and allocation are **Strategies** (you'll be asked to change pricing → it should be a one-class change); (3) spot-fits-vehicle logic lives on the spot/vehicle (Information Expert), not in a giant `if`; (4) discuss extension to reservations/EV-charging/dynamic pricing cleanly. The **full runnable implementation is in [`code/Main.java`](code/Main.java)** — it parks/unparks cars and a bike, computes fees, and shows two strategies.

---

## B. Elevator System

### Requirements
- N elevators serving F floors. Users press **external** buttons (up/down on a floor) and **internal** buttons (target floor inside a car). System dispatches a car and schedules stops to minimize wait/travel. Handle direction, idle, doors, capacity, emergency.

### Entities & responsibilities
- `ElevatorSystem` (controller) → owns cars; routes requests to a car via a **dispatcher**.
- `ElevatorCar` → current floor, **direction** (UP/DOWN/IDLE), door state, a set of **target floors** (the requests it will serve), moves step by step.
- `Request` → `ExternalRequest`(floor, direction) and `InternalRequest`(targetFloor).
- `Direction` (enum), `DoorState` (enum), `ElevatorState` (Moving/Idle/DoorsOpen — **State pattern**).
- `DispatchStrategy` (**Strategy**) → choose which car serves a request (nearest car going the right way; SCAN/LOOK elevator algorithm; minimize estimated wait).
- `Display`/observers (**Observer**) → floor indicators update as cars move.

### The scheduling decision (the meat)
- **SCAN / LOOK ("elevator algorithm"):** keep moving in one direction servicing all requests, then reverse — like a disk-arm scheduler. Maintain two sorted sets per car: up-stops and down-stops; serve current direction to exhaustion, then flip. This minimizes direction changes and starvation.
- **Dispatch:** for an external request, pick the car that (a) is moving toward the floor in the same direction and will pass it, or (b) is idle and nearest. Estimate cost and assign — a **Strategy** so you can swap nearest-car vs minimal-wait vs load-balanced.

### State pattern for the car
```
Idle --(request)--> Moving --(reach target)--> DoorsOpen --(timeout)--> Idle/Moving
```
Each state validates actions (can't open doors while Moving) — replaces status conditionals (Class 13 State).

```java
interface ElevatorState { void step(ElevatorCar c); }   // Moving advances a floor, etc.
```

> **Principal-level signals:** the **SCAN/LOOK scheduling** + a **pluggable DispatchStrategy**, **State** for the car lifecycle, separating **external vs internal** requests, and **Observer** for displays. Discuss multi-car coordination, starvation avoidance, and concurrency (requests arrive on many threads → a thread-safe request queue per car / a control loop thread). Mention capacity and "express" zoning as extensions.

---

## C. Vending Machine

### Requirements
- Holds **products** in slots with prices and inventory. User: select product → insert money (coins/notes/card) → machine validates funds → dispenses product + change → updates inventory. Handle insufficient funds, out-of-stock, cancel/refund.

### Entities & responsibilities
- `VendingMachine` (context) → holds inventory + current state + balance.
- `Inventory` → `Map<Slot, ProductStock>` (Information Expert for stock).
- `Product`, `Slot` (code → product, price, count).
- `MachineState` (**State pattern**): `Idle` → `HasMoney` (or `ProductSelected`) → `Dispensing` → back to `Idle`. Each state only permits valid actions (can't dispense before payment) — replaces `if (state==...)` (matches the runnable State demo in Class 13).
- `PaymentStrategy` (**Strategy**): cash vs card → swap payment method without touching the machine.
- `ChangeCalculator` → greedy coin change (with denomination availability).

### State machine
```
 Idle --selectProduct--> ProductSelected --insertMoney(enough)--> Dispensing --> Idle
   ▲                          |  cancel -> refund                    |
   └──────────────────────────┴─────────────────────────────────────┘
 (out-of-stock / insufficient funds rejected by the current state)
```

### Key invariants
- Dispense only when **paid in full** and **in stock**; decrement inventory **atomically** with dispense; always be able to **refund** on cancel; **change** must be available (handle "exact change only").

> **Principal-level signals:** **State pattern** cleanly enforces the lifecycle (the single biggest signal here), **Strategy** for payment, inventory as Information Expert, atomic dispense+decrement, and graceful handling of edge cases (out-of-stock, insufficient funds, can't-make-change, cancel/refund). Extension: multiple concurrent users (lock per machine), telemetry, restocking.

---

## Cross-cutting principal signals (all three)

1. **State pattern** for lifecycle (elevator car, vending machine, parking session) — replaces conditional sprawl.
2. **Strategy** for the varying policy (parking fee/allocation, elevator dispatch, vending payment) — Open/Closed, "change the rule → one class."
3. **Information Expert** placement (spot fits vehicle; inventory knows stock).
4. **Thread-safety** at the contended mutation (spot assignment, inventory decrement, request queue) — concurrency is the depth probe.
5. **Enums + small cohesive classes**, immutable value objects, clean extension points.

---

## Common pitfalls

1. One giant `if/else` on type/state instead of polymorphism/State/Strategy.
2. Hard-coded pricing/dispatch/payment (not a Strategy) → fails the "change the rule" follow-up.
3. Non-atomic spot assignment / inventory decrement → double-allocation under concurrency.
4. God `ParkingLot`/`VendingMachine` class holding all logic (low cohesion).
5. Ignoring edge cases: out-of-stock, can't-make-change, full lot, starvation in elevator scheduling.
6. No clear entity ownership (who knows what) → muddled responsibilities.

---

## Interview drill-down Q&A

1. **"Where's the concurrency bug in a parking lot and how do you fix it?"** Two gates finding the same free spot then both assigning it; fix by making find-and-occupy atomic (synchronized/CAS on the spot or a lock per level).
2. **"Change parking pricing from hourly to dynamic surge — what changes?"** Only a new `FeeStrategy` implementation; the lot is closed for modification (OCP).
3. **"Model the elevator scheduling."** SCAN/LOOK: serve all stops in the current direction, then reverse; maintain sorted up/down stop sets per car; a pluggable DispatchStrategy assigns requests to cars.
4. **"Why State pattern for the vending machine?"** Each state (Idle/Selected/Dispensing) permits only valid actions and performs transitions, eliminating fragile `if (state==...)` checks and making invalid transitions impossible.
5. **"How do you handle external vs internal elevator requests?"** Separate request types; external (floor+direction) feeds dispatch (which car), internal (target) feeds that car's stop set; both merge into the car's scheduling.
6. **"How do you avoid starvation in the elevator?"** LOOK alternates direction and serves all pending stops each sweep; optionally age requests to bump priority.
7. **"What's the Information Expert in these designs?"** ParkingSpot (fits-vehicle), Inventory (stock levels), ElevatorCar (its own stops) — responsibility goes where the data lives.
8. **"Make the vending machine dispense atomic."** Lock around check-stock → take-payment → decrement → dispense so concurrent buyers can't oversell a slot; refund on any step failure.
9. **"Handle 'exact change only'."** ChangeCalculator checks denomination availability; if change can't be made, reject the payment up front or restrict to exact/card.
10. **"How would you add EV charging spots?"** New SpotType + an allocation strategy that prefers charger spots for ElectricCars; fee strategy adds an energy component — all additive.
11. **"Multiple elevators — how do they coordinate?"** A central dispatcher with a cost function per car (distance, direction, load); assign each external request to the lowest-cost car; cars run independent control loops.
12. **"How do you test these state machines?"** Drive each transition, assert invalid actions are rejected, and assert invariants (no negative stock, no double-occupied spot) — the State/Strategy split makes each unit testable in isolation.

---

## Practice exercises

1. Extend the runnable Parking Lot with reservations and an EV-charging allocation strategy; keep the core lot unchanged (prove OCP).
2. Implement the Elevator `ElevatorCar` State machine (Idle/Moving/DoorsOpen) and a nearest-car DispatchStrategy for 3 cars / 15 floors; simulate a request sequence.
3. Implement the Vending Machine with the State pattern + a cash and a card PaymentStrategy; handle out-of-stock, insufficient funds, cancel/refund.
4. Add multi-gate concurrency to the Parking Lot: spin up 4 threads parking simultaneously and prove no spot is double-assigned.
5. Design (classes only) a parking lot that spans multiple physical lots with a central availability service — what changes from the single-lot model?

---

## Further reading

- *Head First Design Patterns* — State (Ch.10, the gumball/vending machine example), Strategy (Ch.1).
- Larman, *Applying UML and Patterns* — responsibility-driven design on these exact kinds of problems.
- Disk-scheduling SCAN/LOOK algorithms (OS textbooks) — the basis of elevator scheduling.
- See [`code/Main.java`](code/Main.java) + [`code/README.md`](code/README.md) for the full runnable Parking Lot with two fee strategies and concurrency-safe assignment.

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
