# Rapid-Fire Q&A — OOP, SOLID, Clean Code, GRASP, UML & the LLD Method
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff (L6/L7) LLD flashcard bank. 100% interview-focused. Skim aggressively; the edge cases are where senior signal lives.

## OOP Pillars

**Q [must]:** Name the four OOP pillars in one breath and the *purpose* of each.
**A:** Encapsulation (hide state behind behavior), Abstraction (model the essential, drop the rest), Inheritance (reuse via "is-a"), Polymorphism (one interface, many runtime behaviors). Purpose: manage complexity by bounding what each part must know.

**Q [must]:** Encapsulation vs information hiding — same thing?
**A:** No. Encapsulation bundles data + behavior into one unit; information hiding restricts *access* to internals. You can encapsulate poorly (public fields with getters/setters everywhere) and still leak abstraction.

**Q [must]:** Why is "getters/setters on every field" a violation of encapsulation?
**A:** It exposes the internal representation and pushes invariant-checking onto callers, turning the object into a data bag. Real encapsulation exposes *operations* (`account.withdraw(amt)`), not raw state.

**Q [must]:** Abstraction vs encapsulation in one line each.
**A:** Abstraction = design decision about *what to expose* (the contract). Encapsulation = mechanism that *enforces* it (access control + bundling).

**Q [must]:** What are the two distinct meanings of "polymorphism" in OOP interviews?
**A:** Subtype/runtime polymorphism (virtual dispatch via inheritance/interfaces) and parametric polymorphism (generics/templates). Ad-hoc polymorphism (overloading) is a weaker third.

**Q [must]:** Static vs dynamic dispatch — which does method overriding use?
**A:** Overriding uses dynamic (runtime) dispatch via a vtable; overloading is resolved statically at compile time by argument types.

**Q [must]:** Why prefer programming to an interface over a concrete class?
**A:** It decouples callers from implementation, enabling substitution, mocking, and future variation without recompiling/rewriting callers. This is the lever behind DIP and most testability.

**Q [must]:** What's the cost of inheritance that juniors miss?
**A:** It creates the tightest coupling in OOP — the subclass depends on the superclass's *implementation details*, not just its interface (fragile base class problem). Changes to the base ripple unpredictably.

## Inheritance vs Composition

**Q [must]:** State the default rule and the one-line justification.
**A:** "Favor composition over inheritance." Composition couples to an interface and can change at runtime; inheritance couples to implementation and is fixed at compile time.

**Q [must]:** When *is* inheritance the right call?
**A:** True "is-a" with a stable base, genuine LSP substitutability, and a desire for polymorphic dispatch — e.g., `Shape` → `Circle`/`Square`. If you're reaching for it just to reuse code, that's the wrong reason.

**Q [must]:** The classic "inheritance for reuse" trap?
**A:** Subclassing `ArrayList` to make a `Stack` — you inherit `add(index)`, `remove(0)`, etc., breaking the stack abstraction. Compose (`Stack` *has-a* list) and expose only `push`/`pop`.

**Q [must]:** Diamond problem — what is it and how do modern languages handle it?
**A:** Multiple inheritance where two parents share a grandparent, creating ambiguity in which inherited member wins. Java/C# forbid multiple class inheritance (interfaces + default methods with explicit resolution); C++ uses virtual inheritance.

**Q [must]:** What is the "fragile base class" problem?
**A:** Modifying a base class (even adding a method) can silently break subclasses that override or self-call methods. The base and derived are coupled through non-public behavioral contracts.

**Q [must]:** Composition + delegation vs inheritance for the Decorator pattern — why composition wins.
**A:** Decorator wraps an object and forwards calls, adding behavior per-instance at runtime; inheritance would require a class per combination (combinatorial explosion).

## SOLID — Single Responsibility (SRP)

**Q [must]:** State SRP precisely (not "do one thing").
**A:** A class should have one reason to change — i.e., it should be responsible to a single *actor/stakeholder*. Cohesion of responsibility, not count of methods.

**Q [must]:** Give a concrete SRP violation.
**A:** `Employee` with `calculatePay()` (CFO's rules), `reportHours()` (COO's rules), `save()` (DBA's schema). Three actors → three reasons to change packed into one class.

**Q [must]:** SRP fix for that `Employee`.
**A:** Split into `PayCalculator`, `HourReporter`, `EmployeeRepository`, each owned by one actor; `Employee` becomes the shared data/domain entity they operate on.

**Q [must]:** SRP failure mode if applied too literally?
**A:** Class explosion — one-method classes with no cohesion, scattering logic and increasing coupling. "Reason to change" means *actor*, not *line of code*.

## SOLID — Open/Closed (OCP)

**Q [must]:** State OCP and the mechanism that achieves it.
**A:** Open for extension, closed for modification: add behavior without editing existing code. Achieved via polymorphism — depend on an abstraction, add new implementations.

**Q [must]:** Canonical OCP smell?
**A:** A growing `switch`/`if-else` on a type code (`if (shape.type == CIRCLE) ...`). Every new type forces editing the same method. Replace with a `Shape.area()` virtual method per subclass.

**Q [must]:** Is every switch statement an OCP violation?
**A:** No. OCP applies where the variation axis is *expected to grow*. A switch over a fixed, closed set (e.g., days of week) is fine — abstracting it is over-engineering.

**Q [must]:** The hidden cost of OCP via inheritance hierarchies?
**A:** It makes adding *types* cheap but adding *operations* expensive (the Expression Problem). If operations vary more than types, a Visitor or data-oriented switch may be better.

## SOLID — Liskov Substitution (LSP)

**Q [must]:** State LSP formally.
**A:** If S is a subtype of T, objects of T may be replaced with objects of S without altering correctness. Subtypes must honor the supertype's *behavioral* contract, not just its signature.

**Q [must]:** The textbook LSP violation.
**A:** `Square extends Rectangle`: `setWidth` must also change height to stay square, breaking any client that assumes `setWidth` leaves height untouched. The is-a relationship doesn't hold behaviorally.

**Q [must]:** LSP's three contract rules (preconditions/postconditions/invariants)?
**A:** A subtype may *weaken* preconditions (accept more), *strengthen* postconditions (promise more), and must *preserve* invariants. Doing the reverse breaks substitutability.

**Q [must]:** What is the "history constraint" in LSP?
**A:** A subtype must not allow state changes the base type forbids — e.g., a mutable subtype of an immutable base lets clients observe state mutating, violating the base's contract.

**Q [must]:** Throwing `UnsupportedOperationException` from an override — LSP issue?
**A:** Yes. `ReadOnlyList.add()` that throws violates LSP because callers of `List.add()` expect it to work. The fix is interface segregation: `ReadOnlyList` shouldn't expose `add`.

**Q [must]:** Penguin/Bird LSP problem and fix.
**A:** `Penguin extends Bird` with `fly()` breaks if `fly` is in `Bird`. Fix: move `fly` to a `Flyable`/`FlyingBird` abstraction; not all birds are flyable.

**Q [must]:** How do covariance/contravariance relate to LSP for method params/returns?
**A:** Return types may be covariant (narrower), parameter types should be contravariant (wider) to preserve substitutability. Most languages only allow covariant returns.

## SOLID — Interface Segregation (ISP)

**Q [must]:** State ISP.
**A:** No client should be forced to depend on methods it does not use. Prefer many small, role-specific interfaces over one fat interface.

**Q [must]:** Classic ISP violation.
**A:** A `Worker` interface with `work()` and `eat()`; a `RobotWorker` is forced to implement `eat()` with a no-op or exception. Split into `Workable` and `Eatable`.

**Q [must]:** Why is a fat interface bad even if a class can implement all of it?
**A:** Clients recompile/break when *unrelated* methods change, and the interface lies about what callers actually need. Fat interfaces also encourage God objects.

**Q [must]:** ISP relationship to LSP?
**A:** Fat interfaces often force LSP violations (no-op/throwing methods). Segregating interfaces removes the need to fake unsupported operations.

## SOLID — Dependency Inversion (DIP)

**Q [must]:** State both clauses of DIP.
**A:** (1) High-level modules shouldn't depend on low-level modules; both depend on abstractions. (2) Abstractions shouldn't depend on details; details depend on abstractions.

**Q [must]:** DIP vs Dependency Injection — same thing?
**A:** No. DIP is the *principle* (depend on abstractions). DI is a *technique/mechanism* (pass dependencies in via constructor/setter) that helps achieve it. IoC containers automate DI.

**Q [must]:** Who should *own* the abstraction in DIP — high or low level?
**A:** The high-level/policy layer owns the interface; the low-level detail implements it. This inverts the source-code dependency to point against the flow of control.

**Q [must]:** Concrete DIP example.
**A:** `OrderService` depends on a `PaymentGateway` interface (defined in the domain), and `StripeGateway` implements it. Swapping payment providers never touches `OrderService`.

**Q [must]:** Does `new` inside a class always violate DIP?
**A:** No — constructing value objects, DTOs, or stable library types is fine. DIP targets *volatile* concrete dependencies (DB clients, external services), not every instantiation.

## SOLID — Edge Cases & Judgment

**Q [curveball]:** When is applying SOLID over-engineering?
**A:** When abstractions are added for variation that never materializes (speculative generality / YAGNI), in small/throwaway code, or when indirection obscures simple logic. Premature DIP behind interfaces with one impl is a common L5 mistake.

**Q [curveball]:** How do you signal Staff-level judgment when asked "should we apply OCP here?"
**A:** Tie it to a concrete change axis: "Payment methods are added quarterly, so I'll make that extensible; tax rules are stable for our jurisdiction, so I'll inline them." Principle applied where churn lives.

**Q [curveball]:** SRP vs DRY tension — when do they conflict?
**A:** Aggressively DRYing code from two *different actors* couples them, violating SRP; a later change for one actor breaks the other. Prefer duplication over the wrong shared abstraction.

**Q [curveball]:** Can two SOLID principles conflict?
**A:** Yes. DIP/OCP add interfaces and indirection that can fight KISS/YAGNI and SRP-driven simplicity. Senior engineers resolve by asking which forces of change are real.

## GRASP

**Q [must]:** What does GRASP stand for and what problem does it solve?
**A:** General Responsibility Assignment Software Patterns — principles for deciding *which class gets which responsibility* during OO design (the step before/around SOLID).

**Q [must]:** Information Expert — state it.
**A:** Assign a responsibility to the class that has the information needed to fulfill it. E.g., `Order` computes its own total because it holds the line items.

**Q [must]:** Creator — when should class A create instances of B?
**A:** When A aggregates/contains B, closely uses B, or has the initializing data for B. E.g., `Order` creates `OrderLine`.

**Q [must]:** Controller — what is it and what's the anti-pattern?
**A:** A non-UI object that receives system events and coordinates use cases. Anti-pattern: a bloated controller doing all the work (becomes a God object) instead of delegating.

**Q [must]:** Low Coupling and High Cohesion — GRASP's evaluative principles.
**A:** Assign responsibilities to minimize inter-class dependencies (low coupling) and keep each class's responsibilities focused and related (high cohesion). They're tradeoff lenses, not patterns.

**Q [must]:** Polymorphism (GRASP) vs a switch on type?
**A:** When behavior varies by type, assign it via polymorphic methods on the type instead of conditional logic — same insight as OCP, framed as responsibility assignment.

**Q [must]:** Pure Fabrication — what and why?
**A:** A made-up class that doesn't represent a domain concept, created to preserve cohesion/low coupling (e.g., a `Repository` for persistence). Keeps domain objects clean of infrastructure.

**Q [must]:** Indirection — what does it buy you?
**A:** Introduce an intermediary to decouple two components (e.g., an adapter/mediator), so they don't reference each other directly. Trades a hop for flexibility.

**Q [must]:** Protected Variations — the "umbrella" GRASP principle.
**A:** Identify points of predicted instability and wrap them behind a stable interface. It generalizes OCP, DIP, polymorphism, and indirection.

## Coupling & Cohesion

**Q [must]:** Define coupling and cohesion crisply.
**A:** Coupling = degree of interdependence *between* modules (want low). Cohesion = degree to which a module's elements belong together *within* (want high).

**Q [must]:** Worst-to-best forms of coupling?
**A:** Content (reaching into internals) > Common (shared global state) > Control (passing flags that dictate logic) > Stamp (passing whole struct, using part) > Data (passing only needed params). Lower in the list = looser.

**Q [must]:** Best-to-worst forms of cohesion?
**A:** Functional (one well-defined task) > Sequential > Communicational > Procedural > Temporal > Logical > Coincidental (random grouping). Functional is the goal.

**Q [must]:** A "control coupling" code smell?
**A:** `render(true)` / `process(mode=2)` — a boolean/flag param that switches the callee's behavior. Split into two methods or pass a strategy.

**Q [must]:** Why do low coupling and high cohesion travel together?
**A:** Cohesive modules have clear single purposes, so they need fewer external dependencies. Scattered responsibilities force cross-module chatter, raising coupling.

**Q [must]:** Afferent vs efferent coupling?
**A:** Afferent (Ca) = number of classes that depend *on* this one (incoming). Efferent (Ce) = number this one depends *on* (outgoing). Instability I = Ce/(Ca+Ce).

**Q [must]:** Stable Dependencies Principle in one line?
**A:** Depend in the direction of stability — modules should depend on things less likely to change than themselves.

## Law of Demeter

**Q [must]:** State the Law of Demeter.
**A:** A method should only call methods of: itself, its parameters, objects it creates, and its direct component objects — "talk to friends, not strangers."

**Q [must]:** The "train wreck" that violates LoD.
**A:** `order.getCustomer().getAddress().getCountry().getCode()` — each `.` traverses an object you shouldn't know about, coupling you to the whole graph. Tell, don't ask: `order.getShippingCountryCode()`.

**Q [must]:** Does LoD ban all method chaining?
**A:** No. Fluent/builder chains returning the *same* object (`builder.a().b().c()`) are fine. LoD targets chains that navigate *across distinct objects'* internals.

**Q [must]:** LoD relationship to encapsulation?
**A:** Violating LoD leaks structural knowledge of collaborators, breaking encapsulation; refactoring to "ask the friend to do it" restores it. It enforces "Tell, Don't Ask."

**Q [must]:** A downside of strictly following LoD?
**A:** It can create many wrapper/forwarding methods ("Demeter bloat") on the intermediate objects. Apply pragmatically; data structures (DTOs) are exempt.

## Value Objects, Immutability & Domain Modeling

**Q [must]:** What is a value object?
**A:** An object defined by its attributes, not identity — two are equal if their values are equal (e.g., `Money`, `DateRange`, `Coordinate`). Usually immutable.

**Q [must]:** Value object vs entity?
**A:** An entity has identity and a lifecycle (`User` with an ID, equal by ID even if attributes change); a value object has no identity and is equal by value.

**Q [must]:** Why make value objects immutable?
**A:** Thread safety, free aliasing/sharing, safe use as map keys, no defensive copying, and elimination of a whole class of aliasing bugs. Mutation produces a *new* instance.

**Q [must]:** What two methods must you override for value-object equality (Java)?
**A:** `equals()` and `hashCode()` consistently. Java `record` (or Kotlin/Scala data classes, Lombok `@Value`) generate these plus immutability.

**Q [must]:** Defensive copying — when and why?
**A:** When a constructor/getter accepts or returns a mutable reference (array, `Date`, collection), copy it so callers can't mutate internal state. Immutability removes the need entirely.

**Q [must]:** Anemic domain model — define and why it's an anti-pattern.
**A:** Domain objects holding only data (getters/setters) with all behavior in service classes. It's procedural code masquerading as OO; logic and data drift apart, scattering invariants and inviting duplication.

**Q [must]:** Rich domain model — the contrast.
**A:** Domain objects own the behavior that operates on their data (`account.withdraw()` enforcing its own balance invariant). Behavior lives with state — true encapsulation.

**Q [must]:** When is an anemic model actually *acceptable*?
**A:** Thin CRUD apps, DTOs at API boundaries, and simple data-pipeline stages where there are no real domain invariants. Forcing rich behavior there is over-engineering.

**Q [must]:** Primitive Obsession — what and the fix?
**A:** Modeling concepts with raw primitives (`String email`, `double amount`) instead of types. Fix with value objects (`Email`, `Money`) that centralize validation and prevent mixing units.

## UML — Class & Relationship Notation

**Q [must]:** Three compartments of a UML class box?
**A:** Name (top), attributes (middle), operations/methods (bottom). Visibility: `+` public, `-` private, `#` protected, `~` package.

**Q [must]:** Association vs Dependency arrows?
**A:** Association = a structural, persistent link (solid line), often a field. Dependency = a transient "uses" relationship (dashed arrow), e.g., a parameter or local variable.

**Q [must]:** Aggregation vs Composition — symbol and semantics.
**A:** Aggregation = hollow diamond, "has-a" with independent lifecycle (a `Team` and its `Players` outlive each other). Composition = filled diamond, owned part whose lifecycle is bound (a `House` and its `Rooms`).

**Q [must]:** How do you draw generalization (inheritance) vs realization (interface impl)?
**A:** Generalization = solid line, hollow triangle arrowhead, pointing to the parent. Realization = dashed line, hollow triangle, pointing to the interface.

**Q [must]:** Where does the diamond go — on the whole or the part?
**A:** On the *whole* (container) end. The line runs from the whole to the part with the diamond at the whole.

**Q [must]:** What does multiplicity `1..*` vs `0..1` mean on an association end?
**A:** `1..*` = one to many (at least one). `0..1` = optional, at most one. `*` = zero or more.

**Q [must]:** Composition vs aggregation in code — how do they differ?
**A:** Composition: the whole *creates and owns* the part (`new Room()` inside `House`), part dies with whole. Aggregation: the part is *passed in* and shared (`Team(List<Player>)`), independent lifecycle.

**Q [must]:** Which UML diagram for "objects collaborating over time in a use case"?
**A:** Sequence diagram (or communication diagram) — shows messages/ordering between lifelines. Use it in LLD to demo a key flow like "place order."

**Q [must]:** State diagram — when to reach for it in LLD?
**A:** When an object has rich lifecycle states with transitions (an `Order`: created → paid → shipped → delivered/cancelled). Signals you may need the State pattern.

**Q [must]:** Activity diagram vs sequence diagram?
**A:** Activity = workflow/control flow (like a flowchart with forks/joins, parallelism). Sequence = inter-object message exchange ordered in time.

## Clean Code

**Q [must]:** What makes a good function name?
**A:** It states intent and is searchable; functions are verbs/verb-phrases (`isEligible`, `calculateTotal`), classes are nouns. No mental mapping ("d" for days).

**Q [must]:** Ideal function size and argument count (Clean Code guidance)?
**A:** Small — does one thing at one level of abstraction. Zero args ideal; >3 args is a smell (group into an object). Avoid boolean flag args (signals two functions).

**Q [must]:** "One level of abstraction per function" — what does it mean?
**A:** Don't mix high-level policy and low-level detail in the same function (`getHtml()` shouldn't also do byte-buffer manipulation). Each function reads as a paragraph at one altitude.

**Q [must]:** Comments — what's the Clean Code stance?
**A:** Comments are a "necessary evil" compensating for failure to express in code. Prefer self-documenting names; reserve comments for *why* (intent, warnings, legal), not *what*.

**Q [must]:** Command-Query Separation (CQS)?
**A:** A method should either *do* something (command, changes state, returns void) or *answer* something (query, returns value, no side effects) — never both. `if (set("x", v))` is confusing.

**Q [must]:** Tell, Don't Ask — restate as a refactor.
**A:** Instead of querying an object's state and acting on it externally, tell the object to perform the action. Moves behavior to where the data lives (rich model).

**Q [must]:** What is the Boy Scout Rule?
**A:** Leave the code cleaner than you found it — small continuous refactors prevent rot. Senior signal: scoped, safe cleanups, not big-bang rewrites.

**Q [must]:** DRY vs WET vs the danger of over-DRYing?
**A:** DRY = single source of truth for each piece of knowledge. Over-DRYing couples unrelated code via a false abstraction; Sandi Metz: "duplication is far cheaper than the wrong abstraction."

**Q [must]:** Wrong abstraction vs duplication — how do you decide?
**A:** If two code paths are identical *by coincidence* (different reasons to change), keep them separate. Unify only when they represent the *same* concept/knowledge. Wait for the third occurrence (Rule of Three).

**Q [must]:** Magic numbers — why bad, what's the fix?
**A:** Unexplained literals (`* 86400`) hide intent and duplicate knowledge. Replace with named constants (`SECONDS_PER_DAY`) or value objects.

**Q [must]:** KISS, YAGNI, and speculative generality — distinguish.
**A:** KISS = prefer the simplest design that works. YAGNI = don't build for requirements you don't have. Speculative generality = the anti-pattern of abstractions added "just in case."

**Q [must]:** What is a "code smell" and name five?
**A:** A surface symptom of deeper design trouble. Examples: long method, large class (God object), feature envy, shotgun surgery, data clumps, primitive obsession, divergent change.

**Q [must]:** Feature envy — define and fix.
**A:** A method that uses another object's data more than its own. Fix: move the method to the class that owns the data (restores cohesion, lowers coupling).

**Q [must]:** Shotgun surgery vs divergent change?
**A:** Shotgun surgery = one change forces edits across many classes (too little cohesion / scattered responsibility). Divergent change = one class changes for many different reasons (SRP violation). Opposite failure modes.

**Q [must]:** Data clump — what and why fix?
**A:** The same group of fields/params travels together everywhere (`startDate, endDate`). Fix by extracting a value object (`DateRange`) — they're a concept begging to be named.

## The LLD Interview Method

**Q [must]:** What's the first thing you do in an LLD interview before coding?
**A:** Clarify scope and requirements — functional and non-functional — and explicitly state assumptions and what's out of scope. Then agree on the core use cases to drive the design.

**Q [must]:** Outline the standard LLD interview flow.
**A:** (1) Clarify requirements, (2) identify core entities/nouns + key use cases, (3) define relationships & APIs, (4) draft class diagram, (5) apply patterns/SOLID where churn exists, (6) walk a flow, (7) discuss tradeoffs/extensions/concurrency.

**Q [must]:** Fast technique to find candidate classes?
**A:** Noun-verb analysis: nouns in requirements → candidate classes/attributes; verbs → methods/responsibilities. Then prune with GRASP (Information Expert, etc.).

**Q [must]:** How do you decide what to *not* model?
**A:** Drive from the agreed use cases — model only what those flows touch. Abstraction is deciding what to ignore; mention extension points instead of building them.

**Q [must]:** How should you allocate time in a 45-min LLD round?
**A:** ~5 min clarify, ~10 min entities/relationships, ~20 min core class design + one or two flows, ~10 min tradeoffs/extensions/concurrency. Keep coding the *core*, not every getter.

**Q [must]:** What's the single biggest LLD red flag interviewers watch for?
**A:** Jumping to code/patterns before clarifying requirements, or name-dropping patterns without justifying the variation axis they protect. Over-engineering reads as poor judgment.

**Q [must]:** How do you bring in design patterns without over-engineering?
**A:** Introduce a pattern only when a concrete requirement implies a variation point (e.g., "payment methods will grow → Strategy"). Say the pattern *and* the force it addresses.

**Q [must]:** How do you demonstrate extensibility without building everything?
**A:** Design seams (interfaces) at predicted change points and say "to add X, implement this interface — no existing code changes" (OCP/Protected Variations). Show the hook, not ten impls.

**Q [must]:** How do you handle concurrency in an LLD answer?
**A:** Identify shared mutable state, name the contention (e.g., seat double-booking), and pick a strategy: immutability, fine-grained locks, atomic/CAS, optimistic locking with version, or a single-writer queue. State the tradeoff.

**Q [must]:** When the interviewer adds a new requirement mid-design, what's the senior move?
**A:** Show that your seams absorb it: "this slots into the existing `Strategy`/`Repository` — only a new class, no edits." If it doesn't fit, openly refactor and explain why.

**Q [must]:** How do you present a class without drowning in detail?
**A:** Show class name, key fields, and public method signatures (the contract); defer trivial getters/setters and bodies. The interface is the design; bodies are implementation.

**Q [must]:** What separates an L5 from an L6/L7 LLD answer?
**A:** L5 produces a correct, pattern-applied design. L6/L7 articulates *tradeoffs and judgment* — why this abstraction, where it's deliberately simple, failure modes, evolution path, and the cost of each choice.

**Q [must]:** A clean way to validate your design before time runs out?
**A:** Trace a primary use case end-to-end through your objects (a mini sequence walk), confirming each responsibility lands on the right class (Information Expert) and no object knows too much (LoD).

**Q [must]:** How do you talk about persistence in LLD without derailing?
**A:** Hide it behind a `Repository` interface (Pure Fabrication + DIP) so the domain stays storage-agnostic; mention the concrete store as a swappable detail, not the centerpiece.

**Q [must]:** How do you justify *not* using a pattern?
**A:** "The set is fixed and small, so a switch is clearer than a Strategy here; adding indirection would cost readability for no real flexibility." Restraint is senior signal.

## Cross-Cutting Edge Cases

**Q [curveball]:** A subclass overrides a method to do *less* (no-op) — which principle and why bad?
**A:** LSP (and often ISP). Clients relying on the base behavior silently get nothing; the type lies about its capabilities. Fix via interface segregation so the type only promises what it delivers.

**Q [curveball]:** You see one interface with a single implementation injected everywhere — smell?
**A:** Possible speculative generality / "interface-itis." Justified only if a second impl, test double, or boundary isolation is genuinely needed; otherwise it's indirection tax.

**Q [curveball]:** A `Manager` class with 30 methods touching everything — diagnose.
**A:** God object: SRP violation + low cohesion + high coupling. Decompose by actor/responsibility (Information Expert) and push behavior to the data-owning classes.

**Q [curveball]:** When does inheritance beat composition in an interview answer?
**A:** When you need genuine polymorphic substitution over a stable, shallow hierarchy and the subtype truly is-a base with no contract violations — and you say *why* it's safe (LSP holds).

**Q [curveball]:** "Should this be a value object or an entity?" — your deciding question.
**A:** "Do we care *which one* it is, or only *what* it is?" Identity and lifecycle → entity; interchangeable by value → value object. `Money` is a value; `BankAccount` is an entity.

**Q [curveball]:** How do you reconcile rich domain model with a `Repository`/service layer?
**A:** Entities own invariants and behavior; repositories handle persistence (Pure Fabrication); thin application services orchestrate use cases across aggregates. Behavior stays in the domain, not the service.

**Q [curveball]:** Composition-based reuse can also be abused — how?
**A:** Over-delegation: dozens of forwarding methods and deep wrapper chains add LoD-style noise and indirection. Sometimes a small, well-justified inheritance or a richer interface is cleaner.

**Q [curveball]:** Final gut-check question before declaring an LLD design "done"?
**A:** "If requirement X changes, how many classes do I edit, and does each class still have one reason to change?" Low blast radius + clear ownership = a design that will survive review.
