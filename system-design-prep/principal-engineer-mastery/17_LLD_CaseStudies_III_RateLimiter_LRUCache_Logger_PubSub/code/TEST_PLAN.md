# Test Plan — Rate Limiter / LRU / Logger / PubSub

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- LRU get/put update recency correctly and never exceed capacity.
- Rate limiter allows bursts up to capacity and refills according to monotonic time.
- Async logger behavior is explicit when queue is full.
- Pub/Sub isolates slow or failing subscribers.
- Delivery and ordering semantics are tested, not assumed.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
