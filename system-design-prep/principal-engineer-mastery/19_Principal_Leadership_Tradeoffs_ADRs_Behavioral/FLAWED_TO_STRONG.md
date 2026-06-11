# Flawed to Strong — Principal Leadership, Trade-offs, ADRs & Behavioral

Use these drills after reading the mock. Each weak answer is a quote interviewers actually hear; the pushback is what they say next.

---

## Drill 1: Hero story — "I built the whole migration"

**Weak answer:**

> I single-handedly designed and migrated the entire platform to the new store in 8 weeks.

**Why it fails:**

Principal scope is **multiplication and direction**, not solo execution. Hero narratives erase the team (unbelievable at scale) and leave no signal on **influence, delegation, or mechanisms**.

**Interviewer pushback:**

> You had 6 teams and 40 engineers. What did *you* personally do versus what the team did?

**Strong repair:**

Be precise: "I owned the RFC and rollback criteria; **M** built dual-write; **P** ran reconciliation. My contribution: framed the trade-off, aligned skeptics, defined guardrails. Result was a **team outcome**; my leverage was decision quality and durable docs."

**One-sentence lesson:**

Principal stories name your slice of a team win — hero arcs fail the credibility bar at L6/L7.

---

## Drill 2: "We" that erases you

**Weak answer:**

> We migrated the system and we improved reliability across the org.

**Why it fails:**

Interviewers cannot score **your** principal-level contribution. "We" without "I" sounds like passenger participation — especially when probed for decisions you owned.

**Interviewer pushback:**

> When the infra lead blocked the decision, what did **you** do — not the team?

**Strong repair:**

"I wrote the RFC. I pre-briefed **R** 1:1, added TCO including on-call hours, filed ADR-017. I held the rollback threshold at checkout p99 280ms. We delivered together; **I** owned the decision mechanics."

**One-sentence lesson:**

"We" sets context; "I" owns the decision — both, in that order.

---

## Drill 3: No trade-off — "best technology after analysis"

**Weak answer:**

> We chose Kafka because it's the best technology after thorough analysis.

**Why it fails:**

Principal loops test **judgment under competing constraints**. "Best" without named tension, rejected alternatives, and accepted cost sounds like defaulting to hype.

**Interviewer pushback:**

> What did you give up by picking Kafka over SQS — and for which workload would you flip?

**Strong repair:**

"Tension: **ordering + replay** vs **ops complexity + cost**. Kafka for 6 independent consumers needing replay; cost is MSK ops — mitigated with paved-road SDK. **Reversal:** simple task queue with one consumer → SQS. Rejected: RabbitMQ — no durable replay at our volume."

**One-sentence lesson:**

The trade-off is the answer — pick, cost, reversal condition; "best" is not a decision.

---

## Drill 4: ADR without reversal criteria

**Weak answer:**

> We filed an ADR: use Kafka for order events. Status: Accepted.

**Why it fails:**

ADRs without **alternatives considered, consequences, and revisit triggers** become tombstones — future teams can't tell when to supersede or what risk was accepted.

**Interviewer pushback:**

> It's 18 months later. SQS added FIFO at half the cost. How does your ADR tell anyone whether to reopen?

**Strong repair:**

ADR-014: context, decision, **alternatives** (SQS, Rabbit, self-hosted), positive/negative consequences, **revisit triggers** ("reopen if >50M msgs/day or p99 publish >20ms or MSK cost >$X/mo"). Status immutable; supersede with ADR-021, don't silently edit.

**One-sentence lesson:**

An ADR's highest-value line is "we'd flip if…" — without it, you re-litigate forever.

---

## Drill 5: Perfect success story — no failure

**Weak answer:**

> Everything worked smoothly and we delivered on time with no issues.

**Why it fails:**

Strong L6/L7 stories include **conflict, surprise, failure, or learning**. Perfect arcs signal rehearsed fiction or lack of scope. Interviewers probe failures deliberately.

**Interviewer pushback:**

> Something had to go wrong at 40K orders/sec. What broke, and what changed systemically afterward?

**Strong repair:**

"At 10% rollout, checkout p99 spiked 245→310ms — breached 280ms rollback, **auto-rolled back in 8 min**. Root cause: hot `merchant_id` partition. I added hot-key simulation to our RFC template and sub-partitioning by `order_id` hash. Incidents: 3/quarter → **zero in 9 months** post-fix."

**One-sentence lesson:**

The failure and the mechanism you added afterward are the hire signal — smooth sailing isn't.

---

## Drill 6: Disagree without data

**Weak answer:**

> I disagreed with my VP because I knew the technical approach was wrong.

**Why it fails:**

Principal influence uses **data, trade-off tables, and risk matrices** — not conviction alone. "I knew" sounds stubborn; folding without reason is equally bad.

**Interviewer pushback:**

> The VP wanted Postgres sync; you wanted managed quorum. How did you change his mind — or did you?

**Strong repair:**

"I didn't argue in the staff meeting. I added **3-year TCO** including on-call (620 hrs/yr vs 400 hr crossover), POC histogram on *our* query shapes, and **rollback trigger** (+50ms → revert). He needed Q3 board narrative — zero incidents became that story. Dissent recorded in ADR; **disagree-and-commit** after decision."

**One-sentence lesson:**

Influence is making the trade-off legible — RFC with data beats hallway conviction.

---

## Drill 7: One-size-fits-all consistency policy

**Weak answer:**

> We moved everything to the quorum store for consistency.

**Why it fails:**

Principal judgment is **per-data-class policy** — ledger vs catalog vs like-counter have different invariants. Monolith decisions ignore cost and latency on non-load-bearing paths.

**Interviewer pushback:**

> Like-counter and session cart too? Finance only cared about the ledger.

**Strong repair:**

"Split policy: **quorum for ledger only**; async replication for catalog and like-counter. Reversal: like-counter → AP async every time. Articulated in RFC §4 — correctness dominates on money, latency dominates on engagement."

**One-sentence lesson:**

Principals split policies by invariant severity — one store doesn't fit all data classes.

---

## Drill 8: Hallway consensus instead of RFC/ADR

**Weak answer:**

> We aligned in Slack and meetings — everyone was on board.

**Why it fails:**

Hallway decisions **don't scale past ~20 engineers**, aren't reviewable by remote teams, and get **re-litigated** when people leave. No durable "why."

**Interviewer pushback:**

> Team in Tokyo wasn't in the meeting. Six months later they rebuild on SQS. What mechanism prevents that?

**Strong repair:**

"RFC with alternatives + 2-week async review → 45-min decision meeting on unresolved points only → **ADR-014 filed**. Payments' partition-key objection → appendix added. Result: 6 teams onboarded in 8 weeks; **zero re-litigation in 18 months** — 'see ADR-014 §alternatives' ends the debate."

**One-sentence lesson:**

Scale decisions with RFC → ADR — influence that survives timezone and turnover is written influence.