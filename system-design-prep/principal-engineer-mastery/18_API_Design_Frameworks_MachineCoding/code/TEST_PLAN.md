# Test Plan — API / Frameworks / Machine Coding

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- API validation distinguishes bad input, auth failure, not found, conflict, and server error.
- DI container detects missing bindings and scoped singleton behavior.
- Repository/service boundaries are testable with fake implementations.
- Idempotency and retry behavior are covered where relevant.
- Acceptance test exercises the primary user workflow end to end.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
