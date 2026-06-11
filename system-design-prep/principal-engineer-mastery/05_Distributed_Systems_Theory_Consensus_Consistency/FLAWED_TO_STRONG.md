# Flawed to Strong — Distributed Systems Theory, Consensus & Consistency

Use these drills after reading the mock. Each weak answer is a quote interviewers actually hear; the pushback is what they say next.

---

## Drill 1: "CAP means pick 2 of 3"

**Weak answer:**

> CAP says we choose AP because availability matters for our users.

**Why it fails:**

You never trade away **P** — partitions happen. CAP says: **during a partition**, you choose **linearizability (C)** or **availability (A)** for a register, not "2 of 3." With no partition, you can have both. The slogan hides the actual decision.

**Interviewer pushback:**

> Network is healthy. Can you be consistent and available? Now a partition splits the cluster — what specifically breaks, reads or writes?

**Strong repair:**

State CAP precisely (Gilbert-Lynch). Then pivot to **PACELC**: *if Partition → A vs C; else → Latency vs Consistency*. Name per-entity: cart = soft state, AP; inventory = CP with fencing; payments = strict serializability.

**One-sentence lesson:**

CAP is about partition behavior on one register — PACELC is the tool for everyday design.

---

## Drill 2: Raft leader election hand-wave

**Weak answer:**

> We use Raft — followers elect a leader automatically.

**Why it fails:**

Missing the mechanics interviewers probe: **terms**, randomized **election timeouts**, **vote grant only if candidate's log is at least as up-to-date** (election restriction), majority to win, heartbeats to suppress elections. Split votes need randomized timeouts.

**Interviewer pushback:**

> Two candidates start elections in the same term. Neither gets a majority. How does the cluster ever pick a leader — and why can't a stale candidate with an empty log win?

**Strong repair:**

Walk through: follower times out → candidate, increment term, request votes. Voter rejects if candidate log is less up-to-date (compare last-log-term, then index). Majority → leader; heartbeats reset followers' timers. Randomized timeouts break split-vote livelock.

**One-sentence lesson:**

Raft election safety lives in the log-up-to-date vote check — without it, an empty log can steal leadership and lose committed entries.

---

## Drill 3: Raft commit rule (Figure 8)

**Weak answer:**

> Once an entry is replicated on a majority, it's committed forever.

**Why it fails:**

Raft's **Figure 8**: an entry from a **prior term** replicated on a majority can still be **overwritten** by a future leader. Safety rule: leader commits by counting replicas **only for entries from its current term**; prior-term entries commit indirectly once a current-term entry commits on top.

**Interviewer pushback:**

> Old leader replicates entry X on 3/5 nodes, then crashes. New leader overwrites X. Was X committed?

**Strong repair:**

Explain current-term commit rule. Tie to **leader leases + fencing tokens** for liveness: deposed leader's writes rejected by downstreams carrying stale epoch. Safety always; liveness needs partial synchrony (timeouts).

**One-sentence lesson:**

Majority replication ≠ commit in Raft — the current-term commit rule is the difference between reading Raft and implementing it.

---

## Drill 4: Snapshot isolation ≈ serializable

**Weak answer:**

> We use snapshot isolation — that's basically serializable, good enough for inventory.

**Why it fails:**

**SI allows write skew** and (without protection) lost updates. **Serializable** guarantees transactions appear in *some* serial order. **Strict serializability** adds real-time ordering (Spanner). Inventory "qty ≥ 0" is a predicate invariant SI won't catch.

**Interviewer pushback:**

> Two workers read "2 units left," each sells 2 to different customers, both commit. Snapshot isolation stopped that — yes or no?

**Strong repair:**

No — SI doesn't track predicate conflicts. Fix: **Serializable Snapshot Isolation (SSI)** with conflict detection and abort, or `SELECT … FOR UPDATE`. Classify: cart merge = eventual OK; inventory decrement = serializable.

**One-sentence lesson:**

Serializable is about transaction order; snapshot isolation is a weaker snapshot — don't confuse them on money paths.

---

## Drill 5: Serializable ≈ linearizable

**Weak answer:**

> Our DB is serializable, so reads are always fresh — linearizable.

**Why it fails:**

**Serializability** = multi-object transactions execute as some serial order (isolation). **Linearizability** = single-object ops respect real-time order (recency). A serializable system can still return **stale snapshots** on reads. **Strict serializability** = both.

**Interviewer pushback:**

> Client writes x=1, immediately reads x from a follower. Serializable isolation — must they see 1?

**Strong repair:**

Not unless you also guarantee **read-your-writes / linearizable reads**. Map model to use case: leader election → linearizable; feed → causal/eventual; bank transfer → strict serializable or equivalent.

**One-sentence lesson:**

Serializable orders transactions; linearizable orders real time — conflating them overpromises freshness.

---

## Drill 6: Cart at 500K RPS → Spanner everywhere

**Weak answer:**

> Cart needs strong consistency globally — we'll use Spanner for the cart store.

**Why it fails:**

E-commerce mock math: **~500K cart RPS peak globally** (~170K/region). Spanner at that write rate is **~$3–5M/month** vs **~$200K** for DynamoDB Global Tables. Cart is **soft state** — checkout re-validates everything.

**Interviewer pushback:**

> Cart is discarded after 30 days and checkout re-runs inventory. Why pay consensus latency on every add-to-cart globally?

**Strong repair:**

Per-entity table: cart = **AP, session-local with async merge** (max/sum per SKU, reconcile at checkout); inventory = **CP, regional Raft/quorum**; payments = **strongest consistency**. Quantify cost and latency before picking consensus.

**One-sentence lesson:**

Consistency is per-entity, not per-system — soft state doesn't deserve hard consensus.

---

## Drill 7: "Spanner beat CAP"

**Weak answer:**

> Spanner proves you can have consistency and availability always — they solved CAP.

**Why it fails:**

Spanner is **CP**: during a partition that severs a Paxos majority, that group **sacrifices availability**. TrueTime buys **external consistency in the no-partition case** without naive cross-region sync on every app — engineering, not a CAP violation.

**Interviewer pushback:**

> Partition isolates the minority side of a 5-node Paxos group. Can clients on the minority still write?

**Strong repair:**

No — minority loses quorum → writes fail (unavailable) to preserve consistency. TrueTime commit-wait adds latency for global ordering. Position Spanner on PACELC: **PC/EC** — pays coordination even when healthy.

**One-sentence lesson:**

Spanner didn't beat CAP — it chose C over A on the minority side and paid latency on the majority side.

---

## Drill 8: Exactly-once delivery claim

**Weak answer:**

> Kafka gives exactly-once delivery end to end.

**Why it fails:**

Kafka offers **exactly-once semantics within constraints** (idempotent producer + transactions between topics). **End-to-end effects** (DB write, email, charge card) still need **idempotent consumers, outbox, dedupe keys**.

**Interviewer pushback:**

> Consumer reads message, charges card, crashes before commit offset. Kafka redelivers. Exactly once?

**Strong repair:**

At-least-once delivery + **idempotent processing** = effective-once. Outbox pattern: business write + outbox row in one local txn → CDC publishes → consumer tracks processed IDs. State delivery vs processing separately.

**One-sentence lesson:**

Exactly-once is a pipeline property you compose — Kafka alone doesn't make side effects idempotent.