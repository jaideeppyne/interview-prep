# Gold-Standard LLD Mock Interview — "Design a Parking Lot"

**Target level:** FAANG Principal / Staff (L6/L7) — outcome: **STRONG HIRE**
**Format:** Realistic transcript. The candidate demonstrates a repeatable LLD method:
clarify → entities (nouns) → responsibilities (GRASP) → interfaces → patterns (and *why*) → code → extensions / thread-safety.

---

## Part 1 — Framing & Clarification

**Interviewer:** Let's do an object-oriented design. Design a parking lot. Take it wherever you think a real system would go.

**Candidate:** Great — before I write a single class I want to nail down scope, because "parking lot" can mean a five-spot driveway or a multi-site automated garage. Let me ask a handful of clarifying questions, state my assumptions, then I'll work nouns → responsibilities → interfaces → code, and I'll keep concurrency in mind from the start since a real garage has multiple entry gates hitting shared state.

A few clarifying questions:

1. **Vehicle types?** Cars only, or motorcycles / trucks / buses too? That decides whether I need a spot-size hierarchy.
2. **Spot fitment rules?** Can a car take a large truck spot if no compact is free? That's a polymorphic "does this vehicle fit this spot" decision, not a simple equality check.
3. **Pricing?** Flat rate, per-hour, per-vehicle-type, time-of-day surge? This is the part most likely to change, so I'll isolate it behind a strategy.
4. **Single lot or multiple?** One garage, or a chain of lots behind one system? Affects whether `ParkingLot` is a singleton or one of many.
5. **Concurrency?** How many entry/exit gates run in parallel? This is the part that makes or breaks correctness — two gates must never hand out the same spot.
6. **Scale?** Hundreds of spots (in-memory is fine) or hundreds of thousands across sites (needs a datastore / sharding)?

**Interviewer:** Good list. Assume: cars, motorcycles, and trucks. Fitment: a smaller vehicle may use a larger spot if its own size is full. Pricing is per-hour and differs by vehicle type — and yes, assume they'll later want surge pricing. Multiple entry and exit gates run concurrently. Start with a single lot, a few thousand spots, in-memory. But design so multi-lot is a small extension.

**Candidate:** Perfect, that's a rich-enough problem to show real design. Let me lock assumptions:

- **Assumptions:**
  - In-memory single process; a few thousand spots → I can hold state in memory but it's shared mutable state, so it needs proper synchronization.
  - Multiple gates = multiple threads. Correctness requirement: **a spot is assigned to at most one vehicle**, and `park()` is safe under contention.
  - A vehicle of size *S* may occupy any spot of size ≥ *S*; I'll prefer the tightest-fitting free spot to avoid wasting large spots (best-fit).
  - Pricing and spot-allocation policy *will* change → both go behind **Strategy** interfaces so new behavior is a **new class, not an edited one** (Open/Closed).
  - A ticket is issued on entry, settled on exit.

I'll design for extension explicitly: surge pricing, EV charging spots, and multi-lot should each be a new class plugged into a stable interface — I should not have to reopen `ParkingLot`.

---

## Part 2 — Entities (the noun extraction)

**Interviewer:** Walk me through the model. How do you pick your classes?

**Candidate:** I extract the **nouns** from the problem and the **verbs** to find behavior, then allocate responsibility using GRASP — Information Expert (the class that owns the data owns the operation) and Controller (one coordinator for the use case).

**Nouns → candidate classes:**

| Noun | Class | Why it exists |
|------|-------|---------------|
| Vehicle (car, motorcycle, truck) | `Vehicle` (abstract) + subtypes / a `VehicleSize` enum | Knows its size; subject of parking |
| Parking spot | `ParkingSpot` | Owns occupancy state; the atomic unit of contention |
| Spot size | `SpotSize` / `VehicleSize` enum | Drives fitment |
| Level / floor | `Level` | Groups spots; unit of allocation search |
| Parking lot | `ParkingLot` | Use-case **Controller**: park / unpark |
| Ticket | `Ticket` | Records entry time, spot, vehicle → basis for fee |
| Fee | `FeeStrategy` | Pluggable pricing |
| Allocation policy | `SpotAllocationStrategy` | Pluggable "which spot to give" |
| Gate | `EntryGate` / `ExitGate` | Concurrency clients (kept thin) |

**Verbs → behavior:** park, unpark, find-spot, assign, release, price.

**Key GRASP calls:**
- **Information Expert:** `ParkingSpot` owns its own `occupied`/`vehicle` state, so *it* owns `tryAssign()` and `release()`. The lot does **not** reach in and flip a boolean — that would scatter the invariant and make locking impossible.
- **Controller:** `ParkingLot` orchestrates the `park`/`unpark` use case but delegates *which* spot (Strategy) and *how much* (Strategy).
- **Low coupling / High cohesion:** gates know nothing about pricing; pricing knows nothing about spots.

---

## Part 3 — Class diagram

**Interviewer:** Sketch the relationships.

**Candidate:**

```
                         <<interface>>                 <<interface>>
                       SpotAllocationStrategy           FeeStrategy
                       + findSpot(Level[],Vehicle)      + computeFee(Ticket, Instant exit)
                                ^                              ^
                                | implements                  | implements
              +-----------------+--------+        +-----------+-----------------+
              |                          |        |           |                 |
     BestFitAllocation          NearestGateAllocation   FlatHourlyFee  TypeBasedHourlyFee  SurgePricingFee
                                                                                    (decorator/wrapper)

   +------------------+        uses (Strategy)        +------------------------+
   |   ParkingLot     |---------------------------->  | SpotAllocationStrategy |
   |  (Controller)    |---------------------------->  | FeeStrategy            |
   +------------------+                                +------------------------+
   | park(Vehicle):Ticket
   | unpark(Ticket):Money
   +---------+--------+
             | 1
             | composed of  1..*
             v
        +----------+        1        1..*      +--------------+
        |  Level   |---------------------------|  ParkingSpot |
        +----------+                           +--------------+
        | findAndAssign(Vehicle, strat)        | size: SpotSize
        +----------+                           | -occupied (AtomicReference)
                                               | tryAssign(Vehicle): bool  <-- ATOMIC
                                               | release()
                                               | fits(Vehicle): bool
                                               +------^-------+
                                                      | specializations are NEW CLASSES
                                          +-----------+-----------+
                                          | EvParkingSpot         |  (adds Charger, OCP)
                                          | HandicappedSpot       |
                                          +-----------------------+

        +-----------+  1        *   +---------+        size: SpotSize/VehicleSize
        |  Vehicle  |               | Ticket  |        {MOTORCYCLE < CAR < TRUCK}
        | (abstract)|               +---------+
        | size()    |               | id, plate, spot, entryAt, ratePlan
        +-----^-----+               +---------+
              |
    +---------+----------+
    | Car | Motorcycle | Truck |
    +--------------------------+

   Relationships:
     ParkingLot  *--  Level        (composition, 1..*)
     Level       *--  ParkingSpot  (composition, 1..*)
     Ticket      o--> ParkingSpot, Vehicle  (association)
     ParkingLot  --> Strategy interfaces (dependency, injected)
```

The two design seams I care about most are the **dotted strategy arrows** (pricing + allocation change without touching the lot) and the **`tryAssign` on `ParkingSpot`** (the single point where concurrency is made correct).

---

## Part 4 — Patterns and *why*

**Interviewer:** You've named Strategy twice. Justify the patterns rather than just listing them.

**Candidate:** I only reach for a pattern where there's a real axis of change. Three axes here:

1. **Pricing changes** → **Strategy (`FeeStrategy`)**. The interviewer already told me surge is coming. If pricing were an `if/else` inside `ParkingLot.unpark()`, every new rate plan reopens and re-tests the controller. With a strategy, `SurgePricingFee` is a *new class*; `ParkingLot` is untouched. That's Open/Closed in its purest form.

2. **Allocation policy changes** → **Strategy (`SpotAllocationStrategy`)**. "Tightest fit" today, "nearest to the exit gate" or "balance load across levels" tomorrow. Same justification — new policy = new class.

3. **Spot ↔ vehicle fitment** → **polymorphism**, not a pattern, but the important *anti-pattern avoidance*: I do **not** write `switch(vehicle.type)`. Each `ParkingSpot` answers `fits(vehicle)` based on a size ordering. Adding a vehicle type doesn't fan out a switch across the codebase.

I'm deliberately **not** using a Factory-heavy or Visitor design here — there's no need yet, and unjustified patterns are a negative signal. I'd rather add them when a concrete force demands it.

---

## Part 5 — Core code

**Interviewer:** Let's see real code. I care about the spot, the strategies, and the lot's park/unpark.

**Candidate:** I'll write Java. Sizes first, since fitment depends on an ordering.

```java
// Natural ordering: a vehicle fits a spot iff vehicle.size <= spot.size
public enum VehicleSize {
    MOTORCYCLE(1), CAR(2), TRUCK(3);
    private final int rank;
    VehicleSize(int rank) { this.rank = rank; }
    public boolean fitsInto(VehicleSize spot) { return this.rank <= spot.rank; }
}
```

```java
public abstract class Vehicle {
    private final String licensePlate;
    protected Vehicle(String licensePlate) { this.licensePlate = licensePlate; }
    public String getLicensePlate() { return licensePlate; }
    public abstract VehicleSize size();   // polymorphic — no switch anywhere
}

public class Motorcycle extends Vehicle {
    public Motorcycle(String p) { super(p); }
    public VehicleSize size() { return VehicleSize.MOTORCYCLE; }
}
public class Car extends Vehicle {
    public Car(String p) { super(p); }
    public VehicleSize size() { return VehicleSize.CAR; }
}
public class Truck extends Vehicle {
    public Truck(String p) { super(p); }
    public VehicleSize size() { return VehicleSize.TRUCK; }
}
```

Now the **heart of the design — `ParkingSpot` with an atomic `tryAssign`.** This is the only object that needs to be concurrency-correct, because it's the shared contended resource.

```java
import java.util.concurrent.atomic.AtomicReference;

public class ParkingSpot {
    private final String id;
    private final VehicleSize size;
    // The single source of truth for occupancy. null == free.
    private final AtomicReference<Vehicle> occupant = new AtomicReference<>(null);

    public ParkingSpot(String id, VehicleSize size) {
        this.id = id;
        this.size = size;
    }

    public boolean fits(Vehicle v) {
        return v.size().fitsInto(this.size);
    }

    /**
     * ATOMIC claim. Returns true iff THIS call won the spot.
     * Compare-and-set guarantees exactly one of N racing threads succeeds.
     * No lock held across the search — only the claim is serialized.
     */
    public boolean tryAssign(Vehicle v) {
        if (!fits(v)) return false;
        return occupant.compareAndSet(null, v);   // null -> v, atomically
    }

    public void release() {
        occupant.set(null);
    }

    public boolean isFree() { return occupant.get() == null; }
    public String getId() { return id; }
    public VehicleSize getSize() { return size; }
}
```

The whole concurrency story lives in `compareAndSet`: a candidate spot may be selected by two gates simultaneously, but only one `compareAndSet(null, v)` returns `true`. The loser sees `false` and moves on. No coarse global lock, no spot handed to two cars.

**Strategies:**

```java
import java.time.Instant;

public interface SpotAllocationStrategy {
    /** Returns a CLAIMED spot, or empty if none. Claims via tryAssign internally. */
    java.util.Optional<ParkingSpot> allocate(java.util.List<Level> levels, Vehicle v);
}
```

```java
// Best-fit: prefer the tightest spot a vehicle fits into, so big spots stay free
// for big vehicles. New policies = new classes; ParkingLot never changes.
public class BestFitAllocation implements SpotAllocationStrategy {
    public java.util.Optional<ParkingSpot> allocate(java.util.List<Level> levels, Vehicle v) {
        // Try sizes from smallest-that-fits upward.
        for (VehicleSize sizeTier : sizesAtLeast(v.size())) {
            for (Level level : levels) {
                for (ParkingSpot spot : level.spotsOfSize(sizeTier)) {
                    if (spot.tryAssign(v)) {      // atomic claim; loser falls through
                        return java.util.Optional.of(spot);
                    }
                }
            }
        }
        return java.util.Optional.empty();
    }
    private java.util.List<VehicleSize> sizesAtLeast(VehicleSize s) {
        java.util.List<VehicleSize> out = new java.util.ArrayList<>();
        for (VehicleSize candidate : VehicleSize.values())
            if (s.fitsInto(candidate)) out.add(candidate);
        return out; // already smallest -> largest by enum declaration order
    }
}
```

```java
public interface FeeStrategy {
    Money computeFee(Ticket ticket, Instant exitTime);
}

public class TypeBasedHourlyFee implements FeeStrategy {
    private final java.util.Map<VehicleSize, Long> centsPerHour;
    public TypeBasedHourlyFee(java.util.Map<VehicleSize, Long> rates) {
        this.centsPerHour = rates;
    }
    public Money computeFee(Ticket t, Instant exit) {
        long hours = Math.max(1,
            java.time.Duration.between(t.getEntryTime(), exit).toHours());
        long rate = centsPerHour.get(t.getVehicle().size());
        return Money.ofCents(hours * rate);
    }
}
```

`Ticket` and a tiny value object:

```java
public class Ticket {
    private final String id;
    private final Vehicle vehicle;
    private final ParkingSpot spot;
    private final Instant entryTime;
    public Ticket(String id, Vehicle v, ParkingSpot s, Instant entry) {
        this.id = id; this.vehicle = v; this.spot = s; this.entryTime = entry;
    }
    public Vehicle getVehicle() { return vehicle; }
    public ParkingSpot getSpot() { return spot; }
    public Instant getEntryTime() { return entryTime; }
    public String getId() { return id; }
}

public final class Money {
    private final long cents;
    private Money(long c) { this.cents = c; }
    public static Money ofCents(long c) { return new Money(c); }
    public long cents() { return cents; }
}
```

`Level` — owns its spots, indexed by size for an O(1)-ish search:

```java
public class Level {
    private final int floor;
    private final java.util.Map<VehicleSize, java.util.List<ParkingSpot>> bySize;
    public Level(int floor, java.util.List<ParkingSpot> spots) {
        this.floor = floor;
        this.bySize = new java.util.EnumMap<>(VehicleSize.class);
        for (VehicleSize s : VehicleSize.values())
            bySize.put(s, new java.util.ArrayList<>());
        for (ParkingSpot sp : spots) bySize.get(sp.getSize()).add(sp);
    }
    public java.util.List<ParkingSpot> spotsOfSize(VehicleSize s) {
        return bySize.getOrDefault(s, java.util.List.of());
    }
}
```

And the **Controller, `ParkingLot`** — thin, delegating both decisions to strategies:

```java
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

public class ParkingLot {
    private final java.util.List<Level> levels;
    private final SpotAllocationStrategy allocationStrategy;
    private final FeeStrategy feeStrategy;
    // Active tickets keyed by id — concurrent map, no global lock.
    private final ConcurrentHashMap<String, Ticket> activeTickets = new ConcurrentHashMap<>();

    public ParkingLot(java.util.List<Level> levels,
                      SpotAllocationStrategy allocation,
                      FeeStrategy fees) {
        this.levels = levels;
        this.allocationStrategy = allocation;
        this.feeStrategy = fees;
    }

    /** Safe under concurrent gates: allocation does the atomic claim. */
    public Ticket park(Vehicle vehicle) {
        ParkingSpot spot = allocationStrategy.allocate(levels, vehicle)
            .orElseThrow(() -> new LotFullException(vehicle.size()));
        Ticket ticket = new Ticket(java.util.UUID.randomUUID().toString(),
                                   vehicle, spot, Instant.now());
        activeTickets.put(ticket.getId(), ticket);
        return ticket;
    }

    public Money unpark(String ticketId) {
        Ticket ticket = activeTickets.remove(ticketId); // remove() is the atomic gate
        if (ticket == null) throw new InvalidTicketException(ticketId);
        Money fee = feeStrategy.computeFee(ticket, Instant.now());
        ticket.getSpot().release();   // free the spot AFTER we own the removal
        return fee;
    }
}
```

Note the ordering in `unpark`: I `remove()` the ticket first (atomic) and only the thread that *wins* the removal proceeds to `release()`. A double-scan of the exit gate can't release the same spot twice or double-bill.

---

## Part 6 — Deep dive 1: the two-gate race

**Interviewer:** Suppose two entry gates call `park()` at the same instant and your allocation happens to look at the same free compact spot. Walk me through the exact bug a naive implementation has, and prove yours doesn't.

**Candidate:** The classic bug is **check-then-act (TOCTOU)**:

```java
// BROKEN naive version
if (spot.isFree()) {        // T1 reads free, T2 reads free  <-- both true
    spot.setOccupied(true); // T1 sets, then T2 sets          <-- both proceed
    spot.setVehicle(v);     // two vehicles, one spot. Corruption.
}
```

Both threads pass the `isFree()` check before either writes, so both believe they own it. The read and the write are not a single atomic step.

My fix collapses check-and-claim into one atomic CAS:

```java
return occupant.compareAndSet(null, v);
```

`compareAndSet(null, v)` is a single hardware-level atomic. If T1 and T2 both target this spot, the CPU serializes the CAS: exactly one observes `occupant == null` and swaps in its vehicle; the other observes a non-null and returns `false`. The loser's `allocate` loop simply continues to the next candidate spot. **Invariant preserved: a spot holds at most one vehicle, with no global lock.**

**Interviewer:** Why not just `synchronized` the whole `park()` method?

**Candidate:** Correct but it serializes *every* gate through one monitor — a hundred gates parking simultaneously would queue behind a single lock even when they'd take entirely different spots. That throttles throughput to one park at a time. The CAS approach lets non-conflicting parks proceed fully in parallel and only serializes the genuine contention on an individual spot. I get correctness *and* concurrency. If I ever needed per-spot blocking semantics I'd use a striped lock per spot, but CAS is the lightest correct tool here.

---

## Part 7 — Deep dive 2: dynamic surge pricing (OCP under fire)

**Interviewer:** Product wants surge: when the lot is over 80% full, multiply the rate by 1.5x, and it varies by time of day. Show me the change.

**Candidate:** This is exactly why pricing was a strategy. I add a **new class** — I do not touch `ParkingLot`, `TypeBasedHourlyFee`, or any caller. I'll wrap an existing strategy (Decorator-style) so surge composes on top of *any* base rate plan:

```java
public class SurgePricingFee implements FeeStrategy {
    private final FeeStrategy base;              // wrap any base plan
    private final OccupancyProvider occupancy;   // injected; reads live fill %
    private final double surgeThreshold;         // 0.80
    private final double surgeMultiplier;        // 1.5

    public SurgePricingFee(FeeStrategy base, OccupancyProvider occ,
                           double threshold, double multiplier) {
        this.base = base; this.occupancy = occ;
        this.surgeThreshold = threshold; this.surgeMultiplier = multiplier;
    }

    public Money computeFee(Ticket t, Instant exit) {
        Money baseFee = base.computeFee(t, exit);
        double load = occupancy.currentUtilization();        // live signal
        double mult = load >= surgeThreshold ? surgeMultiplier : 1.0;
        mult *= timeOfDayFactor(exit);                       // e.g. 1.2 at peak
        return Money.ofCents(Math.round(baseFee.cents() * mult));
    }
    private double timeOfDayFactor(Instant exit) { /* table lookup */ return 1.0; }
}
```

Wiring is a one-line composition at construction:

```java
FeeStrategy fees = new SurgePricingFee(
        new TypeBasedHourlyFee(rates), occupancyProvider, 0.80, 1.5);
new ParkingLot(levels, allocation, fees);
```

The win: surge **composes** with type-based rates because it decorates rather than replaces, and `ParkingLot` never reopened. Zero regression risk to existing pricing tests — they still exercise `TypeBasedHourlyFee` unchanged.

**Interviewer:** Pushback — isn't a Decorator over-engineering? Just add an `if surge` in the fee method.

**Candidate:** If surge were the *only* future pricing knob, inlining an `if` would be fine and I'd favor it for simplicity. But the requirement already stacks two independent dimensions — occupancy *and* time-of-day — and you've signaled more pricing experiments are coming (promotions, validated parking, member discounts). Inlining means each new rule mutates one growing method, and every rule's tests re-run the whole tangle. Composition lets each rule be an independently testable, independently toggleable class. The cost is one interface I already have. I think the force is real, so the seam earns its keep — but I agree the bar for adding a pattern is "a real, named axis of change," which we have here.

---

## Part 8 — Deep dive 3: EV charging spots

**Interviewer:** Now add EV spots with a charger. Only EVs can use them, and the spot should expose charger status. How much of your design moves?

**Candidate:** Almost none — this is a **new subclass**, the OCP payoff on the spot hierarchy. `ParkingSpot.fits()` is the single override point.

```java
public class EvParkingSpot extends ParkingSpot {
    private final Charger charger;
    public EvParkingSpot(String id, VehicleSize size, Charger charger) {
        super(id, size);
        this.charger = charger;
    }
    @Override
    public boolean fits(Vehicle v) {
        // Restrict to EVs, then defer to size rules.
        return v instanceof ElectricVehicle && super.fits(v);
    }
    public Charger getCharger() { return charger; }
}
```

```java
public interface ElectricVehicle { int batteryPercent(); }
public class ElectricCar extends Car implements ElectricVehicle {
    private int battery;
    public ElectricCar(String p, int battery) { super(p); this.battery = battery; }
    public VehicleSize size() { return VehicleSize.CAR; }
    public int batteryPercent() { return battery; }
}
```

Because allocation calls `spot.tryAssign(v)` → `fits(v)` polymorphically, the existing `BestFitAllocation` *already* routes EVs to EV spots and keeps non-EVs out — **no allocation code changes.** `tryAssign`'s atomic claim is inherited, so concurrency correctness carries over for free.

The one new policy question is *priority*: should a non-EV ever be denied a regular spot so EVs are protected? That's a *new allocation strategy* (`EvAwareAllocation`) if needed — again a new class, not an edit. I'd only add it if EV starvation showed up in metrics.

**Interviewer:** Pushback — `instanceof` is a code smell. Defend it.

**Candidate:** Fair challenge. `instanceof` becomes a smell when it's *sprinkled* across many call sites as a substitute for polymorphism — that's the switch-on-type anti-pattern I avoided in `Vehicle`. Here it's a single, localized type-guard inside the one class whose entire job is to define its own admission rule, and it's the natural expression of "this spot admits only EVs." The alternative — a `capabilities`/tag set on `Vehicle` and `ParkingSpot` and a generic match — is more flexible but heavier; I'd reach for it only when admission rules multiply (handicap, reserved, valet, oversize). One guard, one place: I'll take the simplicity and revisit if the rule-space grows.

---

## Part 9 — Deep dive 4: multi-lot

**Interviewer:** Now make it a chain — many lots across a city, one API. What changes?

**Candidate:** `ParkingLot` was deliberately *not* a singleton, so multi-lot is additive. I introduce a `ParkingService` facade over many lots and a `LotSelectionStrategy` (yes, another strategy — same justification, real axis of change: nearest, cheapest, emptiest):

```java
public class ParkingService {
    private final java.util.Map<String, ParkingLot> lots;
    private final LotSelectionStrategy lotSelector;

    public ParkingService(java.util.Map<String, ParkingLot> lots,
                          LotSelectionStrategy selector) {
        this.lots = lots; this.lotSelector = selector;
    }

    public Ticket park(Vehicle v, Location near) {
        for (ParkingLot lot : lotSelector.rank(lots.values(), near)) {
            try {
                return lot.park(v);      // each lot keeps its own atomic claiming
            } catch (LotFullException full) {
                // try next lot — failover
            }
        }
        throw new LotFullException(v.size());
    }
}
```

At a few thousand spots per lot, in-memory per-lot state stands. At true scale I'd shard: each `ParkingLot` owns its spots behind its own service instance, occupancy/state in a per-lot datastore (Redis for spot availability counters, the atomic claim becoming a Redis `Lua`/`SETNX` CAS instead of an in-JVM `AtomicReference` — *same semantics, different substrate*). The `ParkingService` becomes stateless and horizontally scalable; lot selection consults a per-lot availability counter to avoid stampeding a full lot. The object model doesn't change — only the *implementation* of `tryAssign` moves from CPU CAS to distributed CAS.

---

## Part 10 — Thread-safety recap

**Interviewer:** Summarize your concurrency model in one breath.

**Candidate:**
- **Contended unit = `ParkingSpot`.** Its occupancy is an `AtomicReference`; the claim is a single `compareAndSet(null, v)` — exactly one of N racing gates wins, no lock.
- **No global lock on `park()`** → non-conflicting parks run fully parallel; only true contention on the *same* spot serializes, and only for the duration of one CAS.
- **`unpark` correctness** comes from `activeTickets.remove()` (atomic on `ConcurrentHashMap`): only the thread that wins the removal calls `release()`, so no double-bill, no double-free.
- **No reads held across writes** → no TOCTOU window.
- **Memory visibility** is handled by the atomics and the concurrent map (happens-before guarantees), so a freed spot is promptly visible to other gates.
- **Distributed evolution:** swap the in-JVM CAS for a datastore CAS; the model is unchanged.

---

## Part 11 — Closing recap

**Interviewer:** Wrap up — sell me the design in 30 seconds.

**Candidate:** The design has two load-bearing ideas.

**Extensibility (Open/Closed):** every axis of change is a *new class plugged into a stable interface*, never an edit to the controller:
- new pricing → `SurgePricingFee` (decorates any base plan),
- new allocation → `BestFitAllocation` / `EvAwareAllocation`,
- new spot kind → `EvParkingSpot` overriding `fits()`,
- new vehicle → a `Vehicle` subclass, no switch anywhere,
- multi-lot → `ParkingService` + `LotSelectionStrategy` over unchanged lots.

`ParkingLot` is a thin **Controller** that delegates *which spot* and *how much* to strategies, so it almost never has to reopen.

**Concurrency:** correctness is concentrated in one atomic operation — `ParkingSpot.tryAssign`'s `compareAndSet` — giving us "at most one vehicle per spot" under any number of concurrent gates, with maximal parallelism and a clean path to a distributed CAS at scale.

So: each future requirement is bounded to a small, independently testable class, and the system stays correct under contention by construction rather than by a coarse lock. That's the property I optimize for — change is cheap and localized, and concurrency is correct at the smallest possible granularity.

**Interviewer:** Strong. That's a hire from me.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
