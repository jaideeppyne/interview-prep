# Class 12 — Design Patterns I: Creational & Structural

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff · **Code:** [`code/Main.java`](code/Main.java)

> Goal: master the GoF creational + structural patterns — not as trivia, but as *named solutions to recurring design tensions* you can reach for and **justify**. Each pattern below has: the problem it solves, structure, a code sketch, when to use, and when **not** to (anti-pattern risk). The runnable demo in `code/` exercises the key ones.
>
> **Confusable pairs (Decorator/Proxy/Adapter/Bridge):** canonical one-line intent table lives in [`PRINCIPAL_DEEPDIVE.md`](PRINCIPAL_DEEPDIVE.md) — use that as the single source; RAPID_FIRE repeats for drill only.

---

## 0. Session plan

| Block | Time | Patterns |
|------|------|----------|
| A | 10 min | What patterns are / aren't; how to use them in interviews |
| B | 60 min | Creational: Factory Method, Abstract Factory, Builder, Prototype, Singleton |
| C | 80 min | Structural: Adapter, Decorator, Facade, Proxy, Composite, Bridge, Flyweight |
| D | 20 min | Choosing patterns; combining them; anti-patterns |
| — | 30 min | Code the demo + exercises |

---

## A. Using patterns well

A **design pattern** is a reusable solution to a recurring problem in a context — shared vocabulary, not copy-paste code. **The principal-level skill is restraint:** apply a pattern when it removes a real, *likely* axis of change; skip it when a plain class/method suffices. Naming a pattern you used ("this is a Strategy") is a strong signal; forcing five patterns into a parking lot is a red flag.

**Three GoF categories:** **Creational** (how objects are made), **Structural** (how objects are composed), **Behavioral** (how objects interact/communicate — Class 13).

---

## B. Creational patterns

### Factory Method
**Problem:** code needs to create objects but shouldn't hard-code concrete classes (violates OCP/DIP). **Solution:** define a creation method; subclasses/implementations decide the concrete type.
```java
interface Transport { void deliver(); }
class Truck implements Transport { public void deliver(){ /*road*/ } }
class Ship  implements Transport { public void deliver(){ /*sea*/ } }
abstract class Logistics { abstract Transport createTransport(); 
  void plan(){ createTransport().deliver(); } }     // depends on abstraction
class RoadLogistics extends Logistics { Transport createTransport(){ return new Truck(); } }
```
**Use:** when the exact type is decided by config/subclass/context. **Avoid:** trivial fixed creation (`new`).

### Abstract Factory
**Problem:** create **families** of related products that must be used together (a whole UI theme, or a DB driver's connection+command+reader). **Solution:** a factory interface with a method per product; each concrete factory produces a consistent family.
```java
interface GUIFactory { Button createButton(); Checkbox createCheckbox(); }
class MacFactory implements GUIFactory { /* Mac button + Mac checkbox */ }
class WinFactory implements GUIFactory { /* Win button + Win checkbox */ }
```
**Use:** swap an entire family at once, guaranteeing compatibility. **Avoid:** when there's only one product or families never vary.

### Builder
**Problem:** an object with many (esp. optional) parameters → telescoping constructors / unreadable `new Foo(null, 3, null, true, …)`. **Solution:** a fluent builder that assembles step-by-step and validates on `build()`. Great for **immutable** objects.
```java
Pizza p = new Pizza.Builder().size("L").cheese(true).topping("mushroom").build();
```
**Use:** many optional fields, immutability, validation at construction. (See `code/Main.java`.) **Avoid:** 2–3 simple params (just use a constructor).

### Prototype
**Problem:** creating an object is expensive, and you want copies of a configured instance. **Solution:** `clone()` an existing prototype instead of building from scratch. Watch **deep vs shallow** copy — Java's `Cloneable` is a broken marker interface; prefer **copy constructors** or factory methods for interview code. **Use:** costly init, lots of similar objects, runtime-configured templates.

### Singleton
**Problem:** exactly one instance + global access (a config, a connection pool, a logger). **Solution:** private constructor + a static accessor.
```java
enum Config { INSTANCE; /* enum singleton = thread-safe, serialization-safe (Bloch's pick) */ }
// or lazy holder:
class Logger { private Logger(){} 
  private static class H { static final Logger I = new Logger(); }
  static Logger get(){ return H.I; } }   // thread-safe via classloader
```
**Thread-safety:** prefer the **enum** or **initialization-on-demand holder** idiom over hand-rolled double-checked locking. **Caution (principal-level):** Singletons are often an **anti-pattern** — global mutable state, hidden dependencies, hard to test/mock, contention. Prefer **dependency injection of a single instance** managed by a container (Class 18) over a hard Singleton.

> **Principal-level signal:** know Singleton's downsides and recommend DI-scoped singletons instead; pick Builder for many-optional-field immutables; distinguish Factory Method (one product, subclass decides) from Abstract Factory (a family).

---

## C. Structural patterns

### Adapter
**Problem:** a class's interface doesn't match what the client expects (third-party/legacy). **Solution:** a wrapper that translates one interface into another.
```java
interface MediaPlayer { void play(String file); }
class VlcLib { void playVlc(String f){…} }            // incompatible 3rd-party
class VlcAdapter implements MediaPlayer {             // adapts it
  private final VlcLib lib = new VlcLib();
  public void play(String f){ lib.playVlc(f); } }
```
**Use:** integrate incompatible/legacy/third-party code without changing it. (Object adapter via composition; class adapter via inheritance.)

### Decorator
**Problem:** add responsibilities to objects **dynamically** without subclass explosion. **Solution:** wrap the object in decorators that implement the same interface and add behavior before/after delegating. The textbook example: coffee + milk + sugar pricing; Java I/O (`BufferedInputStream(new FileInputStream(...))`).
```java
interface Coffee { double cost(); }
class Espresso implements Coffee { public double cost(){ return 2.0; } }
abstract class AddOn implements Coffee { protected final Coffee c; AddOn(Coffee c){this.c=c;} }
class Milk extends AddOn { Milk(Coffee c){super(c);} public double cost(){ return c.cost()+0.5; } }
// new Milk(new Sugar(new Espresso())) — stackable, runtime-composed
```
**Use:** orthogonal, stackable, optional features; composition over a combinatorial subclass tree. **Vs inheritance:** runtime + combinable. (In `code/Main.java`.)

### Facade
**Problem:** a complex subsystem is hard to use. **Solution:** a single simplified entry point that orchestrates the subsystem. (A `VideoConverter.convert(file, format)` hiding codecs/muxers/bitrate.)
**Use:** give clients a simple API, decouple them from subsystem internals. **Note:** a Facade doesn't hide the subsystem (advanced clients can still go deep) — it just provides the easy path. (API gateway is a Facade at the service level.)

### Proxy
**Problem:** control access to an object. **Solution:** a stand-in with the same interface that adds a layer:
- **Virtual proxy** (lazy init — don't load the 10 MB image until shown),
- **Protection proxy** (authz checks),
- **Remote proxy** (represents an object in another process/host — RPC stubs),
- **Caching proxy** (memoize results).
```java
interface Image { void display(); }
class RealImage implements Image { RealImage(String f){/*expensive load*/} public void display(){…} }
class ImageProxy implements Image { private RealImage real; private final String f; 
  ImageProxy(String f){this.f=f;}
  public void display(){ if(real==null) real=new RealImage(f); real.display(); } } // lazy
```
**Use:** lazy loading, access control, remoting, caching, logging — transparently. **Vs Decorator:** Decorator *adds behavior*; Proxy *controls access* (same interface, different intent).

### Composite
**Problem:** treat individual objects and **compositions** of objects uniformly (tree structures: files/folders, UI components, org charts). **Solution:** a common component interface for both leaves and containers; containers delegate to children.
```java
interface FsNode { int size(); }
class File implements FsNode { public int size(){ return bytes; } }
class Folder implements FsNode { List<FsNode> kids; 
  public int size(){ return kids.stream().mapToInt(FsNode::size).sum(); } }  // recursion
```
**Use:** part-whole hierarchies you want to treat uniformly. (In `code/Main.java`.)

### Bridge
**Problem:** an abstraction and its implementation both vary → inheritance gives a `ShapeColor` class explosion (`RedCircle, BlueCircle, RedSquare…`). **Solution:** split into two independent hierarchies (abstraction *has-a* implementor) and bridge via composition.
```java
interface Renderer { void renderCircle(); }              // implementation axis
abstract class Shape { protected Renderer r; }            // abstraction axis
class Circle extends Shape { void draw(){ r.renderCircle(); } }
// Shapes × Renderers without N×M classes
```
**Use:** two (or more) orthogonal dimensions of variation. (Distinct from Adapter: Bridge is designed-in up front; Adapter retrofits.)

### Flyweight
**Problem:** millions of similar objects blow up memory. **Solution:** share the **intrinsic** (common, immutable) state in flyweight objects and pass the **extrinsic** (context) state in per call. (Glyphs in a text editor share font/glyph data; positions are extrinsic. Game trees sharing piece-type data.)
**Use:** huge numbers of objects with shared immutable state → big memory savings.

> **Principal-level signal:** crisply distinguish the **confusable pairs**: Adapter (convert interface) vs Bridge (decouple two axes) vs Decorator (add behavior) vs Proxy (control access) vs Facade (simplify a subsystem). They all "wrap," but the *intent* differs — say the intent.

---

## D. Choosing & combining; anti-patterns

- Patterns combine: a Factory builds a tree of Decorators; a Facade hides an Abstract Factory; a Proxy wraps a Composite.
- **Anti-patterns to avoid:** Singleton-as-global-state; "pattern soup" (gratuitous patterns); the Blob/God object; speculative generality (abstractions for changes that never come). 
- **Heuristic:** introduce a pattern when you feel the pain it solves (a type-switch growing, a constructor exploding, a subsystem leaking) — not preemptively.

| Pain you feel | Reach for |
|---------------|-----------|
| Creating concretes hard-coded everywhere | Factory Method / Abstract Factory |
| Constructor with many optional params | Builder |
| Subclass explosion for optional features | Decorator |
| Two independent variation axes exploding | Bridge |
| Incompatible third-party interface | Adapter |
| Complex subsystem hard to use | Facade |
| Need lazy/secure/remote/cached access | Proxy |
| Part-whole tree treated uniformly | Composite |
| Millions of objects, shared state | Flyweight |

---

## Interview drill-down Q&A

1. **"Factory Method vs Abstract Factory?"** Factory Method = one product, subclass decides the concrete type. Abstract Factory = a *family* of related products produced consistently together.
2. **"When Builder over a constructor?"** Many (often optional) parameters + immutability + validation at build; avoids telescoping constructors and unreadable arg lists.
3. **"Why is Singleton often an anti-pattern, and the alternative?"** Global mutable state, hidden deps, hard to test, contention; prefer a single instance managed by DI/container with a defined scope.
4. **"Decorator vs inheritance for add-ons?"** Decorator composes at runtime and stacks combinatorially without a subclass per combination; inheritance is static and explodes.
5. **"Decorator vs Proxy — same structure, different intent?"** Decorator adds new behavior/responsibilities; Proxy controls access (lazy/auth/remote/cache) with the same interface.
6. **"Adapter vs Bridge?"** Adapter retrofits an incompatible interface after the fact; Bridge is a planned separation of an abstraction from its implementation to vary independently.
7. **"Where have you seen Decorator in the JDK?"** `java.io` streams (`BufferedInputStream(new FileInputStream(...))`), `Collections.unmodifiableList`.
8. **"How does Composite simplify a file system?"** Files (leaves) and folders (containers) share a component interface; `size()`/operations recurse uniformly, no type-checking.
9. **"What problem does Flyweight solve and how?"** Memory blowup from many similar objects; share intrinsic immutable state, pass extrinsic state per operation.
10. **"How do you avoid pattern soup?"** Apply a pattern only when its specific pain appears and the change axis is likely; the simplest design that's open to *probable* change wins.
11. **"Make a thread-safe Singleton in Java."** Enum singleton (simplest, serialization/reflection-safe) or initialization-on-demand holder idiom (lazy + threadsafe via classloader).
12. **"Facade vs API gateway?"** Same idea at different scales: both provide a simplified entry point that orchestrates/decouples clients from a complex subsystem/services.

---

## Practice exercises

1. Implement a `NotificationFactory` (Factory Method) that creates Email/SMS/Push senders from a channel enum; add a new channel without touching existing code.
2. Build a pizza-ordering system with a Builder for the pizza and Decorators for toppings/pricing. Show two different pizzas constructed.
3. Model a file system with Composite (`size()`, `print()` recurse) and add a caching Proxy that memoizes folder sizes.
4. Refactor a `RedCircle/BlueCircle/RedSquare/...` class explosion into a Bridge (Shape × Renderer).
5. Design a text editor's character storage with Flyweight: identify intrinsic vs extrinsic state and estimate the memory saved for a 1 M-character document.

---

## Further reading

- *Design Patterns* (GoF), Gamma/Helm/Johnson/Vlissides — the canonical reference.
- *Head First Design Patterns* — the most approachable treatment (Decorator/Factory/Strategy especially).
- *Effective Java*, Bloch — Items on Builder, enum Singleton, static factories.
- refactoring.guru — clear diagrams + code for every pattern.
- See [`code/Main.java`](code/Main.java) for runnable Builder, Decorator, Adapter, Composite, and Proxy demos; run instructions in [`code/README.md`](code/README.md).

---

## Graded Interview Exercise Addendum

Use after the practice exercises. This module tests **pattern recognition and restraint**, not distributed-systems estimation.

### Timed exercise (30 min)

**Prompt:** You are given five short code snippets (notification client, stream wrapper, legacy API adapter, widget family factory, document tree). For each: (1) name the pattern, (2) name one confusable alternative you rejected, (3) state the change axis the pattern protects.

### Expected artifacts

- A table: snippet → pattern → intent (one line) → confusable pair ruled out.
- One snippet where you correctly answer "no pattern needed — just a factory method / plain composition."
- A "pattern soup" counterexample: which three patterns you would *not* add and why.

### Passing criteria

- Correctly distinguishes Adapter vs Decorator vs Proxy on at least two snippets.
- Explains Factory Method vs Abstract Factory with a family-vs-single-product example.
- Does not label every `new` call as Factory or every wrapper as Decorator.

### Strong-hire criteria

- Ties each pattern to OCP: "new channel = new Adapter subclass, not edit Facade."
- Identifies when structural patterns share an interface (Decorator/Proxy/Composite) vs change it (Adapter).
- Mentions testability: Adapter hides third-party SDK; Decorator stacks cross-cutting behavior.

### Red flags

- Memorized GoF catalog with no intent reasoning.
- Cannot explain Decorator vs Proxy when both wrap the same interface.
- Adds Singleton for every shared object instead of DI/container scope.
