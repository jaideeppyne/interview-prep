# Rapid-Fire Q&A: Parking Lot, Elevator, Vending Machine (LLD)
## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> Flashcard bank for FAANG Principal/Staff LLD interviews. Focus: entity/responsibility allocation, Strategy & State patterns, thread-safety, scheduling, OCP extensions. Answers are 1-3 sentences. Drill them cold.

---

## Parking Lot

**Q [must]:** What are the core entities and how do you allocate responsibilities?
**A:** `ParkingLot` (aggregate root), `ParkingFloor`, `ParkingSpot`, `Vehicle`, `Ticket`, `EntryGate`/`ExitGate`, and a `SpotAssignmentStrategy`. Spots own their occupied/free state; floors own spot collections and indexes; the lot orchestrates entry/exit and delegates fee math to a strategy.

**Q [must]:** Why model `ParkingSpot` as the unit of state rather than tracking occupancy in a central map?
**A:** Locality of state keeps invariants (a spot is occupied by exactly one vehicle) enforceable at the smallest scope and makes per-spot locking possible. A central map becomes a contention bottleneck and a single point of inconsistency.

**Q [must]:** How do you handle different spot sizes (compact, large, handicapped, EV)?
**A:** Model `SpotType` as an enum/class and a fit-compatibility matrix (which vehicle types fit which spot types). Keep the matrix data-driven so adding an EV-with-charger type is a config change, not a code rewrite.

**Q [must]:** Should `Vehicle` know its own spot, or should the spot know its vehicle?
**A:** The spot references the vehicle it holds (ownership of state lives with the spot); the ticket links vehicle↔spot for lookup. Avoid bidirectional hard references that create dual sources of truth.

**Q [must]:** Where does fee calculation live and why?
**A:** Behind a `FeeStrategy` interface (`calculate(Ticket)`), injected into the exit flow. This isolates pricing volatility (hourly, flat, tiered, surge, day/night) from the parking domain and satisfies OCP.

**Q [must]:** Give three concrete `FeeStrategy` implementations.
**A:** `FlatRateStrategy` (per-entry fixed), `HourlyTieredStrategy` (first hour cheap, escalating), and `VehicleTypeStrategy` (rate depends on bike/car/truck). A `CompositeStrategy` can stack surcharges (weekend, EV charging).

**Q [must]:** How do you select which spot to assign?
**A:** A `SpotAssignmentStrategy` (Strategy pattern): `NearestToEntrance`, `FirstAvailable`, `LowestFloorFirst`, or `BestFitBySize`. The lot asks the strategy for a candidate, then atomically claims it.

**Q [deep]:** Two cars arrive simultaneously and the strategy returns the same spot. How do you prevent double-assignment?
**A:** Make claiming atomic: the spot has a CAS/atomic flag (`compareAndSet(FREE, OCCUPIED)`) or a per-spot lock; the loser retries against the next candidate. Never trust a read-then-write that crosses a lock boundary.

**Q [deep]:** Why is "find free spot" + "mark occupied" a classic race, and the fix?
**A:** It's a check-then-act TOCTOU bug. Fix by collapsing it into one atomic operation: pull from a concurrent free-spot pool (e.g., `ConcurrentLinkedQueue.poll()`) or CAS the spot flag, so only one thread can win.

**Q [deep]:** How would you keep O(1) availability counts per floor/type under concurrency?
**A:** Maintain `AtomicInteger` counters per (floor, spotType), decremented on successful claim and incremented on release. Counters are advisory for display; the authoritative truth is the atomic claim on the spot itself.

**Q [deep]:** A high-traffic lot has heavy contention on a global free-spot queue. How do you scale it?
**A:** Shard the free pool per floor or per spot-type so threads contend on different structures, and route an arriving vehicle to a shard via the assignment strategy. Fall back to other shards only when the preferred one is empty.

**Q [must]:** How do you implement "lot full" cleanly?
**A:** If the assignment strategy returns empty across all eligible shards after retries, the entry gate rejects with a `LotFullException` (or returns `Optional.empty()`). Keep this a normal control-flow outcome, not an error you log-and-pray on.

**Q [must]:** Where is the `Ticket` issued and what does it carry?
**A:** Issued by the `EntryGate` on successful spot claim; carries ticketId, vehicleRef, spotRef, entryTimestamp, and gate id. It's the receipt that the exit flow uses to compute fee and release the spot.

**Q [must]:** How do you guarantee a spot is released exactly once on exit?
**A:** Release is idempotent: transition the spot `OCCUPIED → FREE` via CAS keyed on the ticket; a duplicate scan/exit finds the ticket already closed and no-ops. Tie ticket closure and spot release into one critical section.

**Q [must]:** How do you support multiple entry/exit gates without a central lock?
**A:** Gates are stateless coordinators that operate on per-spot atomics and sharded pools, so they scale horizontally. Only the small claim/release critical sections synchronize, never the whole lot.

**Q [must]:** How do payments fit in?
**A:** A `PaymentStrategy`/`PaymentProcessor` (cash, card, UPI, wallet) invoked at exit after fee calculation. Keep payment a separate concern from spot release; release on payment success, with a reconciliation/timeout path for failures.

**Q [must]:** Customer prepays at a kiosk vs. pays at exit gate — how does the model absorb both?
**A:** Decouple payment from gate: a `Payment` is associated to a ticket and can be settled at any `PaymentTerminal`. The exit gate checks "ticket settled?" rather than performing payment itself.

**Q [must]:** How do you add a brand-new vehicle type (e.g., oversized RV) with minimal change?
**A:** Add the `VehicleType`, extend the fit-compatibility matrix, and optionally a fee rule — no changes to assignment or gate logic. That's OCP: behavior varies by data and strategy, not by editing core flows.

**Q [must]:** Reserved/handicapped spots — how to enforce without special-casing everywhere?
**A:** Encode eligibility as a predicate on the spot (`canPark(vehicle, permit)`) consulted by the assignment strategy. The strategy filters candidates; the claim logic stays uniform.

**Q [must]:** How do you model a multi-level lot's lookup of "where is my car"?
**A:** Maintain a ticketId→spotRef index (concurrent map) updated atomically with the claim. O(1) lookup for exit and for "find my car" features without scanning floors.

**Q [must]:** What invariant must always hold for a `ParkingSpot`?
**A:** A spot is in exactly one of {FREE, OCCUPIED} and, if OCCUPIED, references exactly one vehicle whose type fits the spot. All transitions go through atomic claim/release to preserve this.

**Q [must]:** How do you test the concurrency of spot assignment?
**A:** Spin N threads claiming from a pool of M spots (N > M), assert exactly M succeed, zero double-claims, and counters reconcile. Add a stress/jitter loop and run under a race detector / repeated iterations.

**Q [must]:** Would you use database row-level locking or in-memory atomics for the assignment?
**A:** For a single-node in-memory design, atomics/locks; for a distributed lot, push the claim into the DB with `SELECT ... FOR UPDATE` or a conditional `UPDATE ... WHERE status='FREE'` returning affected rows. The principle is identical: one atomic compare-and-set wins.

**Q [must]:** How would you handle spot release if a car leaves without paying (tailgating)?
**A:** Spot release is gated on exit detection (sensor/gate), not payment; an unpaid exit raises a violation event for downstream billing/enforcement. Keep physical state (occupancy) and financial state (payment) as independent state machines.

---

## Elevator

**Q [must]:** What are the core entities for an elevator system?
**A:** `ElevatorCar`, `ElevatorController` (per car), a `Dispatcher`/`SystemController` (across cars), `Request` (hall vs. car call), `Button`/`Panel`, and a `SchedulingStrategy`. Cars own motion state; the dispatcher routes hall calls to cars.

**Q [must]:** Distinguish hall calls from car calls and why it matters.
**A:** Hall calls originate outside (floor + direction) and must be assigned to *some* car by the dispatcher; car calls originate inside and bind to *that* car's destination set. Conflating them breaks dispatch and direction semantics.

**Q [must]:** Why model the elevator as a State machine?
**A:** Motion has discrete, rule-bound states — `IDLE`, `MOVING_UP`, `MOVING_DOWN`, `DOORS_OPEN`, `MAINTENANCE` — with legal transitions (you can't open doors while moving). A `State` pattern localizes "what's allowed now" and prevents illegal transitions.

**Q [must]:** List the elevator states and one key guarded transition.
**A:** IDLE, MOVING_UP, MOVING_DOWN, DOORS_OPENING/OPEN/CLOSING, MAINTENANCE. Guard: `MOVING_* → DOORS_OPEN` is illegal; you must pass through a stop/decelerate so doors only open at a floor with zero velocity.

**Q [must]:** How does a single car decide its next stop?
**A:** It maintains two sorted sets of target floors (up-bound and down-bound) and serves all targets in the current direction before reversing — the LOOK algorithm. This minimizes direction changes and starvation.

**Q [must]:** Explain SCAN vs. LOOK for elevators.
**A:** SCAN ("elevator algorithm") travels to the physical end of the shaft before reversing; LOOK reverses as soon as there are no further requests in the current direction. LOOK is preferred because it avoids pointless travel to the extremes.

**Q [must]:** Why not just serve requests FIFO?
**A:** FIFO causes excessive direction reversals and poor throughput/latency (a request just behind you forces a full reversal). Directional sweep (LOOK) batches same-direction stops, drastically cutting average wait.

**Q [must]:** Where does the scheduling algorithm live?
**A:** Behind a `SchedulingStrategy` interface so LOOK, SCAN, or a cost-based dispatcher are swappable. Per-car ordering is one strategy; cross-car assignment is another — keep them as separate pluggable concerns.

**Q [must]:** How does the dispatcher assign a hall call to one of N cars?
**A:** Each car estimates a cost to serve the call (distance, current direction agreement, load, number of pending stops); the dispatcher picks the minimum-cost car. This is a Strategy-driven "nearest/cheapest car" heuristic.

**Q [must]:** Give the cost function intuition for hall-call assignment.
**A:** Prefer a car already moving toward the call in the same direction and about to pass the floor; penalize cars moving away or full. Common formula: `cost = pendingStopsBeforeFloor + directionMismatchPenalty + loadPenalty`.

**Q [must]:** How do you prevent two cars from both answering the same hall call?
**A:** The hall call is assigned exactly once by the dispatcher and marked assigned atomically; cars only serve calls in their own queue. Re-evaluation (reassignment) is allowed but always leaves the call owned by one car.

**Q [deep]:** How does a car insert a new same-direction stop mid-travel?
**A:** Add the floor to the active-direction sorted set; because it's ordered, the car naturally stops there in sequence without recomputation. A `TreeSet`/sorted structure gives O(log n) insert and ordered traversal.

**Q [must]:** How do you avoid starvation of a far-end request?
**A:** LOOK guarantees the current direction is fully drained before reversing, so a request always gets served within at most one full sweep. For fairness across cars, optionally age/boost long-waiting hall calls in the cost function.

**Q [must]:** Model door timing — where does the dwell logic sit?
**A:** In the `DOORS_OPEN` state with a timer; door obstruction sensors reset the timer, and `DOORS_OPEN → DOORS_CLOSING` fires on timeout. The State object owns the dwell rule so it can't leak into motion logic.

**Q [must]:** How do car calls and hall calls merge into one stop list?
**A:** Both feed the same two directional sorted sets keyed by floor; a hall call also records desired direction to decide which set it joins. The car serves the merged ordered set per LOOK.

**Q [must]:** A passenger inside presses a floor opposite to current travel — what happens?
**A:** It goes into the opposite-direction set and is served after the current direction drains and the car reverses. It doesn't trigger an immediate reversal mid-sweep.

**Q [must]:** How do you handle the `MAINTENANCE` / out-of-service transition safely?
**A:** Transition only from a stopped state (IDLE or DOORS_OPEN at a floor); drain/decline new assignments, finish or hand off current passengers, then enter MAINTENANCE. The State machine forbids jumping to maintenance mid-motion.

**Q [must]:** How would you support express elevators or zoned dispatch (skyscraper)?
**A:** Add a `Zone` attribute and a dispatch strategy that restricts cars to floor ranges; the cost function returns infinity for out-of-zone calls. New zoning is a strategy/config change, not a core rewrite (OCP).

**Q [deep]:** Concurrency: who mutates a car's queue and how is it protected?
**A:** Button presses (multiple threads) enqueue requests; the car's control loop dequeues. Protect the queue with a lock or use concurrent sorted structures, and keep the State transitions inside the control thread to serialize motion decisions.

**Q [must]:** Why run each car on its own control loop/thread?
**A:** It isolates per-car motion state and timing, avoids cross-car lock contention, and models reality (cars move independently). The dispatcher only hands work in; it never directly drives motion.

**Q [must]:** How do you make request handling idempotent (button pressed twice)?
**A:** Targets live in a set, so re-pressing the same floor is a no-op. Light the button on first add; clear it when the floor is served.

**Q [must]:** Estimated-Time-of-Arrival display — how computed?
**A:** Simulate the car's remaining ordered stops under LOOK from current position/direction, summing travel + dwell times. It's a pure function of the queue and state, so it's cheap to recompute on change.

**Q [must]:** How do you test the scheduler deterministically?
**A:** Drive it with a virtual clock and a scripted request sequence; assert the stop order matches LOOK and that no illegal state transition occurs. Decouple time from wall-clock so tests are fast and repeatable.

**Q [must]:** What invariant guards correctness of motion?
**A:** Doors are OPEN only when velocity is zero at a valid floor, and direction only flips when the active-direction target set is empty. Every transition passes through the State object enforcing these.

---

## Vending Machine

**Q [must]:** Why is the Vending Machine the canonical State-pattern problem?
**A:** Its behavior depends entirely on a mode — `IDLE/NoSelection`, `ItemSelected`, `HasMoney/CashCollected`, `Dispensing`, `OutOfStock` — and the same action (insert coin, select, cancel) means different things per state. State pattern replaces a giant brittle conditional with per-state objects.

**Q [must]:** Name the states and the action that drives each transition.
**A:** `IdleState` (select→ItemSelected), `ItemSelectedState` (insertCash→HasMoney), `HasMoneyState` (enough→Dispensing, cancel→refund→Idle), `DispensingState` (dispense+change→Idle). `OutOfStockState` short-circuits selection.

**Q [must]:** Where does each action's logic live in the State pattern?
**A:** Each `VendingMachineState` implements the same interface (`selectItem`, `insertMoney`, `dispense`, `cancel`), and the context delegates to the current state object. Illegal actions in a state simply reject (e.g., dispense in IdleState).

**Q [must]:** Why not a single enum + switch for vending logic?
**A:** It centralizes and tangles all transition rules, scales poorly as states/actions grow, and violates OCP — adding a state edits every switch. State objects keep each mode's rules cohesive and extension-friendly.

**Q [must]:** How does the context (machine) relate to its states?
**A:** The `VendingMachine` holds a reference to the current `State` and a `setState()` used by states to transition. States call back into the context for shared resources (inventory, cash box) but own the transition decisions.

**Q [must]:** Where does inventory live and what's the concurrency concern?
**A:** An `Inventory` keyed by slot/item with counts; the concern is two buyers racing to buy the last unit. Decrement must be atomic — CAS or lock the slot so only one buyer wins, the other sees OutOfStock.

**Q [deep]:** Show the atomic inventory-decrement pattern.
**A:** `if (count.get() > 0 && count.compareAndSet(c, c-1)) dispense; else outOfStock;` in a retry loop, or guard the slot with a lock. Never read count, then later decrement without atomicity — that's the last-item double-sell bug.

**Q [must]:** A buyer pays but the item just went out of stock — what's the correct flow?
**A:** Reserve/decrement inventory *before* committing the sale; if decrement fails, refund fully and return to Idle. Money should never be captured for an item you can't dispense.

**Q [must]:** How do you handle the "can't make change" problem?
**A:** Before accepting/committing, check the coin reservoir can form the exact change for `paid - price` (a coin-change feasibility check). If not, reject the sale and refund, or refuse the denomination upfront.

**Q [deep]:** What algorithm makes change and why is greedy risky?
**A:** Greedy (largest coin first) works for canonical denomination systems but can fail or be suboptimal for arbitrary sets; a DP coin-change guarantees feasibility/min-coins. In interviews, state the greedy assumption and offer DP as the robust fallback.

**Q [must]:** Model the cash/coin reservoir — what state and protection?
**A:** A `CashInventory` of denomination→count, mutated on accept (add inserted coins) and on dispense (subtract change). Protect it with a lock or atomic per-denomination counters so concurrent sales don't corrupt counts or double-spend coins.

**Q [must]:** How do payment methods plug in (cash, card, mobile)?
**A:** A `PaymentStrategy` interface (`collect(amount)`, `refund(amount)`) with `CashPayment`, `CardPayment`, `UpiPayment`. The machine's flow is payment-agnostic; only the strategy knows how to capture/refund.

**Q [must]:** Card payment removes the change problem — how does design reflect that?
**A:** The change-feasibility check is part of the cash strategy, not the core flow; card/UPI strategies charge the exact price and skip change. State machine is unchanged — payment specifics hide behind the strategy.

**Q [must]:** How is item selection priced and could pricing be a strategy too?
**A:** Each slot carries a price; a `PricingStrategy` can add dynamic pricing (time-of-day, promotions). Keep base price on the item and let the strategy adjust, preserving OCP for promos.

**Q [must]:** What happens on `cancel` and how do you keep it safe?
**A:** Refund all inserted money and transition back to Idle; if inventory was tentatively reserved, release it. The refund + state reset must be one atomic step so a cancel can't leave money or a reservation dangling.

**Q [must]:** How do you prevent dispensing twice for one payment?
**A:** Dispense is a one-shot transition guarded by state: only `HasMoney/Dispensing` can dispense, and it immediately moves to Idle. Re-entrant or duplicate dispense calls hit IdleState and no-op.

**Q [must]:** Where does the OutOfStock transition get triggered?
**A:** When selection finds count 0, or when an atomic decrement loses the race for the last unit. The machine moves to `OutOfStockState` for that slot (or rejects selection) and refunds if money was taken.

**Q [must]:** How do you add a new state (e.g., `MaintenanceState`) without breaking others?
**A:** Implement the state interface and wire its transitions; existing states are untouched because each owns only its own behavior. That's the OCP payoff of State over switch.

**Q [must]:** How do you restock safely while the machine is live?
**A:** Increment inventory atomically (same counters buyers use) and notify any OutOfStock slot to revert to available. No global pause needed because counters are concurrency-safe.

**Q [must]:** What's the single most important invariant in the vending flow?
**A:** Money captured ⇔ exactly one item dispensed (and correct change returned), or full refund — no partial outcomes. Every state transition must preserve this all-or-nothing settlement.

**Q [must]:** How do you test the State machine thoroughly?
**A:** Table-driven tests over (currentState × action) → (nextState, sideEffect), asserting illegal actions reject and money/inventory invariants hold. Add concurrency tests for last-item and exact-change races.

---

## Cross-cutting

**Q [curveball]:** When do you reach for Strategy vs. State?
**A:** Strategy varies *how* a single operation is done (fee calc, dispatch, payment) and is chosen by the client; State varies *what operations are legal/meaningful* as an object moves through a lifecycle, and transitions are driven internally. Different axes of change.

**Q [curveball]:** Both patterns share a structure — what distinguishes them at runtime?
**A:** Strategy objects are typically stateless and set once; State objects swap themselves at runtime as the context's lifecycle advances. Strategy answers "which algorithm," State answers "where am I in my lifecycle."

**Q [curveball]:** How does OCP show up across all three designs?
**A:** New behavior (fee rule, scheduling policy, payment method, machine state, vehicle type) is added by introducing a new class/config, not by editing core orchestration. Core flows depend on interfaces, not concretions.

**Q [curveball]:** What's the general fix for check-then-act races in these systems?
**A:** Collapse the check and the act into one atomic operation: CAS, a single locked critical section, or a conditional DB update returning rows affected. Spot claim, inventory decrement, and hall-call assignment are all instances of this.

**Q [curveball]:** Optimistic vs. pessimistic locking — when for these designs?
**A:** Optimistic (CAS/version check + retry) shines under low-to-moderate contention and short critical sections — ideal for spot claims and inventory decrements. Pessimistic locks fit longer multi-step critical sections or hot, highly-contended resources where retries thrash.

**Q [curveball]:** How do you keep critical sections small for throughput?
**A:** Lock only the smallest authoritative state (one spot, one slot, one car queue), compute everything else outside the lock, and never do I/O (payment, network) while holding a lock. Fine-grained locking + sharding scales these systems.

**Q [curveball]:** Why prefer immutable value objects (Ticket, Request, Money) here?
**A:** Immutable objects are inherently thread-safe and freely shareable across threads/gates/cars without locking. Mutable shared state is the source of nearly every concurrency bug in these designs.

**Q [curveball]:** How do you decide responsibility allocation (which class owns what)?
**A:** Apply Information Expert/SRP: state lives with the object that owns its invariant (spot owns occupancy, slot owns count, car owns motion), and coordinators (lot, dispatcher, machine) orchestrate without owning low-level state. High cohesion, low coupling.

**Q [curveball]:** Where do enums end and polymorphism begin?
**A:** Enums for closed, behavior-light type tags (SpotType, Direction, Denomination); polymorphic strategy/state classes when each variant carries distinct behavior. Don't switch on an enum to choose behavior — that's a missed polymorphism/OCP opportunity.

**Q [curveball]:** How would you make any of these systems distributed/multi-node?
**A:** Externalize the atomic claim into a shared store (DB conditional update, Redis with atomic ops, or a coordination service), keep nodes stateless coordinators, and shard hot resources. The locking *principle* (one atomic winner) is unchanged; only the mechanism moves out of process.

**Q [curveball]:** What's your interview framing sequence for these problems?
**A:** Clarify requirements/scale → identify entities & responsibilities → name the patterns (Strategy/State) and why → walk the critical concurrency path with the atomic operation → discuss extensions via OCP. Lead with invariants and the race, since that's what separates Staff-level answers.

**Q [curveball]:** One sentence each: the "trap" in each system.
**A:** Parking Lot — double-assigning a spot; Elevator — FIFO scheduling and illegal door-open-while-moving transitions; Vending Machine — selling the last item twice and capturing money you can't make change for.
