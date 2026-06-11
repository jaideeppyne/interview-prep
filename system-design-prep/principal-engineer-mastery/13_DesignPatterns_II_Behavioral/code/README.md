# Class 13 — Behavioral Patterns (runnable demo)

Single-file Java demo (same style as the `chess_lld_java` reference).

Run:
```bash
cd 13_DesignPatterns_II_Behavioral/code
javac Main.java
java Main
```

Patterns demonstrated:
- **Strategy** — swap pricing algorithms (regular/gold/clearance) at runtime on a `Checkout`.
- **State** — a vending machine whose `Idle`/`HasMoney` states transition between themselves and reject invalid actions (no `if (state==...)` conditionals).
- **Observer** — a stock notifies subscribed `Display`s on price change; demonstrates subscribe/unsubscribe.
- **Command** — an editor with `execute`/`undo` and a history stack (append then undo).
- **Chain of Responsibility** — a request flows through auth → rate-limit → business handlers, short-circuiting on rejection.

Each section prints its behavior so you can trace the control flow.
