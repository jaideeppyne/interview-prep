# Gold-Standard Mock Interview — Multi-Region Shopping Cart + Inventory

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** Per-entity consistency table, partition behavior, PACELC.

---

## 0. Framing & Scope

**Interviewer:** Design a multi-region e-commerce system — shopping cart and inventory. Users are in US, EU, and APAC. I care about what happens when the network partitions. Where do you start?

**Candidate:** Cart and inventory have **opposite consistency needs** — that's the heart of this problem. Let me clarify, build a **per-entity consistency table** (my north star artifact), size it, design the architecture, then walk partition behavior and PACELC explicitly.

Clarifiers:

1. **Cart semantics?** **Session-scoped cart** — items added/removed, no payment in this scope. Cart survives login (merged on auth).
2. **Inventory semantics?** **Overselling is unacceptable** — if the site says "3 in stock," we cannot ship to 4 buyers. Revenue loss from underselling is tolerable; overselling is not.
3. **Regions?** **3 active-active regions:** us-east, eu-west, ap-southeast. Users routed to nearest via GeoDNS.
4. **Catalog?** Product metadata is **read-mostly, eventually consistent** across regions (minutes stale OK).
5. **Checkout?** Out of scope, but cart→checkout handoff must pass a **consistent inventory reservation token**.

**Interviewer:** Good. Overselling is the line in the sand. Cart is softer. Go.

---

## 1. Estimation

**Candidate:**

- **50M DAU**, ~5M concurrent at peak.
- **Cart ops:** 5M users × 3 cart mutations/session ≈ **15M cart ops/session** ≈ **~500K cart RPS** peak globally (~170K/region).
- **Inventory checks:** every "Add to cart" + every cart page view ≈ **~1M inventory reads/sec** peak, **~2K inventory decrements/sec** peak globally (actual purchases — sanity: 2K × 3,600 ≈ 7M orders in a peak hour on 50M DAU, not 4.3B/day).
- **SKU count:** 10M active SKUs. Hot SKUs during flash sale: **~100 SKUs** see 10K decrements/sec — the hot-key problem.
- **Latency targets:** cart mutation **p99 < 100 ms** (local region). Inventory check on add-to-cart **p99 < 150 ms**.

---

## 2. Per-Entity Consistency Table

**Candidate:** Before any diagram, I write this table — it's the contract the whole system obeys:

| Entity | Consistency model | Conflict resolution | Partition behavior | Rationale |
|--------|-------------------|---------------------|--------------------|-----------|
| **Shopping cart** | **Per-user eventual** (CRDT / last-writer-wins) | Merge by item `(sku, qty)`; LWW on timestamp per line item | **Available** — each region serves local cart writes | Stale cart for 30 s is annoying, not costly |
| **Inventory count** | **Strong per-SKU** (linearizable within a SKU) | No conflicts — decrements are atomic, never merge | **Consistent** — reject writes if quorum lost | Oversell = customer trust destroyed |
| **Product catalog** | **Eventual** (replicated read model) | LWW on version field | **Available** — serve stale catalog | 5 min stale description is fine |
| **Inventory reservation** | **Strong, short-lived** (TTL 15 min) | Idempotent reserve token; no merge | **Consistent** — no reserve without quorum | Bridges cart (soft) to checkout (hard) |
| **Price** | **Snapshot at add-to-cart** | Price frozen in cart line item | **Available** | User sees the price they agreed to |

This table is what I'd put in the ADR. Every service team aligns to their row.

**Interviewer:** Draw the architecture.

---

## 3. Architecture

**Candidate:**

```
                    ┌──────────── us-east ────────────┐
  [User US] ──▶ [Cart Svc] ──▶ [Cart Store]          │
                (local CRDT)    (DynamoDB/Cassandra   │
                               per-user partition)    │
                    │                                 │
                    │ add-to-cart                     │
                    ▼                                 │
              [Inventory Gateway] ◀── global routing ─┤
                    │                                 │
                    ▼                                 │
              [Inventory Svc] ──▶ [Inventory DB]       │
              (strong per-SKU)    (Spanner / Cockroach │
                                  / custom Raft per   │
                                  hot SKU)            │
                    └─────────────────────────────────┘
                           ▲           ▲
              ┌────────────┘           └────────────┐
        ┌──── eu-west ────┐              ┌── ap-southeast ──┐
        │ (same layout)   │              │ (same layout)    │
        └─────────────────┘              └──────────────────┘

  Cart Store:     1 partition per user_id, replicated within region (eventual cross-region sync)
  Inventory DB:   1 consensus group per SKU-shard (or global for hot SKUs)
  Catalog:        CRDT / event-sourced replica, Kafka-synced across regions
```

**Cart service (AP — availability + partition tolerance):**
- Cart state is a **per-user document**: `{user_id, items: [{sku, qty, price_snapshot, updated_at}]}`.
- Stored in **region-local DynamoDB/Cassandra** with async cross-region replication (DynamoDB Global Tables / Cassandra multi-DC).
- Mutations are **additive CRDTs**: `add(sku, qty)` merges by taking `max(qty)` or sum depending on semantics; `remove(sku)` is a tombstone.
- **No cross-region transaction** on cart writes. User in EU writes to eu-west; if they fly to US, cart merges on next read (CRDT merge, < 5 s convergence).

**Inventory service (CP — consistency + partition tolerance):**
- Each SKU (or SKU-shard) is a **strongly consistent counter** with atomic `decrement_if_available(qty)`.
- Implementation: **CockroachDB/Spanner** for the long tail (geo-distributed consensus, ~1M SKUs/shard). For flash-sale hot SKUs: **dedicated Raft group** per hot SKU in a single leader region with **fast follower reads** (bounded staleness reads disabled for inventory — always read leader or quorum).
- **Reserve flow:** `reserve(sku, qty, token)` → decrements available, creates reservation with 15 min TTL. `commit(token)` on checkout. `release(token)` on abandon. All idempotent on `token`.

**Interviewer:** Network partition between US and EU. Walk me through exactly what each user experiences.

---

## 4. Partition Behavior

**Candidate:** Partition scenario: **us-east ↔ eu-west link severed**, ap-southeast has connectivity to both (partial partition). Let me walk each entity:

### Shopping cart (AP — stays available)

| Actor | Behavior |
|-------|----------|
| US user | Cart read/write to us-east **works normally** |
| EU user | Cart read/write to eu-west **works normally** |
| User who was US, now EU (traveling) | Writes to eu-west cart; CRDT merge on heal — may briefly see duplicate line items, merged within seconds |
| Cross-region cart sync | **Paused** — carts diverge temporarily. On heal, CRDT merge. No data loss. |

**Worst case:** user adds item in US, partition, adds conflicting qty in EU → merge takes **max(qty) per SKU** or **sum** (I'd pick **sum with cap** to be generous to user, reconcile on checkout). Not ideal, but **cart is soft state** — checkout re-validates everything.

### Inventory (CP — refuses to oversell)

| Actor | Behavior |
|-------|----------|
| US user, SKU shard leader in us-east | **Works** — quorum within us-east+ap-southeast (2/3 regions) |
| EU user, same SKU, leader in us-east | **Inventory check fails or returns "try again"** if eu-west cannot reach quorum for that SKU's Raft group |
| Flash-sale SKU with leader in us-east | EU users see **"temporarily unavailable to check stock"** — degraded, not wrong |

**The critical decision:** inventory **fails closed** (reject) rather than **fails open** (guess). A user who can't add to cart during a partition is annoyed. A user who buys an oversold item is **angry and expensive**.

**Quorum math:**
- 3 regions, RF=3, write quorum=2. Partition cuts us-east from eu-west:
  - Leader in us-east: has ap-southeast → **2/3 quorum → writes succeed**.
  - Leader in eu-west: has ap-southeast → **2/3 quorum → writes succeed**.
  - If partition also cuts ap-southeast from one side: one side **loses quorum → writes blocked**. Reads of inventory return **503 / "stock check unavailable"**.

### Product catalog (AP — stale is fine)

- Each region serves **local replica**. During partition, US might show an item EU already delisted. **Acceptable** — caught at inventory check (hard gate).

**Interviewer:** PACELC. Where are you on the spectrum for each entity?

---

## 5. PACELC Deep Dive

**Candidate:** PACELC extends CAP: **if Partition, choose A or C; Else (normal operation), choose Latency or Consistency.**

| Entity | During Partition (PAC) | During Normal Ops (ELC) | My choice |
|--------|------------------------|-------------------------|-----------|
| **Cart** | **A** (available, divergent) | **L** (local write, < 20 ms) | AP + EL — user expects instant cart updates |
| **Inventory** | **C** (refuse write without quorum) | **C** (linearizable decrement) — accept +30 ms for cross-region quorum | CP + EC — oversell prevention trumps latency |
| **Catalog** | **A** (serve stale) | **L** (local replica, < 10 ms) | AP + EL |
| **Reservation** | **C** (no reserve without quorum) | **C** (strong, short-lived) | CP + EC |

**Why inventory picks EC even when there's no partition:**
- A user in EU adding to cart for a SKU whose inventory leader is in us-east: I **could** serve a stale cached inventory count from eu-west (EL) and risk oversell.
- Instead, I route the inventory check to the **leader region** or use **synchronous cross-region quorum** (+50–80 ms RTT). This is the **EC** choice: pay latency in normal ops to guarantee correctness.
- **Optimization without changing the model:** **approximate local cache** for *display only* ("~5 left") with a disclaimer, but the **add-to-cart mutation always hits the leader/quorum**. Display can be EL; decision must be EC.

**Interviewer:** Pushback. Cart and inventory are tightly coupled on "Add to Cart." You're telling me cart is AP and inventory is CP. That sounds like a distributed transaction nightmare.

---

## 6. Pushback — No Distributed Transaction

**Candidate:** It's a **Saga**, not a 2PC. The add-to-cart flow:

```
1. [Cart Svc] Optimistically add item to local cart        (AP, always succeeds)
2. [Cart Svc] Call Inventory.reserve(sku, qty, token)      (CP, may fail)
3a. Reserve OK  → attach reservation_token to cart item   (happy path)
3b. Reserve FAIL → mark cart item "unavailable", notify UI (compensating UX, not rollback)
```

**No rollback of step 1.** Cart keeps the item with status `pending_stock_check`. UI shows "checking availability..." then either ✓ or ✗. If inventory is partitioned (step 2 fails), cart item stays `pending` — user sees "can't verify stock right now."

**On checkout (out of scope but relevant):**
- Checkout **requires** a valid `reservation_token` per line item. No token → cannot purchase. This is the hard gate.
- Cart soft state is **re-validated** against inventory CP layer at checkout. Cart was never the source of truth for stock.

**Why not 2PC cart+inventory?**
- 2PC across regions holds locks across the partition → **both sides block** on partition. I'd get CP cart + CP inventory = unusable site. The Saga keeps cart available while inventory does the correctness heavy lifting.

### Pushback 2 — "CRDT cart merge will show users wrong quantities."

**Candidate:** CRDT merge during partition is bounded:
- Worst divergence: user adds 2 in US, adds 3 in EU → merge yields 5 (sum) or 3 (max). At checkout, **inventory re-validates qty 5 against actual stock**.
- If only 3 available, checkout offers "3 available, update cart?" — not oversell.
- CRDT is for **availability of the cart object**, not for **authoritative stock count**. The per-entity table makes this explicit.

### Pushback 3 — "Why not just use Spanner globally for everything?"

**Candidate:** Spanner gives **external consistency** globally — beautiful for inventory. But:
- Cart at **~500K cart writes/sec globally** (~170K/region). Spanner costs **~$3–5M/month** at that write rate vs **~$200K** for DynamoDB Global Tables.
- Cart doesn't need global serializability — it needs **per-user availability**. Paying Spanner pricing for CRDT-mergeable cart state is a **10× cost for zero user benefit**.
- **Right tool per row of the consistency table** — not one database to rule them all.

---

## 7. Failure Modes & Hot SKU

**Interviewer:** Flash sale. One SKU, 10K decrements/sec, single Raft leader. Bottleneck?

**Candidate:**
1. **Partition inventory counter** into **100 sub-counters** (sharded decrement): `sku_123_shard_{0..99}`, each with own Raft group. Reserve picks a random shard. Sum of shards = available stock. **100× write throughput**.
2. **Pre-allocated inventory pools** per region: US pool = 300 units, EU pool = 200 units. Decrements are **local to region pool** — no cross-region quorum on every decrement. Rebalance pools nightly. Trades perfect global accuracy for **10× lower latency** with bounded regional skew (±5%).
3. **Token-bucket admission** at API gateway: max 2K reserve attempts/sec per SKU. Queue excess with "you're in line" — protects inventory tier.

**Region failure (us-east down):**
- Cart: us-east users fail over to eu-west via GeoDNS (**30 s TTL**). CRDT carts in us-east unavailable until recovery — accept data loss of **unreplicated last 5 s** of cart writes (DynamoDB Global Tables replication lag). Checkout re-validates anyway.
- Inventory: Raft leader re-elects in surviving regions. **~5–10 s** write unavailability during election. Reads fail closed.

---

## 8. Wrap-Up

**Interviewer:** 60 seconds.

**Candidate:** Multi-region cart+inventory is **not one consistency model** — it's a **per-entity table**. Cart is **AP / EL**: CRDT per-user state, region-local writes, merge on heal. Inventory is **CP / EC**: atomic per-SKU decrement, quorum on every reserve, **fail closed on partition**. Catalog is AP with stale OK. The coupling is a **Saga**: cart writes optimistically, inventory reserve is the hard gate, checkout requires reservation tokens. On partition, US and EU users both shop — but only regions with inventory quorum can confirm stock. PACELC isn't a slogan; it's a **per-entity design constraint** that prevents both overselling and building a $5M Spanner cart.

**Interviewer:** Strong hire.

---

### Why this reads as STRONG HIRE
- **Per-entity consistency table** as the central artifact — not a single CAP answer.
- **Partition walkthrough** with concrete user experiences per region.
- **PACELC** applied per entity with latency numbers, not textbook recitation.
- Saga over 2PC for cart+inventory coupling — with compensating UX, not hand-waved.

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
