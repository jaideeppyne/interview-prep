# Class 11 — OOP, SOLID, Clean Code & UML

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: install the foundations and the *method* for the LLD/object-oriented-design interview. Every later LLD class (patterns, concurrency, case studies) assumes you can allocate responsibilities cleanly, apply SOLID/GRASP, and sketch UML fast. The differentiator at principal level is **judgment** — using abstraction where it earns its keep, not pattern soup.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 25 min | The LLD interview: what's scored + a method |
| B | 30 min | OOP pillars done right (encapsulation, abstraction, inheritance, polymorphism) |
| C | 50 min | SOLID — each principle with a refactor example |
| D | 25 min | GRASP responsibility-assignment patterns |
| E | 25 min | Composition over inheritance; coupling/cohesion; law of Demeter |
| F | 30 min | UML you actually need (class + sequence diagrams) |
| G | 25 min | Clean code: naming, functions, error handling, immutability |
| — | 20 min | Exercises |

---

## A. The LLD interview & a repeatable method

**What's scored** (the rubric, Class 00 recap):
- A clean **class model** with correct responsibility allocation (no god classes).
- **Extensibility** — when the interviewer adds a requirement ("now support a new payment type / a new piece"), your design absorbs it **without rewrites** (Open/Closed).
- **Patterns where they earn their keep**, named and justified — not cargo-culted.
- **Correctness**: invariants, edge cases, thread-safety where relevant.
- **Working, compiling code** under time pressure (your chess `Main.java` is a good model: enums, small classes, clear services).

**The method (use every LLD round):**
```
1. Clarify scope & requirements (FRs; what's in/out).      ~5 min
2. Identify core entities (nouns) & behaviors (verbs).     ~5 min
3. Define relationships (has-a / is-a / uses) + multiplicities. 
4. Draw the class diagram (interfaces first, then classes). ~10 min
5. Apply SOLID/patterns; allocate responsibilities (GRASP).
6. Walk a key use case as a sequence (objects collaborating). 
7. Code the core classes; handle invariants/edge cases.    ~remaining
8. Discuss extensions & thread-safety (the curveballs).
```

**Find entities** by extracting **nouns** from the prompt (Game, Board, Piece, Player → classes) and **verbs** for behaviors/methods (move, capture, isCheck → methods/services). Then ask *who owns each responsibility?*

> **Principal-level signal:** drive the same way as HLD — clarify, model, *justify each abstraction*, and proactively show extension points ("if we later add a new piece type, only a new subclass is needed — nothing else changes"). Resist over-engineering; the best design is the simplest one that's open to the *likely* changes.

---

## B. OOP pillars — done right

- **Encapsulation:** bundle state + behavior; hide internals behind methods; protect **invariants** (a `BankAccount` never lets balance go negative via a public setter — only via `withdraw()` which checks). Private fields, minimal public surface.
- **Abstraction:** expose *what*, hide *how*. Program to **interfaces** (`List`, `PaymentGateway`) not implementations. An abstraction should model a concept, not just "a bag of getters."
- **Inheritance (is-a):** share type + behavior. **Use sparingly** — it's the tightest coupling in OOP. Only when a true is-a relationship and Liskov-substitutable. Prefer composition for code reuse.
- **Polymorphism:** one interface, many implementations; the caller doesn't switch on type. **Subtype polymorphism** (override) replaces `if (type==A)…else if(type==B)…` chains with virtual dispatch — the key to Open/Closed. (Also: parametric polymorphism = generics; ad-hoc = overloading.)

```java
// Polymorphism kills the type switch:
interface Shape { double area(); }
record Circle(double r) implements Shape { public double area(){ return Math.PI*r*r; } }
record Square(double s) implements Shape { public double area(){ return s*s; } }
double total(List<Shape> shapes){ return shapes.stream().mapToDouble(Shape::area).sum(); }
// Adding Triangle requires NO change to total() — that's Open/Closed via polymorphism.
```

---

## C. SOLID — with a refactor for each

### S — Single Responsibility Principle
A class should have **one reason to change** (one axis of responsibility). 
- ❌ `Invoice` that calculates totals **and** formats PDF **and** saves to DB **and** emails — four reasons to change.
- ✅ Split: `Invoice` (data + business rules), `InvoiceFormatter`, `InvoiceRepository`, `InvoiceMailer`. Each evolves independently.

### O — Open/Closed Principle
Open for **extension**, closed for **modification**. Add behavior by adding code, not editing existing code.
- ❌ `double discount(Customer c){ if(c.type==GOLD)… else if(c.type==SILVER)… }` — every new tier edits this method.
- ✅ `interface DiscountPolicy { double apply(...); }` with `GoldDiscount`, `SilverDiscount`; new tier = new class. (Strategy pattern, Class 13.)

### L — Liskov Substitution Principle
Subtypes must be **substitutable** for their base without breaking correctness. A subclass must not strengthen preconditions or weaken postconditions or violate invariants.
- ❌ The classic **Rectangle/Square**: `Square extends Rectangle` breaks code that sets width and height independently (`setWidth(5); setHeight(4); assert area==20` fails for Square). 
- ✅ Don't force the inheritance; model `Shape` with `area()` and separate immutable types. *If it can't substitute, it isn't a subtype.*

### I — Interface Segregation Principle
Many small, client-specific interfaces beat one fat interface. Don't force a class to implement methods it doesn't use.
- ❌ `interface Worker { work(); eat(); }` → a `Robot` shouldn't implement `eat()`.
- ✅ Split into `Workable` and `Eatable`. (Java's `Closeable`, `Comparable` are tight, role-based interfaces.)

### D — Dependency Inversion Principle
High-level modules depend on **abstractions**, not concretions; details depend on abstractions. **Inject** dependencies (constructor injection) rather than `new`-ing concretes inside.
- ❌ `class OrderService { private MySqlOrderRepo repo = new MySqlOrderRepo(); }` — bolted to MySQL, untestable.
- ✅ `class OrderService { OrderService(OrderRepository repo){…} }` with `OrderRepository` an interface → swap implementations, mock in tests. (Foundation of DI frameworks, Class 18.)

> **Principal-level signal:** name the principle being violated *and* the concrete refactor. SOLID isn't trivia — it's the vocabulary for *why* one class model is better than another. But also know when applying it is over-engineering (don't extract a strategy for a discount that will never change).

---

## D. GRASP — responsibility assignment

GRASP (General Responsibility Assignment Software Patterns) answers "**who** should do this?":
- **Information Expert:** assign a responsibility to the class that **has the data** to fulfill it. (`Order` computes its own total — it owns the line items.)
- **Creator:** the class that aggregates/contains/closely-uses B should create B. (`Order` creates `OrderLine`.)
- **Controller:** a coordinating object handles a system operation/use case (a `GameController`/service), keeping UI and domain separate.
- **Low Coupling / High Cohesion:** minimize dependencies between classes; keep each class focused on one set of related responsibilities. (The two meta-goals everything else serves.)
- **Polymorphism:** handle type-based variation with subtypes, not conditionals (see §B).
- **Pure Fabrication:** invent a class with no domain counterpart to keep cohesion (e.g., a `Repository` for persistence so the domain entity isn't polluted with SQL).
- **Indirection:** introduce a mediator to decouple (an intermediary so A and B don't directly depend on each other).
- **Protected Variations:** wrap likely points of change behind a stable interface (≈ OCP + DIP).

> **Principal-level signal:** GRASP is *how* you justify class boundaries out loud. "The `Board` is the Information Expert for `isOccupied(square)` because it owns the grid; persistence is a Pure Fabrication (`GameRepository`) so the domain stays clean."

---

## E. Composition over inheritance; coupling, cohesion, Demeter

- **Composition over inheritance:** "favor has-a over is-a." Inheritance is compile-time, rigid, exposes the base to subclasses (fragile base class), and explodes combinatorially (a `FlyingSwimmingDuck` hierarchy). **Composition** (hold a collaborator, delegate) is flexible, swappable at runtime, and testable. (Strategy/Decorator, Class 12–13, are composition in action.)
- **Coupling:** how much classes depend on each other. **Low coupling** = changes don't ripple. Achieve via interfaces, DI, events.
- **Cohesion:** how related a class's responsibilities are. **High cohesion** = a class does one thing well. Low cohesion = a "utils" god class.
- **Law of Demeter ("don't talk to strangers"):** a method should only call methods of its own object, its parameters, objects it creates, and its direct fields — **not** `a.getB().getC().doThing()` (train-wreck) which couples you to B's and C's internals. Tell, don't ask.

```java
// Violates Demeter (couples to wallet & money internals):
double cash = customer.getWallet().getMoney().getAmount();
// Better — tell the object what you want:
boolean ok = customer.canAfford(price);
```

---

## F. UML you actually need

You don't need all 14 UML diagram types. For LLD interviews, two matter:

**Class diagram** — the primary deliverable. Notation:
- Box = class (name / attributes / methods). `+` public, `-` private, `#` protected.
- **Relationships:**
  - **Association** (—): "uses/knows" (a `Player` references a `Game`).
  - **Aggregation** (◇—): "has-a", shared, parts outlive the whole (a `Team` aggregates `Player`s).
  - **Composition** (◆—): "owns-a", parts die with the whole (a `House` composes `Room`s).
  - **Inheritance/Generalization** (—▷): is-a (`Knight —▷ Piece`).
  - **Realization** (- -▷): implements an interface.
  - **Multiplicity:** `1`, `0..1`, `*`, `1..*` on the ends.

```
   <<interface>>
     Piece
   + canMove(from,to): boolean
        △
        │ (realization)
  ┌─────┴──────┬──────────┐
 King        Knight      Queen
        Board ◆── 1..* Square        (composition: board owns squares)
        Game  ──> 2 Player           (association, multiplicity 2)
```

**Sequence diagram** — shows objects collaborating over time for one use case (lifelines + messages). Use it to walk "what happens when a player makes a move": `Player → Game.move() → Board.isLegal() → Piece.canMove() → Board.apply()`. Demonstrates the dynamic behavior of your static model. (State diagrams help for state-machine-heavy designs — Class 15.)

> **Principal-level signal:** draw the **interfaces and key relationships first** (with multiplicities), then a quick sequence for the hero use case. Clean UML communicates the design faster than prose and shows you think in collaborations, not just classes.

---

## G. Clean code essentials

- **Naming:** intention-revealing, pronounceable, searchable. `elapsedTimeInDays` not `d`. Classes are nouns, methods are verbs. No misleading names.
- **Functions:** small, **do one thing**, few arguments (0–3; wrap many in an object), no side effects hidden from the name, no flag arguments (split into two methods). Command-query separation (a method either does something or answers something, not both).
- **Avoid deep nesting:** guard clauses / early returns over arrow code.
- **DRY** but not WET-phobic — premature de-duplication creates wrong abstractions; "duplication is cheaper than the wrong abstraction" (Sandi Metz). Apply judgment.
- **Error handling:** exceptions over error codes; fail fast; don't swallow exceptions; use specific exception types; validate at boundaries. Prefer returning `Optional`/empty over null where it expresses intent.
- **Immutability:** prefer immutable objects (final fields, `record`s, value objects) — inherently thread-safe, easier to reason about, no defensive copying surprises (*Effective Java*: "minimize mutability"). 
- **Encapsulate invariants** in the type (a `Money`/`Email` value object that can't be constructed invalid) rather than validating everywhere.
- **Comments** explain *why*, not *what*; the code should make *what* obvious. Match the surrounding code's style.

> **Principal-level signal:** value objects + immutability + small cohesive classes + meaningful names will make your interview code *look* senior. Mention CQS, guard clauses, and "the wrong abstraction is worse than duplication."

---

## Common pitfalls

1. God classes / "Manager"/"Utils" dumping grounds (low cohesion).
2. Inheritance for code reuse where composition fits (fragile hierarchies, LSP breaks).
3. Type-switch conditionals instead of polymorphism (violates OCP).
4. Anemic domain model (all getters/setters, logic in "services") **or** the opposite extreme — judge per context.
5. `new`-ing concrete dependencies inside classes (DIP violation, untestable).
6. Fat interfaces forcing empty/unsupported method implementations (ISP).
7. Train-wreck chains coupling to deep internals (Demeter).
8. Pattern soup — applying GoF patterns where a plain method would do.

---

## Interview drill-down Q&A

1. **"Give a real SRP violation and the fix."** An `Invoice` that computes totals, renders PDF, persists, and emails — split into Invoice + Formatter + Repository + Mailer; each has one reason to change.
2. **"How does polymorphism enable Open/Closed?"** New behavior is a new subtype implementing an interface; existing call sites dispatch virtually and never change — extension without modification.
3. **"Why is Square extends Rectangle an LSP violation?"** Setting width/height independently breaks for Square (forces both equal), violating substitutability; model immutable Shapes instead.
4. **"Composition vs inheritance — when inheritance?"** Inheritance only for a genuine, substitutable is-a with shared behavior; otherwise compose and delegate — flexible, runtime-swappable, testable.
5. **"What is the Information Expert principle?"** Assign a responsibility to the class that holds the data needed (Order computes its own total).
6. **"How do you make code testable via DIP?"** Depend on interfaces, inject implementations via constructor; mock the interface in tests instead of hitting a real DB.
7. **"High cohesion vs low coupling — define and why both?"** Cohesion = a class does one related thing; coupling = inter-class dependency. High cohesion + low coupling → changes stay local and the design is comprehensible.
8. **"When is applying SOLID over-engineering?"** When you add abstraction for a variation that will never occur (a Strategy for a fixed rule) — speculative generality adds cost with no benefit; abstract for *likely* change only.
9. **"Aggregation vs composition in UML?"** Both are has-a; composition = the part's lifecycle is owned by the whole (Room dies with House); aggregation = shared, independent lifecycle (Player outlives Team).
10. **"Why immutability?"** Thread-safe by construction, easier reasoning, no aliasing surprises, valid-by-construction value objects; downside is allocation/copy cost — usually worth it.
11. **"What's the Law of Demeter and a violation?"** Talk only to immediate collaborators; `a.getB().getC().do()` couples you to B and C internals — replace with a tell-don't-ask method on `a`.
12. **"How do you find the classes in a prompt?"** Extract nouns → candidate entities; verbs → behaviors; then assign responsibilities via GRASP (Information Expert/Creator) and define relationships + multiplicities.

---

## Practice exercises

1. Refactor a god-class `OrderProcessor` (validates, prices, taxes, persists, emails, logs) into SOLID-compliant classes. Draw the class diagram and name the principle each split satisfies.
2. Find and fix an LSP violation in a `Bird`/`Penguin`/`Ostrich` (can't fly) hierarchy. Show the corrected model.
3. Model a coffee shop ordering domain (drinks, sizes, add-ons, pricing) using composition + a strategy for pricing. Draw class + one sequence diagram.
4. Take the prompt "design a notification preferences system" and produce only the entity list, responsibilities (via GRASP), interfaces, and a class diagram — no full code.
5. Identify three Demeter violations in a codebase snippet (provided by your study partner) and rewrite them tell-don't-ask.

---

## Further reading

- *Clean Code* & *Agile Software Development (Principles, Patterns, Practices)*, Robert C. Martin — SOLID origin.
- *Effective Java*, Joshua Bloch — immutability, interfaces, composition over inheritance, builders.
- *Refactoring*, Martin Fowler — code smells & the refactorings that fix them.
- Craig Larman, *Applying UML and Patterns* — GRASP, responsibility-driven design, UML.
- Sandi Metz — "The Wrong Abstraction," *Practical Object-Oriented Design*.
- *Head First Design Patterns* — Ch. 1 (composition, program-to-interface) sets up Class 12–13.

---

## Graded Interview Exercise Addendum

Use after the practice exercises. This module is **OOP/LLD**, not system design — skip back-of-envelope capacity math unless the prompt explicitly asks for scale.

### Timed exercise (30–45 min)

**Prompt:** Design a `NotificationService` that sends email/SMS/push. Draw a UML class diagram, then hunt for SOLID violations in a provided "god class" version.

### Expected artifacts

- Class diagram with entities, interfaces, and dependency direction (arrows point *toward* abstractions).
- Responsibility table: which class owns which invariant.
- SOLID violation list: name the principle broken, the smell, and the refactor (extract interface, split class, inject dependency).
- One before/after snippet showing composition over inheritance or DIP in action.

### Passing criteria

- Diagram is concrete (named classes, not boxes labeled "Service Layer").
- At least three SOLID violations identified with fixes, not just "violates SRP."
- Can explain why `NotificationSender` should not depend on `TwilioClient` directly.

### Strong-hire criteria

- Names GRASP (Information Expert, Low Coupling) alongside SOLID.
- Proposes a test seam (mock channel via interface) without a DI framework lecture.
- Defends one deliberate trade-off (e.g., one `ChannelFactory` vs per-channel builders).

### Red flags

- Jumps to microservices, Kafka, or Redis before modeling objects.
- Uses UML notation incorrectly (aggregation vs composition confusion).
- Lists SOLID letters without tying each to a specific line of code.
