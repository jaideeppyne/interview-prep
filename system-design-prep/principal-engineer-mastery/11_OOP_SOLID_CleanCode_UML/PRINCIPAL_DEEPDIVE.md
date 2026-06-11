# OOP / SOLID / Clean Code / GRASP / UML — Principal Deep Dive

> Interview-only. Assumes you already know what SOLID *stands for*. This is about **judgment, restraint, and naming the change axis** — the things that separate an L7 answer from a correct-but-junior one. The thesis of the whole document: **design is the art of deciding what is allowed to change, and shielding the rest from it.**

---

## The LLD Interview Method (the 7-step script)

A 45-min LLD/machine-coding round. Drive it; don't wait to be driven. Say the step names out loud — interviewers grade *process*.

**Step 0 — Frame (1 min).** "I'll spend ~5 min on requirements and entities, sketch interfaces, then code the core flow end-to-end and leave hooks for extensions. Stop me to redirect." This single sentence signals seniority before you've designed anything.

**Step 1 — Clarify & scope (3-5 min).** Separate *functional* (what it does) from *non-functional* (concurrency, scale, persistence). Then **explicitly cut scope**: "I'll model the in-memory core; persistence is a repository interface I won't implement. Agreed?" Principals are known for what they *defer*, not what they cram in. Write down the 3-4 invariants the system must never violate — these become your value-object validations later.

**Step 2 — Entities & nouns (3 min).** Extract nouns → candidate classes; verbs → methods/services. Distinguish **entities** (identity, mutable lifecycle — `User`, `Order`) from **value objects** (defined by attributes, immutable — `Money`, `Coordinate`). State the aggregate roots: who owns whom, who enforces invariants.

**Step 3 — Responsibilities (3 min, GRASP).** For each behavior ask *who should own this?* using Information Expert ("the class with the data does the work") and Controller ("one entry point coordinates"). This is where you pre-empt the god class. Say: "`ParkingLot` coordinates; `ParkingFloor` knows its own free spots — it's the Information Expert for spot allocation."

**Step 4 — Interfaces & UML (5 min).** Sketch the **seams** — the interfaces across which requirements will change. Don't draw every field. Draw the 3-4 abstractions (`PricingStrategy`, `SpotAllocator`, `Repository<T>`) and the realization/dependency arrows. Verbalize the *change axis* each interface protects: "new vehicle types plug in here; pricing changes plug in there."

**Step 5 — Patterns (name, don't gold-plate) (2 min).** Only introduce a pattern when a concrete second case justifies it. "Pricing varies → Strategy. Notifications fan out → Observer. Object creation will branch on type → Factory." If there's only one case, say "I'd hardcode this now and extract a Strategy when a second pricing rule appears." That restraint scores higher than the pattern.

**Step 6 — Code the core (15-20 min).** Implement ONE end-to-end happy path through the real abstractions — constructor injection, no `new` of collaborators inside methods. Leave `// extension point` comments at the seams. Working vertical slice > broad skeleton.

**Step 7 — Extensions & thread-safety (5 min).** Proactively: "If two threads park simultaneously, spot allocation races — I'd guard with a per-floor lock or `compareAndSet` on an `AtomicReference` of spot state, not a global lock." Then show one extension is a *new class*, not an edit (see Curveballs). Close by restating the change axes you protected.

**Timing tell:** if you're still drawing UML at minute 20, you've failed. Code must be running by minute 25.

---

## Killer Follow-Up Questions & Model Answers

**1. "Refactor this for SRP on the spot."** Given `Invoice` that computes totals *and* prints PDF *and* emails: "Three reasons to change (tax rules, layout, delivery) → three classes: `Invoice` (data + total), `InvoiceRenderer`, `InvoiceSender`. SRP isn't 'one method per class' — it's **one reason to change**. The test: would two different stakeholders request changes to this class? Tax team vs design team vs comms team → split."

**2. "Apply OCP here."** "I make it open for extension by depending on a `TaxPolicy` interface, closed for modification because adding `GstPolicy` needs zero edits to `Invoice`. OCP is *strategic*, not universal — I only apply it on the axis I've identified as volatile. Closing a stable axis is waste."

**3. "Composition over inheritance — why, concretely?"** "Inheritance binds you to the base class's *implementation*, not just its contract — the **fragile base class** problem: a change in `super.add()` silently breaks `MyList.addAll()` if it called `add()` internally (the classic `HashSet`/`InstrumentedSet` bug). Inheritance also fixes behavior at compile time and burns your single-inheritance slot. Composition lets me swap behavior at runtime and only depend on a narrow interface. Rule: inherit only for genuine **is-a + Liskov-substitutable + stable** supertype; otherwise hold a collaborator."

**4. "Find the LSP violation."** Rectangle/Square: `Square extends Rectangle` breaks `setWidth(5); setHeight(4); assert area==20` because the square couples the setters. The fix is they're not an *is-a*; make both implement `Shape` with no mutable width/height contract. **The subtler one:** a `ReadOnlyList implements List` that throws `UnsupportedOperationException` on `add()` — it compiles, satisfies the type, and violates LSP because callers expecting `List` semantics break at runtime (exactly what `Collections.unmodifiableList` does — a deliberate, documented LSP compromise in the JDK). Tell: a subtype that *strengthens preconditions* or *weakens postconditions* is a violation.

**5. "When is applying SOLID over-engineering?"** "When the change axis is speculative. A `StrategyFactory` producing a single strategy, or an interface with one implementer and no second on the horizon, is **speculative generality** — it pays abstraction tax (indirection, navigation cost) for a flexibility nobody asked for. YAGNI wins until the *second* concrete case arrives. I'd rather have honest duplication I can see than a wrong abstraction I have to unwind."

**6. "Information Expert vs Controller — who computes order total?"** "Information Expert: `Order` owns the line items, so `Order.total()` lives there — don't pull items out into a service (that'd be feature envy / anemic model). Controller is different: `OrderController.placeOrder()` *coordinates* (validate → reserve stock → charge → persist) but delegates each computation to the expert. Controller = orchestration; Expert = the actual computation next to the data."

**7. "Anemic vs rich domain model — which here?"** "Anemic (getters/setters + service does everything) is a smell when behavior naturally belongs with data — it scatters invariants across services where they get violated. Rich model: `Account.withdraw(amount)` enforces the overdraft invariant *internally*, impossible to bypass. **But** anemic is legitimate for pure DTOs at boundaries (API edges, persistence rows). Judgment: invariants live with the entity; serialization shapes stay dumb."

**8. "Law of Demeter / Tell-Don't-Ask refactor."** `order.getCustomer().getWallet().deduct(x)` reaches through three objects — train wreck. Tell, don't ask: `order.charge(x)`, and `Order` tells its `Customer`, which tells its `Wallet`. Now wallet internals can change without breaking callers. LoD: a method should talk only to itself, its params, objects it creates, and its direct fields.

**9. "Value objects for safety?"** "I make `Money`, `EmailAddress`, `Quantity` immutable value objects that validate in the constructor — an invalid instance *cannot exist*. This kills two bug classes at once: validation is centralized (not re-checked at every use site), and immutability makes them **free to share across threads** with no locking. `final` fields, no setters, defensive copies of any mutable members, `equals/hashCode` by value."

**10. "Interface Segregation in practice."** "A fat `Worker` interface forcing `RobotWorker` to implement `eat()` is the smell — robots get a stub or throw (an LSP violation downstream). Split into `Workable`, `Eatable`. Clients depend only on the slice they use. Real-world tell: if mocking an interface in a test requires stubbing methods the test doesn't care about, the interface is too fat."

**11. "'The wrong abstraction is worse than duplication' — defend it."** "Sandi Metz's rule. Premature DRY couples unrelated call sites under one abstraction; when one caller's requirement diverges, people add a `boolean flag` / `mode` param, then another, and the abstraction rots into a conditional swamp serving nobody. Duplication is cheap to see and delete; a wrong abstraction is expensive to unwind because callers now depend on it. **Prefer waiting for the third occurrence (Rule of Three)** and de-duplicating only truly identical *concepts*, not coincidentally-identical code."

**12. "Make this testable."** "The class `new`s its dependencies inside methods → untestable without real DB/clock/network. Apply DIP: depend on abstractions, inject via constructor. Now I pass a `FakeClock`, an in-memory `Repository`, a stub `PaymentGateway`. Constructor injection (not field/setter) makes dependencies *explicit and mandatory* — you can't construct an invalid object — and needs no DI framework."

**13. "When does DIP actually matter vs ceremony?"** "DIP earns its keep at I/O and policy boundaries (DB, network, time, randomness, pricing rules) — things that are slow, non-deterministic, or volatile. Wrapping a pure in-memory `List` behind an interface is usually ceremony. Invert dependencies that cross a *change boundary* or a *test boundary*; leave the rest concrete."

**14. "CQS — why split commands and queries?"** "Command-Query Separation: a method either *changes state* (returns void) or *answers a question* (returns a value, no side effects) — never both. It makes code reasoning-safe: you can call a query twice with no consequence, and reorder queries freely. Pragmatic exceptions exist (`stack.pop()`, `queue.poll()`) — name them clearly so the side effect is obvious."

---

## Interviewer Pushback → Your Defense

**1. "Now support a second currency."** → "`Money` already carries a `Currency`; arithmetic rejects mismatched currencies in the constructor. No new branches — the value object absorbed it. Conversion is a separate `ExchangeRateService`, not logic stuffed into `Money`."

**2. "Add a 'happy hour' discount."** → "Pricing is already a `PricingStrategy`. `HappyHourPricing` is a new class wired at config time; `composite` of strategies if they stack. Zero edits to existing pricing — that's the OCP payoff I set up earlier."

**3. "Now persist orders to a DB."** → "`OrderRepository` interface already sits at the boundary. I implement `JdbcOrderRepository`; the domain doesn't change. If you want events, I add a decorator repository that publishes after save — still no core edits."

**4. "Make it handle 10k concurrent bookings."** → "The contended resource is seat allocation. I'd move from a coarse lock to per-resource locking or optimistic concurrency: version column + `compareAndSet`, retry on conflict. The *design* doesn't change — allocation was already behind `SeatAllocator`, so I swap a concurrent implementation in."

**5. "Requirements changed: notifications go to SMS too."** → "Observer/listener list. `SmsNotifier implements OrderListener`, registered alongside `EmailNotifier`. The subject doesn't know its observers' types. If ordering/retries matter, that's a `NotificationDispatcher` concern, not the order's."

**6. "What if pricing depends on user tier AND time AND coupon?"** → "I resist a mega-strategy. Compose: `CompositePricing` folds a list of `PricingRule`s; each rule is independently testable. If the *combination logic* itself is volatile, that becomes a `PricingPipeline`. I name the volatile axis before adding structure."

**7. "Undo the last action."** → "If I used the Command pattern for actions, `undo()` is already on the interface and I keep a history stack. If I didn't, I'm honest: 'I'd refactor mutating operations into Command objects — that's the right seam,' rather than bolting on snapshots ad hoc."

**8. "A new rule: VIP users skip the queue."** → "This is a prioritization change, so it belongs in the `QueuePolicy`/`Comparator`, not scattered `if (user.isVip())` across call sites. One place owns ordering policy; VIP is data feeding that policy."

---

## L5 vs L7 Answer Deltas

**1. Adding a feature.**
L5: "I'll add a method / a flag."
L7: "I'll name the change axis first. If features arrive along this axis repeatedly, it becomes an interface; if it's a one-off, a flag is honest. Today this is a one-off — I won't pre-abstract."

**2. Patterns.**
L5: reaches for a pattern to prove knowledge.
L7: "There's one case, so a pattern is premature. I'd inline it and extract Strategy when the second case lands — pattern soup is a cost, not a credential."

**3. Inheritance.**
L5: "`Square extends Rectangle`."
L7: "Is-a isn't enough — it must be Liskov-substitutable and the base must be stable. Here it isn't, so composition."

**4. Validation.**
L5: validates at every call site.
L7: "Push it into a value object's constructor so an invalid instance can't exist — validation becomes a type guarantee, not a runtime habit."

**5. Concurrency.**
L5: "Synchronize the method."
L7: "Identify the actual contended invariant, scope the lock to it, prefer immutability and optimistic concurrency over a global lock that serializes everything."

**6. DRY.**
L5: de-dupes on sight.
L7: "These look alike but are different *concepts* drifting apart — I'll keep them separate. Wrong abstraction costs more than duplication."

**7. Scope.**
L5: tries to implement everything asked.
L7: "I'll explicitly defer persistence/auth behind interfaces and spend my time on the core invariants — and I'll say what I cut and why."

---

## On-the-spot Refactor Drills (worked)

### Drill 1 — God class → SOLID (SRP + DIP)
**Before:**
```java
class OrderService {
  void place(Order o) {
    if (o.items.isEmpty()) throw new RuntimeException();      // validation
    double t = 0; for (var i : o.items) t += i.price*i.qty;   // pricing
    new MySqlConn().save(o);                                  // persistence (hardcoded)
    new SmtpClient().send(o.email, "confirmed");              // notification
  }
}
```
**After:**
```java
class OrderService {                       // Controller: orchestrates only
  private final OrderValidator validator;
  private final PricingStrategy pricing;
  private final OrderRepository repo;       // DIP: interface, injected
  private final Notifier notifier;
  OrderService(OrderValidator v, PricingStrategy p, OrderRepository r, Notifier n){...}

  void place(Order o) {
    validator.validate(o);
    Money total = pricing.price(o);         // Information Expert lives in strategy
    repo.save(o.withTotal(total));
    notifier.notify(o);
  }
}
```
*Principles:* SRP (four reasons to change → four collaborators), DIP (concrete `MySqlConn`/`SmtpClient` → injected interfaces), now unit-testable with fakes.

### Drill 2 — Type switch → polymorphism (OCP)
**Before:**
```java
double area(Shape s) {
  switch (s.type) {                         // every new shape edits this
    case CIRCLE: return Math.PI*s.r*s.r;
    case SQUARE: return s.side*s.side;
  }
  throw new IllegalArgumentException();
}
```
**After:**
```java
interface Shape { double area(); }          // open for extension
record Circle(double r) implements Shape { public double area(){return Math.PI*r*r;} }
record Square(double side) implements Shape { public double area(){return side*side;} }
```
*Principle:* OCP. A new `Triangle` is a new class — the dispatch logic is never touched. Tell: a `switch`/`instanceof` on a type field is a polymorphism opportunity.

### Drill 3 — Setter injection → constructor injection (testability + validity)
**Before:**
```java
class ReportJob {
  private Clock clock;                       // null until someone remembers
  void setClock(Clock c){ this.clock = c; }
  void run(){ var now = clock.now(); ... }   // NPE risk; temporal coupling
}
```
**After:**
```java
final class ReportJob {
  private final Clock clock;                 // mandatory, immutable
  ReportJob(Clock clock){ this.clock = Objects.requireNonNull(clock); }
  void run(){ var now = clock.now(); ... }
}
```
*Principle:* DIP via constructor injection — dependency is explicit and mandatory, object is never half-constructed, `FakeClock` injected in tests, no temporal coupling between `setClock` and `run`.

---

## Curveballs & "Extend the Design"

For each: the answer is **a new class wired at a seam, not an edit to existing code.**

1. **"Add electric vehicles needing a charging spot."** → `ElectricCar implements Vehicle`; spot matching is a `SpotAllocator` that already keys on a `SpotType` enum/capability. New vehicle = new class + new allocator rule; no edits to parking flow.

2. **"Support PayPal alongside cards."** → `PayPalGateway implements PaymentGateway`. Checkout depends on the interface; wiring is config. (If a `switch (paymentType)` exists anywhere, that's the bug to fix first.)

3. **"Chess: add a new piece with custom moves."** → `MoveStrategy` per piece; new piece is a class returning its legal moves. Board validates against the abstract move set, never `instanceof Knight`.

4. **"Logging: add a JSON formatter."** → `JsonFormatter implements LogFormatter`, injected into the appender. Decorator if you want to *wrap* (e.g., add correlation IDs) without touching the formatter.

5. **"Rate limiter: add a sliding-window algorithm."** → `SlidingWindowLimiter implements RateLimiter`. The `RateLimiter` interface (`boolean allow(key)`) is the seam; token-bucket and sliding-window are siblings.

6. **"Notifications: add a do-not-disturb window."** → A `DndNotifier` **decorator** wrapping the real notifier — composition adds a cross-cutting rule without editing any concrete notifier. Naming the decorator is the L7 move.

7. **"Elevator: add express mode skipping floors."** → New `SchedulingStrategy` (`ExpressScheduling`); the elevator car delegates next-stop selection to the strategy. Mode is data selecting a strategy, not branches in the car.

---

## Instant Red Flags (what fails an LLD loop) + the fix

- **God class** (`Manager`/`Service` doing everything). *Fix:* split by reason-to-change (SRP); name each collaborator.
- **Pattern soup** (Factory of Strategies of Decorators for one use case). *Fix:* delete patterns until each earns its place via a real second case.
- **Type switches / `instanceof` chains** on a kind field. *Fix:* polymorphism — push behavior onto the type.
- **No extension points** — every new requirement edits existing classes. *Fix:* introduce the one interface on the volatile axis.
- **`new` of collaborators inside business methods.** *Fix:* constructor injection (DIP) → testable.
- **Anemic model where invariants belong on the entity.** *Fix:* move `withdraw`/`reserve` onto the entity so the rule can't be bypassed.
- **Train wrecks** (`a.getB().getC().doX()`). *Fix:* Tell-Don't-Ask; add the method to the owning object.
- **Mutable shared state with a global lock.** *Fix:* immutability / value objects; scope locking to the contended invariant.
- **Booleans controlling behavior** (`process(true, false)`). *Fix:* separate methods or a strategy — flag args are a coupling/CQS smell.
- **Premature abstraction** (interfaces with one impl, no second in sight). *Fix:* inline it; abstract on the second occurrence. Restraint is graded.

---

## Memorize-Cold Cheat Sheet

**SOLID (one-liners):**
- **S**RP — one reason to change; split by *who* requests the change.
- **O**CP — extend without modifying; depend on the volatile axis via abstraction.
- **L**SP — subtypes substitutable: no stronger preconditions, no weaker postconditions, no surprise exceptions.
- **I**SP — many thin client-specific interfaces > one fat one; don't force unused methods.
- **D**IP — depend on abstractions; high-level policy and low-level detail both depend on the interface. Constructor-inject.

**GRASP (9):** Information Expert · Creator · Controller · Low Coupling · High Cohesion · Polymorphism · Pure Fabrication · Indirection · Protected Variations. *(Top 4 to say out loud: Expert, Controller, Low Coupling, High Cohesion.)*

**UML relationships (notation + meaning):**
- **Association** — `A ──> B` — A holds/uses B (plain line/arrow).
- **Aggregation** — `A ◇── B` (hollow diamond at A) — "has-a", **shared** lifecycle; B outlives A (Team ◇── Player).
- **Composition** — `A ◆── B` (filled diamond at A) — "owns-a", **exclusive** lifecycle; B dies with A (House ◆── Room).
- **Inheritance/Generalization** — `B ──▷ A` (hollow triangle) — B is-a A.
- **Realization** — `B ┈┈▷ A` (dashed + hollow triangle) — B implements interface A.
- **Dependency** — `A ┈┈> B` (dashed arrow) — A transiently uses B (param/return).
- **Multiplicity** — `1`, `0..1`, `*`, `1..*`, `n..m` placed at the line ends (e.g., `Order "1" ──> "*" LineItem`).

**Composition-vs-inheritance rule:** inherit only for is-a **+ Liskov-substitutable + stable base**; otherwise compose. Favor "has-a." Never inherit to reuse code — that's the fragile base class trap.

**Naming / CQS rules:**
- Commands return `void` and mutate; queries return a value and don't. Never both (except named exceptions like `pop`).
- Name by intent, not implementation (`schedule()`, not `addToTreeMap()`).
- Boolean methods read as predicates (`isEmpty`, `hasNext`); avoid boolean *parameters* that switch behavior.
- A method's name should make its single responsibility obvious; if you need "And" in it, split it.

**The one sentence to leave them with:** *Good OOD isn't maximizing flexibility — it's identifying the one or two axes that will actually change and protecting exactly those, while keeping everything else simple and honest.*
