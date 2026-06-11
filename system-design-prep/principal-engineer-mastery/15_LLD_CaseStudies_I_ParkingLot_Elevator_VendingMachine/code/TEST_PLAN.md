# Test Plan — Parking Lot / Elevator / Vending Machine

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- No two tickets can hold the same spot under concurrent park calls.
- Vehicle-to-spot fit matrix is correct.
- Unpark releases exactly one occupied spot and computes fee correctly.
- Elevator request ordering follows the documented scheduling policy.
- Extension tests cover EV charging, reserved spots, or multi-gate parking.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
