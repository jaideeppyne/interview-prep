# Gold-Standard Mock Interview — Parking Lot LLD (GRASP / SOLID / 45 min)

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** drives the 7-step LLD method.
> **Focus:** GRASP responsibility assignment, SOLID justification for every seam, and a working vertical slice with concurrency.

---

## 0. Framing (Step 0 — 1 min)

**Interviewer:** Design a parking lot system. Object-oriented, low-level design. You have 45 minutes.

**Candidate:** I'll spend ~5 min on requirements and entities, sketch the interfaces and GRASP assignments, then code the core park/unpark flow end-to-end and leave extension hooks. Stop me to redirect. My goal is a design where **each axis of change is a new class, not an edit** — that's the bar I'll hold myself to.

---

## 1. Clarify & Scope (Step 1 — 3 min)

**Interviewer:** What do you need to know?

**Candidate:** Functional vs non-functional, then explicit cuts.

**Functional questions:**
1. Vehicle types? Cars, motorcycles, trucks — or cars only?
2. Can a motorcycle park in a car-sized spot if motorcycle spots are full?
3. Pricing model? Flat, hourly, by vehicle type, surge later?
4. Single lot or multi-lot chain?
5. Payment on exit, or pre-paid?

**Non-functional:**
6. Concurrent entry/exit gates?
7. In-memory or persisted?

**Interviewer:** Cars, motorcycles, trucks. Smaller vehicles can use larger spots. Hourly pricing by vehicle type; surge pricing is coming. Single lot, a few thousand spots, in-memory. Multiple gates concurrent. Ticket on entry, pay on exit.

**Candidate:** Scope locked. **In scope:** park, unpark, ticket issuance, fee computation, spot allocation under concurrency. **Explicitly deferred:** persistence (`ParkingLotRepository` interface only), payment gateway integration (`PaymentProcessor` interface), multi-lot routing (noted as future `ParkingLotRegistry`). **Invariants that must never break:**
- A spot holds **at most one** vehicle.
- A vehicle holds **at most one** ticket at a time.
- Fee is computed from ticket data only — no hidden globals.

---

## 2. Entities & Nouns (Step 2 — 3 min)

**Candidate:** Nouns → classes, verbs → methods. I distinguish **entities** (identity, lifecycle) from **value objects** (immutable, defined by attributes).

| Noun | Type | Class |
|------|------|-------|
| Vehicle | Entity | `Vehicle` (abstract) |
| License plate | Value object | `LicensePlate` (validates format in constructor) |
| Spot | Entity | `ParkingSpot` |
| Size | Value object | `VehicleSize` enum with ordering |
| Floor/level | Entity | `Level` |
| Lot | Entity (Controller) | `ParkingLot` |
| Ticket | Entity | `Ticket` |
| Fee | Value object | `Money` |
| Pricing rules | Strategy | `FeeStrategy` |
| Allocation rules | Strategy | `SpotAllocationStrategy` |

**Aggregate roots:** `ParkingLot` owns `Level`s owns `ParkingSpot`s. `Ticket` references a `ParkingSpot` and `Vehicle` but doesn't own them.

**Interviewer:** Who does what? That's where candidates usually create god classes.

---

## 3. Responsibilities — GRASP (Step 3 — 3 min)

**Candidate:** For each behavior I ask: *who has the information to do this?* (Information Expert) and *who coordinates the use case?* (Controller).

| Behavior | Owner | GRASP principle | Why |
|----------|-------|-----------------|-----|
| `park(vehicle)` | `ParkingLot` | **Controller** | Orchestrates the use case; doesn't own spot data |
| `find free spot` | `SpotAllocationStrategy` | **Polymorphism** | Algorithm varies; lot doesn't know the policy |
| `tryAssign(vehicle)` | `ParkingSpot` | **Information Expert** | Spot owns occupancy state — *it* flips the flag |
| `fits(vehicle)` | `ParkingSpot` | **Information Expert** | Spot knows its size |
| `computeFee(ticket, exitTime)` | `FeeStrategy` | **Polymorphism** | Pricing varies by type/time |
| `release()` | `ParkingSpot` | **Information Expert** | Spot owns the release invariant |
| Search across levels | `Level` | **Information Expert** | Level owns its spot collection |

**Anti-patterns I'm avoiding:**
- **God class:** `ParkingLot` does NOT search spots, compute fees, or flip occupancy booleans.
- **Feature envy:** I don't pull a spot's `occupied` flag into the lot to check it.
- **Anemic model:** `ParkingSpot.tryAssign()` enforces the invariant internally, not via external setter.

**Tell-Don't-Ask:** `lot.park(vehicle)` not `spot = lot.findSpot(); spot.setOccupied(true); lot.createTicket(spot)`.

**Interviewer:** Show me the interfaces and which SOLID principle each protects.

---

## 4. Interfaces & SOLID (Step 4 — 5 min)

**Candidate:**

```
<<interface>>                    <<interface>>
FeeStrategy                      SpotAllocationStrategy
+ computeFee(Ticket, Instant): Money    + allocate(Level[], Vehicle): Optional<ParkingSpot>

        ▲                                    ▲
        │ implements                         │ implements
  TypeBasedHourlyFee                    BestFitAllocation
  SurgePricingFee (Decorator)           NearestGateAllocation

ParkingLot ──uses──▶ FeeStrategy
           ──uses──▶ SpotAllocationStrategy
           *── 1..* Level *── 1..* ParkingSpot
           creates ──▶ Ticket

Vehicle ◀── Ticket ──▶ ParkingSpot
```

**SOLID mapping (say out loud):**

| Principle | Where | What it protects |
|-----------|-------|------------------|
| **SRP** | `ParkingLot` vs `FeeStrategy` vs `SpotAllocationStrategy` | Three reasons to change (orchestration, pricing, allocation) → three classes |
| **OCP** | Strategy interfaces | New surge pricing = new `SurgePricingFee` class, zero edits to `ParkingLot` |
| **LSP** | `Vehicle` subtypes | Any `Vehicle` substitutes in `park()` — `Motorcycle` doesn't break `Truck` assumptions because fitment is size-based, not type-switched |
| **ISP** | Thin interfaces | `FeeStrategy` has one method; clients don't depend on allocation methods they don't use |
| **DIP** | Constructor injection | `ParkingLot` depends on `FeeStrategy` abstraction, not `TypeBasedHourlyFee` concrete |

**Change axes identified:**
- Pricing changes → `FeeStrategy`
- Allocation policy changes → `SpotAllocationStrategy`
- New vehicle types → new `Vehicle` subclass (if size mapping is insufficient)
- New spot types (EV, handicapped) → new `ParkingSpot` subclass with extended `fits()`

**Interviewer:** Patterns? Don't just name them.

---

## 5. Patterns — Justified, Not Gold-Plated (Step 5 — 2 min)

**Candidate:**

1. **Strategy** (×2) — because the interviewer told me surge pricing and allocation policy *will* change. One case each would be a hardcoded method; two axes with confirmed future variance = Strategy earns its keep.

2. **Decorator** (future) — `SurgePricingFee` wraps `TypeBasedHourlyFee` and multiplies the base. Composes without editing the base strategy. I'd add this when surge is requested, not now.

3. **NOT Factory** — vehicle creation is `new Car(plate)` at the gate; no branching logic yet. A `VehicleFactory` would be speculative generality (YAGNI).

4. **NOT Observer** — no event fan-out in v1. If we add "notify security when truck enters," that's when Observer earns its place.

**Restraint signal:** "I'd hardcode flat pricing if you hadn't told me surge is coming. You did, so I extract now."

**Interviewer:** Code the core. I want park, unpark, and the atomic spot assignment.

---

## 6. Core Code (Step 6 — 15 min)

**Candidate:** Value objects first — invalid states can't exist.

```java
public final class LicensePlate {
    private final String value;
    public LicensePlate(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Invalid plate");
        this.value = value.trim().toUpperCase();
    }
    public String value() { return value; }
}

public enum VehicleSize {
    MOTORCYCLE(1), CAR(2), TRUCK(3);
    private final int rank;
    VehicleSize(int rank) { this.rank = rank; }
    public boolean fitsInto(VehicleSize spotSize) { return this.rank <= spotSize.rank; }
}

public final class Money {
    private final long cents;
    public Money(long cents) {
        if (cents < 0) throw new IllegalArgumentException("Negative money");
        this.cents = cents;
    }
    public long cents() { return cents; }
    public Money plus(Money other) { return new Money(this.cents + other.cents); }
}
```

```java
public abstract class Vehicle {
    private final LicensePlate plate;
    protected Vehicle(LicensePlate plate) { this.plate = plate; }
    public LicensePlate plate() { return plate; }
    public abstract VehicleSize size();
}
```

**Information Expert — `ParkingSpot` owns occupancy:**

```java
import java.util.concurrent.atomic.AtomicReference;

public class ParkingSpot {
    private final String id;
    private final VehicleSize size;
    private final AtomicReference<Vehicle> occupant = new AtomicReference<>(null);

    public ParkingSpot(String id, VehicleSize size) {
        this.id = id;
        this.size = size;
    }

    public boolean fits(Vehicle vehicle) {
        return vehicle.size().fitsInto(this.size);
    }

    /** Expert owns the invariant. Returns true iff assignment succeeded. */
    public boolean tryAssign(Vehicle vehicle) {
        if (!fits(vehicle)) return false;
        return occupant.compareAndSet(null, vehicle);
    }

    public void release() {
        occupant.set(null);
    }

    public boolean isOccupied() { return occupant.get() != null; }
    public String id() { return id; }
    public VehicleSize size() { return size; }
}
```

**Strategy — allocation (OCP):**

```java
public interface SpotAllocationStrategy {
    Optional<ParkingSpot> allocate(List<Level> levels, Vehicle vehicle);
}

public class BestFitAllocation implements SpotAllocationStrategy {
    public Optional<ParkingSpot> allocate(List<Level> levels, Vehicle vehicle) {
        ParkingSpot best = null;
        for (Level level : levels) {
            for (ParkingSpot spot : level.spots()) {
                if (spot.fits(vehicle) && !spot.isOccupied()) {
                    if (best == null || spot.size().ordinal() < best.size().ordinal()) {
                        best = spot;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }
}
```

**Strategy — pricing (OCP):**

```java
public interface FeeStrategy {
    Money computeFee(Ticket ticket, Instant exitTime);
}

public class TypeBasedHourlyFee implements FeeStrategy {
    private final Map<VehicleSize, Long> centsPerHour;
    public TypeBasedHourlyFee(Map<VehicleSize, Long> rates) { this.centsPerHour = rates; }

    public Money computeFee(Ticket ticket, Instant exitTime) {
        long hours = Math.max(1, Duration.between(ticket.entryTime(), exitTime).toHours());
        long rate = centsPerHour.get(ticket.vehicle().size());
        return new Money(hours * rate);
    }
}
```

**Controller — `ParkingLot` (SRP: orchestrates only):**

```java
import java.util.concurrent.ConcurrentHashMap;

public class ParkingLot {
    private final String name;
    private final List<Level> levels;
    private final SpotAllocationStrategy allocator;
    private final FeeStrategy feeStrategy;
    private final ConcurrentHashMap<LicensePlate, Ticket> activeTickets = new ConcurrentHashMap<>();

    public ParkingLot(String name, List<Level> levels,
                      SpotAllocationStrategy allocator, FeeStrategy feeStrategy) {
        this.name = name;
        this.levels = levels;
        this.allocator = allocator;
        this.feeStrategy = feeStrategy;
    }

    public Ticket park(Vehicle vehicle) {
        if (activeTickets.containsKey(vehicle.plate())) {
            throw new IllegalStateException("Vehicle already has an active ticket");
        }
        ParkingSpot spot = allocator.allocate(levels, vehicle)
            .orElseThrow(() -> new IllegalStateException("Lot full"));
        if (!spot.tryAssign(vehicle)) {
            throw new IllegalStateException("Spot taken concurrently — retry");
        }
        Ticket ticket = new Ticket(vehicle, spot, Instant.now());
        activeTickets.put(vehicle.plate(), ticket);
        return ticket;
    }

    public Money unpark(Ticket ticket, Instant exitTime) {
        activeTickets.remove(ticket.vehicle().plate());
        ticket.spot().release();
        return feeStrategy.computeFee(ticket, exitTime);
    }
}
```

**DIP in action:** tests inject `FakeFeeStrategy` and `FakeAllocator` — no change to `ParkingLot`.

**Interviewer:** Two threads, one spot. Prove it's safe. Then hit me with extensions.

---

## 7. Extensions & Thread-Safety (Step 7 — 5 min)

**Candidate:** **Concurrency:** `tryAssign` uses `compareAndSet(null, vehicle)` — exactly one thread wins; the other gets `false` and retries at the `ParkingLot` level (or gets "lot full" if no other spot). I scoped the atomic to the **contended resource** (`ParkingSpot`), not a global `synchronized` on the lot — that serializes all gates unnecessarily. **Immutability:** `Money`, `LicensePlate`, `Ticket` entry time are immutable — safe to share across threads without locking.

**Extension 1 — Surge pricing (OCP payoff):**

```java
public class SurgePricingFee implements FeeStrategy {
    private final FeeStrategy base;
    private final double multiplier;
    public SurgePricingFee(FeeStrategy base, double multiplier) {
        this.base = base; this.multiplier = multiplier;
    }
    public Money computeFee(Ticket ticket, Instant exitTime) {
        Money baseFee = this.base.computeFee(ticket, exitTime);
        return new Money((long)(baseFee.cents() * multiplier));
    }
}
// Wiring: new ParkingLot(..., new SurgePricingFee(new TypeBasedHourlyFee(rates), 1.5))
// Zero edits to ParkingLot, ParkingSpot, or Ticket.
```

**Extension 2 — EV charging spots:** `EvParkingSpot extends ParkingSpot` — overrides `fits()` to require `vehicle.hasEvConnector()`. New class, no switch.

**Extension 3 — Multi-lot:** `ParkingLotRegistry` maps lot-id → `ParkingLot`. Each lot is independent. No change to existing classes.

**Extension 4 — Persistence:** `ParkingLotRepository` interface with `save/load`. Domain unchanged.

**Interviewer:** Pushback. Three challenges.

---

## 8. Pushback Moments

### Pushback 1 — "This is over-engineered. Two Strategy interfaces for a parking lot?"

**Candidate:** If pricing were flat forever and allocation were always best-fit, I'd agree — one class, two methods, done. But you told me **surge pricing is coming** and allocation policy **may change** (nearest gate, load balancing). That's two confirmed change axes. Without the interfaces, `ParkingLot.unpark()` accumulates `if/else` branches that every new feature re-tests. The abstraction tax is two interfaces and constructor injection; the benefit is that `SurgePricingFee` is a new file, not a risky edit to a working controller. If you tell me "pricing and allocation are fixed for the life of the product," I'll collapse to methods and show you the refactor point.

### Pushback 2 — "Why not `synchronized` on `park()`? Simpler."

**Candidate:** A global lock serializes *all* gates even when they target different spots on different levels — throughput collapses to one park at a time. The contended invariant is "this specific spot has at most one occupant," which is one `AtomicReference` — I lock at that granularity. For a few thousand spots and multiple gates, per-spot CAS scales; global `synchronized` doesn't. If profiling showed allocation search was the bottleneck, I'd add per-level locks, not a global lock.

### Pushback 3 — "Your `BestFitAllocation` searches all spots. That's O(n)."

**Candidate:** Correct for a few thousand spots in-memory — microseconds. If this were hundreds of thousands across sites, I'd push indexing into `Level` (free-spot sets keyed by `VehicleSize`) behind the same `SpotAllocationStrategy` interface. The *design* doesn't change; I swap `IndexedBestFitAllocation` in via DIP. That's the payoff of depending on the abstraction.

**Interviewer:** You added `LicensePlate` and `Money` value objects. Necessary?

**Candidate:** For a 45-min LLD, yes — they're cheap and they signal two things: (1) **validation is a type guarantee**, not a habit checked at every call site, and (2) **I'm identifying value objects vs entities**, which is the GRASP foundation. `Money` prevents negative-fee bugs; `LicensePlate` prevents blank-plate tickets. Neither has identity — they're defined by their attributes and immutable. If time were tight, I'd keep `Money` (money bugs are expensive) and inline the plate as a `String` with a comment "extract to value object when validation rules arrive."

---

## 9. Closing 60-Second Recap

**Interviewer:** Sell the design in 60 seconds.

**Candidate:** A parking lot where **GRASP assigns behavior to the class that owns the data** — `ParkingSpot.tryAssign()` is the Information Expert; `ParkingLot` is the Controller that orchestrates without reaching into spot internals. **SOLID protects two confirmed change axes:** pricing via `FeeStrategy`, allocation via `SpotAllocationStrategy` — surge pricing is a new class, not an edit. **Concurrency is scoped to the contended resource** — per-spot CAS, not global lock. **Value objects** (`Money`, `LicensePlate`) make invalid states unrepresentable. **Deferred explicitly:** persistence, payment gateway, multi-lot — each behind an interface I didn't implement. The test: every extension I showed is a *new class*, not a modification to a stable one. That's OCP working as intended.

**Interviewer:** Strong hire.

---

### Why this transcript reads as STRONG HIRE
- **Drove the 7-step method** — said step names out loud, managed time.
- **Named GRASP for every responsibility** — Expert vs Controller, not just "I'd put it there."
- **Mapped SOLID to concrete seams** — not abstract definitions.
- **Showed pattern restraint** — Strategy yes, Factory/Observer no (with reasons).
- **Coded a working vertical slice** with atomic concurrency at the right granularity.
- **Took pushback** — agreed to simplify if axes are fixed; defended per-spot CAS over global lock.

---

## Interview Calibration Addendum

**OOP/SOLID rubric (5 lines):** Pass = class diagram with clear ownership, at least one interface breaking a concrete dependency, and a named SOLID fix. Strong hire = GRASP reasoning, composition over inheritance defended, test seam via injection. Over-engineering = microservices/queues before object model. Cut = pricing rules, audit trail. Deepen = SOLID violation hunt on a god class with before/after refactor.
