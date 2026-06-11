# Behavioral Design Patterns — Principal/Staff LLD Deep Dive (Interview-Only)

> Fundamentals are assumed. This is the layer **above** "name the pattern": which two patterns actually win rounds, the confusable-pair intents interviewers probe, and the L7 framing to say out loud. No basics re-taught.

---

## The Two Patterns That Win Most LLD Rounds

In a 45-minute LLD round the curveball is almost always one of two shapes:

1. **"Make this extensible / pluggable / configurable."** → **Strategy.** Pricing rules, payment methods, retry policies, ranking functions, compression codecs, eviction policies. The move: pull the varying algorithm behind an interface, inject it, and the call site stops caring which concrete one it holds.

2. **"Model this lifecycle / workflow / it behaves differently depending on what state it's in."** → **State.** Order/payment/document lifecycles, connection handshakes, circuit breakers, media players. The move: make each state an object that owns *its own* transitions, so the entity delegates behavior to its current state.

**Why these two dominate:** most "design X" prompts smuggle in *change over time* (different inputs → State) or *change across variants* (different choices → Strategy). If you can correctly route a curveball to one of these and articulate why, you've already cleared the bar most candidates miss.

**The OCP sentence to say out loud:**
> "I want this **open for extension, closed for modification** — adding a new payment method (or a new order state) should be a *new class*, not an `if`-branch edited into a method five other features depend on. So I'll put the varying axis behind an interface."

That single framing signals you're optimizing for *blast radius of future change*, which is the L6/L7 lens. Strategy and State are structurally **the same UML** (context holds a reference to an interface, delegates to it) — the difference is entirely *intent and who drives transitions* (see the first follow-up). Saying that distinction unprompted is a strong signal.

```java
// Strategy: caller picks, algorithm is stateless & swappable
interface PricingStrategy { Money price(Cart c); }
class Checkout {
    private final PricingStrategy pricing;          // injected, OCP-closed
    Checkout(PricingStrategy p) { this.pricing = p; }
    Money total(Cart c) { return pricing.price(c); } // no branching on type
}
```

---

## Killer Follow-Up Questions & Model Answers

**1. Strategy vs State — same UML, what's the real difference?**
Intent + who drives the switch. **Strategy:** the *client* picks one algorithm and it doesn't change itself — independent, interchangeable choices ("compress with gzip vs lz4"). The strategies don't know about each other. **State:** the object is a **self-transitioning machine** — a state can decide the *next* state ("Pending → Paid → Shipped"), states are aware of siblings and hand off control. Litmus: *do the variants know about each other and trigger transitions?* Yes → State. No → Strategy.

**2. Strategy vs Template Method — when each?**
Both vary an algorithm. **Template Method = inheritance**: skeleton fixed in a base class, subclasses override hook steps. **Strategy = composition**: whole algorithm injected. Prefer Strategy — it swaps at runtime, avoids the fragile-base-class / deep-hierarchy trap, and lets one object hold *several* strategies. Reach for Template Method only when the *invariant ordering of steps* is the thing worth enforcing (e.g., a framework's `process()` that must always validate→transform→persist) and you control the hierarchy.

**3. Strategy vs Command — both wrap behavior in an object?**
**Strategy = an algorithm to run *now*** that computes/returns a result; it's a *how*. **Command = a request reified as an object** to run/queue/log/retry/**undo** *later*; it's a *what + when*. If you need a history, a queue, scheduling, or undo, it's Command. If you just need to swap *how* a single computation happens, it's Strategy. Command typically binds receiver + args at construction; Strategy is usually stateless.

**4. Observer vs Mediator — both decouple many objects?**
**Observer = broadcast**, one→many, publishers don't know subscribers; flow is one-directional (subject changed → notify). **Mediator = central hub** for *many↔many* interaction where peers must coordinate (a dialog box where toggling one control enables/disables others). Observer removes the *subject→listener* dependency; Mediator removes the *peer→peer* dependency by routing everything through a hub. Rule of thumb: pure notification → Observer; complex *bidirectional* coordination → Mediator. (An event bus is Observer; a chat-room router is Mediator.)

**5. Observer's classic memory leak — what is it and how do you fix it?**
The **lapsed-listener** problem: subject holds a strong reference to each observer, so an observer that's logically dead never gets GC'd as long as it's still subscribed — a slow leak in long-lived publishers. Fixes, in order of preference: (a) **explicit lifecycle** — `unsubscribe()` paired with subscribe, often via a returned `Subscription`/`AutoCloseable` handle; (b) **weak references** in the subject's listener list (note: requires the caller to retain the listener or it vanishes — a footgun); (c) bounded/expiring registries. In interviews, *mention it unprompted* when you draw Observer — it's a top L7 differentiator.

```java
interface Subscription extends AutoCloseable { void close(); }
Subscription subscribe(Listener l) {
    listeners.add(l);
    return () -> listeners.remove(l);   // caller owns teardown
}
```

**6. How do you implement undo/redo cleanly?**
**Command + Memento.** Each Command exposes `execute()` and `undo()`. Two stacks: undo and redo. `execute()` pushes onto undo, clears redo; undo pops→`undo()`→pushes to redo. For commands that can't trivially invert (e.g., a formatting change losing prior state), the command captures a **Memento** (opaque snapshot of the receiver's internals) on `execute()` and restores it on `undo()` — this keeps the receiver's encapsulation intact (the originator creates/reads the memento; the caretaker just stores it without peeking).

**7. Chain of Responsibility vs Decorator — both are linked handlers?**
Structurally similar (a chain of wrappers), opposite contracts. **CoR: a handler *may stop* the chain** — it decides whether to handle and whether to pass on; not every link runs. **Decorator: every wrapper *always forwards*** and adds behavior around the call — the whole chain runs, no short-circuit. So: auth/validation/rate-limit middleware where any layer can reject → CoR. Layering compression+buffering+encryption where all must apply → Decorator.

**8. Visitor — what's double dispatch and what's the trade-off?**
A virtual call's target depends on *one* runtime type (the receiver). Visitor achieves **double dispatch**: `element.accept(visitor)` dispatches on the element type, then calls `visitor.visit(this)` which dispatches on the visitor type — the executed method is chosen by *both* runtime types. The **inverse trade-off**: Visitor makes adding a **new operation easy** (one new visitor class) but a **new element type hard** (every visitor must add a method). It's the mirror image of the OO default (easy new types via subclasses, hard new ops). Use Visitor when the type set is *stable* and operations *churn* (AST → typecheck, codegen, pretty-print).

**9. When State vs just a `status` enum + conditionals?**
Enum + `if`/`switch` is fine when: ~2-3 states, transitions are trivial, and behavior barely differs per state. Reach for **State** when: behavior *significantly* differs per state, transitions are non-trivial/guarded, or the same `switch(status)` shape is *duplicated across many methods* (the smell). State trades more classes for: localized transition logic, compiler-enforced exhaustiveness, and OCP on adding states. Don't over-engineer a 2-state toggle into 4 classes — say that out loud to show judgment.

**10. Can a lambda replace Strategy?**
Yes — a single-method strategy interface is a functional interface, so a lambda *is* a Strategy. `Comparator`, `Function`, retry-`Predicate`, eviction-`BiFunction` are all lambda strategies. Use a named interface/class when the strategy carries state, needs multiple methods, or wants a meaningful name in stack traces/config; use a lambda for stateless one-liners. Modern LLD: most "make it pluggable" answers are "inject a function."

**11. How do you make Observer notifications resilient and ordered?**
A throwing observer must not break the others or corrupt the subject. Isolate each `notify` in a try/catch (or dispatch async to a queue). Decide sync vs async explicitly: sync = simple, ordered, but couples publisher latency to slowest observer; async (event queue) = decoupled, but reorders and needs backpressure. Snapshot the listener list before iterating to avoid `ConcurrentModificationException` when a callback (un)subscribes mid-notify.

**12. Mediator — what's the failure mode at scale?**
The mediator becomes a **god object** — all coordination logic centralizes until it's an unmaintainable blob. Mitigations: split into multiple focused mediators by concern, or push logic back into peers and use Observer for the notification slices. Name this risk before the interviewer does.

**13. Iterator — why bother when every language has `for`?**
Iterator decouples *traversal* from the collection's internal structure, lets you offer multiple traversal orders, and enables **lazy/infinite** sequences and uniform iteration over heterogeneous structures (tree vs list behind one `Iterator`). The L7 angle is *lazy evaluation + composability* (generators/streams), not "loop over an array."

**14. Interpreter — does anyone actually use it?**
Rarely as the textbook class-per-grammar-rule version (it explodes for real grammars — use a parser generator instead). But the *idea* — represent rules/expressions as a composable tree you evaluate — shows up in feature-flag rule engines, query/filter DSLs, and pricing-rule evaluators. In interviews: acknowledge it's right for *small, stable, frequently-evaluated* grammars and over-engineering otherwise.

---

## Interviewer Pushback → Your Defense

1. **"Strategy is overkill — just use an `if`."**
   → "For two fixed cases I'd agree. But the prompt said *new methods get added by other teams*; an `if` means editing a hot method on every addition (merge conflicts, regressions). Strategy makes each addition an isolated class — I'm trading a little structure for a bounded change blast radius."

2. **"Why State and not a status field?"**
   → "Behavior diverges sharply per state and the transition guards are non-trivial. A status enum here means the *same* `switch(status)` copy-pasted into `cancel()`, `ship()`, `refund()` — change one rule, hunt five sites. State co-locates each state's rules. If it were a 2-state toggle I'd keep the enum."

3. **"Your Observer setup will leak."**
   → "Right — lapsed listener. I'm returning a `Subscription` handle that callers close, tied to their lifecycle; for caller-owned listeners I can back it with weak refs. I'd also isolate each notify so one bad observer can't break the broadcast."

4. **"This Visitor is a lot of boilerplate."**
   → "It is — justified only because the element types are *stable* (a fixed AST) and operations *churn*. If new node types were frequent I'd flip to ops-as-methods on the nodes. The boilerplate buys me 'add an operation without touching any node class.'"

5. **"Your Mediator is becoming a god object."**
   → "Agreed it's trending that way. I'll split it per coordination concern and move pure notifications to Observer so the mediator only holds genuinely cross-cutting *coordination*, not every interaction."

6. **"Command objects everywhere — isn't that heavy?"**
   → "I only reify as Command what needs queue/log/retry/undo. Fire-and-forget calls stay plain method calls. The objects earn their weight exactly where we need a *history* or *deferred execution*."

7. **"Template Method would be simpler than your Strategy here."**
   → "If the *step ordering* were the invariant worth enforcing, yes. Here the whole algorithm varies and I want runtime swapping + testability in isolation, so composition beats locking behavior into an inheritance tree."

8. **"Why not just use a big switch for the chain of validators?"**
   → "Order and composition matter and teams add validators independently. CoR lets each be a unit-testable handler, reorderable in config, and any can short-circuit. A switch centralizes what should be pluggable."

**Graceful-change defense (the meta-move):** when pushed, *don't dig in* — restate the axis of change you're protecting, then *agree on the simpler option for the smaller case*. "You're right for N=2; my design pays off at N=10 and when other teams extend it. Want me to start simple and show the refactor point?" That flexibility reads as senior; rigidity reads as junior.

---

## L5 vs L7 Answer Deltas

| # | L5 answer | L7 answer |
|---|-----------|-----------|
| 1 | "I'll use Strategy here." | "I'll put the *varying axis* behind an interface to bound the blast radius of future change; here that axis is the pricing algorithm." |
| 2 | Names State correctly. | Names State **and** flags who owns transitions, draws the state-transition table, and calls out the illegal transitions to reject. |
| 3 | Implements Observer. | Implements Observer **and** preempts lapsed-listener leak, sync-vs-async dispatch, and throwing-observer isolation. |
| 4 | "Visitor for the AST ops." | "Visitor because types are stable and ops churn — and I accept that adding a node type now touches every visitor; here's why that trade is right." |
| 5 | Adds Command for undo. | Command + Memento, two stacks, and notes which commands need snapshot vs computed inverse, plus coalescing rapid edits. |
| 6 | Picks one pattern, commits. | States the trade-off, names when he'd choose the *simpler* non-pattern, and where the design would refactor next. |
| 7 | Pattern-matches by name. | Reasons from *axis of change + blast radius*; treats patterns as the consequence, not the goal — and warns against over-engineering. |

---

## "Which Pattern?" Rapid Drills (worked)

1. **"Support multiple payment methods, more added later."** → **Strategy.** Independent, client-selected algorithms with no transitions between them. `PaymentMethod` interface, injected; new method = new class. *Not* State — paying by card doesn't "become" paying by wallet.

2. **"Model an order's lifecycle: created→paid→shipped→delivered, with cancellation rules per stage."** → **State.** Self-transitioning machine; each state owns its legal transitions and rejects illegal ones (can't ship an unpaid order). Each state is a class; entity delegates `ship()`/`cancel()` to current state.

3. **"Add undo/redo to the document editor."** → **Command + Memento.** Each edit is a Command with `execute`/`undo`; undo/redo stacks; commands that can't compute an inverse snapshot the model via Memento. Bonus: coalesce consecutive keystrokes into one undo unit.

4. **"Request pipeline: auth, rate-limit, validation, logging — any can reject."** → **Chain of Responsibility.** Each is a handler that may handle/short-circuit or pass on; reorderable, independently testable. (Contrast: if every layer must always run and wrap, that's Decorator.)

5. **"When inventory drops, notify cart, search index, and email service."** → **Observer.** One→many broadcast; publisher stays ignorant of subscribers. Return subscription handles; isolate each notify; decide sync vs async by latency/coupling needs.

6. **"Run typecheck, codegen, and pretty-print over a fixed AST."** → **Visitor.** Stable node types, churning operations → double dispatch puts each operation in one visitor class. Accept the cost: a new node type touches every visitor.

---

## Curveballs & "Extend the Design"

1. **"Now strategies need to be chosen *and* ordered dynamically per request."** → Compose: a registry/factory resolves the Strategy, and if several must apply in sequence, wrap them in a CoR or a composite strategy. Keep selection (factory) separate from execution (strategy).

2. **"Your State machine must persist across restarts."** → State *behavior* lives in classes, but the *current state* must be a serializable token (enum/string) rehydrated to the right state object via a map on load. Don't serialize the object graph; serialize the discriminator + entity data.

3. **"Add audit logging to every Command without touching them."** → Wrap commands in a **Decorator** (`LoggingCommand` forwarding to the inner) or dispatch through an invoker that logs centrally. Cross-cutting concern → don't edit each Command.

4. **"Observers now need delivery guarantees and replay."** → You've outgrown in-process Observer; move to a durable log/queue (outbox + broker). Observer is the in-memory shape; at-least-once + replay is an infra concern. Naming this boundary is the senior move.

5. **"Some chain handlers must run even after one 'handles' the request."** → That's no longer pure CoR — split into a *filter phase* (CoR, may stop) and a *side-effect phase* (always-run, Observer/Decorator). Forcing one pattern to do both muddies the contract.

6. **"State explosion — 12 states × 8 events."** → Introduce a transition **table** (map of (state,event)→state+action) instead of 12 classes, or hierarchical/nested states to share common behavior. Table-driven beats class-per-state past a certain size; say where that line is.

---

## Instant Red Flags

- **`switch(status)` / `if (type == ...)` duplicated across many methods** → missing State (for lifecycle) or Strategy (for variants). The duplicated switch is the tell.
- **Editing a hot method every time a new variant is added** → OCP violation; should be a new Strategy class.
- **Subject holds strong refs to observers with no `unsubscribe`** → lapsed-listener leak.
- **One `notify` throwing kills the whole broadcast / corrupts subject state** → missing per-observer isolation.
- **A Mediator that knows every detail of every peer** → god object; split or push to Observer.
- **Visitor used over a type set that changes often** → wrong axis; every new type breaks every visitor.
- **Command objects for plain fire-and-forget calls** → ceremony with no queue/log/undo payoff.
- **Class-per-grammar-rule Interpreter for a non-trivial grammar** → use a parser generator.
- **Deep inheritance via Template Method where the whole algorithm varies** → should be Strategy (composition over inheritance).
- **Undo implemented by manually reversing each field** → fragile; snapshot via Memento.

---

## Memorize-Cold Cheat Sheet

**One-line intents**
- **Strategy** — swap *how* an algorithm runs, chosen by the client, now.
- **State** — object changes behavior as a *self-transitioning* machine.
- **Template Method** — fixed step skeleton, subclasses fill hooks (inheritance).
- **Observer** — broadcast one→many; subject ignorant of listeners.
- **Mediator** — central hub for many↔many coordination.
- **Command** — a request reified to queue/log/retry/**undo** later.
- **Chain of Responsibility** — linked handlers, any *may stop* the chain.
- **Visitor** — add operations to a *stable* type set via double dispatch.
- **Iterator** — traverse without exposing internal structure (lazy/uniform).
- **Memento** — opaque snapshot to restore state without breaking encapsulation.
- **Interpreter** — evaluate a small, stable grammar as a tree.

**Confusable pairs (the difference is the whole answer)**
- **Strategy vs State** — independent client choice *vs* self-transitioning machine that knows its siblings.
- **Strategy vs Template Method** — composition (runtime swap) *vs* inheritance (fixed ordering).
- **Strategy vs Command** — compute *how* now *vs* run/undo a *what* later.
- **Observer vs Mediator** — one-way broadcast *vs* central many↔many hub.
- **CoR vs Decorator** — *may stop* *vs* *always forwards*.
- **Visitor trade-off** — easy new *ops*, hard new *types* (inverse of OO default).

**Lambda note:** any single-method Strategy *is* a lambda — `Comparator`, `Predicate`, retry/eviction functions. Modern "make it pluggable" usually = "inject a function," not a class hierarchy. Use a named class only for stateful/multi-method/named strategies.

**The closing line for any pattern question:** "I pick the pattern by the *axis of change* and the *blast radius* of adding the next variant — and I'll use the simpler non-pattern when the axis is fixed."
