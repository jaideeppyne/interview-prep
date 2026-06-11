# Test Plan — Design Patterns I

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- Builder rejects invalid mandatory fields and preserves immutability.
- Decorator composition order is explicit and pricing/result is deterministic.
- Adapter translates legacy/provider result without leaking legacy types.
- Composite recursive size/print handles nested empty and non-empty trees.
- Proxy lazy-loads exactly once and delegates consistently.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
