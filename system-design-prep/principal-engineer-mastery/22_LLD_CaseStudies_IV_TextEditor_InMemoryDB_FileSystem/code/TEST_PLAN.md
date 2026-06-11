# Test Plan — Text Editor / In-Memory DB / File System

Use this as the acceptance checklist after compiling and running `Main.java`. Prefer deterministic assertions over console-only inspection.

## Core invariants

- Text editor undo/redo works across insert/delete sequences.
- Gap buffer or editor cursor invariants hold after edge-position edits.
- KV store TTL expiration and eviction order are deterministic.
- Filesystem tree rejects invalid parent/child operations.
- Command registry rejects unknown commands cleanly.

## Required test categories

- Happy path for the main workflow.
- Boundary cases: empty input, single item, capacity limits, duplicate operations.
- Negative cases: invalid state transition, bad input, unsupported type.
- Concurrency cases where the module claims thread-safety.
- Extension case that proves Open/Closed behavior.

## Interview standard

In a real machine-coding round, say the invariants before coding, write the simplest deterministic tests first, and only then add optional features. Console output is acceptable for a demo, but the design should be easy to convert into assertions.
