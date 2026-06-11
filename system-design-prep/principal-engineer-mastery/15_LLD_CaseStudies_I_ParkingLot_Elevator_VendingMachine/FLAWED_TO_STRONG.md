# Flawed to Strong — Parking Lot, Elevator, Vending Machine LLD

Use these drills after reading the mock and running `code/Main.java`. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: Noun list, no behavior

**Weak answer:**

> Classes are `ParkingLot`, `Vehicle`, `Ticket`, `Spot`.

**Why it fails:**

A noun list is not a design — responsibilities, invariants, and mutation boundaries are missing.

**Interviewer pushback:**

> Walk me through `park()` — who does what?

**Strong repair:**

Assign GRASP roles: `ParkingSpot` knows fit/claim, `SpotAllocationStrategy` picks candidates, `FeeStrategy` prices, `ParkingLot` orchestrates; show `park → ticket` and `unpark → fee + release` sequences.

**One-sentence lesson:**

LLD interviews grade behaviors and invariants, not class names on a whiteboard.

## Drill 2: Global lock on `park()`

**Weak answer:**

> `synchronized park()` on the lot so two gates never collide.

**Why it fails:**

Correct but serializes every gate through one monitor — the folder's own code/README contradiction flagged in STRICT_REVIEW_V2; throughput dies when gates pick different spots.

**Interviewer pushback:**

> Six gates, four open spots — why is one lock a problem?

**Strong repair:**

Push atomicity to **`ParkingSpot.tryAssign`**: `occupant.compareAndSet(null, vehicle)`; loser retries next candidate; `ConcurrentHashMap` for tickets; no controller-level lock.

**One-sentence lesson:**

Scope the lock (or CAS) to the contended invariant — one spot, one vehicle — not the whole facility.

## Drill 3: Lost ticket at exit

**Weak answer:**

> `unpark(ticketId)` — no ticket, no exit.

**Why it fails:**

Real lots need a defined policy; rejecting outright ignores revenue recovery, fraud, and the exit-gate concurrency story.

**Interviewer pushback:**

> Driver lost the ticket but claims they entered 2 hours ago. What happens?

**Strong repair:**

State a **lost-ticket policy** up front: lookup by license plate + entry-gate log, charge max/lost-ticket fee from `FeeStrategy`, manager override path, audit log; exit gate still uses atomic `activeTickets.remove(ticketId)` to prevent double-release.

**One-sentence lesson:**

Edge-case policies (lost ticket, full lot, exact change) separate Staff from candidates who only draw the happy path.

## Drill 4: FCFS elevator scheduling

**Weak answer:**

> Queue requests first-come-first-served and serve them in order.

**Why it fails:**

FCFS thrashes direction — a request one floor behind forces a full reversal; wait times explode.

**Interviewer pushback:**

> SCAN vs LOOK — which do you ship and why?

**Strong repair:**

Per-car sorted up/down stop sets; **LOOK** serves all requests in current direction then reverses at the last stop (not the physical shaft end); add request aging to bound starvation.

**One-sentence lesson:**

Elevator scheduling is directional batching (LOOK), not a FIFO queue.

## Drill 5: Nearest-car-only dispatch

**Weak answer:**

> Always send the physically nearest elevator to a hall call.

**Why it fails:**

Nearest may be moving away, overloaded, or wrong direction — this confuses **which car** (dispatch) with **which floor next** (scheduling).

**Interviewer pushback:**

> What's destination dispatch, and when would you use it?

**Strong repair:**

Separate seams: `DispatchStrategy.selectCar()` with cost = distance + direction alignment + load + wait aging; for **destination dispatch** (KONE-style), users enter target floor at the lobby panel and the system assigns the car that minimizes system-wide wait — different UX, same two-strategy split.

**One-sentence lesson:**

"Which car" and "which stop next" are two pluggable strategies — don't hard-code nearest-car as the whole design.

## Drill 6: External and internal requests merged

**Weak answer:**

> A request is just `{floor}` — handle them all the same.

**Why it fails:**

Hall calls carry **direction** and are claimable by any car; in-car calls carry **destination** and bind to one car — conflating them breaks dispatch semantics.

**Interviewer pushback:**

> User presses UP on floor 5 vs presses 12 inside car 2 — trace both paths.

**Strong repair:**

Model `ExternalRequest(floor, direction)` → dispatcher assigns car; `InternalRequest(carId, destination)` → goes directly into that car's stop set; both feed the car's LOOK scheduler.

**One-sentence lesson:**

Request type drives routing — external is a system decision, internal is a car-local decision.

## Drill 7: Vending machine `if (state == …)`

**Weak answer:**

> Track `status` int and branch in every method.

**Why it fails:**

Conditionals metastasize; illegal transitions (dispense while idle) compile fine; adding `OUT_OF_SERVICE` edits every method.

**Interviewer pushback:**

> Why is State pattern worth it on a "simple" vending machine?

**Strong repair:**

`IdleState`, `ProductSelectedState`, `HasMoneyState`, `DispensingState` as classes; each permits only valid actions; transitions via `machine.setState(next)`; illegal calls throw.

**One-sentence lesson:**

Finite lifecycles with illegal transitions are the State pattern's sweet spot — not over-engineering.

## Drill 8: Dispense without atomic inventory claim

**Weak answer:**

> Check `qty > 0`, take money, then decrement stock.

**Why it fails:**

Two buyers can both pass the check on the last can; retrying a money-taking transaction risks double-charge.

**Interviewer pushback:**

> Two threads hit the last Coke — who wins?

**Strong repair:**

`AtomicInteger.compareAndSet(q, q-1)` (or per-slot lock) **before** dispensing; dispense only if decrement succeeds; on hardware failure roll back decrement and refund; money commits with inventory.

**One-sentence lesson:**

Claim inventory atomically first, then take money — never the reverse.