# Class 12 — Creational & Structural Patterns (runnable demo)

Single-file Java demo (same style as the `chess_lld_java` reference project).

Run:
```bash
cd 12_DesignPatterns_I_Creational_Structural/code
javac Main.java
java Main
```

Patterns demonstrated:
- **Builder** — immutable `Pizza` with required + optional fields, validated at `build()`.
- **Factory Method** — `NotifierFactory` maps a `Channel` enum to a concrete `Notifier`; new channels are additive.
- **Decorator** — stackable coffee add-ons (`Sugar(Milk(Espresso))`) computing cost/description.
- **Adapter** — `LegacyLoggerAdapter` exposes an incompatible 3rd-party logger via our `AppLogger` interface.
- **Composite** — file system where `size()` recurses uniformly over files (leaves) and folders (containers).
- **Proxy** — virtual/lazy `ImageProxy` defers the expensive `RealImage` load until first `display()`.

Expected output ends with the proxy loading `photo.jpg` only on the first `display()` call, then reusing it.
