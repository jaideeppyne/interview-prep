# Class 13 — Design Patterns II: Behavioral

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff · **Code:** [`code/Main.java`](code/Main.java)

> Goal: behavioral patterns govern **how objects communicate and distribute responsibility**. These show up constantly in LLD interviews — Strategy and State alone resolve most "make this extensible" curveballs. Each entry: problem, structure, code sketch, when to use, confusable-with.

---

## 0. Session plan

| Block | Time | Patterns |
|------|------|----------|
| A | 45 min | Strategy, Template Method |
| B | 40 min | Observer, Mediator |
| C | 45 min | State, Command |
| D | 40 min | Chain of Responsibility, Visitor, Iterator, Memento, Interpreter (brief) |
| E | 15 min | Choosing/confusable pairs |
| — | 35 min | Code the demo + exercises |

---

## A. Strategy & Template Method (the two "vary an algorithm" patterns)

### Strategy
**Problem:** multiple interchangeable algorithms for a task; you want to pick/swap at runtime without `if/else` chains. **Solution:** encapsulate each algorithm behind a common interface; the context holds a strategy and delegates.
```java
interface PricingStrategy { double price(double base); }
class RegularPricing implements PricingStrategy { public double price(double b){ return b; } }
class GoldPricing    implements PricingStrategy { public double price(double b){ return b*0.8; } }
class Checkout {
  private PricingStrategy strategy;                 // composition
  Checkout(PricingStrategy s){ this.strategy = s; }
  void setStrategy(PricingStrategy s){ this.strategy = s; }   // swap at runtime
  double total(double base){ return strategy.price(base); }
}
```
**Use:** payment methods, pricing/discount rules, sorting comparators, compression algorithms, ranking. **The #1 fix** for "this design has a growing type-switch" → it's just Strategy + the Open/Closed Principle. **Confusable with State** (same structure): Strategy's variants are *independent and client-chosen*; State's transition *between each other*.

### Template Method
**Problem:** several algorithms share the same **skeleton** but differ in steps. **Solution:** a base class defines the invariant skeleton in a `final` method calling overridable hook steps; subclasses fill the steps.
```java
abstract class DataExporter {
  final void export() { open(); writeHeader(); writeRows(); close(); }  // fixed order
  abstract void writeHeader(); abstract void writeRows();               // vary
  void open(){…} void close(){…}                                        // shared
}
```
**Use:** frameworks ("don't call us, we'll call you" — the **Hollywood Principle**), build/parse pipelines with fixed phases. **Strategy vs Template Method:** Strategy = composition (swap whole algorithm at runtime); Template Method = inheritance (override steps, structure fixed at compile time).

---

## B. Observer & Mediator (the "decouple communication" patterns)

### Observer (Publish-Subscribe)
**Problem:** when one object changes, many dependents must update — without tight coupling. **Solution:** the **subject** keeps a list of **observers** and notifies them on change; observers subscribe/unsubscribe.
```java
interface Observer { void update(String event); }
class Subject {
  private final List<Observer> obs = new ArrayList<>();
  void subscribe(Observer o){ obs.add(o); }  void unsubscribe(Observer o){ obs.remove(o); }
  void notifyAll(String e){ for (Observer o : obs) o.update(e); }   // push
}
```
**Use:** event systems, UI listeners, reactive updates, the in-process version of pub/sub (Class 06 is the distributed version; Class 17 builds a pub/sub system). **Trade-offs:** notification order undefined; risk of cascades; memory leaks if observers aren't unsubscribed (lapsed-listener). Push (send data) vs pull (observer queries subject).

### Mediator
**Problem:** many objects referencing each other → an N² tangle. **Solution:** a **mediator** object centralizes the interaction; components talk to the mediator, not each other.
```java
// Air-traffic control: planes don't talk to each other, they talk to the tower (mediator).
interface Tower { void requestLanding(Plane p); }
```
**Use:** complex UI dialogs (widgets coordinating), chat rooms, workflow coordination. Reduces coupling but the mediator can become a god object — keep it focused. (Distributed analog: the orchestrator in a Saga, Class 03.)

---

## C. State & Command

### State
**Problem:** an object's behavior depends on its internal **state**, and you have sprawling `if (state==X)…` conditionals everywhere. **Solution:** represent each state as a class implementing a common interface; the context delegates to its current state object, which also decides **transitions**.
```java
interface DoorState { DoorState open(); DoorState close(); }
class Closed implements DoorState { public DoorState open(){ return new Open(); } public DoorState close(){ return this; } }
class Open   implements DoorState { public DoorState open(){ return this; } public DoorState close(){ return new Closed(); } }
class Door { private DoorState s = new Closed(); void open(){ s = s.open(); } }
```
**Use:** state machines — order lifecycle (Class 09), TCP connection, vending machine / elevator / traffic light (Class 15), game phases (your chess `GameState`). **State vs Strategy:** identical structure, different intent — State objects **transition to one another** and encode a machine; Strategy variants are picked by the client and don't know about each other.

### Command
**Problem:** decouple the **invoker** of an action from its **execution**; you want to queue, log, undo, or parameterize actions as objects. **Solution:** encapsulate a request as a command object with `execute()` (and often `undo()`).
```java
interface Command { void execute(); void undo(); }
class AddTextCommand implements Command { /* execute: insert; undo: delete */ }
class Editor { Deque<Command> history = new ArrayDeque<>();
  void run(Command c){ c.execute(); history.push(c); }
  void undo(){ if(!history.isEmpty()) history.pop().undo(); } }
```
**Use:** undo/redo, transactional ops, job queues (a Command is a serializable task), macro recording, remote-control/menu actions, GUI buttons. **Distributed analog:** a message/task in a queue (Class 06).

---

## D. The rest (know the intent)

- **Chain of Responsibility:** pass a request along a chain of handlers until one handles it. Each handler decides to process or forward. **Use:** middleware pipelines (auth → logging → rate-limit → handler), event bubbling, approval chains, exception handling. Decouples sender from receiver; the request may go unhandled. (In `code/Main.java`.)
- **Visitor:** add new operations to an object structure **without modifying** its classes, by externalizing the operation into a visitor with a method per element type (double dispatch). **Use:** when element classes are stable but operations change often (AST traversal, compilers, report generation over a fixed type hierarchy). **Trade-off:** adding a new *element type* now touches every visitor (the opposite trade-off from normal OOP — it favors new operations over new types).
- **Iterator:** provide sequential access to a collection's elements without exposing its internals. **Use:** any custom collection traversal; Java's `Iterator`/`Iterable`/for-each are this pattern built into the language.
- **Memento:** capture and restore an object's state without violating encapsulation (a snapshot token). **Use:** undo/checkpoints/save-games; pairs with Command for undo.
- **Interpreter:** represent a grammar and evaluate sentences in it (expression trees). **Use:** small DSLs, rule engines, query/filter languages — niche; usually a parser generator is better.

---

## E. Choosing & confusable pairs (memorize the *intent* differences)

| Pattern | One-line intent |
|---------|-----------------|
| Strategy | Swap an interchangeable algorithm (client chooses) |
| State | Behavior changes with state; states transition between themselves |
| Template Method | Fixed skeleton, overridable steps (inheritance) |
| Observer | One-to-many change notification (pub/sub in-process) |
| Mediator | Centralize many-to-many interaction through a hub |
| Command | Action as an object (queue/log/undo) |
| Chain of Responsibility | Pass request along handlers until handled |
| Visitor | New operations over a stable type hierarchy (double dispatch) |
| Iterator | Sequential access without exposing structure |
| Memento | Snapshot/restore state (undo) |

**Confusable pairs to nail:** Strategy vs State (independent-choice vs self-transitioning machine); Strategy vs Template Method (composition vs inheritance); Observer vs Mediator (broadcast notifications vs centralized coordination); Command vs Strategy (a *request/action to run later/undo* vs an *algorithm to compute now*); Chain of Responsibility vs Decorator (CoR may stop/handle and not forward; Decorator always wraps and delegates to add behavior).

> **Principal-level signal:** when asked "make this extensible," reach for **Strategy** (vary an algorithm) or **State** (a lifecycle) and *name the OCP benefit*. For "support undo / queue actions," reach for **Command**. For "many things react to a change," **Observer**. Always justify the *intent*, and don't over-apply Visitor/Interpreter unless the type hierarchy and operations genuinely warrant it.

---

## Interview drill-down Q&A

1. **"Strategy vs State — same structure, what's the difference?"** Strategy: independent algorithms the client selects; variants don't reference each other. State: behaviors of a state machine where states transition to one another and the object's behavior changes with its state.
2. **"How does Strategy honor Open/Closed?"** A new algorithm is a new class implementing the interface; the context and existing strategies are untouched — no growing if/else.
3. **"Strategy vs Template Method?"** Strategy swaps a whole algorithm via composition at runtime; Template Method fixes a skeleton and overrides steps via inheritance at compile time.
4. **"When does Observer leak memory?"** Lapsed-listener: observers that never unsubscribe keep the subject (or vice versa) alive; use weak references or explicit unsubscribe.
5. **"Observer vs Mediator?"** Observer broadcasts a subject's changes to many subscribers; Mediator centralizes complex many-to-many interactions through a coordinating hub.
6. **"Where is Command the right tool?"** Undo/redo, job/task queues, macro recording, transactional/replayable actions — encapsulate the request (with execute/undo) as an object.
7. **"Implement undo — which patterns?"** Command (execute/undo) + optionally Memento (state snapshots) with a history stack.
8. **"What does Chain of Responsibility model?"** A request passed along handlers (middleware/approval chain) until one handles it; decouples sender from the specific handler.
9. **"Visitor's trade-off?"** Easy to add new operations over a stable type set, but adding a new element type forces changes in every visitor — favors changing operations over types.
10. **"Why is Java's for-each the Iterator pattern?"** `Iterable`/`Iterator` give sequential access without exposing the collection's internal structure.
11. **"Model an order lifecycle — which pattern?"** State: each status (created/paid/shipped/delivered/cancelled) is a state object that validates and performs transitions, replacing status conditionals.
12. **"Command vs Strategy?"** Command encapsulates an *action to perform/queue/undo later*; Strategy encapsulates an *algorithm to compute now*. Different intents despite similar shape.

---

## Practice exercises

1. Build a payment checkout with Strategy for payment methods (card/UPI/wallet) and swap the method at runtime; add a new method without touching the context.
2. Implement a text editor supporting undo/redo using Command (+ Memento) with a history stack; demonstrate inserting and undoing.
3. Model a vending machine's behavior with State (idle → hasMoney → dispensing); show that invalid transitions are rejected by the state objects, not by conditionals.
4. Build a request-processing pipeline with Chain of Responsibility (auth → rate-limit → validation → handler); show a request short-circuiting at rate-limit.
5. Implement an Observer-based stock ticker: multiple display observers update when the price changes; demonstrate subscribe/unsubscribe.

---

## Further reading

- *Design Patterns* (GoF) — behavioral patterns section.
- *Head First Design Patterns* — Strategy (Ch.1), Observer (Ch.2), Command (Ch.6), State (Ch.10), Template Method (Ch.8).
- refactoring.guru — behavioral patterns with diagrams and per-language code.
- *Effective Java*, Bloch — function objects/strategy via lambdas; the modern Java take (Strategy ≈ a passed lambda).
- See [`code/Main.java`](code/Main.java) for runnable Strategy, State, Observer, Command (with undo), and Chain-of-Responsibility demos.

---

## Graded Interview Exercise Addendum

Use after the practice exercises. This module tests **refactoring judgment**, not HLD capacity planning.

### Timed exercise (35–45 min)

**Prompt:** Refactor a provided `OrderProcessor` class: a 200-line method with nested `if/switch` on order status, payment type, and shipping rules. Produce a pattern-based design and show one vertical slice of code.

### Expected artifacts

- Smell inventory: long method, switch on type, tight coupling to concrete payers/shippers.
- Refactor map: State (order lifecycle), Strategy (payment/shipping), Command (undoable actions), Observer (status notifications) — use only what the code earns.
- Before/after class diagram or sequence sketch for the happy path.
- One implemented slice (e.g., `PendingState.pay()` delegating to `PaymentStrategy`).

### Passing criteria

- Replaces at least one status `switch` with State objects and explains illegal-transition handling.
- Extracts one variation axis (payment or shipping) behind an interface.
- Keeps the public API stable for callers of `OrderProcessor`.

### Strong-hire criteria

- Distinguishes Strategy (swappable algorithm) from State (lifecycle governs legality).
- Adds Command for undo without storing full snapshots (inverse data in command).
- Names what was deliberately *not* refactored and why (YAGNI).

### Red flags

- Rewrites everything as Observer/Command soup.
- Confuses State with Strategy ("state objects that compute shipping cost" without lifecycle guards).
- Breaks encapsulation by exposing internal state collections to callers.
