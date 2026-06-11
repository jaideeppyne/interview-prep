# Test Plan — Games / Splitwise / BookMyShow

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- BookMyShow seat hold prevents double booking under concurrent attempts.
- Expired holds cannot be confirmed unless the policy explicitly allows grace.
- Payment callback is idempotent.
- Splitwise rounding preserves total owed amount.
- Game state rejects illegal moves and reaches terminal state correctly.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
