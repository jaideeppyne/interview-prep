# RAPID-FIRE Q&A — Creational & Structural Design Patterns
## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff LLD flashcard bank. Interview-focused. Cover the answer, recall, reveal.

---

## Factory Method

**Q [must]:** What is the one-line intent of Factory Method?
**A:** Define an interface for creating an object but let subclasses decide which concrete class to instantiate, deferring instantiation to subclasses.

**Q [must]:** What problem does Factory Method solve?
**A:** It decouples client code from concrete product classes so new product variants can be added without modifying the client (Open/Closed).

**Q [must]:** Factory Method vs Simple Factory — are they the same?
**A:** No. Simple Factory is just a static method with a switch; Factory Method uses inheritance and polymorphic overriding of a creation method in subclasses.

**Q [must]:** What is the "creator" in Factory Method?
**A:** An abstract class/interface that declares the factory method and often contains business logic operating on the product it creates.

**Q [must]:** When does Factory Method become an anti-pattern?
**A:** When you spawn a subclass solely to change which product is created — that subclass explosion is a smell; consider a parameterized factory or Abstract Factory instead.

**Q [must]:** Give a JDK example of Factory Method.
**A:** `Collection.iterator()`, `java.util.Calendar.getInstance()`, and `java.lang.Object.toString()` overrides; classic is the `iterator()` returning subtype-specific iterators.

**Q [must]:** How does Factory Method support testing?
**A:** Subclasses can override the factory method to inject mock/stub products without touching the algorithm in the base creator.

---

## Abstract Factory

**Q [must]:** One-line intent of Abstract Factory?
**A:** Provide an interface for creating families of related/dependent objects without specifying their concrete classes.

**Q [must]:** The single most-asked distinction: Factory Method vs Abstract Factory?
**A:** Factory Method creates ONE product via inheritance/overriding; Abstract Factory creates FAMILIES of related products via object composition (a factory object with many create methods).

**Q [must]:** When do you reach for Abstract Factory over Factory Method?
**A:** When you must guarantee that products used together come from the same family (e.g., all Mac widgets vs all Windows widgets) and stay consistent.

**Q [deep]:** What is the chief weakness of Abstract Factory?
**A:** Adding a NEW product type forces changing the abstract factory interface and every concrete factory — it's open to new families, closed to new products.

**Q [deep]:** How are Abstract Factory and Factory Method related in implementation?
**A:** Concrete factory methods inside an Abstract Factory are frequently implemented as Factory Methods.

**Q [must]:** JDK example of Abstract Factory?
**A:** `javax.xml.parsers.DocumentBuilderFactory`, `javax.xml.transform.TransformerFactory`, and `java.sql.Connection` (creates Statement/PreparedStatement families).

**Q [must]:** Abstract Factory vs Builder — key difference?
**A:** Abstract Factory returns the product immediately and emphasizes product families; Builder constructs step-by-step and returns the result only at the end, emphasizing complex assembly.

---

## Builder

**Q [must]:** One-line intent of Builder?
**A:** Separate the construction of a complex object from its representation so the same process can create different representations.

**Q [must]:** What concrete problem does Builder fix?
**A:** The telescoping constructor anti-pattern and objects with many optional parameters, by replacing them with readable, fluent step-by-step construction.

**Q [must]:** What is the Director's role and is it required?
**A:** The Director encapsulates a fixed construction sequence; it's optional — the fluent-builder style common in Java often omits it and lets the client drive steps.

**Q [must]:** How does Builder enable immutability?
**A:** The product has no setters and a private constructor taking the builder; once `build()` runs, the immutable object is returned fully initialized.

**Q [must]:** When NOT to use Builder?
**A:** When the object is simple or has few fields — a constructor or factory is clearer; Builder adds boilerplate that isn't justified.

**Q [must]:** JDK example of Builder?
**A:** `StringBuilder`, `java.util.stream.Stream.Builder`, `java.lang.ProcessBuilder`, and `java.util.Locale.Builder`.

**Q [must]:** How do you enforce required fields in a fluent Builder?
**A:** Put required fields in the builder's constructor and only optional ones as chained setters, or validate in `build()` and throw on missing required state.

**Q [must]:** Builder vs Prototype — when each?
**A:** Builder assembles a complex object from parts; Prototype clones an existing fully-formed object to avoid costly construction.

---

## Prototype

**Q [must]:** One-line intent of Prototype?
**A:** Create new objects by copying an existing instance (the prototype) rather than instantiating from scratch.

**Q [must]:** Primary use case for Prototype?
**A:** When object creation is expensive (DB hit, network, heavy computation) or when classes are decided at runtime and you clone a registered prototype.

**Q [must]:** Shallow vs deep copy in Prototype — why does it matter?
**A:** Shallow copy shares mutable referenced objects between original and clone causing aliasing bugs; deep copy duplicates the object graph for true independence.

**Q [deep]:** What's wrong with Java's `Cloneable`/`Object.clone()`?
**A:** It's broken by design — `clone()` is protected, bypasses constructors, does shallow copy, and `Cloneable` is a marker with no `clone` method; copy constructors or serialization are preferred.

**Q [must]:** Prototype vs Factory Method — difference?
**A:** Factory Method instantiates via subclasses/new; Prototype produces objects by cloning an existing instance, avoiding subclass proliferation.

**Q [must]:** JDK example of Prototype?
**A:** `Object.clone()`, `ArrayList.clone()`, and `BeanUtils.cloneBean`-style copying; `java.util.ArrayList` cloning is the canonical one.

---

## Singleton

**Q [must]:** One-line intent of Singleton?
**A:** Ensure a class has exactly one instance and provide a global access point to it.

**Q [must]:** Why is eager initialization sometimes preferred?
**A:** It's inherently thread-safe (instance created at class load) and simple, ideal when the instance is cheap and always needed.

**Q [must]:** What's the bug in naive lazy Singleton under concurrency?
**A:** Two threads can both pass the null check simultaneously and create two instances — it's not thread-safe.

**Q [deep]:** How does double-checked locking work and why `volatile`?
**A:** Check null, synchronize, check null again, then create; `volatile` prevents instruction reordering so other threads never see a partially-constructed object reference.

**Q [must]:** What is the Bill Pugh / initialization-on-demand holder idiom?
**A:** A static nested holder class holds the instance; the JVM lazily loads it on first access, giving lazy, thread-safe init with no synchronization cost.

**Q [must]:** Why is enum the best Singleton in Java (per Effective Java)?
**A:** Enum provides serialization safety, reflection safety against extra instantiation, and thread-safe single instantiation for free.

**Q [must]:** How can reflection break a Singleton and how to defend?
**A:** Reflection can call the private constructor via `setAccessible(true)`; defend by throwing from the constructor if the instance already exists, or use an enum.

**Q [must]:** How can serialization break a Singleton?
**A:** Deserialization creates a new instance; implement `readResolve()` to return the existing singleton, or use enum which is serialization-safe.

**Q [must]:** Why is Singleton often called an anti-pattern?
**A:** It introduces global mutable state, hidden dependencies, tight coupling, and makes unit testing/mocking hard; DI containers managing single-instance scope are preferred.

**Q [must]:** JDK example of Singleton?
**A:** `java.lang.Runtime.getRuntime()` and `java.awt.Desktop.getDesktop()`.

**Q [must]:** Singleton vs static class — when use which?
**A:** Use Singleton when you need polymorphism, interface implementation, lazy init, or to pass the instance as an argument; static utility class for pure stateless functions.

**Q [must]:** Does Singleton work across multiple classloaders or JVMs?
**A:** No — each classloader gets its own instance and each JVM is separate, so "global" is per-classloader; distributed singletons need external coordination.

---

## Adapter

**Q [must]:** One-line intent of Adapter?
**A:** Convert the interface of a class into another interface clients expect, letting incompatible interfaces work together.

**Q [deep]:** Object Adapter vs Class Adapter?
**A:** Object Adapter uses composition (holds the adaptee) and is preferred in Java; Class Adapter uses multiple inheritance, impossible in single-inheritance Java without interfaces.

**Q [must]:** Adapter vs Decorator — intent difference?
**A:** Adapter CHANGES an interface to make it compatible; Decorator KEEPS the same interface and ADDS responsibilities.

**Q [must]:** Adapter vs Facade — difference?
**A:** Adapter makes an existing interface usable through a different expected interface; Facade defines a NEW simplified interface over a whole subsystem.

**Q [must]:** Adapter vs Proxy — difference?
**A:** Proxy keeps the same interface and controls access; Adapter deliberately provides a different interface.

**Q [must]:** When is Adapter the wrong choice?
**A:** When you can change the source — fixing the interface directly is better than wrapping; Adapter is for code you don't own (legacy/third-party).

**Q [must]:** JDK example of Adapter?
**A:** `java.util.Arrays.asList()`, `java.io.InputStreamReader` (byte stream → char stream), and `javax.xml.bind.annotation.adapters.XmlAdapter`.

---

## Decorator

**Q [must]:** One-line intent of Decorator?
**A:** Attach additional responsibilities to an object dynamically, providing a flexible alternative to subclassing for extending behavior.

**Q [deep]:** The critical question: Decorator vs Proxy?
**A:** Both wrap and share the interface, but Decorator ADDS behavior/responsibilities and is typically stacked by the client; Proxy CONTROLS access (lazy load, security, remoting) and usually manages the subject's lifecycle itself.

**Q [must]:** Decorator vs Inheritance — why prefer Decorator?
**A:** Inheritance is static and causes class explosion for feature combinations; Decorator composes behaviors at runtime in any order.

**Q [must]:** Decorator vs Composite — relationship?
**A:** Both rely on recursive composition; Composite aggregates children to treat them uniformly, while Decorator wraps a single component to add behavior (a degenerate composite with one child plus added duties).

**Q [must]:** What is the key structural requirement of Decorator?
**A:** The decorator implements the same interface as the wrapped component and holds a reference to it, delegating then augmenting.

**Q [must]:** When is Decorator a poor fit?
**A:** When wrapping order matters in confusing ways, when many small classes hurt readability, or when behavior should be a permanent attribute (use subclass/strategy).

**Q [must]:** Canonical JDK example of Decorator?
**A:** `java.io` streams — `BufferedInputStream`, `DataInputStream`, `GZIPInputStream` wrapping `InputStream`; also `Collections.synchronizedList`/`unmodifiableList`.

**Q [must]:** Why are `java.io` streams the textbook Decorator?
**A:** Each wrapper adds one capability (buffering, compression, typed reads) over the same `InputStream` interface and can be stacked arbitrarily.

---

## Facade

**Q [must]:** One-line intent of Facade?
**A:** Provide a unified, simplified interface to a set of interfaces in a subsystem, making it easier to use.

**Q [must]:** Does Facade hide the subsystem entirely?
**A:** No — it simplifies common usage but clients can still bypass it and use subsystem classes directly when they need fine-grained control.

**Q [must]:** Facade vs Adapter — restate the difference?
**A:** Facade introduces a new high-level interface to simplify a subsystem; Adapter conforms an existing interface to one the client already expects.

**Q [must]:** Facade vs Mediator — difference?
**A:** Facade is unidirectional (clients call subsystem) and the subsystem is unaware of it; Mediator centralizes bidirectional communication between peers that know the mediator.

**Q [must]:** When does a Facade become a code smell?
**A:** When it grows into a "God object" that knows about everything; that signals the subsystem boundaries are wrong.

**Q [must]:** JDK example of Facade?
**A:** `javax.faces.context.FacesContext`, `java.net.URL.openConnection()` hiding protocol handlers, and SLF4J's `LoggerFactory`.

---

## Proxy

**Q [must]:** One-line intent of Proxy?
**A:** Provide a surrogate or placeholder for another object to control access to it.

**Q [must]:** Name the main Proxy variants.
**A:** Virtual proxy (lazy/expensive creation), protection proxy (access control), remote proxy (different address space), and smart reference (extra bookkeeping like ref counting).

**Q [must]:** Proxy vs Decorator — the trap restated?
**A:** Proxy controls access and typically creates/owns its subject; Decorator enhances behavior and is given its component by the client. Intent differs even though structure is similar.

**Q [deep]:** How do you build dynamic proxies in Java?
**A:** Via `java.lang.reflect.Proxy.newProxyInstance` with an `InvocationHandler`, or CGLIB/ByteBuddy for class-based proxies (used by Spring AOP, Hibernate lazy loading).

**Q [must]:** Where does Hibernate use Proxy?
**A:** Lazy-loaded entities return proxies that hit the DB only when a field is accessed — a virtual proxy.

**Q [must]:** JDK example of Proxy?
**A:** `java.lang.reflect.Proxy`, `java.rmi.*` remote stubs, and Spring's `@Transactional`/AOP proxies.

**Q [must]:** When is Proxy overkill?
**A:** When access control or lazy loading isn't needed; the indirection adds latency and complexity for no benefit.

---

## Composite

**Q [must]:** One-line intent of Composite?
**A:** Compose objects into tree structures to represent part-whole hierarchies, letting clients treat individual objects and compositions uniformly.

**Q [must]:** What are the three roles in Composite?
**A:** Component (common interface), Leaf (no children), and Composite (holds children and delegates operations to them recursively).

**Q [deep]:** The "safety vs transparency" trade-off in Composite?
**A:** Transparent design puts add/remove in the Component interface (uniform but unsafe for leaves); safe design puts them only in Composite (type-safe but clients must distinguish nodes).

**Q [must]:** Composite vs Decorator — restate?
**A:** Composite is about aggregating many children for uniform treatment; Decorator wraps one component to add behavior.

**Q [must]:** When is Composite a bad fit?
**A:** When the hierarchy isn't truly recursive/tree-shaped, or when leaf and composite behaviors diverge so much that a uniform interface becomes leaky.

**Q [must]:** JDK example of Composite?
**A:** `java.awt.Container`/`Component`, Swing `JPanel` holding components, and `javax.swing.JMenu`/`JMenuItem`.

---

## Bridge

**Q [must]:** One-line intent of Bridge?
**A:** Decouple an abstraction from its implementation so the two can vary independently.

**Q [must]:** The classic interview pair: Adapter vs Bridge?
**A:** Adapter is applied AFTER the fact to make unrelated/incompatible interfaces work together; Bridge is designed UP-FRONT to let abstraction and implementation evolve separately.

**Q [must]:** What "two dimensions" problem does Bridge solve?
**A:** It prevents class explosion when you have two independent axes of variation (e.g., shape × rendering API) by composing them instead of multiplying via inheritance.

**Q [deep]:** How is Bridge structured?
**A:** The Abstraction holds a reference to an Implementor interface; refined abstractions and concrete implementors extend their sides independently and are wired by composition.

**Q [must]:** Bridge vs Strategy — difference?
**A:** Structurally similar (composition + delegation), but Bridge separates an abstraction hierarchy from an implementation hierarchy structurally; Strategy swaps interchangeable algorithms behaviorally.

**Q [must]:** Bridge vs Abstract Factory — can they combine?
**A:** Yes; an Abstract Factory can create and configure the right Implementor for a Bridge's Abstraction.

**Q [must]:** JDK example of Bridge?
**A:** `java.sql.DriverManager` with JDBC drivers, and the AWT peer architecture (Component abstraction over native peer implementations).

**Q [must]:** When is Bridge unnecessary?
**A:** When there's only one implementation or the abstraction won't vary independently — the extra indirection is premature abstraction.

---

## Flyweight

**Q [must]:** One-line intent of Flyweight?
**A:** Use sharing to support large numbers of fine-grained objects efficiently by minimizing memory.

**Q [deep]:** What is intrinsic vs extrinsic state in Flyweight?
**A:** Intrinsic state is shared and stored in the flyweight (immutable, context-independent); extrinsic state is passed in by the client per use (context-dependent).

**Q [must]:** Why must flyweights be immutable?
**A:** Because they're shared across many contexts; mutating shared intrinsic state would corrupt every client using that flyweight.

**Q [must]:** What manages flyweight reuse?
**A:** A flyweight factory that caches and returns existing instances for a given intrinsic key, creating new ones only when absent.

**Q [must]:** Classic Flyweight example?
**A:** Character glyphs in a text editor sharing font/shape (intrinsic) while position is extrinsic; or rendering thousands of trees in a game.

**Q [must]:** JDK example of Flyweight?
**A:** `Integer.valueOf()` caching -128..127, `String` interning, `Boolean.valueOf()`, and `Character.valueOf()`.

**Q [must]:** When does Flyweight backfire?
**A:** When extrinsic state computation cost exceeds memory saved, or objects aren't numerous enough — the factory lookup and complexity aren't worth it.

---

## Cross-Cutting & Confusable Pairs

**Q [curveball]:** Quick map: which patterns share the same interface as what they wrap?
**A:** Decorator, Proxy, and Composite all keep the component's interface; Adapter intentionally changes it; Facade introduces a brand-new one.

**Q [curveball]:** Composition over inheritance — which structural patterns embody it?
**A:** Bridge, Decorator, Proxy, Composite, and Adapter (object form) all favor composition/delegation over inheritance.

**Q [curveball]:** Which creational patterns return immediately vs build over steps?
**A:** Factory Method, Abstract Factory, and Prototype return the product in one call; Builder constructs incrementally and returns at `build()`.

**Q [curveball]:** Decorator vs Proxy vs Adapter — one-word intents?
**A:** Decorator = enhance; Proxy = control; Adapter = convert.

**Q [curveball]:** Factory Method vs Abstract Factory — one-word distinction?
**A:** Factory Method = one product via inheritance; Abstract Factory = product families via composition.

**Q [curveball]:** Which patterns most help honor the Open/Closed Principle?
**A:** Factory Method, Abstract Factory, Decorator, and Strategy let you add variants/behaviors without modifying existing code.

**Q [curveball]:** A reviewer says "this Decorator is really a Proxy." How do you decide?
**A:** Ask who controls instantiation and intent: if the wrapper manages the subject's lifecycle/access it's a Proxy; if the client stacks it to add features it's a Decorator.

**Q [curveball]:** When would you choose Builder over a static Factory with many overloads?
**A:** When there are many optional/interdependent parameters and combinatorial overloads become unreadable or ambiguous (same-type params).

**Q [curveball]:** Which patterns commonly collaborate with Abstract Factory?
**A:** Factory Methods implement its create operations, Singleton often holds the concrete factory, and Prototype can clone products instead of subclassing factories.

**Q [curveball]:** A senior-level trap: is Spring's `@Autowired` singleton a GoF Singleton?
**A:** No — Spring's default scope is one instance PER container (managed by the IoC container), not the GoF pattern that enforces one instance globally via a private constructor.

**Q [curveball]:** How do you explain "prefer DI over Singleton" in an interview?
**A:** DI gives you single-instance lifecycle management without global state, hidden coupling, or testing pain — you inject the dependency and can substitute mocks freely.

**Q [curveball]:** Which structural pattern would you use to add caching to a service without changing callers?
**A:** A Proxy (caching/virtual proxy) that wraps the real service behind the same interface and serves cached results transparently.

**Q [curveball]:** Which pattern fixes a "too many constructor parameters of the same type" bug?
**A:** Builder — named fluent setters remove positional ambiguity that constructors with several same-typed args suffer from.

**Q [curveball]:** Which pattern best simplifies onboarding to a sprawling legacy subsystem?
**A:** Facade — a curated high-level API hiding subsystem complexity while leaving direct access available for power users.
