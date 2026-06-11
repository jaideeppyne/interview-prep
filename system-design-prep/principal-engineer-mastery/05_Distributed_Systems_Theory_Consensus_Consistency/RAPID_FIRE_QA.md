# Distributed Systems Theory — Rapid-Fire Q&A Flashcard Bank
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff (L6/L7) prep. Above-standard interview rigor. Cover exact statements + common misconceptions.

---

## Fallacies of Distributed Computing

**Q [must]:** Who authored the "Fallacies of Distributed Computing" and how many are there?
**A:** Originally attributed to L. Peter Deutsch and James Gosling at Sun Microsystems; the canonical list has 8 fallacies (Deutsch's 7 plus the 8th added by Gosling).

**Q [must]:** List the 8 fallacies.
**A:** (1) The network is reliable, (2) latency is zero, (3) bandwidth is infinite, (4) the network is secure, (5) topology doesn't change, (6) there is one administrator, (7) transport cost is zero, (8) the network is homogeneous.

**Q [must]:** Why is "latency is zero" distinct from "bandwidth is infinite"?
**A:** Latency is per-message round-trip delay (bounded by speed of light, ~ms cross-region) and cannot be fixed by buying more capacity; bandwidth is throughput. Batching helps bandwidth but worsens latency for a single request.

**Q [must]:** What practical design pattern directly contradicts the "network is reliable" fallacy?
**A:** Idempotent operations + retries with timeouts, deduplication, and the assumption that any RPC may be lost, duplicated, delayed, or reordered.

**Q [must]:** Common misconception: "TCP guarantees my message was processed."
**A:** TCP guarantees in-order, reliable byte delivery to the remote socket buffer, not that the application read it or that the remote node didn't crash after ACK — application-level acknowledgments are still required.

---

## Failure Models

**Q [curveball]:** Name the failure models from weakest to strongest assumption (most benign to most adversarial).
**A:** Crash-stop (fail-stop), crash-recovery, omission, timing (performance), and Byzantine (arbitrary/malicious) — Byzantine is the hardest because nodes can lie inconsistently.

**Q [curveball]:** Difference between fail-stop and crash-stop?
**A:** Crash-stop: a node halts and never returns. Fail-stop: a node halts AND other nodes can reliably detect the halt — fail-stop is strictly stronger (detectability) and rarely achievable in async networks.

**Q [curveball]:** What is the Byzantine fault tolerance quorum bound?
**A:** To tolerate f Byzantine nodes you need n ≥ 3f + 1 total nodes (and quorums of 2f+1), because you must out-vote f liars plus f possibly-unreachable honest nodes.

**Q [curveball]:** Why can't you distinguish a crashed node from a slow node in an asynchronous network?
**A:** With no bound on message delay or processing time, an unresponsive node is indistinguishable from one that is merely slow — this is the crux of FLP impossibility.

**Q [curveball]:** What is a "fail-silent" node?
**A:** A node that either produces correct output or no output at all (never wrong output) — i.e., it exhibits only crash/omission faults, not Byzantine faults.

**Q [curveball]:** What is a gray failure?
**A:** A partial/degraded failure where a component appears healthy to its own health checks but is failing from the perspective of users (e.g., high latency, dropping some requests) — a key cause of hard-to-debug incidents.

---

## Synchrony Models

**Q [must]:** Define synchronous, asynchronous, and partially synchronous models.
**A:** Synchronous: known bounds on message delay and clock drift. Asynchronous: no bounds at all. Partially synchronous (Dwork, Lynch, Stockmeyer 1988): bounds exist but are unknown, or hold only after some unknown Global Stabilization Time (GST).

**Q [must]:** Why does the partial synchrony model matter for consensus?
**A:** Most real consensus algorithms (Paxos, Raft) circumvent FLP by assuming partial synchrony — they guarantee safety always but only guarantee liveness/termination once the network becomes synchronous enough (after GST).

**Q [must]:** Common misconception: "Paxos works in a fully asynchronous network."
**A:** Paxos is *safe* under full asynchrony but cannot guarantee *termination* there (FLP) — progress requires eventual synchrony to elect a stable leader/proposer.

---

## Time, Clocks, and Ordering

**Q [must]:** Why can't you trust wall-clock (NTP) timestamps to order events across machines?
**A:** Clock skew (typically 10s–100s of ms with NTP, even after sync) plus drift and leap-second/step adjustments mean a later event can have an earlier timestamp — physical time gives no reliable cross-node ordering.

**Q [must]:** What is the "happens-before" relation (Lamport 1978)?
**A:** A partial order →: a→b if same process and a precedes b, or a is a send and b its receive, or transitively. If neither a→b nor b→a, events are concurrent.

**Q [must]:** How do Lamport logical clocks work and what's their key property?
**A:** Each process keeps a counter, increments on events, and on receive sets clock = max(local, msg)+1. Property: a→b ⟹ L(a) < L(b). Crucially the converse does NOT hold.

**Q [must]:** Common misconception: "If L(a) < L(b) then a happened before b."
**A:** False — Lamport clocks only guarantee one direction. L(a)<L(b) is consistent with a and b being concurrent; you cannot infer causality from Lamport timestamps alone.

**Q [must]:** How do you derive a total order from Lamport clocks?
**A:** Break ties on equal timestamps using a deterministic process ID ordering — yields a total order consistent with happens-before, but it's arbitrary among concurrent events.

**Q [must]:** What do vector clocks add over Lamport clocks?
**A:** Vector clocks (Fidge/Mattern) track a per-process counter vector, giving the property V(a)<V(b) ⟺ a→b — they can *detect concurrency* (incomparable vectors) which Lamport clocks cannot.

**Q [must]:** What is the space cost of vector clocks and why is it a problem?
**A:** O(n) per timestamp for n participating nodes, and the entry set grows as nodes join/leave — this motivates version vectors, dotted version vectors, and pruning schemes in production systems.

**Q [must]:** How do you compare two vector clocks?
**A:** V1 ≤ V2 if every component V1[i] ≤ V2[i]; V1 < V2 if ≤ and at least one strictly less. If neither ≤ the other, the events are concurrent (conflict).

**Q [must]:** What is a Hybrid Logical Clock (HLC)?
**A:** HLC (Kulkarni et al. 2014) combines a physical timestamp with a logical counter, staying close to NTP time while preserving happens-before (causality). Used by CockroachDB, MongoDB.

**Q [must]:** Why use HLC instead of pure physical or pure logical clocks?
**A:** HLC gives timestamps that are within bounded distance of real time (so they're meaningful/comparable to wall clock) yet guarantee monotonicity and causal consistency without TrueTime-style hardware.

**Q [must]:** What is Google's TrueTime and what's its core API?
**A:** TrueTime (Spanner) returns an interval [earliest, latest] guaranteed to contain the true time, bounding uncertainty ε (typically a few ms) using GPS + atomic clocks across datacenters.

**Q [must]:** How does Spanner use TrueTime to provide external consistency?
**A:** It uses "commit wait": after picking a commit timestamp t, a transaction waits until TT.after(t) (i.e., until the uncertainty window passes, ~2ε) before releasing locks/acking — guaranteeing later transactions get strictly later timestamps.

**Q [must]:** What consistency level does Spanner achieve and what's the exact term?
**A:** External consistency (= linearizability for transactions, a.k.a. strict serializability): if T1 commits before T2 starts in real time, T1's timestamp < T2's.

**Q [must]:** Common misconception: "TrueTime eliminates clock uncertainty."
**A:** No — it *bounds and exposes* uncertainty ε; Spanner pays for that uncertainty via commit-wait latency, trading throughput/latency for the guarantee.

---

## CAP Theorem

**Q [must]:** State the CAP theorem precisely (Brewer conjecture, Gilbert & Lynch 2002 proof).
**A:** In an asynchronous network, a register cannot simultaneously provide Consistency (linearizability), Availability (every request to a non-failing node returns), and Partition tolerance (tolerates arbitrary message loss). Under a partition you must sacrifice C or A.

**Q [must]:** What does the "C" in CAP actually mean?
**A:** Linearizability (a.k.a. atomic/strong consistency on a single object) — NOT the "C" (any integrity constraint) of ACID. Conflating them is a classic error.

**Q [must]:** Why is "you must pick 2 of 3" a misleading framing of CAP?
**A:** Partitions are not optional in real networks, so P is effectively mandatory — the real choice is between C and A *only during a partition*. When there's no partition you can have both.

**Q [must]:** Give an example of a CP system and an AP system.
**A:** CP: ZooKeeper, etcd, HBase, Spanner (refuse/block on minority partition to preserve consistency). AP: Dynamo, Cassandra (default), Riak (serve possibly-stale data, reconcile later).

**Q [must]:** Is a single-node database "CA"?
**A:** Loosely yes (no partitions possible internally), but the label is meaningless in distributed terms — CA only makes sense if you assume partitions never happen, which violates the premise.

---

## PACELC

**Q [must]:** State PACELC (Abadi 2012).
**A:** If there is a Partition (P), trade between Availability and Consistency (A/C); Else (E), in normal operation trade between Latency and Consistency (L/C). It extends CAP to the no-partition case.

**Q [must]:** Classify Spanner and Dynamo/Cassandra in PACELC terms.
**A:** Spanner: PC/EC (consistent under partition, and consistent at the cost of latency normally). Dynamo/Cassandra: PA/EL (available under partition, low-latency over consistency normally).

**Q [must]:** Why is PACELC considered more useful than CAP for real systems?
**A:** Because partitions are rare but the latency-vs-consistency tradeoff is paid on *every* request — the "ELC" half captures the dominant everyday design decision that CAP ignores.

---

## Consistency Models (Spectrum)

**Q [deep]:** Order these from strongest to weakest: causal, eventual, linearizable, sequential.
**A:** Linearizable > sequential > causal > eventual. (Linearizable respects real-time order; sequential a single global order; causal only causally-related order; eventual just convergence.)

**Q [deep]:** Define linearizability precisely.
**A:** Each operation appears to take effect atomically at some instant between its invocation and response, consistent with real-time ordering — it's a single-object guarantee and is composable (local).

**Q [deep]:** Define sequential consistency and how it differs from linearizability.
**A:** Sequential consistency (Lamport 1979): there exists some total order of all operations consistent with each process's program order — but it need NOT respect real-time order across processes. Linearizability adds the real-time constraint.

**Q [deep]:** Why is linearizability "composable" but sequential consistency is not?
**A:** If each object is individually linearizable, the whole system is linearizable; sequential consistency lacks this locality property — composing sequentially-consistent objects can violate sequential consistency.

**Q [deep]:** Define causal consistency.
**A:** Writes that are causally related (via happens-before) are seen by all processes in the same order; concurrent writes may be seen in different orders. It's the strongest model that remains available under partitions (Mahajan/Attiya results).

**Q [deep]:** What is "causal+" consistency?
**A:** Causal consistency plus a convergent conflict-resolution rule (e.g., last-writer-wins) so all replicas eventually agree on concurrent writes — used by COPS, Eiger.

**Q [deep]:** Define eventual consistency.
**A:** If no new updates are made, all replicas eventually converge to the same value — a liveness property with no bound on convergence time and no safety guarantee on what you read meanwhile.

**Q [deep]:** What is strict serializability?
**A:** Serializability (transactions appear in some serial order) + linearizability (that order respects real-time) — the gold standard for multi-object transactions; this is Spanner's "external consistency."

**Q [deep]:** Difference between serializability and linearizability?
**A:** Serializability is a multi-object *transaction* isolation property (some serial order); linearizability is a single-object *real-time* ordering property. Strict serializability = both.

**Q [deep]:** What are the "session guarantees" (Bayou)?
**A:** Read-your-writes, monotonic reads, monotonic writes, and writes-follow-reads — per-client guarantees that make eventual consistency tolerable without full causal consistency.

**Q [deep]:** Common misconception: "Eventual consistency means data is eventually correct."
**A:** It only means replicas converge to *the same* value, not necessarily a semantically correct one — convergence requires deterministic conflict resolution, which can silently drop updates (e.g., LWW).

**Q [deep]:** What is read-your-writes consistency and why is it commonly needed?
**A:** A client always sees its own prior writes — needed because users get confused when their just-submitted update vanishes (e.g., posting a comment then not seeing it). Often implemented by pinning to a primary or tracking write versions.

**Q [deep]:** What is monotonic reads?
**A:** Once a client reads a value, subsequent reads never return an *older* value — prevents "moving backward in time" when bouncing between replicas of differing freshness.

---

## FLP Impossibility

**Q [must]:** State the FLP result (Fischer, Lynch, Paterson 1985).
**A:** In an asynchronous system, no deterministic consensus algorithm can guarantee both safety and termination if even a single process may crash (fail by stopping).

**Q [must]:** What exactly does FLP forbid — does it say consensus is impossible?
**A:** No. It says no *deterministic* algorithm can guarantee termination in *every* execution under full asynchrony with one crash — there's always at least one infinite non-deciding run. It does not forbid solving consensus in practice.

**Q [must]:** How do real systems "circumvent" FLP?
**A:** By weakening the model or guarantees: assume partial synchrony (timeouts for leader election), use randomization (Ben-Or), or use failure detectors — keeping safety always while making termination probabilistic or conditional.

**Q [must]:** What is a Ω (Omega) failure detector and its relation to FLP/consensus?
**A:** Ω eventually outputs the same correct leader at all processes; Chandra-Toueg-Hadzilacos showed Ω is the *weakest* failure detector sufficient to solve consensus — it captures exactly the synchrony needed.

**Q [must]:** Common misconception: "FLP means Paxos can deadlock forever in practice."
**A:** In theory an adversarial scheduler can prevent progress; in practice randomized timeouts make the bad scenario probability-zero over time, so Paxos/Raft make progress whenever the network is reasonably stable.

---

## Consensus: Paxos

**Q [must]:** What problem does Paxos solve and who/when?
**A:** Single-decree consensus — agreeing on one value among proposers despite crashes — by Leslie Lamport ("The Part-Time Parliament" 1998; "Paxos Made Simple" 2001).

**Q [must]:** Name the three roles in Paxos.
**A:** Proposers, Acceptors, and Learners (a node may play multiple roles). Safety depends only on acceptors and majority quorums.

**Q [must]:** Describe the two phases of Paxos.
**A:** Phase 1 (Prepare/Promise): proposer picks ballot n, asks a majority to promise not to accept lower ballots and report any already-accepted value. Phase 2 (Accept/Accepted): proposer sends accept(n, v) where v is the highest-numbered previously-accepted value (or its own if none); majority accept ⟹ chosen.

**Q [must]:** What invariant makes Paxos safe?
**A:** If a value v is chosen (accepted by a majority at ballot n), any higher-ballot proposal must also propose v — guaranteed because any new majority overlaps the old one and reports v in phase 1.

**Q [must]:** What is Multi-Paxos?
**A:** Running Paxos per log slot but electing a stable leader so phase 1 is done once (amortized), and steady-state commits need only phase 2 — reducing to ~1 round trip per command.

**Q [must]:** What is a "dueling proposers" / livelock scenario in Paxos?
**A:** Two proposers repeatedly preempt each other's ballots, neither completing phase 2 — resolved by electing a distinguished leader (Multi-Paxos) and randomized backoff (this is FLP made concrete).

**Q [must]:** What does the quorum-intersection property require?
**A:** Any two quorums must intersect in at least one acceptor, so a new quorum learns about prior decisions. For majority quorums of n nodes, |Q| = ⌊n/2⌋+1 guarantees overlap.

**Q [must]:** What is Fast Paxos and its tradeoff?
**A:** Fast Paxos (Lamport 2006) lets clients send directly to acceptors to save a round trip, but requires larger fast quorums (>3n/4) and adds a recovery path on collisions.

**Q [must]:** What is EPaxos (Egalitarian Paxos)?
**A:** A leaderless Paxos variant where commands commit in 1 round trip if they don't conflict (interfere); it tracks dependencies and orders only conflicting commands — improving latency and balancing load vs. Multi-Paxos's single leader.

---

## Consensus: Raft

**Q [must]:** What was Raft's design goal (Ongaro & Ousterhout 2014)?
**A:** Understandability — to be an equivalent-to-Multi-Paxos consensus algorithm that's easier to teach and implement, decomposed into leader election, log replication, and safety.

**Q [must]:** What are Raft's three server states and the role of terms?
**A:** Follower, Candidate, Leader. Terms are monotonic logical clock epochs; each term has at most one leader, and terms let nodes detect stale leaders.

**Q [must]:** How does Raft elect a leader?
**A:** On election timeout a follower becomes candidate, increments its term, votes for itself, and requests votes; a candidate winning a majority becomes leader. Randomized election timeouts prevent split votes.

**Q [must]:** What is Raft's Log Matching Property?
**A:** If two logs contain an entry with the same index and term, then (a) they store the same command and (b) all preceding entries are identical — enforced by the AppendEntries consistency check.

**Q [must]:** How does Raft ensure an elected leader has all committed entries?
**A:** The "election restriction": a voter rejects a candidate whose log is less up-to-date (lower last-term, or same term but shorter) — so only a node with all committed entries can win a majority.

**Q [must]:** When is a Raft log entry considered committed, and the subtle rule?
**A:** When replicated to a majority *and* it's from the leader's current term. Crucially, a leader does NOT commit entries from *prior* terms by counting replicas alone (Figure 8 bug) — it commits them indirectly by committing a current-term entry.

**Q [must]:** Difference between Raft and Multi-Paxos at a high level?
**A:** Both are leader-based majority-quorum consensus. Raft mandates a strong leader and contiguous, gap-free logs (only flows leader→follower); Multi-Paxos allows out-of-order/gap commits and is more flexible but less prescriptive.

**Q [must]:** What is the danger of allowing reads from the Raft leader without precaution?
**A:** A deposed-but-unaware leader (stale leader) can serve stale reads — mitigated via lease-based reads or by committing a no-op/ReadIndex through a quorum heartbeat to confirm leadership.

**Q [must]:** What is ReadIndex in Raft?
**A:** A linearizable read optimization: leader records its commit index, confirms it's still leader via a heartbeat majority, then serves the read once its state machine has applied up to that index — avoids writing to the log for reads.

---

## Quorums

**Q [must]:** State the quorum consistency condition for read/write quorums.
**A:** With N replicas, write quorum W and read quorum R: if R + W > N you guarantee read-write overlap (a read sees the latest write), and W > N/2 guarantees write-write overlap (serialized writes).

**Q [must]:** Why does W > N/2 matter separately from R + W > N?
**A:** R+W>N ensures a read intersects the latest write; W>N/2 ensures two writes can't both succeed on disjoint replicas (avoids split-brain divergence in the write set).

**Q [must]:** What is a sloppy quorum and hinted handoff (Dynamo)?
**A:** During partitions, writes go to the first N *reachable* nodes (not the canonical preference list); a substitute node holds a "hint" and forwards the data to the rightful replica when it recovers — boosts availability but weakens R+W>N guarantees.

**Q [must]:** With N=3, W=2, R=2, is the system strongly consistent?
**A:** Not necessarily linearizable — quorum overlap guarantees you read *a* recent value but concurrent reads during in-flight writes, sloppy quorums, and read repair can still expose stale/concurrent values; quorums alone ≠ linearizability.

**Q [must]:** What is a flexible/grid quorum or Paxos flexible quorums (Howard et al.)?
**A:** They relax the majority requirement: phase-1 and phase-2 quorums need only intersect *each other* (Q1 + Q2 > N), not be majorities — e.g., you can shrink the steady-state accept quorum at the cost of a larger recovery quorum.

---

## Leaderless / Dynamo-Style Replication

**Q [must]:** What are the core techniques in Amazon's Dynamo (2007)?
**A:** Consistent hashing for partitioning, vector clocks for versioning, quorum (N,R,W) reads/writes, sloppy quorums + hinted handoff for availability, Merkle trees for anti-entropy, and gossip for membership.

**Q [must]:** What is consistent hashing and what problem does it solve?
**A:** Maps keys and nodes onto a ring; a key is owned by the next node clockwise. Adding/removing a node remaps only ~1/N of keys (vs. nearly all with mod-N hashing).

**Q [must]:** Why does Dynamo use virtual nodes (vnodes)?
**A:** To smooth load imbalance from random ring placement and to spread a failed node's load across many peers rather than one neighbor — each physical node owns many small ring segments.

**Q [must]:** What is read repair?
**A:** During a read, if replicas return divergent versions, the coordinator returns the merged/latest value to the client AND writes the reconciled value back to stale replicas — opportunistic anti-entropy.

**Q [must]:** What is anti-entropy with Merkle trees?
**A:** Replicas build hash trees over their key ranges and exchange tree nodes top-down; matching subtree hashes are skipped, so only divergent ranges are transferred — efficient background sync.

**Q [must]:** What is last-write-wins (LWW) and its danger?
**A:** Conflict resolution by highest timestamp wins. Danger: clock skew can silently discard the "real" latest write, causing lost updates — Cassandra's default, a frequent data-loss footgun.

**Q [must]:** How does Dynamo detect conflicting versions and who resolves them?
**A:** Vector clocks detect concurrent (incomparable) versions; Dynamo returns all conflicting "siblings" to the *application* for semantic resolution (e.g., merging shopping carts) rather than guessing.

---

## CRDTs

**Q [must]:** What is a CRDT and what guarantee does it provide?
**A:** Conflict-free Replicated Data Type (Shapiro et al. 2011) — a data type whose replicas can be updated independently and concurrently and are *guaranteed* to converge (Strong Eventual Consistency) without coordination or conflict resolution conflicts.

**Q [must]:** Difference between state-based (CvRDT) and operation-based (CmRDT) CRDTs?
**A:** State-based: replicas exchange full state, merged via a commutative, associative, idempotent *join* (least upper bound on a semilattice). Op-based: replicas broadcast operations that must be commutative (and need reliable causal delivery, no idempotency required if delivered once).

**Q [must]:** What mathematical structure underlies state-based CRDTs?
**A:** A join-semilattice: states form a partial order with a least-upper-bound (join) that is commutative, associative, and idempotent — and updates are monotonically increasing (inflationary), guaranteeing convergence.

**Q [must]:** Give examples of common CRDTs.
**A:** G-Counter, PN-Counter, G-Set, 2P-Set, OR-Set (observed-remove set), LWW-Register/Set, RGA/sequence CRDTs for collaborative text (used in collaborative editors), version vectors.

**Q [must]:** Why is an OR-Set preferred over a 2P-Set?
**A:** 2P-Set can never re-add a removed element (remove is permanent). OR-Set tags each add with a unique token so concurrent add/remove resolves to "add wins" for distinct tokens, allowing re-addition.

**Q [must]:** What's the main cost/downside of CRDTs?
**A:** Metadata overhead (tombstones, version tags, causal context) that can grow unboundedly without careful garbage collection; and they only support operations expressible as commutative merges — not arbitrary invariants like "balance ≥ 0."

**Q [must]:** Common misconception: "CRDTs give you consistency for free."
**A:** They give *convergence* (SEC) without coordination, but the merged result must be *semantically* acceptable; you can't enforce global invariants (uniqueness, non-negative balance) without coordination.

---

## Coordination Services (ZooKeeper / etcd)

**Q [must]:** What consistency model does ZooKeeper provide?
**A:** Linearizable writes (via ZAB atomic broadcast) but FIFO client order; reads are served locally and are *sequentially consistent* (may be stale) unless a `sync()` is issued first. So ZK is not fully linearizable for reads by default.

**Q [must]:** What is ZAB?
**A:** ZooKeeper Atomic Broadcast — a primary-backup atomic broadcast protocol (leader-based, majority quorum) that totally orders state updates; similar in spirit to Multi-Paxos/Raft but optimized for primary-order broadcast.

**Q [must]:** What is a znode and the key types?
**A:** ZooKeeper's data nodes. Types: persistent, ephemeral (auto-deleted when the creating session ends), and sequential (auto-appended monotonic counter) — ephemeral+sequential enables leader election and locks.

**Q [must]:** How do you implement a lock with ZooKeeper without the herd effect?
**A:** Create an ephemeral-sequential znode; the lowest sequence number holds the lock; each waiter watches only the *next-lower* znode (not the lock node) so a release wakes exactly one waiter — avoids the thundering herd.

**Q [must]:** What is etcd and how does it differ from ZooKeeper?
**A:** A distributed key-value store using Raft (not ZAB), exposing a gRPC API, MVCC with revisions, leases, and linearizable reads by default (via ReadIndex) — the backing store for Kubernetes.

**Q [must]:** What is a session and why does ephemeral-node-based liveness matter?
**A:** A client session has a timeout maintained by heartbeats; ephemeral nodes vanish when the session expires, signaling liveness loss. But a GC pause or network blip can expire a session while the process is alive — hence fencing tokens are still required.

---

## Fencing Tokens

**Q [must]:** What problem do fencing tokens solve?
**A:** They prevent a process that wrongly believes it still holds a lock (after a GC/STW pause or lost lease) from corrupting shared state — the classic distributed-lock failure mode.

**Q [must]:** How does a fencing token work?
**A:** The lock service issues a monotonically increasing token with each lock grant; the protected resource (storage) rejects any write carrying a token lower than the highest it has seen — so a stale lock holder's late writes are refused.

**Q [must]:** Why are fencing tokens necessary even with a "correct" lock service?
**A:** Because the *client* can be paused (GC, page fault, scheduling) past its lease expiry; the lock service may correctly grant the lock to another node, but the resource itself must reject the paused client's writes — locks alone can't enforce mutual exclusion across pauses.

**Q [must]:** What is the critique of Redlock (Redis distributed lock) by Martin Kleppmann?
**A:** Redlock relies on timing assumptions (bounded clock drift and pauses) for safety and lacks fencing tokens, so a GC pause or clock jump can let two clients hold the lock simultaneously — it's unsafe for correctness-critical mutual exclusion.

---

## Gossip & Failure Detection

**Q [curveball]:** What is a gossip (epidemic) protocol and its convergence property?
**A:** Each node periodically exchanges state with random peers; information spreads epidemically, reaching all N nodes in O(log N) rounds with high probability — scalable, robust to failures, but only eventually consistent.

**Q [curveball]:** What is the SWIM failure detector?
**A:** Scalable Weakly-consistent Infection-style Membership (Das et al. 2002): separates failure *detection* (random direct + indirect pings via k proxies) from *dissemination* (gossip), giving constant per-node load and low false positives.

**Q [curveball]:** Why does SWIM use indirect pings (ping-req)?
**A:** To avoid false positives from a single congested link: if a direct ping to a target times out, the node asks k random peers to ping the target — only declaring it suspect if all routes fail.

**Q [curveball]:** What is the "suspicion" mechanism in SWIM?
**A:** A node first marks an unresponsive peer as *suspect* (gossiped), giving it a grace period to refute before being declared *dead* — reduces false-positive evictions from transient slowness.

**Q [curveball]:** What is a φ (phi) accrual failure detector?
**A:** Hayashibara's accrual detector outputs a continuous suspicion level φ (based on the statistical distribution of inter-arrival heartbeat times) rather than a boolean, letting each application choose its own threshold. Used in Cassandra/Akka.

**Q [curveball]:** What property does a φ-accrual detector decouple?
**A:** It decouples *monitoring* (continuously producing a suspicion value) from *interpretation* (the app's threshold) — adapting to changing network conditions instead of a fixed timeout.

**Q [curveball]:** Completeness vs. accuracy in failure detectors (Chandra-Toueg)?
**A:** Completeness: every crashed process is eventually suspected. Accuracy: correct processes are not (wrongly) suspected. You can't have perfect both in async networks; detectors are classified (e.g., ◇P = eventually perfect) by which they relax.

---

## Atomic Commit & Transactions

**Q [must]:** What is Two-Phase Commit (2PC) and its fatal weakness?
**A:** A coordinator runs prepare (vote) then commit/abort across participants. Fatal weakness: it's a *blocking* protocol — if the coordinator crashes after some participants vote-yes, those participants block holding locks until it recovers (no progress).

**Q [must]:** How does Three-Phase Commit (3PC) try to fix 2PC?
**A:** 3PC adds a pre-commit phase to make commit non-blocking under crash-stop with synchronous assumptions — but it's unsafe under network partitions and rarely used in practice.

**Q [must]:** How is 2PC made fault-tolerant in modern systems (e.g., Spanner)?
**A:** By making the coordinator's decision itself a replicated/consensus-backed log entry (Paxos/Raft per participant group), so coordinator failure doesn't block — combining atomic commit *across* groups with consensus *within* each group.

**Q [must]:** Difference between 2PC and Paxos?
**A:** 2PC is an *atomic commit* protocol requiring *unanimity* (one no-vote aborts) and blocks on coordinator failure; Paxos is a *consensus* protocol needing only a *majority* and tolerates minority failures. They solve different problems.

**Q [must]:** What is the Saga pattern?
**A:** A long-lived transaction split into local transactions each with a compensating action; on failure, completed steps are undone via compensations — trades atomicity/isolation for availability in microservices (no distributed locks).

---

## Replication & Broadcast Primitives

**Q [must]:** Define total order (atomic) broadcast.
**A:** A broadcast primitive where all correct nodes deliver the same set of messages in the same order — provably equivalent to consensus (you can build each from the other).

**Q [must]:** Why is "total order broadcast ≡ consensus"?
**A:** Agreeing on the next message to deliver in the total order is exactly an instance of consensus; conversely, a consensus sequence yields a total order — so both share FLP's impossibility and partial-synchrony workaround.

**Q [must]:** Difference between FIFO, causal, and total order broadcast?
**A:** FIFO: messages from the same sender delivered in send order. Causal: respects happens-before across senders (FIFO + causal). Total: all nodes agree on one global order (may or may not respect causality). Total+causal is the strongest common combination.

**Q [must]:** What is state machine replication (SMR)?
**A:** Replicate a deterministic state machine by feeding all replicas the same totally-ordered sequence of commands (via consensus/atomic broadcast) — they stay identical. The foundational pattern behind Raft/Paxos-backed systems.

**Q [must]:** Why must the replicated state machine be deterministic?
**A:** Given identical input order, non-determinism (random numbers, wall-clock reads, map iteration order, thread races) would cause replicas to diverge despite identical command logs.

---

## Delivery Semantics

**Q [must]:** Define at-most-once, at-least-once, and exactly-once delivery.
**A:** At-most-once: messages may be lost but never duplicated. At-least-once: never lost but may be duplicated (retries). Exactly-once: each message effectively processed once — the strongest and hardest.

**Q [must]:** Is true "exactly-once delivery" achievable over an unreliable network?
**A:** Not as raw network delivery (the Two Generals / FLP limits apply). What's achievable is *exactly-once processing/effects* via at-least-once delivery + idempotency or deduplication — "effectively once."

**Q [must]:** How does Kafka achieve "exactly-once semantics" (EOS)?
**A:** Idempotent producers (sequence numbers + producer IDs to dedupe retries) plus transactions (atomic writes across partitions and atomic offset commits) — giving exactly-once *within Kafka's read-process-write*, not arbitrary external side effects.

**Q [must]:** What is idempotency and why is it the practical answer to exactly-once?
**A:** An operation is idempotent if applying it multiple times has the same effect as once (e.g., SET x=5, or keyed upserts). Combined with at-least-once retries it yields effectively-once results without distributed coordination.

**Q [must]:** What is the outbox pattern and what problem does it solve?
**A:** It solves the dual-write problem (update DB + publish event atomically): write the event to an "outbox" table in the same local DB transaction, then a relay/CDC process publishes it — guaranteeing the event is sent iff the transaction committed.

**Q [must]:** What is the dual-write problem?
**A:** When a service must update its database *and* notify another system (queue/cache), a crash between the two writes leaves them inconsistent; you can't make two independent systems' writes atomic without a protocol like outbox/CDC or 2PC.

**Q [must]:** What is the Two Generals Problem and its lesson?
**A:** Two generals must coordinate an attack over an unreliable channel; it's provably impossible to guarantee common knowledge of agreement with lossy messages. Lesson: you can never be certain a message was received — design for uncertainty (acks, idempotency, retries).

---

## Membership, Sharding & Misc

**Q [must]:** What is split-brain and how is it prevented?
**A:** A partition where both sides believe they're the active leader/primary, causing divergent writes. Prevented by majority quorums (a minority can't elect a leader), leases + fencing, and STONITH in HA clusters.

**Q [must]:** What is a lease and how does it differ from a lock?
**A:** A lease is a *time-bounded* lock granted by a server; it auto-expires, so a crashed holder doesn't block others forever. It trades safety-under-clock-assumptions for liveness — hence still needs fencing tokens for correctness.

**Q [must]:** What is the difference between a leader lease and a quorum read for linearizable reads?
**A:** A leader lease lets the leader serve reads locally for the lease duration (fast, but assumes bounded clock drift); a quorum/ReadIndex read confirms leadership via a majority heartbeat each time (safe without clock assumptions, but an extra round trip).

**Q [must]:** What is rebalancing and a key anti-pattern to avoid?
**A:** Moving partitions across nodes as the cluster scales. Anti-pattern: hash-mod-N partitioning, which remaps nearly all keys on resize — use consistent hashing or a fixed large number of partitions assigned to nodes instead.

**Q [must]:** What is the difference between a coordinator-based and leaderless write path?
**A:** Coordinator/leader-based (Raft, primary-replica): all writes funnel through one node for ordering — simpler consistency, leader is a bottleneck/SPOF. Leaderless (Dynamo): any replica accepts writes — higher availability, but requires version reconciliation.

**Q [must]:** What is "tail latency amplification" in quorum/scatter-gather systems?
**A:** A request waiting on R replicas is as slow as the slowest of R responses, so p99 latency compounds with fan-out; mitigated via hedged/speculative requests, tied requests, and `R < N` quorums (Dean & Barroso, "The Tail at Scale").

**Q [must]:** What is a hedged request?
**A:** Send a request to one replica, and if it doesn't respond within (e.g.) the p95 latency, send a duplicate to another replica and take the first response — trims tail latency at modest extra load.

---

## Consistency in Practice / Common Traps

**Q [deep]:** Does using a single leader give you linearizability automatically?
**A:** No — async replication can serve stale reads from followers, and a stale leader (post-partition) can serve stale data; linearizability requires routing reads to confirm currency (leases/ReadIndex) or reading from the leader synchronously.

**Q [deep]:** Common misconception: "Strong consistency and high availability are mutually exclusive always."
**A:** Only *during a network partition* (CAP). With no partition you can have both; even with partitions, the *majority* side of a CP system stays available and consistent — only the minority loses availability.

**Q [deep]:** Why isn't "eventual consistency" the same as "no consistency"?
**A:** Eventual consistency provides a real safety/liveness guarantee (convergence) plus often session guarantees; "no consistency" gives nothing. The label "eventual" understates how much careful conflict handling is involved.

**Q [deep]:** When would you deliberately choose causal consistency over linearizability?
**A:** When you need the strongest model that stays *available under partition* and *low-latency* (linearizability can't), while still avoiding causality anomalies (e.g., a reply appearing before its message) — used in social/collaboration systems.

**Q [deep]:** What is the CALM theorem?
**A:** Consistency As Logical Monotonicity (Hellerstein/Ameloot): a program has a coordination-free, eventually-consistent implementation *if and only if* it is monotonic (logic only adds, never retracts facts) — formalizes when you can skip coordination.

**Q [deep]:** What does CALM tell you about needing coordination?
**A:** You need coordination *only* for non-monotonic operations (those that can change their mind, e.g., negation, aggregation, distinct-counting); monotonic logic (set unions, joins) can run coordination-free and still converge.

**Q [deep]:** Why can't quorum systems with read-repair claim linearizability without extra mechanism?
**A:** Read repair and last-writer-wins can resurrect or reorder values, and concurrent reads during an in-flight write may return old then new and then old again — you need an ABD-style read-repair-write-back on every read (Attiya-Bar-Noy-Dolev) for atomic registers.

**Q [deep]:** What is the ABD algorithm?
**A:** Attiya–Bar-Noy–Dolev: a quorum-based protocol implementing a linearizable (atomic) single-writer/multi-reader register in an async message-passing system; readers write back the highest value they read to ensure subsequent reads don't go backward.

**Q [deep]:** What is the difference between consistency (CAP) and consensus?
**A:** Consistency is a *property* of how reads/writes appear (e.g., linearizability); consensus is a *mechanism/problem* — agreeing on one value — often used to *implement* strong consistency. You can have weak consistency without consensus, and consensus underpins strong consistency.

---

## Rapid Definitions Lightning Round

**Q [must]:** Liveness vs. safety property?
**A:** Safety: "nothing bad ever happens" (violated in finite time, e.g., two leaders). Liveness: "something good eventually happens" (only violated by infinite executions, e.g., termination). FLP is about sacrificing liveness to preserve safety.

**Q [must]:** What is monotonicity of a logical clock and why does it matter for HLC?
**A:** Timestamps never go backward even if the physical clock jumps back (NTP correction); HLC enforces this by bumping the logical component, so causal order is never violated by clock adjustments.

**Q [must]:** What is the "thundering herd" in distributed coordination?
**A:** Many waiters all woken by a single event (e.g., lock release) and stampeding the resource; avoided by having each waiter watch only its immediate predecessor (ZK lock recipe) or randomized backoff.

**Q [must]:** What is anti-entropy vs. read repair?
**A:** Both reconcile replicas. Read repair is *foreground*, triggered by client reads (only touches read keys). Anti-entropy is *background*, proactive, comparing whole ranges via Merkle trees regardless of access.

**Q [must]:** What is a write-ahead log (WAL) and its role in replication?
**A:** An append-only log written before applying changes, giving durability and crash recovery; in replication the WAL is shipped/replicated so followers replay the same operations (basis of SMR and physical/logical replication).

**Q [must]:** What is "monotonic write" consistency?
**A:** Writes by a single client are applied in the order they were issued at every replica — prevents a later write being overwritten by an earlier one arriving out of order.

**Q [must]:** What is the bully algorithm?
**A:** A classic leader-election algorithm where the highest-ID live node wins: a node noticing the leader is down challenges higher-ID nodes; if none respond it declares itself leader — simple but chatty and assumes known IDs/synchrony.

**Q [must]:** What is consistent hashing's "bounded loads" improvement?
**A:** Consistent hashing with bounded loads (Mirrokni et al., used by Vimeo/Google) caps each node's load at a factor of the average, redirecting overflow to the next node — fixing hot-spot imbalance of plain consistent hashing.

**Q [must]:** What is the difference between a "version vector" and a "vector clock"?
**A:** They share the mechanism, but *vector clocks* track causality among *events*, while *version vectors* track causality among *replica states/object versions*; in storage systems you almost always want version vectors (per-replica, not per-event).

**Q [must]:** What is a dotted version vector and why use it?
**A:** A version vector variant (Preguiça et al.) that precisely tracks individual writes ("dots") to avoid false conflicts and unbounded sibling growth in systems with many concurrent clients per key (used in Riak).

**Q [must]:** Why are timeouts fundamentally a "guess" in distributed systems?
**A:** Because of asynchrony, a timeout can't distinguish a crashed node from a slow network/node — too short causes false positives (declaring live nodes dead), too long delays recovery; there is no correct universal value.

**Q [must]:** What is the relationship between the number of failures tolerated and quorum size for crash faults?
**A:** To tolerate f crash failures with majority quorums you need n ≥ 2f + 1 (so a majority of f+1 always survives and any two majorities intersect) — contrast with 3f+1 for Byzantine.

**Q [must]:** What is PBFT and its quorum/round structure?
**A:** Practical Byzantine Fault Tolerance (Castro-Liskov 1999): tolerates f Byzantine faults with n=3f+1 via pre-prepare/prepare/commit phases and 2f+1 quorums; the first practical efficient BFT for the partially-synchronous model.

**Q [must]:** What is the key insight distinguishing "consistency" from "consensus" in interviews?
**A:** Consensus solves *agreement on a single value/order* (a building block); consistency models *describe what clients observe*. Engineers conflate them — name the model (linearizable, causal) and the mechanism (Raft, quorum) separately.

**Q [must]:** What is a "leader lease" violation risk with clock-based reads?
**A:** If the leader's clock runs slow or a new leader's lease overlaps the old one's (due to drift), two leaders may both serve reads — mitigated by making lease duration > max clock error and using monotonic clocks, or by quorum reads instead.

**Q [must]:** What is "happens-before" vs. "wall-clock before"?
**A:** Happens-before is a causal partial order derivable from message flow; wall-clock before is a physical-time total order subject to skew. Two events can be wall-clock-ordered yet causally concurrent, and vice versa — never substitute one for the other.

**Q [must]:** Why does Spanner still need Paxos *and* TrueTime?
**A:** Paxos provides fault-tolerant agreement on the write order *within* each shard; TrueTime provides globally meaningful commit timestamps so transactions *across* shards are externally consistent. They solve orthogonal problems (agreement vs. global time).

**Q [must]:** What is the "stale read" guarantee knob in systems like DynamoDB?
**A:** A per-request choice: "eventually consistent reads" (cheaper, possibly stale, served from any replica) vs. "strongly consistent reads" (routed to the leader/quorum, current) — exposing the L/C tradeoff of PACELC to the developer.

**Q [must]:** Final trap: "We use Raft, so all our reads are linearizable."
**A:** Only if reads go through the leader with a ReadIndex/lease check or through the log; follower reads or unconfirmed-leader reads can be stale. Using a consensus protocol does not by itself make every read path linearizable.
