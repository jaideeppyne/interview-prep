# Class 23 — Calendar/Scheduler, Card Game, ATM (runnable)

Run:
```bash
cd 23_LLD_CaseStudies_V_Calendar_CardGame_ATM/code
javac Main.java
java Main
```

Three LLD designs, runnable:

- **Meeting Scheduler** — interval-overlap **conflict detection** (rejects double-booking) and **find-earliest-common-free-slot** with merged busy intervals across calendars.
- **Card Game** — a 52-card deck with **Fisher–Yates shuffle**, `deal()` removes cards from the deck, and a **Strategy-based hand evaluator** including the Ace-low wheel straight (A-2-3-4-5).
- **ATM** — a **State machine** (Idle → Authenticated) with **atomic debit-then-dispense** using `long balanceCents`; `dispense()` throws on jam and the balance is rolled back.

The lecture (`LECTURE.md`) covers recurrence-rule (RRULE) expansion, interval trees, time zones/DST, and the deeper ATM compensation/Saga handling; the `PRINCIPAL_DEEPDIVE.md` has the interview-only drilling.