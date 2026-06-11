# Test Plan — Calendar / Card Game / ATM

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- Calendar recurrence handles timezone/DST and conflict detection edge cases.
- Card deck shuffle produces valid deck with no duplicates or missing cards.
- Hand evaluator is deterministic for known fixtures.
- ATM state transitions reject invalid operations.
- Cash dispense failure leaves audit/ledger state reconcilable.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
