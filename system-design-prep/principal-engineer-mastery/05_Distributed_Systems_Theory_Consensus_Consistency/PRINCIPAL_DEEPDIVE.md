# Distributed Systems Theory — Principal/Staff Deep Dive (L6/L7)

> Interview-only material. One level above standard prep. This is the theory that separates a senior who has read the DDIA chapter from a principal who can reason about correctness under partition, clock skew, and concurrent writers *in real time, at the whiteboard*. Fundamentals assumed. Precision is the product here.

---

## The 60-Second Whiteboard Script

The mistake mid-level candidates make: they either (a) never mention consistency at all, or (b) "do a CAP detour" and spend 8 minutes proving they read a blog. Principals weave theory *into* a design decision and then move on. The move is: **name the invariant, name the failure mode that threatens it, name the mechanism, name the cost.** Four beats, ~15 seconds each.

The script, applied to any stateful component:

1. **"What's the correctness invariant here?"** — e.g. "balance never goes negative," "a username maps to exactly one account," "an order is fulfilled at most once." This is the linearizability/serializability question in disguise. Most "consistency" debates dissolve once you state the invariant precisely — most data does *not* need linearizability.
2. **"What breaks it under partition / concurrency / clock skew?"** — concurrent writers to the same key, a leader that doesn't know it's been deposed, a node whose clock is 200ms ahead, a retried-but-not-idempotent message.
3. **"What mechanism enforces it, and where does coordination live?"** — single-writer-per-key, quorum reads/writes, consensus on a replicated log, a CRDT that needs no coordination, an idempotency key. Be explicit about *which operations pay the coordination tax* (PACELC's EL axis).
4. **"What's the cost — latency, availability, blast radius?"** — "this op now takes a cross-AZ round trip," "this loses availability of the minority partition," "this is eventually consistent so reads can be stale by up to gossip-interval."

Then the principal close: **"So I'd make the 1% that needs linearizability go through consensus, and keep the 99% on a cheaper model."** That sentence — *consistency as a per-operation budget, not a system-wide setting* — is the whole game. Say it and stop. Don't lecture FLP unless asked.

---

## Killer Follow-Up Questions & Model Answers

**Q1. State CAP precisely. What's the common misconception?**
CAP: in an asynchronous network that may *drop messages indefinitely* (a partition), a register cannot be both available (every request to a non-failing node returns a non-error response) and linearizable. Gilbert & Lynch's formalization. The misconception is "pick 2 of 3." You never trade away P — partitions are not a choice, they happen. The real statement: **when a partition occurs, choose C or A.** When there's no partition you get both. CAP is also narrow: it's about *one register* and *linearizability specifically*, not "consistency" colloquially. PACELC is the better tool because it covers the common case.

**Q2. What's PACELC's "Else, Latency vs Consistency" trade-off?**
PACELC (Abadi): *if* Partition, choose A vs C; *Else* (normal operation), choose Latency vs Consistency. The EL axis is the one that actually dominates 99.99% of uptime. A linearizable system pays a coordination round trip on *every* write even when the network is perfectly healthy — that's the latency you trade. Dynamo/Cassandra are PA/EL (available + low-latency, sacrifice consistency both modes). Classic single-master RDBMS is PC/EC. Spanner is PC/EC: it *chooses* to pay commit-wait latency to stay linearizable even in the happy path. Naming a system's PACELC class is the L7 signal; CAP class alone is L5.

**Q3. Linearizability vs sequential vs causal vs serializability — give a distinguishing example for each.**
- **Linearizability** (single-object, real-time): there's one global order consistent with real-time; once a write completes, every later read sees it or newer. *Distinguishing:* if you write x=1, your write returns, then I start a read of x, I must not see x=0. A merely sequentially-consistent store *could* return 0.
- **Sequential consistency** (Lamport): some single total order consistent with each process's *program order*, but **not** real-time. *Distinguishing:* two replicas can each apply ops in the same order but lag wall-clock; a read after your completed write may return the old value because real-time isn't respected.
- **Causal consistency**: operations related by happens-before are seen in that order by all; concurrent ops may be seen in different orders. *Distinguishing:* "post" then "comment on post" — nobody sees the comment without the post. But two unrelated posts can appear in different orders to different users. This is the strongest model available under partition (Mahajan: real-time causal is the ceiling for an always-available system).
- **Serializability** (multi-object, transactions): the result equals *some* serial execution of transactions — says nothing about real-time or which serial order. *Distinguishing:* two transactions can be reordered freely; a committed transaction's effects may not be visible to a transaction that started "later" in wall-clock.
- **Strict serializability** = serializability + linearizability's real-time order. This is what Spanner and a "true" SQL distributed DB give. The classic trap: serializability ≠ linearizability. Serializability is about transaction *isolation* (the I in ACID); linearizability is a recency guarantee on single objects. A system can be serializable but return stale snapshots (snapshot isolation is not even serializable; serializable-snapshot-isolation fixes write-skew).

**Q4. Why does Last-Write-Wins-by-timestamp lose data, and what's the fix?**
LWW resolves concurrent writes by keeping the one with the higher physical timestamp. Two problems: (1) **clock skew** — node B's clock is ahead, so B's *older-in-causality* write silently overwrites A's newer write; the data isn't conflicting, it's *lost*. (2) **true concurrency** — two genuinely concurrent writes both valid, LWW discards one with zero record. Cassandra's LWW famously drops writes under skew. Fixes, in order of rigor: use **logical clocks** (Lamport/vector) so causality, not wall-clock, decides; for genuinely concurrent writes, **don't pick a winner — merge** via a CRDT or surface siblings to the app (Dynamo/Riak vector-clock siblings). LWW is acceptable only when losing one of two concurrent writes is semantically fine (e.g. a cache, presence state).

**Q5. How do vector clocks detect concurrency, exactly?**
Each node i keeps a vector V; on a local event it increments V[i]; on send it ships V; on receive it takes elementwise max then increments its own slot. For two events A, B: A→B (happens-before) iff V_A ≤ V_B elementwise and V_A ≠ V_B. They're **concurrent** iff neither dominates — ∃ i where V_A[i] > V_B[i] AND ∃ j where V_A[j] < V_B[j]. That's the detection: incomparable vectors = concurrent = a real conflict the app must resolve. Lamport scalar clocks can't do this — they give a total order but lose the information needed to *detect* concurrency (L→ implies clock order, but not the converse). Cost: O(N) per entry; version vectors / dotted version vectors and pruning are the production mitigations.

**Q6. Walk through Raft leader election and the commit-safety rule. Why the rule?**
Election: terms are logical-clock epochs. A follower that times out (randomized timeout to avoid split votes) becomes candidate, increments term, votes for itself, requests votes. A server grants its vote only if the candidate's log is **at least as up-to-date** (compare last-log-term, then index). Majority → leader. The subtle, essential safety rule: **a leader may only mark an entry committed by counting replicas if that entry is from its *own current term*.** Entries from prior terms are committed only *indirectly*, once an entry from the current term commits on top of them. Why: Raft's Figure 8 scenario — an entry replicated on a majority by an old leader can still be *overwritten* by a future leader, because being on a majority is not sufficient when leadership changed. Requiring a current-term entry to commit guarantees the new leader's term "locks in" everything beneath it. Miss this rule and you get committed-then-lost entries — the canonical "I've read Raft vs I've implemented Raft" tell.

**Q7. Give the quorum-intersection argument.**
With N replicas, a write quorum W and read quorum R, if **R + W > N** then any read set and any write set share at least one replica (pigeonhole: two subsets of an N-set whose sizes sum to >N must overlap). That overlapping replica has seen the latest write, so the read *can observe* it. Similarly W + W > N (i.e. W > N/2) makes two writes intersect, preventing two concurrent quorum-writes from both "winning" without a common witness. This is why majority quorums (W=R=⌈(N+1)/2⌉) are the default.

**Q8. If R+W>N, isn't that linearizable?**
No — and this is a precision question that filters hard. R+W>N guarantees the read quorum *intersects* the latest *completed* write, but: (1) **in-flight writes** — a write in progress to a quorum, not yet acked, can be seen by one read and not the next (read-your-write but non-monotonic), so successive reads can go *backwards*. (2) **no atomic visibility** — Dynamo-style quorums don't coordinate read and write order; you need read-repair + a real recency mechanism. (3) sloppy quorums / hinted handoff (Dynamo) let writes land on non-home nodes, breaking intersection entirely. Plain quorum NWR gives you a *staleness bound*, not linearizability. To get linearizability you need either consensus (Raft/Paxos per key) or the ABD register algorithm (read-phase writes back the max value before returning — the "second round trip" most quorum stores skip).

**Q9. What must a CRDT merge satisfy?**
The merge (join) must form a **bounded join-semilattice**: states are partially ordered, merge is the **least upper bound**, and it must be **commutative, associative, and idempotent**. Those three give you convergence regardless of message *order, duplication, or batching* — exactly the guarantees an unreliable async network can't otherwise provide. Idempotent ⇒ duplicate delivery is safe; commutative+associative ⇒ reorder is safe. Two flavors: **state-based (CvRDT)** ship and merge whole states (need semilattice); **op-based (CmRDT)** ship operations (need commutativity + reliable causal-order delivery, no idempotence if dedup'd). Examples: G-Counter (per-node maxes, merge=elementwise max), PN-Counter (two G-Counters), OR-Set (add-wins via unique tags so re-add after concurrent remove survives), LWW-Register, RGA/sequence CRDTs for text. The principal point: CRDTs buy **availability without coordination**, paying with metadata growth and *semantically constrained* operations (you can resolve "add to set," you cannot resolve "withdraw exactly $100 with overdraft check").

**Q10. Fencing tokens — and why is Redlock unsafe for correctness?**
A distributed lock cannot prevent a holder from being paused (GC, VM freeze) past lease expiry, waking up, and writing while believing it still holds the lock — *two* writers now. The lock service cannot fix this; the **protected resource** must. **Fencing token**: the lock grants a monotonically increasing token; the storage layer rejects any write carrying a token lower than the highest it has seen. Stale writer's old token is rejected — correctness restored, lock service or not. **Redlock** (Kleppmann's critique vs Antirez): it relies on bounded clock drift and timing assumptions across independent Redis masters to declare a quorum-acquired lock valid; under GC pause, clock jump, or network delay those assumptions break and two clients hold the lock — and crucially Redlock provides **no fencing token**, so the resource can't defend itself. Redlock is fine for efficiency (avoid duplicate work), unsafe as a *correctness* lock. Correct answer: lease + fencing token validated at the resource (or just use Zookeeper/etcd, which give monotonic versions to fence with).

**Q11. Is exactly-once *delivery* possible? What's the real solution?**
Exactly-once *delivery* over an unreliable network is impossible — the Two Generals result: with possible message loss you can never be certain a message was delivered, so you must retry, and retries mean at-least-once. You cannot have "exactly once" on the wire. The real solution is **exactly-once *processing/effect***: at-least-once delivery + **idempotent consumers** (dedup by idempotency key / sequence number, or make the side effect naturally idempotent). For multi-step pipelines: idempotency keys + a dedup store, or transactional outbox + consumer offset commit in the same transaction (Kafka EOS = idempotent producer + transactional writes binding offset commit to output atomically). Say "there is no exactly-once delivery; there is exactly-once *effect* via idempotency." That distinction is a hard filter.

**Q12. State FLP. How do real systems escape it?**
FLP (Fischer-Lynch-Paterson): in a fully **asynchronous** system with **no clocks/timeouts** and even **one** crash-fault, there is **no deterministic** consensus protocol that *always* terminates. It's an impossibility of *guaranteed liveness*, not safety — you can never both stay safe and guarantee progress with zero timing assumptions, because you can't distinguish a crashed node from a slow one. Systems escape it by **adding assumptions FLP forbids**: (1) **partial synchrony** (Dwork-Lynch-Stockmeyer) — eventually the network behaves, after some unknown GST; Paxos/Raft are *always safe*, and *live* once partial synchrony holds. (2) **failure detectors** (Chandra-Toueg ◇W is the weakest detector for consensus) — effectively timeouts. (3) **randomization** (Ben-Or) — terminates with probability 1. Raft's randomized election timeout is exactly the partial-synchrony/timeout escape hatch. The phrasing that scores: "FLP costs us *guaranteed* liveness, never safety; we buy liveness back with timeouts, accepting that a pathological scheduler can delay progress forever — which is fine because real networks aren't adversarial schedulers."

**Q13. Hybrid Logical Clocks vs TrueTime — when each?**
**TrueTime** (Spanner): hardware (GPS + atomic clocks) gives a bounded-uncertainty interval [earliest, latest] with ε typically ~1–7ms. Spanner assigns commit timestamps and **waits out ε** ("commit-wait") so that timestamp order = real-time order → external consistency (strict serializability) globally. Cost: special hardware + commit-wait latency; benefit: globally meaningful timestamps. **HLC** (Kulkarni et al.): software-only; combines a physical component (tracks NTP wall-clock, monotonic) with a logical counter that captures causality like a Lamport clock — l grows with physical time but the counter c breaks ties and preserves happens-before. HLC gives you **timestamps close to physical time that also respect causality**, with bounded divergence from wall-clock, *without* special hardware — used by CockroachDB, MongoDB. Trade: HLC can't bound *real-time* uncertainty the way TrueTime does, so CockroachDB handles uncertainty windows with read restarts rather than commit-wait. Pick TrueTime when you control the datacenter and want zero-restart external consistency; HLC when you can't deploy atomic clocks and can tolerate uncertainty-restarts.

**Q14. Phi-accrual / gossip failure detection — why not just a timeout?**
A binary timeout forces one threshold for all conditions; too short → false positives flap, too long → slow detection. **Phi-accrual** (Hayashibara, used in Cassandra/Akka) outputs a *continuous suspicion level* φ = −log₁₀(P(node still alive | time since last heartbeat)), estimated from the recent inter-arrival distribution of heartbeats. The app picks an action threshold (φ=8 ≈ very confident), and detection adapts to actual network jitter instead of a hand-tuned constant. **Gossip** (SWIM, Cassandra) spreads membership/heartbeat state in O(log N) rounds with bounded per-node load instead of all-to-all O(N²) pinging; SWIM separates *failure detection* (direct + indirect pings to avoid false positives from one bad link) from *dissemination*. The L7 point: failure detection is a *probabilistic, tunable* component, and false positives are not free — a wrongly-evicted leader triggers an election and a latency cliff, so you tune φ against your re-election cost.

**Q15. Two-phase commit vs consensus — why is 2PC not fault-tolerant?**
2PC is a *blocking* atomic-commit protocol: if the coordinator crashes after PREPARE but before broadcasting the decision, participants who voted YES are **stuck holding locks** until it recovers — they cannot unilaterally decide. It's not partition-tolerant for liveness. Consensus (Paxos/Raft) replicates the *decision* on a majority, so the commit decision survives coordinator loss. The principal pattern: **make the transaction coordinator's decision a consensus-replicated log entry** (Spanner runs 2PC *over* Paxos groups — Paxos for replication within a shard, 2PC across shards, so the coordinator state is itself fault-tolerant). 3PC adds a phase to reduce blocking but assumes synchrony and dies under partition — don't propose it.

**Q16. What consistency does a typical "read replica" give, and what's the principal-level caveat?**
Async read replicas give, at best, **eventual consistency with no recency bound** and frequently *not even monotonic reads* if a client load-balances across replicas at different lag. Three named hazards to call out: **read-your-writes** (write to primary, read from a lagging replica, your own write vanishes), **monotonic reads** (consecutive reads hit replicas at different lag, time appears to go backwards), **monotonic writes** / causal violations across replicas. Fixes: route a client's reads to one replica (sticky) for monotonicity; read-from-primary or "read your writes via session token / LSN watermark" (Aurora, DynamoDB session tokens) for RYW; or HLC/version-token based "read at ≥ my last write." The L5 answer is "it's eventually consistent"; the L7 answer enumerates *which* session guarantee each fix buys and what it costs.

---

## Interviewer Pushback → Your Defense

**1. "Just use a distributed lock to prevent double-processing."**
Defense: A lock can't survive a GC pause crossing the lease boundary — the holder wakes and writes as a second writer. I'd add a **fencing token** the resource validates, or make the operation idempotent. The lock becomes an optimization, not the correctness boundary. (If they cite Redlock, cite Kleppmann: no fencing, timing-dependent.)

**2. "We're CP because we use a quorum, so reads are consistent."**
Defense: A quorum with R+W>N gives a *staleness bound*, not linearizability — in-flight writes and the missing read-repair/write-back round trip let successive reads go backwards. For real linearizability I need ABD's read-then-write-back or per-key consensus. Otherwise call it "strongly consistent-ish," which won't survive a Jepsen test.

**3. "Eventually consistent is fine, the data converges."**
Defense: Convergence requires the merge to be a semilattice — commutative, associative, idempotent. Plain LWW *converges* but *loses* concurrent writes and is wrong under clock skew. "Converges to a consistent state" ≠ "converges to the *correct* state." For counters/sets I'd use a CRDT; for money I need coordination, full stop.

**4. "Add more replicas to tolerate more failures."**
Defense: For a *consensus* group, more replicas means *more* nodes whose majority you must reach — it raises quorum size and write latency, and tolerance is ⌊(N−1)/2⌋, so 5 nodes tolerate 2, 7 tolerate 3, with diminishing returns and worse tail latency. Beyond 5–7 you shard, not grow the group. More replicas helps *read* availability/throughput, hurts *write* coordination.

**5. "Use timestamps to order events across nodes."**
Defense: Physical timestamps disagree under clock skew, so they can't safely order causally-related events — you'll reorder cause and effect. I'd use logical/Lamport or vector clocks for causality, or HLC if I also want near-physical-time values, or TrueTime+commit-wait if I have the hardware and need external consistency.

**6. "Exactly-once with Kafka, so no duplicates."**
Defense: Kafka EOS gives exactly-once *processing within Kafka* via idempotent producer + transactional offset/output binding — it is **not** exactly-once delivery to an external sink with side effects. The moment I call an external API, I need idempotency keys; the network's Two-Generals problem doesn't care about Kafka.

**7. "Snapshot isolation is basically serializable."**
Defense: No — SI permits **write skew** (two transactions each read an overlapping set, write disjoint rows, both commit, violating an invariant like "at least one doctor on call"). SI ≠ serializable. Serializable Snapshot Isolation (Cahill/PostgreSQL SERIALIZABLE) adds conflict detection to close it, aborting one transaction. If the interview's invariant is cross-row, SI is unsafe.

**8. "Spanner proves you can beat CAP."**
Defense: Spanner doesn't beat CAP — it's CP. During a partition that severs a Paxos group's majority, it sacrifices availability for that group. What TrueTime buys is *external consistency in the no-partition case without giving up low-ish latency the way naive synchronous replication would* — it's a brilliant PACELC/EC engineering point, not a CAP violation.

**9. (Graceful change) "Then how would you actually ship strong consistency cheaply?"**
Defense: Scope it. Put only the true invariants (uniqueness, balances, leader identity) behind a consensus/single-writer path; serve everything else from a cheaper causal or eventual layer with session guarantees. I'd rather have 1% of operations pay a round trip than make 100% linearizable. If the boundary's wrong I can move a specific operation across it without re-architecting — that's why I'd isolate the coordination point early.

---

## L5 vs L7 Answer Deltas

| # | Prompt | L5 answer | L7 answer |
|---|--------|-----------|-----------|
| 1 | "What consistency does it need?" | "It's CP / strongly consistent." | "Per-operation: the uniqueness check and balance debit are linearizable via single-writer-per-key; profile reads are causal+RYW; analytics is eventual. Consistency is a budget I spend where invariants demand." |
| 2 | "Pick CAP." | "We choose consistency." | "CAP only bites *during* a partition and only for linearizability of one register. The real axis is PACELC-EL: am I willing to pay a coordination RTT on every healthy-path write? Usually only for the 1%." |
| 3 | "Quorum reads?" | "R+W>N so reads are consistent." | "R+W>N bounds staleness via intersection but isn't linearizable — in-flight writes and no write-back let reads regress. Full linearizability needs ABD read-repair or per-key consensus." |
| 4 | "Resolve write conflicts?" | "Last write wins by timestamp." | "LWW loses data under skew and on true concurrency. I'd detect concurrency with version vectors and *merge* via a CRDT, or surface siblings — only LWW where dropping a concurrent write is semantically safe." |
| 5 | "Leader election?" | "Use Raft/Zookeeper." | "Raft, and the non-obvious part is the commit rule — a leader commits prior-term entries only by committing a current-term entry on top (Figure 8), else a majority-replicated entry can still be lost." |
| 6 | "Distributed lock?" | "Redis/Redlock lock." | "Lease + fencing token validated *at the resource*; the lock can't stop a paused holder. Redlock has no fence and timing assumptions — efficiency only, not correctness." |
| 7 | "Exactly once?" | "Kafka gives exactly-once." | "Exactly-once *delivery* is impossible (Two Generals). I get exactly-once *effect* via at-least-once + idempotency keys / transactional outbox. Kafka EOS is exactly-once *within Kafka* only." |
| 8 | "Order events across nodes?" | "Use timestamps." | "Physical clocks reorder causality under skew. Lamport/vector for causality, HLC for near-physical + causal, TrueTime+commit-wait if I need external consistency and own the hardware." |

---

## Numerical Drills (worked)

**Drill 1 — Quorum sizing & fault tolerance (2f+1).**
"I need to tolerate f=2 simultaneous node failures in a consensus group and keep writing. How many nodes, what's the quorum, what if I want to tolerate 2 *Byzantine* faults?"
- Crash-fault consensus (Raft/Paxos) needs **N = 2f+1** to keep a majority alive: f=2 → **N=5**, majority quorum = ⌊5/2⌋+1 = **3**. With 5 nodes and 2 down, 3 remain = quorum, still live. (4 nodes would *not* do f=2: losing 2 leaves 2, not a majority of 4.)
- Tolerance of an N-node majority group = **⌊(N−1)/2⌋**: 3→1, 5→2, 7→3.
- Byzantine (BFT, e.g. PBFT) needs **N = 3f+1** because you must out-vote liars *and* tolerate non-responders: f=2 → **N=7**, BFT quorum = 2f+1 = **5**. The jump from 5→7 nodes is the price of not trusting your own replicas — only pay it in adversarial settings (blockchains), never inside one trusted datacenter.

**Drill 2 — Vector-clock comparison.**
Nodes {A,B,C}. Event X has VC = [A:2, B:1, C:0]; event Y has VC = [A:1, B:1, C:3].
- Compare elementwise: A: 2>1, C: 0<3. One slot where X>Y *and* one where X<Y → **neither dominates → X and Y are concurrent (conflict)**. The app must merge or pick by policy; you cannot say one "happened before" the other.
- Contrast: Z = [A:2, B:2, C:0] vs X = [A:2, B:1, C:0] → Z ≥ X elementwise and ≠ → **X → Z** (X happened-before Z); safe to overwrite X with Z, no conflict.
- The takeaway you'd say aloud: scalar Lamport clocks would have given X and Y a total order and *hidden* this conflict; vector clocks surface it.

**Drill 3 — Commit-wait latency from clock uncertainty.**
Spanner-style: TrueTime uncertainty ε has the property that true time ∈ [t−ε, t+ε]. To guarantee a commit timestamp s is *in the past* everywhere before releasing locks, the coordinator waits until TT.after(s) — i.e. waits ~**2ε** worst case (assign s = TT.now().latest, then wait until TT.now().earliest > s).
- If ε = 4ms, commit-wait adds up to **~8ms** of latency *per read-write transaction* before locks release — that directly bounds single-row write throughput contention.
- Drive ε down (more time masters / better GPS) and latency drops linearly; this is *why* Spanner invests in atomic clocks — ε is a direct latency tax. If ε spikes to 100ms (clock failure), commit-wait blows up and Spanner deliberately slows writes rather than violate external consistency. Compare: CockroachDB (HLC, no ε bound) instead pays *occasional read restarts* within a ~max-offset window (e.g. 500ms default) rather than a fixed per-write wait — different point on the same curve.

---

## Curveballs & "Extend the Design"

**1. Design a fault-tolerant, correct distributed counter (e.g. likes).**
Two regimes. If approximate/monotone-up is fine (likes): **G-Counter CRDT** — each node holds a per-node count, value = sum, merge = elementwise max; no coordination, AP, converges. Needs increment-and-decrement? **PN-Counter** (two G-Counters, P−N). If it must be *exact with a hard limit* (inventory "only 100 left"): CRDTs can't enforce the bound (you can't merge-resolve "did we oversell") — you need **coordination**: single-writer-per-key or consensus, or **escrow/reservation** (partition the 100 into per-region budgets, coordinate only when a region's budget runs low). The principal move is recognizing the bound is what forces coordination.

**2. Extend: now the counter must shard across 1000 keys with global top-K.**
Per-key CRDT counters + periodic gossip/rollup to an approximate top-K (Count-Min + heap); exactness on top-K is prohibitively coordination-heavy, so negotiate an approximation SLA. Don't put a global lock on a hot leaderboard.

**3. Design leader election that never has two leaders act.**
Election alone (Raft/Zookeeper ephemeral-node) is not enough — a deposed-but-paused leader can still act. Pair election with **leader leases + fencing**: the leader's term/epoch is a monotonic token; every action it takes (writes, RPCs) carries the token, and downstreams reject stale tokens. Old leader wakes, its token < current, its writes bounce. Two leaders may *exist* briefly; only one can *act*.

**4. Design a distributed lock done safely.**
etcd/Zookeeper lease → get a **monotonic revision/version as the fence** → every protected write to the datastore includes the fence → datastore enforces "reject token < max seen." Lease auto-expires on crash. Never rely on the lock holder behaving; rely on the resource rejecting stale fences. (State plainly you would not use Redlock for correctness.)

**5. Extend: multi-region writes to the same logical entity.**
Three options, pick by invariant: (a) **single-region home / leader per entity** (route writes to the entity's home region; simplest correct; cross-region writers pay latency) — Spanner/leaderful. (b) **CRDT per entity** if the type allows conflict-free merge (collaborative doc, shopping cart) — low latency, no coordination, but constrained ops. (c) **consensus across regions** (Paxos/Raft quorum spanning regions) for linearizable global writes — correct but every write eats a cross-region RTT, so co-locate the quorum or accept the latency. Name which one and why; "multi-master with LWW" is a trap (data loss).

**6. Extend: a region partitions away. What happens to in-flight writes there?**
Depends on the regime: leaderful/consensus → minority region loses write availability (CP), buffered writes block or fail fast (don't silently accept — that's split-brain). CRDT/AP → region keeps accepting, merges on heal. Make the choice *explicit per data class*: orders block, presence keeps flowing.

**7. Design at-most-once side effects for a payment webhook you must retry.**
At-least-once retries + **idempotency key** = the (account, request-id) tuple; a dedup store records "processed" atomically with the effect (same transaction, or conditional-write on the key). Charge is wrapped so the *first* commit of the idempotency key wins and retries are no-ops. This is exactly-once *effect* built on at-least-once *delivery*.

---

## Instant Red Flags

Saying any of these unqualified will sink a principal loop. Each line: ❌ misconception → ✅ correct statement.

- ❌ "CAP means pick 2 of 3." → ✅ "P is mandatory; CAP is C-vs-A *during a partition only*, for linearizability of one register."
- ❌ "R+W>N makes reads linearizable." → ✅ "It bounds staleness via quorum intersection; linearizability needs read-back (ABD) or consensus."
- ❌ "Last-write-wins resolves conflicts safely." → ✅ "LWW *loses* concurrent writes and is wrong under clock skew; merge via CRDT or surface siblings."
- ❌ "Serializable = linearizable." → ✅ "Serializability is transaction isolation (any serial order); linearizability is single-object real-time recency. Strict serializability = both."
- ❌ "Snapshot isolation is serializable." → ✅ "SI allows write skew; you need SSI to be serializable."
- ❌ "A distributed lock prevents two writers." → ✅ "A paused holder defeats any lock; you need fencing tokens validated at the resource."
- ❌ "Redlock is a safe correctness lock." → ✅ "Redlock is timing-dependent and fence-less — efficiency only."
- ❌ "Kafka/our queue gives exactly-once delivery." → ✅ "Exactly-once delivery is impossible (Two Generals); achieve exactly-once *effect* via idempotency."
- ❌ "More replicas = more write fault tolerance, always." → ✅ "Consensus tolerance is ⌊(N−1)/2⌋ but quorum size and write latency grow; beyond 5–7 you shard."
- ❌ "Use wall-clock timestamps to order distributed events." → ✅ "Use logical/vector clocks for causality; physical clocks reorder cause and effect under skew."
- ❌ "Spanner beat CAP." → ✅ "Spanner is CP; TrueTime buys external consistency cheaply in the no-partition case."
- ❌ "FLP means consensus is impossible." → ✅ "FLP forbids *guaranteed* liveness in pure async with one fault; safety always holds; timeouts/partial synchrony restore liveness."
- ❌ "Vector clocks give a total order." → ✅ "They give a *partial* order and, uniquely, *detect concurrency*; Lamport gives a total order that hides conflicts."
- ❌ "2PC is fault-tolerant atomic commit." → ✅ "2PC blocks on coordinator failure; run the decision over consensus (Spanner: 2PC over Paxos)."

---

## Memorize-Cold Cheat Sheet

**Consistency ladder (strong → weak):** Strict serializability (= serializable + linearizable) → Linearizability (single-object, real-time) / Serializability (multi-object, some serial order) → Sequential consistency (program order, no real-time) → Causal+ / Causal consistency (happens-before respected; the strongest available under partition) → Session guarantees (read-your-writes, monotonic reads, monotonic writes, writes-follow-reads) → Eventual consistency. *Causal is the ceiling for an always-available system (Mahajan).*

**Quorum math:**
- Crash consensus: N = 2f+1; tolerate ⌊(N−1)/2⌋; majority = ⌊N/2⌋+1.
- Byzantine: N = 3f+1; BFT quorum = 2f+1.
- NWR: R+W>N ⇒ read sees latest *completed* write (intersection); W>N/2 ⇒ no two writes both win. Intersection ⇏ linearizability.

**Raft safety rules:** (1) Election Safety — ≤1 leader per term. (2) Leader Append-Only. (3) Log Matching — same index+term ⇒ identical prefixes. (4) Leader Completeness — a committed entry is in all future leaders' logs. (5) **State Machine Safety / current-term commit rule** — commit-by-counting only for current-term entries; prior-term entries commit indirectly (Figure 8).

**CRDT types:** G-Counter (max-merge), PN-Counter (P−N), G-Set, 2P-Set, OR-Set (add-wins via unique tags), LWW-Register/Map, MV-Register, RGA/Logoot/Treedoc (sequences). Requirement: **commutative + associative + idempotent merge = bounded join-semilattice (LUB).** CvRDT (state, ship+merge) vs CmRDT (ops, need causal-order delivery).

**Delivery semantics:** at-most-once (fire-forget, may lose) · at-least-once (retry, may dup → needs idempotency) · exactly-once *delivery* impossible · exactly-once *effect* = at-least-once + idempotency/dedup. Two Generals = no certain delivery; FLP = no guaranteed async consensus liveness.

**Clocks:** Lamport scalar (total order, hides concurrency) · Vector (partial order, *detects* concurrency, O(N)) · HLC (physical+logical, near-wall-clock + causal; CockroachDB/Mongo) · TrueTime (GPS+atomic, bounded ε, commit-wait ≈ 2ε → external consistency; Spanner).

**Key papers/names to drop precisely:** Gilbert & Lynch (CAP proof) · Abadi (PACELC) · Lamport (Time/Clocks/Ordering 1978; Paxos "Part-Time Parliament") · Fischer-Lynch-Paterson (FLP 1985) · Dwork-Lynch-Stockmeyer (partial synchrony) · Chandra-Toueg (failure detectors, ◇W) · Ongaro & Ousterhout (Raft) · Attiya-Bar-Noy-Dolev (ABD register) · DeCandia et al. (Dynamo) · Shapiro et al. (CRDTs) · Corbett et al. (Spanner/TrueTime) · Kulkarni et al. (HLC) · Hayashibara (phi-accrual) · Das et al. (SWIM) · Kleppmann (Redlock critique; DDIA) · Cahill et al. (Serializable Snapshot Isolation) · Herlihy & Wing (linearizability 1990).
