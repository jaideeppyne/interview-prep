# Class 16 — Splitwise + BookMyShow (full runnable LLD)

Run:
```bash
cd 16_LLD_CaseStudies_II_Games_Splitwise_BookMyShow/code
javac Main.java
java Main
```

A complete expense-splitting engine plus a minimal concurrent seat-booking demo:

- **Strategy** — `SplitStrategy` with `EqualSplit`, `ExactSplit`, `PercentSplit`; each validates its own inputs. Adding a new split type is one class (Open/Closed).
- **Money in long cents** — no floating-point drift; `PercentSplit` distributes remainder cents to the last participant (same pattern as `EqualSplit`).
- **Information Expert** — `ExpenseManager` owns the net-balance map; each expense updates payer (+) and participants (−).
- **Greedy debt simplification** — matches the biggest creditor with the biggest debtor repeatedly to minimize settle-up transactions.
- **BookMyShowSeat** — per-seat `AtomicReference` CAS; 10-thread stress test proves exactly 5 holds on 5 seats (no double-booking).

The **Games** (chess/tic-tac-toe — model on the `chess_lld_java` reference) designs are written up in the class `LECTURE.md`. The seat-booking CAS pattern is runnable here and reuses the same `AtomicReference` approach shown in Class 15's Parking Lot.