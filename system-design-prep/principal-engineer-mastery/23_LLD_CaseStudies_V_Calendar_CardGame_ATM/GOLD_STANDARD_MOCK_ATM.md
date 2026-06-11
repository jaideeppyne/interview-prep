# Gold-Standard LLD Mock — Design an ATM (L6/L7)

> **Focus:** State pattern PIN lockout, long cents, WAL + idempotency.

---

**Interviewer:** Design an ATM system — insert card, PIN, withdraw, deposit, balance. Handle wrong PIN lockout, power failure mid-transaction, duplicate network retries. Go.

**Candidate:** I'll model the ATM as a **State pattern** machine (idle → card inserted → authenticated → transaction), store money as **long cents** (never float), and use **WAL + idempotency keys** so retries and crashes don't double-dispense.

**Assumptions:**
- Single ATM, talks to **bank host** over unreliable network.
- **3 PIN attempts** → capture card / lock session.
- Cash dispenser tracks **available bills**; ledger authoritative at host.
- Out of scope: multi-ATM cash management network.

**Interviewer:** State diagram and classes.

**Candidate:**

```
                    +-------------+
         no card    |  IdleState  |
        +---------->|             |
        |           +------+------+
        |                  | insertCard()
        |                  v
        |           +-------------+
        |           | HasCardState|---- invalid PIN x3 ---> +------------+
        |           +------+------+                         | LockedState|
        |                  | valid PIN                       +------------+
        |                  v
        |           +------------------+
        |           | AuthenticatedState|
        |           +--------+---------+
        |                    | withdraw / deposit / balance
        |                    v
        |           +------------------+
        +-----------| TransactionState  | (optional sub-states)
        ejectCard   +------------------+
```

```java
interface AtmState {
    void insertCard(AtmContext ctx, String cardId);
    void enterPin(AtmContext ctx, String pin);
    void selectTransaction(AtmContext ctx, TransactionType type, long amountCents);
    void ejectCard(AtmContext ctx);
}

final class AtmContext {
    private AtmState state = new IdleState();
    private String currentCardId;
    private int pinAttempts = 0;
    private static final int MAX_PIN_ATTEMPTS = 3;

    private final BankGateway bank;
    private final CashDispenser dispenser;
    private final TransactionLog wal;

    void setState(AtmState s) { this.state = s; }

    void insertCard(String cardId) { state.insertCard(this, cardId); }
    void enterPin(String pin)       { state.enterPin(this, pin); }
    // ...
}
```

**Interviewer:** PIN lockout — State pattern in detail.

**Candidate:**

```java
final class HasCardState implements AtmState {
    public void enterPin(AtmContext ctx, String pin) {
        boolean ok = ctx.bank().validatePin(ctx.cardId(), pin);
        if (ok) {
            ctx.resetPinAttempts();
            ctx.setState(new AuthenticatedState());
            ctx.showMenu();
        } else {
            ctx.incrementPinAttempts();
            if (ctx.pinAttempts() >= AtmContext.MAX_PIN_ATTEMPTS) {
                ctx.setState(new LockedState());
                ctx.captureCard();   // retain card
                ctx.showMessage("Card captured — too many attempts");
            } else {
                ctx.showMessage("Wrong PIN. Attempts left: "
                    + (AtmContext.MAX_PIN_ATTEMPTS - ctx.pinAttempts()));
            }
        }
    }

    public void insertCard(AtmContext ctx, String cardId) {
        throw new IllegalStateException("card already inserted");
    }
}

final class LockedState implements AtmState {
    public void enterPin(AtmContext ctx, String pin) {
        ctx.showMessage("Card locked. Contact bank.");
    }
    public void insertCard(AtmContext ctx, String cardId) {
        ctx.showMessage("Remove captured card at branch.");
    }
    // all ops blocked
}

final class IdleState implements AtmState {
    public void insertCard(AtmContext ctx, String cardId) {
        ctx.setCardId(cardId);
        ctx.resetPinAttempts();
        ctx.setState(new HasCardState());
        ctx.promptPin();
    }
}
```

**Why State not if-else:** each state **rejects invalid ops** locally — `AuthenticatedState.insertCard` is no-op/error without a global `if (locked)`. Adding **MaintenanceState** = new class, not growing switch.

**Interviewer:** Money — long cents. Show withdraw.

**Candidate:**

```java
/** All money in minor units — USD cents */
record Money(long cents) {
    Money {
        if (cents < 0) throw new IllegalArgumentException("negative");
    }
    static Money ofDollars(long dollars) { return new Money(dollars * 100); }
}

final class WithdrawalService {
    public void withdraw(AtmContext ctx, long amountCents, String idempotencyKey) {
        // 0. Feasibility before any account mutation
        if (!ctx.dispenser().canDispense(amountCents)) {
            ctx.showMessage("Cannot make amount from ATM inventory");
            return;
        }

        // 1. WAL: intent record BEFORE host call or dispense
        wal.append(WalEntry.pending(idempotencyKey, ctx.cardId(), amountCents));

        try {
            // 2. Host authorize/hold — idempotent, reserves funds, NO debit yet
            HostResult hold = ctx.bank().authorize(
                ctx.cardId(), amountCents, idempotencyKey);

            if (hold.status() == ALREADY_PROCESSED) {
                reconcileAndDispense(ctx, idempotencyKey, amountCents);
                return;
            }
            if (!hold.approved()) {
                wal.append(WalEntry.failed(idempotencyKey));
                ctx.showDeclined(hold.reason());
                return;
            }

            // 3. Dispense cash — irreversible act BEFORE commit
            try {
                ctx.dispenser().dispense(amountCents);
            } catch (DispenseException e) {
                ctx.bank().release(hold.txnId(), idempotencyKey);  // release hold, not reverse debit
                wal.append(WalEntry.failed(idempotencyKey));
                ctx.showMessage("Dispense failed — hold released");
                return;
            }

            // 4. Commit debit only after confirmed dispense
            ctx.bank().commit(hold.txnId(), idempotencyKey);
            wal.append(WalEntry.completed(idempotencyKey));

        } catch (NetworkException e) {
            // WAL stays PENDING — recovery on reboot; never auto-commit
            ctx.showMessage("Transaction status unknown — check statement");
        }
    }
}
```

**Never `double`/`float`** — `0.1 + 0.2` bugs kill ledger trust.

**Interviewer:** WAL recovery — power fails after host hold, before dispense.

**Candidate:**

**On ATM boot:**

```java
final class WalRecovery {
    void replay(TransactionLog wal, BankGateway bank, CashDispenser dispenser) {
        for (WalEntry e : wal.pendingEntries()) {
            HostStatus status = bank.inquire(e.idempotencyKey());
            switch (status) {
                case HOLD_PLACED -> {
                    if (dispenser.canDispense(e.amountCents())) {
                        dispenser.dispense(e.amountCents());
                        bank.commit(e.hostTxnId(), e.key());   // commit only after dispense
                        wal.append(WalEntry.completed(e.key()));
                    } else {
                        bank.release(e.hostTxnId(), e.key());  // release hold, no debit
                        wal.append(WalEntry.failed(e.key()));
                        alertOps();
                    }
                }
                case COMMITTED -> wal.append(WalEntry.completed(e.key())); // dispense unknown → reconcile
                case NOT_FOUND -> wal.append(WalEntry.failed(e.key()));
                case PENDING -> /* leave for ops or retry inquire */;
            }
        }
    }
}
```

**Ordering invariant:** hold → dispense → commit; WAL `PENDING` before host call → we always know intent. **Idempotency key** = `(cardId, sessionId, txnSeq)` client-generated or ATM monotonic.

**Host side:** `idempotency_key UNIQUE` — duplicate authorize/commit returns same `txn_id` without double-hold or double-debit.

**Interviewer:** Idempotency — user taps withdraw twice, two requests same second.

**Candidate:**

```java
final class AuthenticatedState implements AtmState {
    private long txnSeq = 0;

    public void selectTransaction(AtmContext ctx, TransactionType type, long amountCents) {
        String key = ctx.cardId() + ":" + ctx.sessionId() + ":" + (++txnSeq);
        // UI debounce + same key if user double-taps within 2s:
        key = ctx.currentTxnKey().orElse(key);
        ctx.withdrawService().withdraw(ctx, amountCents, key);
    }
}
```

**UI layer:** disable button after first press; **protocol layer:** idempotency key dedupes network retry.

**Interviewer:** Deposit — cash acceptor.

**Candidate:** Simpler path — accept bills → count → WAL `PENDING` → host `credit(idempotencyKey)` → complete. **No dispense** — if crash after credit, WAL `COMPLETED` on recovery without mechanical action. Asymmetric risk vs withdraw.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **State pattern for PIN flow** — lockout localized in `LockedState`. *Trade-off:* more classes than enum switch.

2. **long cents everywhere** — exact arithmetic. *Trade-off:* display formatting at UI only.

3. **WAL before external side effect** — crash recoverable. *Trade-off:* disk append latency (tiny vs network).

4. **Idempotency keys end-to-end** — ATM + host dedupe. *Trade-off:* key storage TTL at host.

5. **Hold → dispense → commit** — never commit debit before dispensing. *Trade-off:* release hold (not reverse debit) if dispense fails.

6. **3-strike PIN** — security vs UX; configurable in `AtmConfig`.

**One-liner:** State machine gates PIN attempts, cents avoid float bugs, and WAL plus idempotency keys ensure hold → dispense → commit so a crash or retry never pays cash without a matching commit.

**Interviewer:** Strong LLD. Thanks.

**Candidate:** Thank you — ATMs are finite state machines where the WAL is the only honest record of what you meant to do before the network lied.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
