# Rapid-Fire Q&A — Behavioral Design Patterns (FAANG Principal/Staff LLD)
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

Flashcard bank. Cover the answer, recall it, flip. Confusable pairs are flagged. Above standard interview level — assume the obvious is known and push on trade-offs.

---

## Foundations & Classification

**Q [must]:** What problem space do behavioral patterns address, versus creational and structural?
**A:** Behavioral patterns deal with algorithms, responsibility assignment, and communication between objects. Creational handle *how objects are made*; structural handle *how objects are composed*; behavioral handle *how objects interact and distribute work*.

**Q [must]:** Which behavioral patterns are fundamentally about "swap the algorithm" versus "swap the workflow"?
**A:** Strategy and State swap a whole pluggable algorithm/behavior object; Template Method swaps only the variable *steps* of a fixed workflow skeleton via subclass hooks.

**Q [must]:** Which behavioral patterns are class-based (use inheritance) versus object-based (use composition)?
**A:** Template Method and Interpreter are inheritance-based; Strategy, State, Observer, Command, Mediator, CoR, Visitor, Iterator, Memento are composition/delegation-based. Composition-based ones are runtime-swappable.

**Q [must]:** Why do principal-level reviewers prefer composition-based behavioral patterns over inheritance-based ones?
**A:** Composition allows runtime reconfiguration, avoids the fragile-base-class problem, sidesteps inheritance's single-parent limit, and keeps behaviors independently testable and substitutable.

**Q [must]:** What single OO principle underlies Strategy, State, Command, and Observer?
**A:** "Program to an interface, not an implementation" plus "encapsulate what varies" — each isolates a varying concern (algorithm, state-behavior, request, change-notification) behind an interface so it can vary independently.

---

## Strategy

**Q [must]:** One-sentence definition of Strategy?
**A:** Define a family of interchangeable algorithms behind a common interface and let the client select/swap which one the context uses at runtime.

**Q [must]:** What is the canonical "code smell" that signals you should refactor to Strategy?
**A:** A large conditional (`if/else` or `switch`) selecting between behavioral variants of the same operation — e.g., choosing a payment method, sort comparator, or compression algorithm.

**Q [must]:** Who selects the Strategy, and why does that matter?
**A:** The client (or context configurer) selects it; the context is unaware of the concrete algorithm. This is the defining contrast with State, where the *objects themselves* drive transitions.

**Q [must]:** How do you avoid a class explosion when strategies are stateless?
**A:** Make them stateless singletons / flyweights or pass them as lambdas/function objects — in modern languages a Strategy interface with one method is just a functional interface (`Comparator`, `Function`).

**Q [must]:** Is Strategy still a "pattern" when you just pass a lambda?
**A:** Conceptually yes — a lambda/first-class function is the degenerate form of Strategy. The GoF class hierarchy is only needed when strategies carry state or need multiple methods.

**Q [must]:** How does the Strategy context pass data to the strategy — push or pull?
**A:** Either: push (context passes needed params to the strategy method) or pull (strategy holds a reference back to context and queries it). Push keeps strategies decoupled; pull suits strategies needing rich context.

**Q [must]:** Give a real Strategy example beyond payments/sorting.
**A:** Pricing engines (per-customer-tier discount rules), routing (shortest vs fastest vs cheapest path), ret/ backoff policies (fixed, exponential, jitter), and serialization format selection.

---

## State

**Q [must]:** One-sentence definition of State?
**A:** Allow an object to alter its behavior when its internal state changes, by delegating to a state object, so the object *appears to change class*.

**Q [must]:** Structurally, why are State and Strategy "twins"?
**A:** Both have a context delegating to a polymorphic behavior object behind an interface — identical UML. They differ entirely in *intent and who controls transitions*.

**Q [must]:** **Strategy vs State** — the crisp distinction?
**A:** Strategy's objects are independent and unaware of each other, chosen externally and usually fixed for a context's lifetime; State's objects know about each other and *trigger transitions* between themselves, changing over the context's lifetime.

**Q [must]:** In State, where should the transition logic live — context or state objects?
**A:** Either, but a common principal-level choice is to put transitions inside the concrete states (each state knows its valid successors), keeping the context thin. Centralizing transitions in the context is the alternative when you want one authoritative transition table.

**Q [must]:** Trade-off of putting transitions inside state objects?
**A:** It decentralizes the state machine, making each state self-contained but creating compile-time dependencies between concrete states and scattering the overall machine — hard to see the whole graph at a glance.

**Q [must]:** **When State vs a simple status enum + switch?**
**A:** Use a status enum when behavior per status is trivial and transitions are few/stable. Use State when each status has substantial distinct behavior across many operations, transitions are complex, or you want to forbid invalid operations per state via the type system.

**Q [must]:** What's the maintenance argument for State over enum-switch?
**A:** Adding a new state with enum-switch forces editing every switch across the codebase (shotgun surgery); with State you add one class implementing the interface. The cost is more classes and a less-obvious global transition view.

**Q [must]:** Real State example a reviewer respects?
**A:** TCP connection (Listen/Established/Closed), order lifecycle (Created/Paid/Shipped/Delivered/Cancelled) where each state permits/forbids different operations, document workflow (Draft/Review/Published), or a vending machine.

**Q [must]:** How does State enforce invalid-operation rejection cleanly?
**A:** Each state implements the full interface; illegal operations in a given state throw or are no-ops in that state's class, so the context never needs guard conditions.

**Q [must]:** Can State objects be shared/flyweighted?
**A:** Yes, if they're stateless (behavior only, no instance data) — share singletons. If a state holds context-specific data, it must be per-context.

---

## Strategy vs Template Method

**Q [must]:** **Strategy vs Template Method** — core difference?
**A:** Both vary parts of an algorithm. Template Method varies *steps* via subclass inheritance at compile time (the skeleton is fixed in the base class); Strategy varies the *whole algorithm* via composition/delegation at runtime.

**Q [must]:** Which gives finer-grained variation, and which gives runtime swapping?
**A:** Template Method gives finer granularity (override individual steps, reuse the rest); Strategy gives runtime swapping and avoids inheritance. They're often combined: a template method whose steps are Strategy objects.

**Q [must]:** When is Template Method the *wrong* choice?
**A:** When you need to change behavior at runtime, when you'd need multiple independent axes of variation (inheritance is single-axis), or when subclasses would only override and break the skeleton's invariants.

---

## Strategy vs Command

**Q [must]:** **Strategy vs Command** — the key distinction?
**A:** Strategy answers "*how* to do one thing" (interchangeable algorithm, usually invoked immediately and stateless); Command answers "*what* to do" — it reifies a request as an object to be queued, logged, undone, or executed later, bundling receiver + action + params.

**Q [must]:** Which one typically supports undo, queuing, and logging?
**A:** Command — because it encapsulates a *complete invocation* (receiver, method, arguments) it can be stored and replayed/reversed. Strategy just encapsulates an algorithm and has no notion of a deferred or reversible action.

**Q [must]:** Can a Command hold a Strategy?
**A:** Yes — orthogonal axes. A Command might delegate its `execute()` to a chosen Strategy. Command = invocation envelope; Strategy = pluggable algorithm inside.

---

## Template Method

**Q [must]:** One-sentence definition of Template Method?
**A:** Define the skeleton of an algorithm in a base method, deferring certain steps to subclasses, so subclasses redefine steps without changing the algorithm's structure.

**Q [must]:** What is a "hook" in Template Method?
**A:** An optional step with a default (often empty) implementation that subclasses *may* override, versus an abstract step they *must* implement. Hooks let subclasses inject behavior at defined extension points.

**Q [must]:** What design principle does Template Method embody?
**A:** The Hollywood Principle — "Don't call us, we'll call you." The base class controls flow and calls down into subclass steps, inverting the usual control direction.

**Q [must]:** How do you keep Template Method from being abused?
**A:** Make the template method `final` (non-overridable), make step methods `protected`, and minimize the number of abstract steps. Too many hooks signals you should have used Strategy/composition instead.

**Q [must]:** Template Method's main liability at scale?
**A:** Inheritance coupling — subclasses are bound to the base class structure; changing the skeleton can break all subclasses (fragile base class), and you can't vary two dimensions independently.

---

## Observer

**Q [must]:** One-sentence definition of Observer?
**A:** Define a one-to-many dependency so that when a subject changes state, all registered observers are notified and updated automatically.

**Q [must]:** Push vs pull model in Observer — trade-off?
**A:** Push sends the changed data in the notification (less coupling to subject internals for the call, but subject guesses what observers need); pull sends only "something changed" and observers query the subject (more flexible, but couples observers to subject's interface and risks extra calls).

**Q [must]:** What are the classic failure modes of naive Observer?
**A:** Lapsed-listener memory leak (observers never unregister), notification storms / cascading updates, unspecified notification order dependencies, and re-entrancy bugs when an observer mutates the subject during notification.

**Q [must]:** How do you prevent the lapsed-listener leak?
**A:** Use weak references for observers, or enforce explicit lifecycle unsubscription (RAII/`try-finally`/disposable subscription handles). Returning an unsubscribe token from `subscribe()` is the modern idiom.

**Q [must]:** How does Observer relate to pub/sub and event buses?
**A:** Pub/sub is Observer with an intermediary (broker/channel) decoupling subject and observer so they don't reference each other and may differ in topic/time. Raw Observer has the subject directly holding observer references.

**Q [must]:** Is the Observer notification synchronous or asynchronous?
**A:** GoF Observer is synchronous and in-process (same thread, blocking). Asynchronous delivery, buffering, and cross-process fan-out are event-driven extensions, not the base pattern.

**Q [must]:** Thread-safety concern with Observer's observer list?
**A:** Concurrent registration/notification can throw or skip observers; copy the listener list before iterating (snapshot), or use a concurrent collection, so unsubscribes during notification don't corrupt iteration.

**Q [must]:** How do modern reactive libraries (RxJava, Reactive Streams) extend Observer?
**A:** They add composability (map/filter/merge), backpressure (consumer controls flow), and explicit completion/error signals — Observer plus stream algebra and flow control.

---

## Mediator

**Q [must]:** One-sentence definition of Mediator?
**A:** Encapsulate how a set of objects interact in a mediator object, so they refer to the mediator instead of each other, reducing the many-to-many coupling to many-to-one.

**Q [must]:** **Observer vs Mediator** — the principal-level distinction?
**A:** Observer broadcasts *one subject's* changes to many observers (one-to-many, unidirectional notification); Mediator coordinates *bidirectional, many-to-many* interactions among a set of colleagues, centralizing complex interaction logic. Mediator often *uses* Observer internally to talk to colleagues.

**Q [must]:** What smell pushes you toward Mediator?
**A:** A web of objects each holding references to many others ("spaghetti" object graph), where adding a participant means wiring it to several existing ones — classic in UI dialogs and air-traffic-control-style coordination.

**Q [must]:** Mediator's main risk?
**A:** The mediator becomes a god object — all interaction complexity migrates into it. You trade distributed coupling for a centralized complexity hotspot; mitigate by scoping mediators narrowly.

**Q [must]:** Mediator vs Facade — difference?
**A:** Facade offers a simplified one-way interface to a subsystem (clients call in, subsystem doesn't know the facade); Mediator enables multidirectional communication *between* colleagues that know and call the mediator. Facade is structural; Mediator is behavioral.

---

## Command

**Q [must]:** One-sentence definition of Command?
**A:** Encapsulate a request as an object — bundling the receiver, action, and parameters — so you can parameterize clients, queue/log requests, and support undo.

**Q [must]:** Name the participants in Command.
**A:** Command (interface with `execute()`), ConcreteCommand (binds receiver+action), Receiver (does the actual work), Invoker (triggers `execute()`), and Client (creates and configures commands).

**Q [must]:** Why decouple Invoker from Receiver via Command?
**A:** The invoker (button, menu, queue, scheduler) needs only `execute()`; it knows nothing of the receiver or how the work is done — enabling generic toolbars, undo stacks, job queues, and macro recording.

**Q [must]:** How does Command implement undo?
**A:** Each command stores enough state to reverse its effect and exposes `undo()`. The invoker keeps a history stack; undo pops and calls `undo()`, redo re-executes. (See undo section for Memento interplay.)

**Q [must]:** What is a MacroCommand / CompositeCommand?
**A:** A command containing a list of commands; its `execute()` runs each in order and `undo()` reverses them in inverse order — Command + Composite, enabling transactional grouping.

**Q [must]:** How does Command enable the "queue + worker" architecture?
**A:** Commands are serializable units of work placed on a queue; workers pull and `execute()` them. This is the conceptual basis of job/task queues and the actor message model.

**Q [must]:** Command vs simply passing a callback/function?
**A:** A callback is the minimal Command. You upgrade to a full Command object when you need state (params, receiver), undo, serialization for queuing/logging, or composition into macros.

---

## Undo: Command + Memento

**Q [must]:** **Two strategies for implementing undo, and when to use each?**
**A:** (1) Command with reverse-operation `undo()` — store the inverse action; ideal when operations have cheap, well-defined inverses. (2) Memento — snapshot state before the change and restore it; ideal when computing an inverse is hard or operations are coarse.

**Q [must]:** How do Command and Memento combine for robust undo?
**A:** The Command captures the *intent*; before executing it stores a Memento of the affected state. `undo()` restores from the Memento. This avoids per-command inverse logic — restore-from-snapshot reverses anything.

**Q [must]:** Trade-off: reverse-command undo vs memento-snapshot undo?
**A:** Reverse-command is memory-light but requires correct, possibly complex inverse logic per command; memento is simpler to get correct but can be memory-heavy (full/partial state copies). Choose by inverse-complexity vs state-size.

**Q [must]:** How do you bound memory in a memento-based undo history?
**A:** Cap history depth (ring buffer), store deltas/diffs instead of full snapshots, use copy-on-write/structural sharing for immutable state, or coalesce rapid edits into one memento.

**Q [must]:** One-sentence definition of Memento?
**A:** Capture and externalize an object's internal state — without violating encapsulation — so it can be restored later.

**Q [must]:** How does Memento preserve encapsulation?
**A:** The memento exposes a wide interface only to its originator (who can read all its fields to restore) and a narrow interface to the caretaker (who only stores/passes it opaquely, never inspecting internals).

**Q [must]:** Roles in Memento?
**A:** Originator (creates and restores from mementos), Memento (opaque state snapshot), Caretaker (holds mementos, e.g., the undo stack, but treats them as black boxes).

**Q [must]:** Memento gotcha with mutable/reference state?
**A:** A shallow snapshot can be silently mutated after capture. Deep-copy or snapshot immutable values; otherwise "restore" reflects later mutations and undo is broken.

---

## Chain of Responsibility

**Q [must]:** One-sentence definition of Chain of Responsibility?
**A:** Pass a request along a chain of handlers; each either handles it or forwards to the next, decoupling sender from the specific receiver.

**Q [must]:** What request-handling guarantees does CoR make?
**A:** None by default — a request may reach the end unhandled. You must decide whether the chain guarantees handling (default/terminal handler) or permits drop-through.

**Q [must]:** **CoR vs Decorator** — the crucial distinction?
**A:** Both build a linked pipeline of objects with the same interface. Decorator: *every* wrapper adds behavior and *always* delegates onward — all participate, augmenting one result. CoR: handlers are *alternatives* — one (or some) handle and the request may *stop* mid-chain; not all participate.

**Q [must]:** CoR vs Decorator — intent in one phrase each?
**A:** Decorator = "add layered responsibilities to one object's call"; CoR = "find the right handler among many for one request." Augmentation vs dispatch.

**Q [must]:** Real CoR examples a reviewer respects?
**A:** Middleware pipelines (auth → logging → rate-limit → handler), event bubbling in UIs, approval workflows (escalate by amount), exception handlers, and servlet/HTTP filter chains.

**Q [must]:** Subtlety: are middleware pipelines CoR or Decorator?
**A:** Hybrid. Each middleware can short-circuit (CoR: e.g., auth rejects) *or* wrap and continue (Decorator: e.g., add timing around `next()`). Modern middleware blends both — note this in interviews.

**Q [must]:** CoR liabilities?
**A:** Hard to debug (which handler ran?), no handling guarantee, potential performance cost from long chains, and ordering sensitivity (handler order is significant and implicit).

---

## Visitor

**Q [must]:** One-sentence definition of Visitor?
**A:** Represent an operation to be performed on elements of an object structure, letting you add new operations without modifying the element classes.

**Q [must]:** What problem does Visitor solve that plain polymorphism can't?
**A:** Adding a *new operation* across a fixed class hierarchy without touching every class. Visitor moves the operation into a separate visitor, so a new operation = a new visitor class.

**Q [must]:** What is double dispatch and why does Visitor need it?
**A:** Double dispatch selects a method based on *two* runtime types (element type and visitor type). The element's `accept(visitor)` calls `visitor.visit(this)`, so the concrete element type and concrete visitor type together pick the method.

**Q [must]:** Visitor's central trade-off (the "expression problem")?
**A:** Visitor makes adding *operations* easy but adding *new element types* hard (every visitor must add a `visit` method). Plain polymorphism is the reverse: easy to add types, hard to add operations. Choose by which axis changes more.

**Q [must]:** When is Visitor a poor fit?
**A:** When the element hierarchy changes frequently (each new element breaks every visitor), or when the structure is small/stable enough that switch-on-type or simple methods suffice. It also breaks element encapsulation by exposing internals to visitors.

**Q [must]:** Real Visitor example?
**A:** Compilers/ASTs (type-check, optimize, generate code as separate visitors over one node hierarchy), document object models (export to PDF/HTML), and static analysis passes.

---

## Iterator

**Q [must]:** One-sentence definition of Iterator?
**A:** Provide a way to access elements of an aggregate sequentially without exposing its underlying representation.

**Q [must]:** Internal vs external iterator — difference and trade-off?
**A:** External (active): client controls advancement (`hasNext`/`next`) — flexible, supports early stop and multiple simultaneous traversals. Internal (passive): the iterator drives and applies a callback (`forEach`) — simpler client code, less control.

**Q [must]:** What is fail-fast iteration?
**A:** The iterator detects structural modification of the collection during traversal (via a mod-count) and throws `ConcurrentModificationException` rather than yielding undefined behavior. Contrast with weakly-consistent/snapshot iterators.

**Q [must]:** How do lazy iterators/generators extend Iterator?
**A:** They compute elements on demand (`yield`), enabling infinite sequences and pipeline composition without materializing the whole collection — Iterator as a streaming abstraction.

**Q [must]:** Why is Iterator considered "structurally trivial but conceptually foundational"?
**A:** It's mostly language-builtin now (`for-each`, `IEnumerable`, generators), but it underpins streams, lazy evaluation, and the separation of traversal policy from data structure — principal candidates should discuss multiple concurrent traversals and traversal-order strategies.

---

## Interpreter

**Q [must]:** One-sentence definition of Interpreter?
**A:** Given a language, define a grammar representation and an interpreter that uses the representation to evaluate sentences in the language.

**Q [must]:** When is Interpreter appropriate — and when not?
**A:** Appropriate for simple, stable grammars with a well-defined recurring DSL (rule engines, search filters, simple expressions). Inappropriate for complex grammars — the class-per-rule explosion makes a real parser generator or AST-walking interpreter far better.

**Q [must]:** How does Interpreter relate to Composite and Visitor?
**A:** The grammar is represented as a Composite tree of terminal/non-terminal expression nodes; evaluation is a recursive tree walk. For multiple operations over that tree, Visitor often replaces per-node `interpret()` methods.

**Q [must]:** Why do principal engineers rarely hand-roll Interpreter today?
**A:** Maintaining a class per grammar rule scales poorly; parser combinators, ANTLR/yacc-style generators, or expression-tree libraries are more maintainable for anything beyond trivial DSLs.

---

## Cross-Pattern Disambiguation (Confusable Pairs)

**Q [must]:** Quick test: Strategy or State?
**A:** Ask "who decides the next behavior?" If the *client* picks and it stays put → Strategy. If the *object* transitions itself between behaviors over its lifetime → State.

**Q [must]:** Quick test: Strategy or Template Method?
**A:** "Do I swap the whole algorithm at runtime (Strategy) or override individual steps of a fixed skeleton via inheritance (Template Method)?"

**Q [must]:** Quick test: Command or Strategy?
**A:** "Do I need to store, queue, log, or undo the action (Command), or just pick how to compute something now (Strategy)?"

**Q [must]:** Quick test: Observer or Mediator?
**A:** "Is it one-source broadcast to many listeners (Observer) or coordinating bidirectional traffic among several peers (Mediator)?"

**Q [must]:** Quick test: CoR or Decorator?
**A:** "Do handlers *compete* to handle one request and it may stop early (CoR), or do all wrappers *cooperate*, each always adding behavior and delegating on (Decorator)?"

**Q [must]:** Quick test: Mediator or Observer when both seem to fit?
**A:** If you need centralized, complex coordination logic with mutual awareness → Mediator (it may use Observer under the hood). If it's pure change-propagation → Observer.

**Q [must]:** Visitor or polymorphic method — which axis is changing?
**A:** If operations change often and types are stable → Visitor. If types change often and operations are stable → ordinary virtual methods. This is the expression problem.

**Q [must]:** Memento or Command for undo?
**A:** Hard-to-invert or coarse-grained state changes → Memento snapshot. Cheap, well-defined inverses and fine-grained ops → Command `undo()`. Often combine both.

---

## Principal-Level Trade-offs & Pitfalls

**Q [curveball]:** What's the most common over-engineering trap with behavioral patterns in interviews?
**A:** Reaching for State/Strategy/Visitor when a simple enum, lambda, or `switch` would do. Justify the pattern by *expected change*: only pay the indirection cost when the corresponding axis actually varies.

**Q [curveball]:** How do behavioral patterns affect testability?
**A:** They generally improve it — each algorithm/state/command/handler is an isolated, injectable unit you can test in isolation and mock. The cost is more indirection and more files, which can obscure control flow.

**Q [curveball]:** Which behavioral patterns introduce hidden control flow that hurts readability?
**A:** Observer (implicit cascades), CoR (which handler ran?), and Mediator/State (control bounces between objects). Mitigate with explicit logging, clear naming, and documenting the interaction/transition graph.

**Q [curveball]:** How do you decide between centralizing logic (Mediator) and distributing it (Observer/State-in-states)?
**A:** Centralize when interaction logic is complex, cross-cutting, and benefits from one authoritative place; distribute when each participant's logic is self-contained and you want independent evolution. It's a coupling-vs-cohesion judgment.

**Q [curveball]:** A common concurrency pitfall shared by Observer, Command queues, and State?
**A:** Mutable shared state under concurrent access: observer-list mutation during notify, command execution races, and state transitions racing reads. Solutions: snapshots, immutable state, single-threaded confinement, or proper locking.

**Q [curveball]:** How does the Command pattern underpin event sourcing?
**A:** Commands (or the events they produce) are persisted as an append-only log; current state is a fold/replay over that log. Undo, audit, and time-travel debugging fall out naturally — Command + Memento at architecture scale.

**Q [curveball]:** When does Strategy degrade into a "configuration anti-pattern"?
**A:** When you create dozens of trivial strategy classes that each wrap one line, or when strategy selection logic itself becomes a sprawling factory `switch` — at that point you've just moved the conditional, not eliminated complexity.

**Q [curveball]:** How do you present a State machine in an LLD interview to maximize signal?
**A:** Draw the state-transition diagram first (states, events, guards, actions), then map states→classes, events→interface methods, and transitions→returned next-state. Mention illegal-transition handling and where transition logic lives.

**Q [curveball]:** What's the relationship between State pattern and a formal finite state machine?
**A:** The State pattern is one *implementation* of an FSM (states as polymorphic classes). Alternatives: a transition table (data-driven), or enum+switch. Choose table-driven for many uniform transitions, class-based for rich per-state behavior.

**Q [curveball]:** Why might you reject the State pattern even with a real state machine?
**A:** If transitions are numerous and behavior-light, a transition *table* is more maintainable and lets you see the whole machine as data; the class-per-state approach scatters the machine and adds boilerplate.

**Q [curveball]:** How do behavioral patterns interact with the Open/Closed Principle?
**A:** Most extend behavior by adding classes rather than modifying existing ones: new Strategy, new State, new Command, new Visitor (for operations), new Handler. The exception is Visitor for *new element types*, which violates OCP across visitors.

**Q [curveball]:** Which behavioral patterns most commonly combine, and how?
**A:** Command+Memento (undo), Command+Composite (macros), State/Strategy + Template Method (steps as strategies), Mediator+Observer (mediator notifies via observers), Interpreter+Composite+Visitor (AST + passes), Iterator+Composite (traverse trees).

**Q [curveball]:** Final synthesis: how do you choose a behavioral pattern under interview pressure?
**A:** Name the thing that varies (algorithm, state-behavior, request, notification, traversal, coordination, operation-over-structure), confirm it varies enough to justify indirection, then pick the pattern whose intent matches that varying axis — and be ready to defend why a simpler construct wouldn't suffice.
