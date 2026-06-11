# Design Patterns I — Creational & Structural: Principal/Staff Deep-Dive

> Interview-only material. Assumes you already know each pattern's mechanics. This is about **judgment under questioning** at L6/L7: when to reach for a pattern, when *not* to, and how to defend the call. The senior signal in an LLD round is restraint and crisp intent-disambiguation, not reciting GoF.

---

## How To Use Patterns In An Interview (without losing points)

**The core principle: a pattern is the *answer to a pain*, not a thing you install up front.** Introduce a pattern only at the moment its motivating pain becomes concrete in *this* design. If you can't point at the pain, you're decorating, not designing.

The senior move is the opposite of the junior move:
- **Junior:** "I'll use a Factory here, a Builder here, a Singleton for config..." — names patterns before requirements demand them. Reads as cargo-culting.
- **Senior:** "Right now a plain constructor is fine. *When* we add a second payment provider, the `new StripeClient()` call site becomes a coupling point — that's where I'd introduce a factory to isolate the choice." — defers, then justifies on a trigger.

**How to justify out loud (the 3-beat structure):**
1. **The pain:** "The problem is X varies / X is coupled / X is expensive."
2. **The forces:** "We need to vary X without touching Y, and we have N call sites."
3. **The pattern + its cost:** "A Strategy/Decorator/Factory isolates that. The cost is one more indirection — worth it because the variation is real and recurring."

If you can't say beat 3's cost, you don't understand the pattern well enough to use it under pushback.

**Pattern-soup is a red flag.** Interviewers actively dock for over-abstraction. A design with five patterns and one requirement is *worse* than a design with zero patterns. The phrase that earns points: *"I'm not going to add a pattern here yet — YAGNI. Here's the seam where I'd introduce one if requirement Z appears."* Naming the **seam** without paying for the abstraction is the strongest signal you can give.

**Vocabulary discipline:** use pattern names as *compression*, not decoration. "This is a Decorator" should save the interviewer 30 seconds of explanation, not start a 2-minute lecture. Say the name, state the intent in one clause, move on.

---

## Killer Follow-Up Questions & Model Answers

**Q1. Factory Method vs Abstract Factory — when does one become the other?**
Factory Method = *one* product, deferred to a subclass via an overridden method (`createConnection()`). Abstract Factory = a *family* of related products created together so they stay mutually consistent (`UiFactory` → `Button` + `Checkbox` + `Menu`, all "dark theme"). The trigger to graduate from FM to AF: a **second varying axis appears that must agree**. One product varying → Factory Method. A *set* that must match → Abstract Factory. AF is usually *implemented* with a bunch of factory methods internally — they compose.

**Q2. Builder vs telescoping constructor — and why immutability?**
Reach for Builder when you have many optional params, no sane positional ordering, or invariants checked at `build()` time. The deeper answer is immutability: the Builder accumulates mutable scaffolding, then emits a **fully-constructed, immutable** object — no half-initialized state ever escapes. That kills a whole class of bugs (thread-safety, defensive copying, accidental mutation). Constructor-with-defaults handles 3–4 params fine; Builder earns its keep past ~5 or when there are conditional invariants ("if `tls` then `cert` required") you want to fail at build, not at use.
```java
Server s = Server.builder().host("h").port(443).tls(true).cert(c).build(); // validates here
```

**Q3. Why is Singleton "usually an anti-pattern"? What replaces it?**
Singleton conflates two concerns: *"there is one"* (a lifecycle fact) and *"everyone reaches a global to get it"* (a coupling decision). The second is the poison — it creates hidden dependencies, defeats testing (no seam to substitute a fake), and serializes scaling. The fix: keep the **one instance**, but inject it. **DI container owns the single instance; consumers receive it via constructor.** Same uniqueness, zero global coupling, fully mockable.

**Q4. If you *must* implement Singleton, the thread-safe idioms?**
Two correct ones. **Enum** (Effective Java item): JVM guarantees single instantiation and serialization safety for free.
```java
enum Cache { INSTANCE; }
```
**Initialization-on-demand holder** for lazy init without locks — the classloader gives you the memory barrier:
```java
class Cfg { static class H { static final Cfg I = new Cfg(); } static Cfg get(){ return H.I; } }
```
Double-checked locking *works only with `volatile`* (pre-Java-5 it was broken); mention it to show you know why `volatile` matters (prevents publishing a partially-constructed object), but prefer the holder.

**Q5. Decorator vs inheritance — what does Decorator actually buy?**
It defeats **combinatorial explosion**. With inheritance, N independent features → up to 2^N subclasses (`BufferedGzipEncryptedStream`...). Decorator makes features *composable at runtime*: stack them in any order, any subset, decided dynamically. You also get *open/closed* — add a new feature without touching existing classes. Cost: many small objects, harder debugging (deep wrapper chains), and identity issues (`decorated == original` is false).

**Q6. Decorator vs Proxy — they look identical (same interface, wrap a target).**
**Intent, not structure, distinguishes them.** Decorator *adds behavior/responsibility* to the wrapped object (transform the data). Proxy *controls access* to it — same behavior, but gated: lazy-load it, check permissions, cache the result, marshal it across a network. Litmus test: "does the wrapper change *what the operation does* (Decorator) or *whether/when you get to the real operation* (Proxy)?" A Proxy usually *owns* creation of the real subject; a Decorator is *handed* its target.

**Q7. Adapter vs Bridge — both have two sides.**
Adapter is **retrofit**: two incompatible interfaces already exist, you glue them after the fact (`Enumeration` → `Iterator`). It's remedial, born of legacy. Bridge is **designed-in**: you *deliberately* split an abstraction from its implementation into two independently-extensible hierarchies *before* the explosion happens (`Shape` × `Renderer`). Adapter wraps *one* class to change its face; Bridge holds an implementor reference to let *both* dimensions vary. Tell: Adapter is reactive ("oops, mismatch"); Bridge is proactive ("two axes will both grow").

**Q8. Facade vs API Gateway?**
Facade is an *in-process*, language-level simplification: one coarse interface hiding a tangle of subsystem classes; no network, no policy. API Gateway is a *distributed-systems* component: a network hop that adds auth, rate-limiting, routing, aggregation, protocol translation across services. Same *shape* (one front door over many things), different *plane*. In an LLD round say "Facade"; in an HLD/system-design round say "Gateway." Conflating them signals you don't know which altitude you're at.

**Q9. When is Composite the right call, and what's its sharp edge?**
Composite when clients should treat **part and whole uniformly** — a tree where leaves and containers share one interface (`render()`, `size()`, filesystem files/dirs, UI widget trees, org charts). The sharp edge: the **transparency vs safety** tradeoff. Put `add(child)` in the common interface and leaves must throw on it (transparent but unsafe); put it only on `Composite` and clients must type-check (safe but not uniform). State your choice and why. Also flag recursion depth / cycle risks on adversarial input.

**Q10. Flyweight — intrinsic vs extrinsic, and show me the math.**
Split state: **intrinsic** = shared, context-free, immutable (a glyph's outline, a tree-species mesh) → pooled and reused. **extrinsic** = per-instance context (position, color) → passed in by the caller, never stored. Math: rendering 1M trees of 20 species — naive = 1M × (mesh + texture, say ~2KB) ≈ 2GB. Flyweight = 20 shared meshes (~40KB) + 1M × (x,y,scale ≈ 16B) ≈ 16MB. ~100×. Flyweight only pays off when (a) object count is huge, (b) most state is shareable, (c) the shared part is immutable.

**Q11. Builder vs Factory — aren't they both "creation"?**
Factory answers *"which type do I instantiate?"* (polymorphic choice, returns by interface). Builder answers *"how do I assemble one complex instance step-by-step?"* (same type, many configurations). Factory hides the *class*; Builder hides the *construction process*. They compose: a factory can return a builder, or a builder can use a factory for sub-parts.

**Q12. Prototype — when over a factory?**
When constructing fresh is expensive or the *configuration* is what you want to clone, not the class. Prototype copies a pre-configured live instance (`clone()`) — useful for spawning many near-identical objects (game entities, deeply-configured request templates) or when the set of types is dynamic/registered at runtime rather than known at compile time. Watch the **deep vs shallow copy** trap: shallow clone shares mutable internals — a classic interview gotcha.

**Q13. Bridge vs Strategy — both inject an implementation object.**
Structurally near-identical (object holds a reference to a pluggable collaborator). Intent differs: Strategy swaps an **algorithm** (behavioral, often per-call, "how to sort/pay"); Bridge decouples an **abstraction from its implementation platform** (structural, set-once, "this Shape renders via that GraphicsAPI"). If the injected thing is "an interchangeable algorithm," say Strategy; if it's "the implementation half of a two-axis design," say Bridge.

**Q14. When do you deliberately NOT use a pattern?**
When the variation is hypothetical (YAGNI), when there's one call site (a plain `if`/`new` is clearer), when the team's velocity matters more than future-proofing, or when the abstraction would hide a *leaky* boundary (e.g., a Facade over subsystems whose error semantics callers genuinely need). The senior answer always includes "and here's the cost I'd be paying" — patterns trade present complexity for future flexibility, and that trade can be negative.

---

## Interviewer Pushback → Your Defense

1. **"Isn't this Factory over-engineered? It's one product."**
   → "Fair — with one product and one call site I'd use a plain constructor. I'd introduce the factory at the *second* implementation, because that's when the `new` call site becomes a branching coupling. Want me to design for that now or defer?" (Offers the trade, doesn't dig in.)

2. **"Why a Builder? Just add constructor overloads."**
   → "Overloads work to ~4 params; past that, positional args become unreadable and ambiguous (`new X(true, false, true)`), and I lose a place to validate cross-field invariants. Builder gives named params, optional fields, and a single `build()` validation point that emits an immutable object."

3. **"You used a Singleton — defend it."**
   → "I want *one instance*, not *global access*. So I'll register it as a singleton in the DI container and inject it. Same uniqueness guarantee, but it stays mockable and there's no hidden global. If we truly can't use DI, enum-singleton for thread-safety."

4. **"This Decorator chain is hard to debug."**
   → "Valid — deep wrapper stacks obscure stack traces and break object identity. I'd cap the depth, give each decorator a clear `toString`/name for tracing, and only decorate the cross-cutting concerns; core logic stays in the component. If there are only 2 fixed combinations, I'd skip Decorator entirely."

5. **"Why not just inherit instead of all this composition?"**
   → "Inheritance here couples the features at compile time and explodes into 2^N subclasses for N independent options. Composition lets me mix them at runtime in any subset/order, and add a new feature without recompiling the others. The cost is more small objects, which I think is worth it given the features are orthogonal."

6. **"A Facade just hides complexity we'll need later."**
   → "The subsystem stays public — Facade is *additive*, the 80% convenience path. Power users drop to the underlying classes. I'm not removing capability, I'm providing a default door."

7. **"Your Abstract Factory is rigid — adding a new *product* means changing every factory."**
   → "Correct, that's AF's known weakness: easy to add a new *family*, painful to add a new *product type* to all families. If product-axis churn is likely, I'd reconsider — maybe Bridge, or accept the factory interface change. AF assumes the product set is stable and the *families* vary."

8. **"This Proxy adds a network hop / latency."**
   → "Yes — a remote proxy trades transparency for a real I/O cost callers can't see. I'd make the boundary honest: timeouts, a clearly-typed remote exception, and caching in the proxy where safe. If callers must reason about latency, a transparent proxy is the wrong abstraction and I'd expose an explicit async client instead."

---

## L5 vs L7 Answer Deltas

1. **Naming.** L5: "I'll use the Strategy pattern." L7: "Payment method varies per request — that's a strategy; I'll defer it until we have the second provider, and here's the seam."
2. **Restraint.** L5 adds patterns to demonstrate knowledge. L7 *removes* them and names the future trigger instead — over-abstraction is a tax, not a flex.
3. **Cost-awareness.** L5 lists a pattern's benefits. L7 leads with its *cost* and the conditions under which the trade flips negative.
4. **Confusable pairs.** L5 conflates Decorator/Proxy and Adapter/Bridge. L7 disambiguates by **intent** ("add behavior" vs "control access") in one sentence.
5. **Altitude.** L5 says "Facade" for everything front-door-shaped. L7 distinguishes in-process Facade from a distributed API Gateway and knows which round they're in.
6. **Testability framing.** L5 treats Singleton as a convenience. L7 frames it as a *coupling and testing* decision and reaches for DI.
7. **Evolution.** L5 designs for today's requirement. L7 narrates how the design *changes* under the likely next requirement, and which patterns absorb that change cheaply (open/closed seams) vs which force a rewrite.

---

## "Which Pattern?" Rapid Drills (worked)

1. **"Logs can go to console, file, or syslog, chosen at startup from config."**
   → *Pain:* one product, choice deferred to runtime config. → **Factory** (simple/method). Not AF — single product, no family. Not Strategy — it's about *creation*, not swapping an algorithm per call.

2. **"A request can optionally be gzip-compressed, encrypted, and/or signed, in any combination."**
   → *Pain:* independent, stackable, runtime-composed behaviors → 2^N if inherited. → **Decorator**. The "any combination" phrase is the tell.

3. **"We need dark/light themes; every widget (button, menu, scrollbar) must match the active theme."**
   → *Pain:* a *family* of products that must stay mutually consistent. → **Abstract Factory** (`ThemeFactory`). The "must match" is what rules out plain Factory.

4. **"A third-party SDK exposes `fetch(Callback)` but our codebase is all `CompletableFuture`."**
   → *Pain:* two existing incompatible interfaces, retrofit. → **Adapter**. Reactive glue, not a designed-in two-axis split.

5. **"Loading the full user profile hits three services; most screens only need the name, but some need everything."**
   → *Pain:* control *when* the expensive load happens, same interface. → **Virtual/lazy Proxy** (or lazy-loading). Adds no behavior — gates access. Not Decorator.

6. **"A CAD app: 50K identical bolt objects on screen, each with position/rotation; memory is blowing up."**
   → *Pain:* massive count, most state shareable + immutable (bolt geometry), per-instance state is just transform. → **Flyweight**: pool the geometry, pass transform as extrinsic state.

---

## Curveballs & "Extend the Design"

1. **"Now add a third UI theme (high-contrast)."** — With Abstract Factory: implement one new `HighContrastFactory` producing the matching family; *zero* changes to clients or existing factories. This is AF's payoff — the family axis is open/closed. (Contrast: adding a new *widget type* would touch every factory — name that asymmetry unprompted.)

2. **"Add rate-limiting on top of the existing retry + logging wrappers."** — Decorator: new `RateLimitingDecorator` implementing the same interface, slot it into the chain. Order matters — discuss it: rate-limit *outside* retry (don't retry past the limit) vs *inside*. Showing you reason about decorator ordering is the senior tell.

3. **"This object now lives on another machine."** — Remote **Proxy**: same interface, marshals calls over the wire. Make the boundary honest — timeouts, typed remote failures, idempotency/retry semantics. Don't pretend it's a local call.

4. **"Add access control: only admins can call `delete()`."** — Protection **Proxy** wrapping the real subject, checking the caller's role before delegating. Distinct concern from a Decorator — it's gating, not transforming.

5. **"Render a folder tree with per-node total size and a filter."** — **Composite**: `File`/`Directory` share a `size()`/`accept(Visitor)` interface; size recurses. Pair with **Visitor** for the filter to avoid bloating node classes. Flag cycle/symlink and depth-limit handling on hostile trees.

6. **"Cache expensive computed results transparently."** — Caching **Proxy** (memoizing): same interface, returns cached result on hit, computes+stores on miss. Discuss invalidation and whether the cache key captures all inputs — the hard part isn't the pattern, it's correctness of the key and eviction.

---

## Instant Red Flags

- **Pattern named before the requirement that needs it.** → Fix: state the requirement/pain first, *then* the pattern, *then* its cost.
- **Five patterns, one requirement (pattern soup).** → Fix: delete abstractions; name the *seam* where you'd add one later instead of adding it now.
- **Singleton reached as a global, no DI.** → Fix: "one instance via DI, injected" — uniqueness without global coupling.
- **Decorator and Proxy used interchangeably.** → Fix: "add behavior" vs "control access" — state intent explicitly.
- **Adapter called Bridge (or vice-versa).** → Fix: "retrofit a mismatch" vs "designed-in two-axis split."
- **"Facade" used for a network gateway** in an LLD context (or vice-versa). → Fix: name the altitude (in-process vs distributed).
- **Builder used for a 2-field object.** → Fix: plain constructor; Builder earns its keep past ~5 params or with cross-field invariants.
- **Abstract Factory proposed when only one product varies.** → Fix: Factory Method; AF is for *consistent families*.
- **Shallow `clone()` on a Prototype with mutable internals.** → Fix: deep-copy mutable fields, or document the sharing intentionally.
- **Composite with `add()` on the leaf interface and no story for the unsupported op.** → Fix: state transparency-vs-safety choice and how leaves handle it.
- **Mutable Builder output / object escapes half-built.** → Fix: emit an immutable instance; validate in `build()`.

---

## Memorize-Cold Cheat Sheet

**Pain you feel → reach for:**

| Pain | Pattern |
|---|---|
| "Which concrete type?" deferred to runtime/subclass | Factory Method |
| A *family* of products must stay mutually consistent | Abstract Factory |
| Too many constructor params / cross-field invariants / want immutable | Builder |
| Cloning a pre-configured/expensive instance | Prototype |
| Need exactly one instance | DI-scoped singleton (not global) |
| Stackable, runtime-composed, orthogonal behaviors (2^N if inherited) | Decorator |
| Two existing incompatible interfaces, glue after the fact | Adapter |
| One simple front door over a messy subsystem | Facade |
| Control *access/when/where* (lazy, remote, protected, cached) | Proxy |
| Part/whole tree treated uniformly | Composite |
| Two independent axes will both grow (designed-in) | Bridge |
| Huge object count, most state shareable+immutable | Flyweight |

**Confusable pairs — intent in one line each:**
- **Factory Method vs Abstract Factory:** one product, deferred ↔ a consistent *family* of products.
- **Builder vs Factory:** *how to assemble* one complex thing ↔ *which type* to instantiate.
- **Decorator vs Proxy:** *add behavior* (transform) ↔ *control access* (gate/lazy/remote/cache). Same structure, opposite intent.
- **Decorator vs Inheritance:** runtime-composable mix-and-match ↔ compile-time, explodes to 2^N.
- **Adapter vs Bridge:** *retrofit* a mismatch (reactive) ↔ *designed-in* two-axis decoupling (proactive).
- **Bridge vs Strategy:** decouple abstraction from *implementation platform* (structural, set-once) ↔ swap an *algorithm* (behavioral, per-call).
- **Facade vs API Gateway:** in-process simplification ↔ network component with auth/routing/rate-limit.
- **Proxy vs Adapter:** same interface, controls access ↔ *different* interface, converts it.

**Thread-safe Singleton idioms (if forced):**
- **Enum** — `enum X { INSTANCE; }` — JVM-guaranteed single instance + serialization-safe. Default choice.
- **Holder** — lazy, lock-free; classloader supplies the memory barrier (`static class H { static final X I = new X(); }`).
- **Double-checked locking** — only correct with `volatile` (prevents publishing a partially-built object); prefer holder. Mention to show you know *why* `volatile`.

**JDK examples (drop these to prove fluency):**
- **Decorator:** `java.io` streams — `new BufferedInputStream(new GzipInputStream(new FileInputStream(...)))`.
- **Adapter:** `Arrays.asList()`, `Collections.list(Enumeration)`, `InputStreamReader` (byte→char).
- **Factory Method:** `Calendar.getInstance()`, `Iterable.iterator()`.
- **Abstract Factory:** `DocumentBuilderFactory`, `DateFormat`/`NumberFormat` by locale.
- **Builder:** `StringBuilder`, `Stream.Builder`, `HttpRequest.newBuilder()`.
- **Proxy:** `java.lang.reflect.Proxy` (dynamic proxies → Spring AOP, mocking frameworks), RMI stubs.
- **Flyweight:** `Integer.valueOf()` cache (−128..127), `String` interning.
- **Composite:** AWT/Swing `Container`/`Component`, JSF component tree.
- **Facade:** `javax.faces.context.FacesContext`, SLF4J over logging backends.
- **Bridge:** JDBC `Driver` (abstraction) over vendor implementations.
