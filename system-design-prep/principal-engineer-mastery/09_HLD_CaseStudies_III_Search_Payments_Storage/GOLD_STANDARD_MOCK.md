# Gold-Standard Mock Interview — Design a Payment System (No Double-Charge, Exactly-Once Effect)

**Level:** FAANG Principal / Staff (L6/L7)
**Outcome target:** STRONG HIRE
**Focus:** Correctness reasoning — idempotency, exactly-once effect against external PSPs, immutable double-entry ledger, reconciliation as the safety net.

---

**Interviewer:** Let's design a payment system. The headline requirement is that a customer must never be double-charged, and every successful payment must have exactly-once effect on the customer's money and on our ledger. Take it wherever you want, but I'll keep pulling on correctness. Where do you start?

**Candidate:** Before I draw anything, I want to nail down scope and what "correct" means here, because in payments the failure modes are the design. Let me ask a handful of clarifying questions, state assumptions, and then I'll size it, define the API, the architecture, the data model, the state machine, and finally spend most of our time on the exactly-once story — which is the actual heart of this problem.

First, the clarifiers:

1. **What flow are we building?** Card-not-present e-commerce checkout — a customer paying a merchant — versus, say, peer-to-peer wallet transfers or payouts. I'll assume **card checkout against external Payment Service Providers (PSPs)** like Stripe, Adyen, or direct card networks, because that's where the exactly-once-against-an-external-system problem is hardest.

2. **Are we the merchant of record or a payments platform** serving many merchants? I'll assume a **platform** — we move money on behalf of merchants — because it forces us to take the ledger seriously.

3. **Authorize-and-capture, or sale?** Cards distinguish **authorization** (hold funds) from **capture** (actually move them). I'll assume we support **auth then capture** since that's the general case; immediate sale is a degenerate version.

4. **Do we own the money or just orchestrate?** I'll assume we **orchestrate external PSPs** and keep an **internal ledger of record**. We are not a bank; the PSP and the networks hold real funds. Our ledger is the authoritative record of what *we believe* happened, reconciled against the PSP.

5. **Consistency expectation?** I'll assume: **strongly consistent where money is** (a charge either happened exactly once or not at all, no ambiguity that survives), **eventually consistent everywhere else** (analytics, notifications, merchant dashboards).

**Interviewer:** Good. Assume card checkout, platform, auth+capture, external PSPs, internal ledger of record. What are the hard constraints?

**Candidate:** Let me write down the non-negotiables, because these drive every later decision:

- **No double-charge.** A retry, a network blip, or a duplicate user click must never produce two charges for one intent.
- **Exactly-once *effect*.** I'm deliberate about the word "effect." We cannot guarantee exactly-once *delivery* of a network call to an external PSP — that's impossible over an unreliable network. What we *can* guarantee is exactly-once *effect*: at most one charge results, and our ledger reflects reality exactly once. The trick is making the operation **idempotent** so that delivering it one or five times yields one effect.
- **No money created or destroyed.** Every cent that leaves one place lands somewhere. This is why I'll use a double-entry ledger — it's not bookkeeping aesthetics, it's a correctness invariant.
- **Durable intent.** We must never lose the record that a customer *tried* to pay, even if we crash mid-flight. Losing intent is how you double-charge.
- **Auditability.** Every state transition is reconstructable. Regulators and disputes demand it.

Non-goals for this session: fraud/risk scoring, FX, the full dispute/chargeback lifecycle, PCI tokenization internals — I'll assume card data is tokenized by the PSP and we never touch a PAN. I'll mention these where they intersect correctness but won't design them.

---

## Estimation — sizing the correctness-critical paths

**Interviewer:** Give me a sense of scale.

**Candidate:** Let me size a large platform so I know where the pressure is.

- Say **10,000 payments/sec at peak** (Black Friday-ish for a big platform). Average maybe 2,000/sec.
- Each payment is a **multi-step orchestration**: create intent, authorize at PSP, capture, ledger writes. Call it ~6 internal state writes per payment. So ~**60,000 ledger/state writes/sec** at peak.
- **Read:write is modest** on the write path but status polling and idempotency lookups dominate reads — a client may poll, retry, and we check idempotency on every attempt. Call it 5-10x reads.
- **Storage:** a payment record + ledger entries is maybe ~2 KB. At 2,000/sec average × 86,400 sec ≈ **170M payments/day** at peak-adjacent load; realistically tens of millions/day. Over years that's **tens of TB of immutable ledger** — append-only, never updated, perfectly partitionable by time.
- **Latency:** checkout is synchronous to the user, but the slow part is the PSP round-trip (100-800ms, occasionally seconds). So our own overhead must be small — single-digit ms for idempotency check and intent persist — and we must **tolerate PSP slowness without holding locks**.

The takeaway: the bottleneck isn't raw QPS, it's **correctness under partial failure** at the PSP boundary, and **write integrity** on the ledger. That's where I'll invest.

---

## API design

**Interviewer:** Show me the API.

**Candidate:** The single most important design decision in the whole API is the **idempotency key**, so I'll lead with it.

```
POST /v1/payments
Headers:
  Idempotency-Key: <client-generated UUID>   <-- REQUIRED, not optional
  Authorization: Bearer <merchant token>
Body:
  {
    "amount": 4999,                 // minor units (cents). Integers, never floats.
    "currency": "USD",
    "payment_method_token": "tok_...",   // PSP token, never raw card
    "merchant_id": "m_123",
    "customer_id": "c_456",
    "capture": "automatic" | "manual",
    "metadata": { "order_id": "..." }
  }

Response 200/201:
  {
    "payment_id": "pay_789",
    "status": "requires_capture" | "succeeded" | "processing" | "failed",
    "amount": 4999,
    "created_at": "..."
  }
```

Supporting endpoints:

```
POST /v1/payments/{id}/capture     // capture a prior auth (also idempotent)
POST /v1/payments/{id}/refund      // refunds carry their own Idempotency-Key
GET  /v1/payments/{id}             // status, for polling
```

Three rules I'll defend later:

1. **The Idempotency-Key is client-generated and required.** The client mints a UUID *before* the first attempt and reuses the *same* key on every retry of *that same logical payment*. This is the linchpin of no-double-charge. The server, not the client, is responsible for enforcing at-most-once.

2. **Money is always in integer minor units.** Floats are a correctness bug waiting to happen. No `4999/100.0` anywhere.

3. **`POST` is safe to retry here precisely because of the idempotency key.** Without it, retrying a POST is dangerous; with it, retrying is *the expected behavior*.

**Interviewer:** Why client-generated? Why not have the server hand out a key first?

**Candidate:** Because the dangerous window is *before* the server has acknowledged anything. If the client says "give me a key," and that call times out, the client doesn't know if it got a key — and now it has to retry the key-fetch, and we're back to the same ambiguity one layer up. You can never bootstrap your way out of network uncertainty by adding a round-trip; you just move the uncertainty.

The client already has a natural moment of certainty: the user clicked "Pay" exactly once for one cart. At that instant, *on the client*, we mint one UUID and bind it to this checkout attempt. Every subsequent retry — by the SDK, by the user refreshing, by our load balancer replaying — carries that same key. The key *is* the identity of the intent, generated at the only place that knows the intent is singular: the origin.

---

## Architecture

**Interviewer:** Draw the system.

**Candidate:**

```
                        Idempotency-Key (client UUID)
   [ Client/SDK ] ───────────────────────────────────────────┐
        │  retries reuse the SAME key                         │
        ▼                                                     ▼
   ┌──────────────┐        ┌───────────────────────────────────────────┐
   │  API Gateway │───────▶│            PAYMENT SERVICE                  │
   │  (auth, rate │        │  ┌─────────────────────────────────────┐   │
   │   limit)     │        │  │ 1. Idempotency layer (key store)    │   │
   └──────────────┘        │  │    - lookup key -> return saved resp│   │
                           │  │    - else INSERT key (unique)       │   │
                           │  ├─────────────────────────────────────┤   │
                           │  │ 2. Orchestrator / Saga coordinator  │   │
                           │  │    payment state machine            │   │
                           │  └─────────────────────────────────────┘   │
                           └───────┬───────────────┬───────────────┬────┘
                                   │ (1) record    │ (2) call      │ (3) ledger
                                   │     intent    │     PSP       │     writes
                                   ▼               ▼               ▼
                    ┌──────────────────┐  ┌──────────────┐  ┌────────────────────┐
                    │  PAYMENT STORE   │  │  PSP ADAPTER │  │  LEDGER SERVICE     │
                    │  (payments +     │  │  (Stripe/    │  │  immutable          │
                    │   idempotency    │  │   Adyen ...) │  │  double-entry       │
                    │   keys, RDBMS)   │  └──────┬───────┘  │  append-only store  │
                    └──────────────────┘         │          └─────────┬──────────┘
                                                 ▼                    │
                                       ┌──────────────────┐          │
                                       │ External PSP /   │          │
                                       │ Card Networks    │          │
                                       │ (REAL MONEY)     │          │
                                       └────────┬─────────┘          │
                                                │ webhooks +         │
                                                │ settlement files   │
                                                ▼                    ▼
                                       ┌─────────────────────────────────────┐
                                       │       RECONCILIATION SERVICE        │
                                       │  compares: our ledger  vs  PSP      │
                                       │  - finds orphans / unknowns         │
                                       │  - finds missing captures           │
                                       │  - emits repair / alert events      │
                                       └─────────────────────────────────────┘

   Async fan-out (eventual consistency): payment events ──▶ Kafka ──▶
        notifications, merchant dashboards, analytics, fraud, tax
```

The shape of the correctness argument is visible in the picture:

- **Idempotency layer** is the front door — it's how a retried request collapses into one effect.
- **Payment store** holds durable intent and the state machine; it's a transactional RDBMS because money wants ACID.
- **PSP adapter** is the only place that talks to the outside world where real money moves — and it's the only place where exactly-once is genuinely *hard*, because we don't control the other side.
- **Ledger service** is the immutable, double-entry record of truth.
- **Reconciliation service** is the **safety net** — the assumption baked into the whole design is that the online path *will* occasionally fail to know the truth, and reconciliation is how we converge to it. I'll come back to this; it's not an afterthought, it's load-bearing.
- Everything to the right of the Kafka bus is **eventually consistent** and explicitly not on the critical money path.

**Interviewer:** Why is the payment store a relational DB and not something horizontally scalable from the start?

**Candidate:** Because the money path needs **transactions and a uniqueness constraint I can trust**. The idempotency key enforcement is `INSERT ... ON CONFLICT` on a unique index — that single atomic operation is what makes concurrent duplicate requests safe. I want that guarantee from the storage engine, not bolted on. Modern relational stores (or NewSQL like Spanner/CockroachDB) give me that *and* horizontal scale, and the data partitions cleanly by `payment_id` / time. I'd reach for an eventually-consistent store only on the read/analytics side, never for the authoritative payment and ledger records.

---

## Data model — immutable double-entry ledger

**Interviewer:** Show me the schema, and convince me about the ledger.

**Candidate:** Two parts: the orchestration tables and the ledger.

**Orchestration / idempotency:**

```
TABLE idempotency_keys
  key             UUID         PRIMARY KEY        -- client-generated
  request_hash    BYTEA                           -- hash of the request body
  payment_id      UUID                            -- the resource it created
  response_code   INT
  response_body   JSONB                           -- the saved response to replay
  state           ENUM(in_progress, completed)
  created_at      TIMESTAMPTZ
  expires_at      TIMESTAMPTZ                      -- e.g. 24h retention

TABLE payments
  payment_id      UUID PRIMARY KEY
  idempotency_key UUID  UNIQUE
  merchant_id     UUID
  amount          BIGINT          -- minor units
  currency        CHAR(3)
  status          ENUM(...)       -- the state machine, below
  psp_intent_id   TEXT            -- our key we sent TO the psp (also idempotent)
  psp_ref         TEXT            -- the psp's id once known
  version         INT             -- optimistic concurrency
  created_at / updated_at
```

**Ledger — immutable, append-only, double-entry:**

```
TABLE ledger_accounts
  account_id   UUID PK
  type         ENUM(customer_receivable, psp_clearing, merchant_payable,
                    platform_fee, ...)
  currency     CHAR(3)

TABLE ledger_entries           -- IMMUTABLE. No UPDATE, no DELETE. Ever.
  entry_id     UUID PK
  transaction_id UUID          -- groups the legs of one balanced transaction
  account_id   UUID
  direction    ENUM(debit, credit)
  amount       BIGINT          -- always positive; direction carries the sign
  created_at   TIMESTAMPTZ
  -- INVARIANT: per transaction_id, SUM(debits) == SUM(credits)
```

Now the defense, because I expect you to push here.

**Why double-entry and not a `balance` column on an account?**

Three reasons, all about correctness:

1. **The invariant is self-checking.** With double-entry, every transaction balances: debits equal credits. At any moment I can run `SUM(debits) - SUM(credits)` across the whole ledger and it must equal zero. If it doesn't, I have a bug or corruption, and I know *immediately*. A bare `balance` column has no such global invariant — a lost update silently corrupts it and nothing tells you.

2. **It's append-only, so it's auditable and concurrency-safe.** A `balance` column is a hot mutable cell: read-modify-write, contention, lost updates, and no history. Append-only entries never update in place. The balance is a *derived* quantity — `SUM` of entries — which means there's no update to lose. History is the data; you can reconstruct the balance at any past instant for a dispute or audit.

3. **It models reality.** Money always moves *from* somewhere *to* somewhere. A charge isn't "+$50 appears"; it's "$50 debit customer-receivable, $50 credit psp-clearing." Forcing every movement to name both sides makes it impossible to accidentally create or destroy money. That's the core correctness property a payment system exists to protect.

A successful capture posts one balanced transaction. **Remainder-cent policy (canonical):** compute `platform_fee = round(amount × rate)` in minor units first; `merchant_payable = amount − platform_fee` — the merchant absorbs any remainder so Σ debits = Σ credits always holds. At 1% on 4999¢: fee = round(49.99) = 50¢, merchant = 4949¢.

```
transaction_id = T1
  DEBIT   psp_clearing        4999
  CREDIT  merchant_payable    4949
  CREDIT  platform_fee          50
  (4999 == 4949 + 50  -> balanced)
```

If I ever need to "correct" something, I do **not** edit an entry — I post a **reversing** transaction. The original stays as a permanent fact. Immutability plus reversal is how you stay auditable and never lose the trail.

---

## Payment state machine

**Interviewer:** What are the states?

**Candidate:** The state machine is where idempotency and recovery live, so I keep it explicit and persisted on every transition.

```
                 ┌─────────┐
                 │ CREATED │  intent recorded, idempotency key INSERTed
                 └────┬────┘
                      │ call PSP authorize
                      ▼
              ┌───────────────┐   PSP says no / declined
              │  AUTHORIZING  │──────────────────────────────▶ ┌────────┐
              └───────┬───────┘                                │ FAILED │
                      │ PSP auth OK                            └────────┘
                      ▼
            ┌───────────────────┐
            │ REQUIRES_CAPTURE  │  (or auto-capture -> straight on)
            └─────────┬─────────┘
                      │ capture
                      ▼
              ┌───────────────┐
              │  CAPTURING    │
              └───────┬───────┘
                      │ capture OK + ledger posted
                      ▼
                ┌───────────┐
                │ SUCCEEDED │ ── refund ──▶ PARTIALLY_REFUNDED / REFUNDED
                └───────────┘

  Special: any PSP call can return UNKNOWN (timeout). That does NOT move us
  to FAILED. It moves us to a "pending verification" sub-state where the
  ONLY allowed next action is QUERY the PSP (never blind re-authorize).
```

The critical design rule: **a timeout is not a failure.** `FAILED` means "the PSP told us no." A timeout means "we don't know," which is a completely different state with completely different allowed transitions. Conflating those two is the classic double-charge bug — you time out, assume failure, retry, and now you've authorized twice.

Every transition is persisted with optimistic concurrency (`version`), so two concurrent workers can't both advance the same payment.

---

## Saga + compensation

**Interviewer:** This spans multiple services. How do you keep it consistent without a distributed transaction across the PSP?

**Candidate:** I can't run a 2-phase commit across an external PSP — they won't enlist in my transaction, and even if they did, holding a prepare across a flaky network is a liveness disaster. So this is an **orchestration-based Saga**: a coordinator drives a sequence of local-transactional steps, each with a defined **compensation**.

```
Step 1: Record intent          | Local TX on payment store.
        (CREATED)              | Compensation: mark abandoned (safe, no money moved).

Step 2: Authorize at PSP        | External call with our idempotency key.
                                | Compensation: VOID the authorization (release hold).

Step 3: Capture at PSP          | External call (idempotent).
                                | Compensation: REFUND (you can't un-capture; you reverse).

Step 4: Post to ledger          | Local TX, double-entry, balanced.
                                | Compensation: post a reversing transaction.

Step 5: Emit event to Kafka     | Compensation: not needed — downstream is idempotent
                                | and eventually consistent.
```

Two things make the Saga correct:

- **Compensations are themselves idempotent and never destroy history.** "Compensate a capture" is a refund — a *new* forward fact, not a deletion. "Compensate a ledger post" is a reversing entry, not an edit. The ledger only ever grows.

- **The coordinator is crash-recoverable.** Saga state lives in the payment store, not in memory. If the coordinator dies between step 2 and step 3, a recovery worker reads "this payment is in REQUIRES_CAPTURE" and resumes deterministically. Because every external step is idempotent, resuming is always safe — re-driving step 3 with the same idempotency key can't double-capture.

The Saga gives me **atomicity-of-effect without distributed locks**: either the whole thing completes, or compensations unwind it to a clean state, and at no point do I hold a lock across the PSP.

---

## DEEP DIVE 1 — The client retries after a timeout. How do you not double-charge?

**Interviewer:** Concretely: client sends `POST /payments`, we process it, but the response is lost on the way back. Client times out and retries with — you said — the same key. Walk me through *exactly* what happens, step by step, and prove there's only one charge.

**Candidate:** This is the whole ballgame, so let me be precise.

**First request arrives** with `Idempotency-Key = K`.

1. Payment service does an **atomic** `INSERT INTO idempotency_keys (key, request_hash, state) VALUES (K, hash(body), 'in_progress')`. The `key` column is the primary key, so this either succeeds (we're the first) or conflicts (someone's already here). We're first: insert succeeds. This single atomic insert is the concurrency gate.
2. We record intent, drive the Saga, authorize+capture at the PSP, post the ledger.
3. On completion we **update the idempotency row** to `state='completed'` and store the exact `response_body` and `response_code`.
4. We send `201` back to the client — **and it's lost on the network.**

**Retry arrives**, same `Idempotency-Key = K`, same body.

1. We attempt the `INSERT`. It **conflicts** on the primary key.
2. On conflict we **read the existing row.** Three cases:
   - **`state = 'completed'`:** we **replay the stored response verbatim** — same `201`, same `payment_id`. The client gets exactly what it would have gotten the first time. **Zero additional work, zero additional charge.** This is the happy path of the retry.
   - **`state = 'in_progress'`:** the original is still running concurrently. We **do not start a second execution.** We return `409 Conflict` ("a request with this key is in flight, retry shortly") or, better, block briefly and then replay. The client retries again and eventually hits `completed`.
   - We also **verify `request_hash` matches.** If the same key arrives with a *different* body (a client bug or key reuse for a different cart), we reject with `422` — the key is bound to one specific request, so reusing it for different money is an error we surface loudly rather than silently charge.

So the proof: the *only* path that performs a charge is the path that *won the atomic insert*. Every retry either replays a saved answer or is told to wait. There is exactly one winner per key, therefore exactly one charge.

**Interviewer:** What if the crash happens *after* the insert but *before* you finished the charge? The row is stuck `in_progress` forever.

**Candidate:** Right — `in_progress` must not be a tombstone. Two mechanisms:

1. **The idempotency row stores `payment_id`**, and the payment's own state machine is the real source of truth. A recovery worker scans for `in_progress` rows older than a threshold whose payment is in a non-terminal state, and **resumes the Saga** for them — which, because every step is idempotent, is safe. When the Saga reaches a terminal state, it writes the response back and flips the key to `completed`.
2. While it's mid-recovery, a client retry on K sees `in_progress` and is told to wait — it never kicks off a parallel charge. So even the crash window can't double-charge; it can only delay.

The key insight: I never rely on the client retry *or* the response being delivered for correctness. Correctness comes from the **atomic insert + the durable state machine + idempotent resume**. The network can lose anything it wants.

---

## DEEP DIVE 2 — The PSP call times out with unknown outcome. What now?

**Interviewer:** Now the genuinely scary one. You call the PSP to authorize. The call times out. You have *no idea* whether the PSP charged the card or not. What do you do?

**Candidate:** This is the case that separates a correct payment system from a broken one, and the wrong instinct — "retry the authorize" — is exactly how you double-charge. Here's the discipline:

**Rule 1: I send my *own* idempotency key to the PSP.** Every reputable PSP (Stripe, Adyen, Braintree) accepts an idempotency key on charge creation. *Before* I make the first authorize call, I generate and **persist** `psp_intent_id` on the payment row. I send that as the PSP's idempotency key. So even if I *did* blindly retry, the PSP itself would collapse the duplicate. I get a second layer of protection for free. But I don't rely on it as my primary mechanism — I design as if it weren't there.

**Rule 2: On timeout, I do NOT retry the mutating call. I QUERY.** A timeout moves the payment into the "pending verification" sub-state. The only allowed action is a **read**: `GET` the charge from the PSP by my `psp_intent_id`. There are three possible answers:

- **PSP says it succeeded** -> the card *was* charged. I advance my state machine forward (record `psp_ref`, move to `REQUIRES_CAPTURE`/`SUCCEEDED`), post the ledger. Exactly one charge, and now I know about it.
- **PSP says it doesn't exist / never happened** -> safe to retry the authorize, *with the same `psp_intent_id`*. Still at-most-once.
- **PSP still can't tell me** (their side is also degraded) -> I **leave it pending and back off.** I absolutely do not guess. The payment sits in pending-verification and the **reconciliation safety net** will resolve it (next deep dive). I'd rather a payment be slow than double-charged.

**Rule 3: query, not blind retry — because retrying a mutation under uncertainty is the bug.** The whole point is to convert an unknown into a known *before* taking any action that moves money. A timeout is missing information, and the cure for missing information is to *go get the information* (query), not to *act again* (retry) and hope.

**Interviewer:** But querying also adds latency, and the user is staring at a spinner. Isn't that a bad experience?

**Candidate:** It is, and I'll optimize the experience *without* compromising correctness. A few moves:

- I bound the synchronous wait. If verification doesn't resolve within, say, a couple seconds, I return **`status: "processing"`** to the client — an honest "we've got it, we're confirming" — rather than a fake success or a fake failure. The client polls `GET /payments/{id}` or gets a webhook when it resolves.
- This is also why **auth and capture are split**: I can authorize quickly and confirm asynchronously, decoupling the user's perceived latency from full settlement.
- Crucially, I never trade correctness for latency. Showing "success" when I don't know is how you ship a double-charge or a phantom charge. "Processing" is the truthful state, and truthful is the only acceptable answer when money is involved. A two-second spinner is a far cheaper problem than a customer charged twice and a chargeback.

---

## DEEP DIVE 3 — How do you catch what the online path missed? (Reconciliation as the safety net)

**Interviewer:** You keep invoking "reconciliation." Make it concrete. The online path has these pending-verification cases, plus presumably bugs you haven't thought of. How does reconciliation actually guarantee you converge to the truth?

**Candidate:** Right — the honest premise of this whole design is: **the online path will sometimes be wrong or uncertain, so I build a second, independent path whose entire job is to detect and repair divergence.** I treat the PSP's records as the external source of truth about what actually happened to real money, and I continuously compare our ledger against it.

There are two feeds from the PSP:

1. **Webhooks (near-real-time):** the PSP pushes events — `charge.succeeded`, `charge.failed`, `charge.refunded`. These are great for latency but **not trustworthy on their own** — webhooks can be lost, duplicated, or reordered. So I treat them as *hints* that trigger a verifying query, and I process them **idempotently** (each PSP event id applied at most once).
2. **Settlement / reconciliation files (batch, daily):** the PSP gives an authoritative end-of-day report of every transaction and the actual money settled. This is the ground truth.

The **reconciliation service** runs a continuous compare:

```
For each payment in a window:
  our_view   = state + ledger entries (what WE think happened)
  psp_view   = webhook/query/settlement (what the PSP says happened)

  classify:
   (a) match           -> nothing to do
   (b) PSP charged, we have NO record   -> ORPHAN charge
   (c) we think charged, PSP has nothing -> PHANTOM (we over-recorded)
   (d) we're pending-verification        -> RESOLVE using PSP truth
   (e) amount/currency mismatch          -> ALERT, halt auto-repair
```

How each class is handled — and this is where correctness converges:

- **(b) Orphan** — the PSP charged the customer but our online path crashed before recording it. This is the dangerous "customer was charged, we don't know" case. Reconciliation **detects it from the settlement file**, creates the payment record, posts the ledger entries, and — because the customer paid for nothing they got — either fulfills or auto-refunds per policy. The money is accounted for; nothing is lost.
- **(c) Phantom** — we recorded a charge the PSP never made (e.g., a bug double-posted). Reconciliation flags it; we post a **reversing ledger transaction** so our books match reality. Immutability means we correct by reversal, never by deletion.
- **(d) Pending-verification** — exactly the timeout cases from deep dive 2. Reconciliation is the backstop that eventually resolves every one of them against settlement truth, even if every online query failed.
- **(e) Mismatch / off-by-amount** — never auto-repaired. These halt to a human/alert, because a silent auto-fix on a money discrepancy can mask a systemic bug.

The convergence guarantee: any single online failure produces a *detectable* divergence between our ledger and the PSP, and reconciliation is the independent process that finds and repairs every such divergence. The online path optimizes for **latency**; reconciliation guarantees **eventual correctness**. Together they give exactly-once *effect* even though no single component can promise exactly-once on its own.

**Interviewer:** What's your invariant that tells you reconciliation is *working* — not silently broken itself?

**Candidate:** Two continuously-monitored invariants:

1. **Global ledger balance == 0** at all times (`SUM(debits) == SUM(credits)`). If it drifts, money was created or destroyed — page someone.
2. **`psp_clearing` account == actual PSP settled balance.** I reconcile our internal clearing account to the PSP's reported balance daily. The delta should be only in-flight items with known ages. A growing unexplained delta means reconciliation itself is falling behind, and that's a first-order alert.

If those two hold, I can state with confidence that every dollar is accounted for exactly once.

---

## PUSHBACK 1

**Interviewer:** I think you're over-engineering. Stripe already gives you idempotency keys and handles dedup. Why build your own idempotency layer and reconciliation at all? Just trust the PSP.

**Candidate:** I use the PSP's idempotency key — that's deep-dive-2 rule 1 — but I'd push back on *only* relying on it, for three reasons.

First, the PSP's key only protects the **PSP boundary**. It does nothing about *my* double-charge risk *before* I ever reach the PSP: duplicate user clicks, my own load balancer retrying, my Saga coordinator resuming after a crash. My idempotency layer dedups *my* side; the PSP's dedups *its* side. They're complementary, not redundant.

Second, I run **multiple PSPs** — for redundancy, routing, and cost. If I outsource correctness to one PSP's semantics, I've coupled my correctness to a single vendor and can't fail over. My ledger and reconciliation are vendor-neutral truth.

Third, and most important: **I am the ledger of record.** When a customer disputes a charge or a regulator audits us, "Stripe says so" is not an answer — *we* must be able to prove what happened from our own immutable books, reconciled independently. Trusting the PSP blindly means I have no independent way to detect when the PSP itself is wrong or when our integration has a bug. The reconciliation layer is exactly the independent check that catches those. So this isn't over-engineering; for a payments platform it's table stakes. I'd happily *cut* fraud scoring or multi-currency from a v1, but the idempotency layer, the double-entry ledger, and reconciliation are the irreducible core — remove any one and "no double-charge" becomes a hope, not a guarantee.

---

## PUSHBACK 2

**Interviewer:** Your synchronous "processing" state hurts conversion. Product is going to demand you just optimistically show success and reconcile later. Defend or fold.

**Candidate:** I won't fold on showing a *charge* as successful when I don't know it succeeded — that's the one place optimism is unacceptable, because the failure mode is charging a customer who sees "failed" and retries (double charge) or showing "success" to a customer we never charged (revenue loss + fulfillment of unpaid goods). But I can absolutely meet product where the risk is low:

- **Decouple authorization from fulfillment perception.** Authorize is fast and usually deterministic; the slow/uncertain part is rarer. For the common case the user sees instant success because we genuinely *got* a definitive auth. "Processing" only appears in the genuinely-uncertain minority.
- **Optimistically advance the *experience*, not the *money*.** I can let the user proceed to an order-confirmation page that says "payment confirming" while the money path finalizes — the UX moves on, but our ledger and the word "charged" only commit on real confirmation.
- **Measure it.** The uncertain-outcome rate is small (PSP timeouts are rare). I'd show product the actual number and the cost of a double-charge incident (chargebacks, fines, trust, support load) versus the conversion delta on a sub-1% slice. That's a data-driven trade, and it almost always favors correctness.

So: optimistic on *experience*, never on *the assertion that money moved*. That line is non-negotiable, and I can usually give product 95% of what they want without crossing it.

---

## PUSHBACK 3

**Interviewer:** Append-only double-entry ledger that you never delete from — that's going to be enormous and slow. A balance column would be smaller and faster. Are you sure?

**Candidate:** The size and speed concerns are real and solvable; the correctness loss from a balance column is not recoverable. Let me take both.

On **size**: yes, tens of TB over years. But ledger entries are the cheapest possible data — append-only, immutable, perfectly **partitioned by time**. Old partitions are cold and go to cheap object storage; recent partitions stay hot. Append-only is the friendliest possible workload for storage engines: no in-place updates, no vacuum pressure, no write amplification from mutation. It scales beautifully precisely *because* it's immutable.

On **speed**: I never compute a balance by scanning all of history at request time. I maintain **materialized balance snapshots** — e.g., a periodic checkpoint per account — and compute current balance as `snapshot + SUM(entries since snapshot)`. That's fast, and it's *derived*, so it can be rebuilt from the entries at any time if it's ever wrong. The entries remain the source of truth; the snapshot is a cache.

On the **balance-column alternative**: a mutable balance cell has no audit trail, suffers lost updates under concurrency, and gives you **no global invariant** to detect corruption. The single most valuable property in a payment system is being able to say "the books balance to zero, every dollar accounted for, and here's the immutable proof for any past instant." A balance column throws that away to save storage that's already cheap. So I'm sure: append-only double-entry, with snapshots for speed and partitioning for size. Correctness first, and the performance concerns are engineering details I've already addressed.

---

## Closing — trade-off recap

**Interviewer:** Wrap it up. Give me the one-paragraph trade-off summary.

**Candidate:** The governing principle is **strong consistency where the money is, eventual consistency everywhere else.** On the money path, I refuse ambiguity: a **client-generated, required idempotency key** makes the whole charge operation idempotent so retries collapse to one effect; an **atomic insert** on that key is the concurrency gate that guarantees exactly one execution wins; **durable intent plus an explicit state machine** mean a crash can only delay, never double-charge; and I treat a **timeout as "unknown," not "failed,"** so on PSP uncertainty I **query, never blind-retry**, sending my own idempotency key to the PSP as a second line of defense. The **immutable double-entry ledger** is the source of truth — append-only, self-checking (debits equal credits, books balance to zero), corrected only by reversal, never by edit — because the one thing a payment system must never do is silently create or destroy money. And because no online component can promise exactly-once alone, I make **reconciliation a first-class safety net**: an independent path that compares our ledger against PSP webhooks and settlement files and converges every orphan, phantom, and pending case to the truth. Off the money path — notifications, dashboards, analytics — I deliberately accept eventual consistency for scale and latency. The result is **exactly-once *effect***: at most one charge, fully accounted for, provable from our own immutable books. If I had to cut scope for a v1, I'd drop fraud scoring, multi-currency, and the full dispute lifecycle before I'd touch the idempotency layer, the ledger, or reconciliation — those three are the irreducible core of "no double-charge."

**Interviewer:** That's a clear story. Thanks.

**Candidate:** Thank you — happy to go deeper on the reconciliation repair workflows, the multi-PSP routing layer, or the refund/chargeback state machine if we have time.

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
