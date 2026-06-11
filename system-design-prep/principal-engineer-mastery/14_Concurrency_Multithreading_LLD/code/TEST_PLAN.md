# Test Plan — Concurrency

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- Concurrent operations preserve the documented invariant.
- No data race is required for correctness.
- Threads terminate; tests do not depend on sleep-only timing.
- Interrupts are handled or restored.
- Contention behavior is explained: coarse lock, fine lock, or CAS.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
