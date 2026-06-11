# Class 05 — Distributed Systems Theory: Consensus, Consistency & Coordination

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: this is the theory that separates principal candidates from everyone else. You must precisely state CAP/PACELC, reason with logical/vector clocks, explain Raft and quorums from memory, and know CRDTs and delivery semantics. Interviewers probe here to find your ceiling.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 20 min | Fallacies, failure models, partial failure |
| B | 30 min | Time & clocks: Lamport, vector clocks, HLC, TrueTime |
| C | 25 min | CAP & PACELC, precisely |
| D | 35 min | Consistency models (full spectrum) |
| E | 45 min | Consensus: FLP, Paxos, Raft |
| F | 35 min | Leaderless quorums, read repair, CRDTs |
| G | 25 min | Coordination services, locks, fencing, gossip/failure detection |
| H | 15 min | Delivery semantics & idempotency |
| — | 15 min | Exercises |

---

## A. The ground truth of distributed systems

**8 Fallacies of Distributed Computing** (assume the opposite of each):
1. The network is reliable. 2. Latency is zero. 3. Bandwidth is infinite. 4. The network is secure. 5. Topology doesn't change. 6. There is one administrator. 7. Transport cost is zero. 8. The network is homogeneous.

**Failure models** (what can go wrong):
- **Crash-stop:** node halts and never returns.
- **Crash-recovery:** node crashes, later restarts (may have lost in-memory, kept disk).
- **Omission:** messages dropped (send/receive omission).
- **Byzantine:** node behaves arbitrarily/maliciously (lies). Needs BFT consensus (3f+1 nodes to tolerate f); relevant to blockchains, not typical internal systems (which assume non-Byzantine).

**Partial failure** is the defining difficulty: in a single machine, components fail together; in a distributed system, *some* nodes/links fail while others run, and **you often can't tell a slow node from a dead one** (the heart of FLP). You can only set timeouts and guess — which is why failure detectors are *unreliable* by nature.

---

## B. Time in distributed systems

Physical clocks drift (quartz skew), **NTP** corrects them but with error (ms), and clocks can jump backward. **Never trust wall-clock ordering across machines** for correctness (e.g., last-write-wins on physical timestamps silently loses data).

### Lamport logical clocks

A counter per node. Rules: increment on each local event; on send, attach the counter; on receive, set `local = max(local, received) + 1`. Gives a **total-ordering-consistent partial order**: if `a → b` (a happens-before b) then `L(a) < L(b)`. **But** `L(a) < L(b)` does *not* imply `a → b` (could be concurrent). Captures causality one-directionally only.

### Vector clocks (capture concurrency)

Each node keeps a **vector** `V[1..n]` of counters (one per node). Increment your own index on an event; on receive, take element-wise `max` then increment your own.

Compare two vectors:
- `V1 < V2` (every element ≤, at least one <) → `event1` **happened-before** `event2`.
- Neither dominates → **concurrent** (genuine conflict to resolve).

```
Worked example (nodes A,B):
A: e1 [A:1,B:0]
A: send e2 [A:2,B:0] ─────────▶ B receives: max([0,0],[2,0])+B = [A:2,B:1]
B: e3 [A:2,B:2]
A (independently): e4 [A:3,B:0]
Compare e3 [2,2] vs e4 [3,0]: neither ≤ other → CONCURRENT → conflict.
```

Used by Dynamo/Riak to detect conflicting writes (siblings) so the app/CRDT can merge. **Version vectors** are the same idea for replica versions.

### Hybrid Logical Clocks (HLC) & TrueTime

- **HLC:** combine physical time (for human-meaningful, monotonic-ish timestamps) with a logical component to preserve causality even when physical clocks are slightly off. Used by CockroachDB/Yugabyte.
- **Google TrueTime (Spanner):** GPS + atomic clocks give a **bounded uncertainty interval** `[earliest, latest]` (a few ms). To commit a transaction at timestamp `t`, Spanner **waits out** the uncertainty (`commit-wait`) so that by the time it returns, `t` is definitely in the past everywhere → **external (linearizable) consistency** globally. The cost is added commit latency.

> **Principal-level signal:** when someone proposes "resolve conflicts by latest timestamp," call out clock skew → silent data loss, and propose vector clocks / version vectors / CRDTs / HLC instead.

---

## C. CAP & PACELC — precisely

**CAP theorem (Brewer/Gilbert-Lynch):** in the presence of a **network Partition (P)**, a distributed system must choose between **Consistency (C, linearizability)** and **Availability (A, every request gets a non-error response)**. You **cannot** have both *during a partition*.

**Common misconceptions to avoid:**
- It's **not** "pick 2 of 3." Partitions *happen* to you; you only choose **C vs A when one occurs**. When there's no partition, you can have both.
- "C" here = **linearizability**, not ACID's "C".
- CP vs AP is a **per-operation spectrum**, not a static label: a system can serve some reads AP and others CP.

**PACELC** (extends CAP): **if Partition (P) → choose A or C; Else (E) → choose Latency (L) or Consistency (C).** Even with no partition, strong consistency costs latency (coordination/quorums). 
- **PA/EL:** Dynamo, Cassandra (available + low latency, eventual).
- **PC/EC:** Spanner, traditional RDBMS w/ sync replication (consistent, pay latency).
- **PA/EC, PC/EL** exist too.

> **Principal-level signal:** never just say "it's CP" — say "during a partition I'd favor availability for the like-counter (AP) but consistency for the payment ledger (CP); and even with no partition, the ledger pays latency for synchronous quorum commits (EC)."

---

## D. Consistency models (the full spectrum)

From strongest (most coordination/latency) to weakest (cheapest/most available):

| Model | Guarantee | Cost |
|-------|-----------|------|
| **Linearizability** (atomic/strong) | Every operation appears to take effect instantly at some point between its call and return; a read sees the most recent completed write. There's a single, real-time-respecting total order. | Highest (consensus/quorum, latency, unavailable under partition) |
| **Sequential consistency** | All nodes see operations in the *same* order, consistent with each process's program order — but not necessarily real-time order. | High |
| **Causal consistency** | Operations causally related are seen in order by everyone; concurrent ops may be seen in different orders. Preserves "reply after post." | Moderate — *available under partition* |
| **Eventual consistency** | If writes stop, replicas eventually converge. No ordering guarantee meanwhile. | Lowest |

**Client-centric (session) guarantees** (subset, often layered on eventual):
- **Read-your-writes:** you always see your own writes.
- **Monotonic reads:** you never see time go backward (a value you saw doesn't disappear).
- **Monotonic writes:** your writes apply in order.
- **Writes-follow-reads (causal session):** writes are ordered after the reads they depend on.

**Linearizability vs Serializability** (commonly confused):
- **Serializability** = transactions (multi-object) appear in *some* serial order (isolation property).
- **Linearizability** = single-object, real-time recency.
- **Strict serializability** = both (Spanner). A DB can be serializable but not linearizable (the serial order may not respect real time).

```
Linearizability:  one timeline, reads see latest write, respects real time.
Causal:           cause before effect for everyone; concurrent = any order.
Eventual:         converges if writes stop; no in-flight guarantee.
```

> **Principal-level signal:** map the model to the use case. "A distributed lock or leader election needs linearizability (hence consensus). A social feed is fine with causal/eventual. A bank balance needs strict serializability."

---

## E. Consensus

**The problem:** get a set of nodes to **agree on a single value** (or an ordered log of values) despite failures. Agreement must be: **safe** (never two different decided values) and ideally **live** (eventually decides). It underpins leader election, replicated logs (state machine replication), distributed locks, config, and strongly-consistent databases.

### FLP impossibility

In a **purely asynchronous** system (no timing assumptions) with even **one** crash-faulty process, **no deterministic consensus algorithm can guarantee both safety and termination** — because you can't distinguish a crashed node from a slow one. Real systems escape FLP by adding **partial synchrony** (timeouts) and **randomization/leaders** — they keep safety always and provide liveness *when the network is well-behaved*. (Raft/Paxos never violate safety; they can stall liveness during chaos.)

### Paxos

- **Roles:** proposers, acceptors, learners. **Basic Paxos** agrees on one value via two phases:
  - **Phase 1 (Prepare/Promise):** proposer picks a ballot number `n`, asks a majority of acceptors to promise not to accept anything `< n`; they return any value they've already accepted.
  - **Phase 2 (Accept/Accepted):** proposer sends `accept(n, v)` (v = highest-numbered previously-accepted value, or its own if none); a **majority** accepting decides.
- **Majority quorums** guarantee any two quorums overlap → safety. **Multi-Paxos** elects a stable leader to skip Phase 1 per entry → efficient replicated log. Notoriously hard to implement correctly → motivated Raft.

### Raft (know this thoroughly — most-asked)

Designed for **understandability**. A replicated log via a **strong leader**.

1. **Leader election:** time divided into **terms**. Nodes are follower/candidate/leader. A follower that hears no heartbeat within a randomized **election timeout** becomes a **candidate**, increments the term, votes for itself, and requests votes. A node grants its vote (one per term) if the candidate's log is **at least as up-to-date**. A candidate winning a **majority** becomes leader and sends heartbeats. Randomized timeouts prevent perpetual split votes.
2. **Log replication:** clients send commands to the leader; it appends to its log and sends **AppendEntries** to followers. Once a majority has stored an entry, the leader **commits** it (applies to the state machine) and tells followers. Followers reject entries that don't match the leader's `prevLogIndex/Term` → logs converge by overwriting conflicting follower suffixes.
3. **Safety:** the **Election Restriction** (only a candidate with an up-to-date log can win) + **commit rules** ensure a committed entry is never lost or overwritten. A leader only commits entries from its **current term** directly (avoids a subtle overwrite bug).
4. **Membership changes:** **joint consensus** (old+new config overlap) to safely add/remove nodes without two disjoint majorities.

```
        ┌───────── heartbeats ─────────┐
   Leader ──AppendEntries──▶ Follower1  │
     │   ──AppendEntries──▶ Follower2  ◀┘
  commit when majority (incl. leader) has the entry
  no heartbeat → follower times out → new term → election
```

- **Quorum math:** a cluster of **2f+1** nodes tolerates **f** failures (majority = f+1). 3 nodes tolerate 1, 5 tolerate 2. Even-sized clusters waste a node (4 still only tolerates 1) → use odd counts.
- **Zab** (ZooKeeper) and **etcd/Raft** are the production workhorses.

---

## F. Leaderless replication, quorums & CRDTs

### Dynamo-style quorums (recap + depth)

- Write to **N** replicas, require **W** acks; read from **R**; **W + R > N** → read quorum overlaps the latest write quorum. Also **W > N/2** prevents two conflicting writes both succeeding.
- **Sloppy quorum + hinted handoff:** during a partition, write to the first N *reachable* nodes (even if not the "home" nodes); a stand-in holds a **hint** and forwards the data home when it recovers → high write availability, weaker consistency.
- **Read repair:** a read that sees divergent replicas writes the freshest value back to stale ones.
- **Anti-entropy:** background sync using **Merkle trees** — replicas compare hash trees, only exchange differing branches → efficient reconciliation of huge datasets.
- **Conflict resolution:** last-write-wins (simple, loses data on concurrent writes) vs **version vectors** (detect concurrency, surface siblings) vs **CRDTs** (auto-merge).

### CRDTs (Conflict-free Replicated Data Types)

Data types that **merge automatically and deterministically** regardless of order → strong eventual consistency without coordination. The merge must be **commutative, associative, idempotent** (a join/least-upper-bound on a lattice).

- **G-Counter** (grow-only): vector of per-node counts; merge = element-wise max; value = sum. 
- **PN-Counter:** two G-Counters (increments, decrements) → supports decrement.
- **LWW-Register:** value with a timestamp; merge keeps the higher timestamp. **Warning:** concurrent writes to the same register still lose one side — LWW is *not* a general CRDT for arbitrary concurrent updates; use only when last-writer semantics is acceptable.
- **OR-Set** (observed-remove set): tag each add with a unique id so concurrent add/remove resolve sensibly (add wins unless the specific tagged element was removed).
- **Two types:** **state-based (CvRDT)** ship and merge full state; **operation-based (CmRDT)** ship commutative ops (need reliable delivery). Used in Riak, collaborative editors (Automerge/Yjs), Redis CRDT, shopping carts.

> **Principal-level signal:** "For a multi-region counter or shopping cart with offline edits, I'd use a CRDT (PN-Counter / OR-Set) to get conflict-free convergence without consensus latency — accepting that I trade away a global total order."

---

## G. Coordination, locks, fencing, gossip

### Coordination services: ZooKeeper / etcd / Chubby

Provide a small, **linearizable**, replicated key/value + primitives via consensus (Zab/Raft/Paxos):
- **Leader election**, **distributed locks**, **config management**, **service discovery**, **group membership**, **watches** (notify on change). Used by Kafka (historically), HBase, Kubernetes (etcd), Hadoop.

### Distributed locks are unsafe without fencing

A client acquires a lock, **GC-pauses or network-stalls** past the lease, the lock expires and is granted to another client, then the first wakes and writes → **two writers**. Fix: the lock service issues a **monotonically increasing fencing token**; every protected resource **rejects** writes with a stale (lower) token. (Martin Kleppmann's "How to do distributed locking" argument — be ready to reproduce it.) This is why **Redlock** is controversial for correctness-critical locking.

### Gossip & failure detection

- **Gossip (epidemic) protocols:** each node periodically exchanges state with a few random peers → cluster state spreads in `O(log N)` rounds, robust, decentralized (membership, metadata; Cassandra, Dynamo, Serf).
- **Failure detection:** heartbeats with timeouts (binary, brittle) vs **phi-accrual** (outputs a *suspicion level* from inter-arrival history, adaptive to network conditions). **SWIM** = scalable membership + failure detection via randomized probing + indirect pings + gossip dissemination.

---

## H. Delivery semantics & idempotency

- **At-most-once:** send and forget; may lose messages. (fire-and-forget metrics)
- **At-least-once:** retry until ack; may **duplicate**. (the common default)
- **Exactly-once *delivery*** is impossible in general (two-generals); what systems provide is **exactly-once *processing*** = at-least-once delivery **+ idempotent consumers / dedup**. Kafka does this with idempotent producers + transactions within Kafka (Class 06).
- **Idempotency** = applying an operation N times == applying once. Achieve via **idempotency keys** (dedupe table), natural idempotency (set absolute value, not increment), or upserts. Essential everywhere retries exist (which is everywhere).

> **Principal-level signal:** "I'll assume at-least-once delivery and make every consumer idempotent with an idempotency key + dedup store; chasing true exactly-once delivery is a red flag."

---

## Common pitfalls / misconceptions debunked

1. "CAP means pick 2 of 3." No — you choose C vs A *only during a partition*.
2. LWW by physical timestamp is safe. No — clock skew silently drops writes.
3. A distributed lock guarantees mutual exclusion. No — not without fencing tokens.
4. Quorum (R+W>N) gives linearizability. Not by itself (read-repair races, concurrent writes); needs extra mechanisms.
5. "Exactly-once delivery." Impossible; use at-least-once + idempotency.
6. Raft/Paxos can't lose data if you have a majority. They preserve safety but can stall liveness under partition.
7. Even-sized clusters are more fault-tolerant. No — 4 nodes tolerate the same 1 failure as 3; use odd counts.
8. Linearizability == serializability. Different (single-object recency vs multi-object isolation).

---

## Interview drill-down Q&A

1. **"State CAP precisely."** Under a network partition you must choose between linearizable consistency and availability; with no partition you can have both. PACELC adds: else, choose latency vs consistency.
2. **"Why do vector clocks beat Lamport clocks for conflict detection?"** Lamport gives a one-way order (a→b ⇒ L(a)<L(b)) but can't detect concurrency; vector clocks detect concurrent (conflicting) events when neither vector dominates.
3. **"Walk me through Raft leader election."** Terms + randomized election timeouts; a candidate increments term, votes self, requests votes; majority + up-to-date-log restriction → leader; heartbeats keep it; split votes resolved by randomized timeouts.
4. **"How many nodes to tolerate 2 failures in Raft?"** 2f+1 = 5 (majority 3). Use odd counts; even sizes waste a node.
5. **"Why is FLP not a death sentence?"** It forbids guaranteed termination in pure async with one fault; real systems add partial synchrony (timeouts)/randomization to get liveness when the network behaves, while never sacrificing safety.
6. **"Choose W and R for N=3, write-heavy, must read latest."** R+W>N: e.g., W=2,R=2 balanced; if reads must always see latest and writes are frequent, W=2,R=2 with read-repair, or stronger W=3 (less write availability).
7. **"Design a conflict-free multi-region like-counter."** PN-Counter CRDT: per-region increments/decrements merged by element-wise max; converges without coordination.
8. **"Distributed lock with a DB row / Redis — what breaks it?"** Process pause past lease → double holder. Fix with fencing tokens that resources validate (monotonic), not just a lock flag.
9. **"Causal vs eventual consistency — example where causal matters."** Comment reply visible before the original post under eventual; causal consistency preserves the post→reply order for all readers while staying partition-available.
10. **"Linearizability vs serializability?"** Linearizable = single-object real-time recency; serializable = multi-object transactions in some serial order; strict serializability = both.
11. **"How does Spanner get global strong consistency despite no global clock?"** TrueTime gives bounded uncertainty; commit-wait ensures timestamps are externally consistent; Paxos groups per shard. Cost = commit latency.
12. **"How do nodes detect a peer is dead at scale?"** Gossip + phi-accrual/SWIM (adaptive suspicion, indirect probes) rather than brittle fixed-timeout heartbeats; remember you can't truly distinguish slow from dead.

---

## Practice exercises

1. Two replicas receive concurrent writes to the same key in different regions. Show, with vector clocks, how you detect the conflict, and pick a resolution (LWW vs CRDT) with justification.
2. Design leader election + a replicated config store for a 5-node cluster. Specify quorum size, what happens on a 2-node partition, and how clients find the current leader.
3. Reproduce the "distributed lock is unsafe" scenario step by step and show how fencing tokens fix it, including what the protected resource must check.
4. For a shopping cart synced across a phone (offline) and web, design the data type and merge semantics. Why a CRDT, and which one?
5. Classify these as needing linearizable / causal / eventual and justify: (a) leader election, (b) news feed, (c) bank transfer, (d) presence/online status, (e) username uniqueness.

---

## Further reading

- DDIA, Kleppmann — Ch. 5, 8, 9 (replication, distributed troubles, consistency & consensus). The best single source for this class.
- Papers: **"Paxos Made Simple"** (Lamport), **Raft** ("In Search of an Understandable Consensus Algorithm", Ongaro & Ousterhout), **FLP** (Fischer-Lynch-Paterson), **Dynamo**, **Spanner/TrueTime**, **CRDTs** (Shapiro et al.), **Chubby** (Burrows), **SWIM**.
- Kleppmann, "How to do distributed locking" (fencing tokens, Redlock critique).
- Jepsen (jepsen.io) — real-world consistency violations in popular databases.
- The Raft visualization (thesecretlivesofdata.com/raft) and raft.github.io.

---

## Graded Interview Exercise Addendum

Use this after the practice exercises. Treat it as the deliverable for a timed mock, not as extra reading.

### Timed exercise

45 minutes. Produce the smallest complete answer that preserves the core invariant of this module.

### Expected artifacts

- Scope and non-goals.
- Requirements and constraints.
- Back-of-the-envelope estimate or complexity analysis.
- API, class model, or operation contract.
- Data model and ownership boundaries.
- Architecture or object interaction diagram.
- Bottleneck table.
- Failure-mode table.
- Observability, test, or validation plan.
- Trade-off recap with one explicit alternative rejected.

### Passing criteria

- The main invariant is stated explicitly.
- The design handles the happy path and at least two realistic failures.
- The API/data model/class model is concrete enough to implement.
- The answer has one clear trade-off, not a list of technologies.
- The candidate can cut scope if interrupted.

### Strong-hire criteria

- Quantifies the design or complexity before optimizing.
- Defends a decision under pushback.
- Names migration, rollback, cost, security, or operability where relevant.
- Identifies what changes at 10x scale or stricter correctness.
- Includes a recovery plan for a wrong first answer.

### Red flags

- Starts drawing components before clarifying the invariant.
- Uses a tool, pattern, queue, cache, or consensus without explaining why.
- Ignores failure modes, testing, and observability.
- Gives a memorized answer that does not adapt to the prompt.
- Cannot explain what to cut in a shorter interview.

### Model answer outline

1. One-sentence framing.
2. Requirements and non-goals.
3. Estimate or complexity bound.
4. Core design.
5. Deep dive into the hardest mechanism.
6. Failure/operability plan.
7. Trade-off recap and alternative rejected.
