# Class 18 — Mini Dependency-Injection Container (runnable)

Run:
```bash
cd 18_API_Design_Frameworks_MachineCoding/code
javac Main.java
java Main
```

A working DI container built from scratch — the core of what Spring/Guice do:

- **Register bindings** — `interface → implementation` (`OrderRepository → InMemoryOrderRepository`, etc.).
- **Recursive autowiring** — resolving `OrderService` sees its constructor needs `(OrderRepository, PricingService)` and constructs them automatically (greediest-constructor selection via reflection).
- **Constructor injection** — dependencies are `final` and the object is always valid.
- **Singleton scope** — `@Singleton` annotation (or explicit registration) caches one instance; repeated `get` returns the same object.
- **Prototype scope** — `Scope.PROTOTYPE` creates a fresh instance on every `get` (e.g. `RequestContext`).
- **Circular-dependency detection** — a deliberately cyclic `A↔B` pair throws a clear error instead of stack-overflowing.

What the output shows: an order graph wired and used, proof of singleton sharing, prototype instances differ, and a caught circular-dependency error.

The lecture (`LECTURE.md`) covers REST/gRPC API design, framework/plugin (SPI) extensibility, and the machine-coding rubric + 90-minute approach.