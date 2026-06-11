# Consensus & Consistency — Mechanism Internals (L6/L7 Deep Reference)

The "go deep into the algorithm internals" layer. This is the level where you stop
saying "Raft elects a leader" and start drawing the log, naming the RPC fields, and
proving why the commit rule is safe. Sources cited inline: Ongaro & Ousterhout
*"In Search of an Understandable Consensus Algorithm (Extended)"* (Raft, 2014);
Lamport *"The Part-Time Parliament"* (1998) and *"Paxos Made Simple"* (2001);
Lamport *"Time, Clocks, and the Ordering of Events"* (1978); Shapiro et al.
*"Conflict-free Replicated Data Types"* (INRIA RR-7687, 2011); Hayashibara et al.
*"The φ Accrual Failure Detector"* (2004); Herlihy & Wing *"Linearizability"* (1990).

---

## Why This Matters In The Room

At L6/L7 the interviewer probes whether you understand *why a protocol is correct*,
not just its API. The discriminating questions are always about the safety edge cases:
"Why can't a newly-elected Raft leader commit entries from a previous term by counting
replicas?" "Two clients both hold a lock — how does the storage layer reject the stale
one?" "Your read went to a leader that was partitioned 5 seconds ago — is it
linearizable?" If you can reconstruct the figure-8 commit hazard, the quorum
intersection argument, or the fencing-token check from first principles, you signal you
can *design* a correct system, not just wire one. Hand-waving here is the single most
common reason strong-on-paper candidates get a "lean hire / no hire" on the deep-dive.

The mental model to carry in: **consensus = agreement on a single growing log of
commands**; **consistency model = the contract on what reads may observe**; safety lives
in the **quorum-intersection invariant** (any two quorums share a node, so committed
facts survive). Everything below is a refinement of those two sentences.

---

## Raft Internals

### Persistent state, log structure, terms

Each server persists (must survive crash, fsync'd before responding to RPCs):
- `currentTerm` — latest term the server has seen (monotonic, starts 0).
- `votedFor` — candidateId voted for in `currentTerm`, or null.
- `log[]` — entries; each entry = `{ term, index, command }`. Index is 1-based.

Volatile on all servers: `commitIndex` (highest index known committed),
`lastApplied` (highest applied to state machine). Volatile on leader, reset on
election: `nextIndex[]` (next index to send each follower), `matchIndex[]` (highest
index known replicated on each follower).

A **term** is a logical clock — a monotonically increasing integer acting as a global
epoch. Each term has at most one leader (election safety). Terms let stale leaders be
detected: any RPC carries `term`; a receiver seeing a higher term steps down to
follower and updates `currentTerm`; a sender seeing a higher term in a reply steps down.

### RequestVote RPC

Args: `term`, `candidateId`, `lastLogIndex`, `lastLogTerm`.
Reply: `term`, `voteGranted`.

Receiver grants the vote iff: (1) `term >= currentTerm`; (2) `votedFor` is null or
already equals `candidateId` (idempotent retries); AND (3) the candidate's log is
**at least as up-to-date** as the receiver's. "Up-to-date" is defined by §5.4.1:
compare `lastLogTerm` first — higher term wins; if equal, longer log (higher
`lastLogIndex`) wins. This is the **election restriction** and is the linchpin of
safety (below).

### AppendEntries RPC

Args: `term`, `leaderId`, `prevLogIndex`, `prevLogTerm`, `entries[]`, `leaderCommit`.
Reply: `term`, `success` (+ optimization fields like `conflictTerm`/`conflictIndex`
for fast backup).

Receiver logic:
1. Reply false if `term < currentTerm` (stale leader).
2. Reply false if log doesn't contain an entry at `prevLogIndex` whose term equals
   `prevLogTerm` — this is the **consistency check**.
3. If an existing entry conflicts with a new one (same index, different term), delete
   it and all that follow. Then append any new entries.
4. If `leaderCommit > commitIndex`, set `commitIndex = min(leaderCommit, index of last new entry)`.

Empty `entries[]` = heartbeat. Followers reset their election timer on any valid
AppendEntries from the current leader.

### Log Matching Property

Two guarantees (§5.3):
- If two logs contain an entry with the **same index and term**, they store the **same
  command**. (Because a leader creates at most one entry per index per term, and entries
  never change position.)
- If two logs contain an entry with the same index and term, the logs are **identical in
  all preceding entries**.

Proof of the second by induction: the AppendEntries consistency check is the inductive
step. When AppendEntries succeeds at `prevLogIndex`, the follower's log matched the
leader's up to `prevLogIndex` (same index+term ⇒ identical prefix). Appending one more
matched entry extends the invariant. So the log is self-healing: a single matching point
implies a matching prefix.

### The Safety Argument: election restriction + commit-only-current-term

**Leader Completeness Property (§5.4):** if a log entry is committed in a given term,
then that entry is present in the logs of all leaders of higher terms.

The election restriction alone is *not* sufficient. Consider why a leader must **not**
commit an entry from a *previous* term merely because it is stored on a majority. This is
the famous **Figure 8** scenario:

```
            S1  S2  S3  S4  S5
(a) term2:  [2]                      S1 leader t2, appends idx2(t2), replicates to S2
(b)         S5 becomes leader t3 (votes from S3,S4 + itself). KEY: the up-to-date
            check compares the candidate against EACH VOTER, not the whole cluster —
            S5's log is at least as up-to-date as S3's and S4's (none have idx2),
            so they grant votes; S1/S2 would refuse, but they aren't needed for
            majority. S5 then appends its own idx2(t3), uncommitted
(c) term4:  S1 leader again, copies idx2(t2) to S3 -> idx2(t2) now on S1,S2,S3 (majority)
            If S1 COMMITS idx2(t2) here based on majority replication...
(d)         S5 (term5, votes from S2,S3,S4 — its idx2(t3) > idx2(t2)) becomes leader and
            OVERWRITES idx2(t2) on everyone. A committed entry was lost. CONTRADICTION.
(e)         BUT if in (c) S1 instead first commits a *current-term* entry idx3(t4) on a
            majority, that entry's higher term blocks S5 from ever winning -> safe.
```

**The fix (§5.4.2):** a leader only counts replicas to advance `commitIndex` for entries
from **its own current term**. Entries from prior terms are committed only *indirectly* —
once a current-term entry above them is committed via the Log Matching Property, the
older entries are committed transitively. So the commit rule is:
`commitIndex = N` is allowed iff `N > commitIndex`, a **majority** of `matchIndex[i] >= N`,
**and** `log[N].term == currentTerm`.

Combined with the election restriction (a candidate needs an up-to-date log to win), this
yields Leader Completeness, and hence **State Machine Safety**: if any server has applied
an entry at index `i`, no other server applies a different entry at `i`.

### Snapshotting / log compaction (§7)

The log grows unboundedly; compaction discards a prefix. Each server independently
snapshots its applied state machine, writing `lastIncludedIndex`, `lastIncludedTerm`, and
the serialized state. The log prefix up to `lastIncludedIndex` is discarded; the snapshot's
metadata replaces it (so the consistency check still works at the boundary). A leader that
has already discarded the next entry a slow follower needs sends the **InstallSnapshot**
RPC instead of AppendEntries (chunked: `term`, `lastIncludedIndex`, `lastIncludedTerm`,
`offset`, `data[]`, `done`). Copy-on-write / fork is used to snapshot without stalling
serving.

### Membership change: joint consensus (§6)

Changing the cluster set naively is unsafe: there's a window where two disjoint majorities
(old config vs new config) could each elect a leader. Raft's solution is **joint
consensus** (C_old,new), a transitional configuration in which:
- Log entries are replicated to servers in **both** configurations.
- A server from **either** config may be leader.
- Agreement (election + commit) requires **separate majorities from both C_old and
  C_new**.

Sequence: leader appends `C_old,new` (takes effect immediately when seen, not when
committed). Once `C_old,new` is committed, no decision can happen without both majorities,
so the configs can't diverge. Then leader appends `C_new`; once committed, the change is
done and servers not in C_new can be retired. (The simpler **single-server change** —
add/remove one node at a time — is what etcd/most production systems actually use, since
any old-majority and new-majority overlap when the set changes by one.)

### Linearizable reads: read-index and lease reads

A naive read at the leader can be stale (leader may have been deposed without knowing).
Two mechanisms:
- **ReadIndex**: leader records current `commitIndex` as `readIndex`, confirms it is still
  leader by exchanging **one round of heartbeats with a majority** (proving no newer leader
  exists), waits until `lastApplied >= readIndex`, then serves the read. No log write
  needed. Safe under clock skew.
- **Lease read**: leader assumes leadership for a `leaseTimeout` shorter than the election
  timeout after a successful heartbeat round; within the lease it serves reads with **no**
  network round-trip. Faster but relies on **bounded clock drift** — a paused/skewed leader
  could serve stale reads. (Also: a leader must commit a **no-op entry** at the start of its
  term to learn its true `commitIndex` before serving any reads.)

---

## Paxos Internals

Single-decree (Synod) Paxos decides **one** value. Three roles (often co-located):
proposers, acceptors, learners. Safety needs only that any **two majorities of acceptors
intersect**.

### Ballot/proposal numbers

Each proposal has a globally unique, totally-ordered number `n` (e.g.,
`(round, serverId)`). Higher `n` = more authoritative. Acceptors track, persistently:
`promisedN` (highest prepare seen), `acceptedN`, `acceptedValue`.

### Phase 1 — Prepare / Promise

Proposer picks `n`, sends **Prepare(n)** to a majority.
An acceptor, on Prepare(n): if `n > promisedN`, set `promisedN = n` and reply
**Promise(n, acceptedN, acceptedValue)** — promising never to accept anything numbered
`< n`, and reporting any value it already accepted. Else ignore/NACK.

### Phase 2 — Accept / Accepted

If the proposer gets Promises from a majority, it must propose: the
**value of the highest-numbered acceptedValue** among the promises (if any acceptor had
already accepted), otherwise its own value. This is the crux — it forces a new proposer
to **adopt any value that might already be chosen**. It sends **Accept(n, value)** to a
majority. An acceptor accepts iff it has not promised a higher `n` (`n >= promisedN`).
Once a majority Accepts, the value is **chosen**; learners are notified.

### Why majority quorums make it safe

The chosen invariant: if value `v` was chosen with proposal `n`, then every proposal
issued with number `> n` also has value `v`. Why? Any later proposal `n' > n` must
complete Phase 1 with some majority Q'. The choosing majority Q and Q' **intersect in at
least one acceptor** (|Q| + |Q'| > N). That acceptor accepted `v` at `n` and — because
acceptors only accept in increasing `n` and report their accepted value in Promises — it
reports `v` (or a value chained from `v`) in its Promise, forcing the proposer to re-propose
`v`. Induction on `n'` closes it. Quorum intersection is the *entire* safety story.

### Multi-Paxos

Running full two-phase Paxos per log slot is two round-trips per command. **Multi-Paxos**
elects a **stable leader** (distinguished proposer) and runs **Phase 1 once** for a range
of slots. Thereafter the leader skips Prepare and only does **Phase 2 (Accept)** per
command — one round-trip. This is structurally identical to Raft's steady-state
(leader → AppendEntries → majority). The difference: classic Multi-Paxos allows **gaps /
out-of-order** acceptance across slots and reconciles later; Raft enforces a **contiguous,
no-gaps log** via the AppendEntries consistency check, which is what makes Raft easier to
reason about.

---

## State-Based & Op-Based CRDTs

### State-based (CvRDT) — join-semilattice

A CvRDT's state set forms a **join-semilattice**: a partial order `≤` with a least-upper-
bound **merge** `⊔` that is **commutative, associative, idempotent**. Replicas ship full
state; merge is the join. Convergence requires only that local updates are **inflations**
(`s ≤ update(s)`) and that the network is **eventually-delivering** (no ordering/exactly-once
needed — duplicates and reordering are absorbed by idempotent+commutative merge). This is
**Strong Eventual Consistency (SEC)**: replicas that received the same set of updates have
the same state, with no conflict resolution.

### Op-based (CmRDT) — commutativity + causal delivery

Replicas broadcast **operations**, not state. Convergence requires concurrent ops to
**commute**, and the delivery layer must provide **reliable causal broadcast** (exactly-once,
causal order). Cheaper on the wire (ship ops, not full state) but demands more from the
network. State-based and op-based are formally equivalent in expressiveness.

### PN-Counter

Two G-Counters (grow-only): `P[]` (increments) and `N[]` (decrements), one slot per
replica. Increment bumps `P[self]`; decrement bumps `N[self]`. Value = `Σ P[i] − Σ N[i]`.
Merge = element-wise `max` on both vectors (that's the join; max is commutative/idempotent).

### OR-Set (Observed-Remove Set) — the tag trick

Naive add/remove sets can't decide concurrent add vs remove. The OR-Set attaches a
**unique tag** (e.g., `(replicaId, uuid)`) to every add. State = set of `(element, tag)`
pairs, plus a tombstone set of removed tags.
- `add(e)`: generate fresh tag `t`, add `(e, t)`.
- `remove(e)`: tombstone **exactly the tags currently observed** for `e` at this replica.
- `lookup(e)`: true iff some tag for `e` exists that is not tombstoned.

Result: a `remove` only cancels the specific adds it *observed*. A **concurrent** `add`
carries a tag the remover never saw, so the element survives — **add wins** over a
concurrent remove. Merge = union of element-tag pairs and union of tombstones. (Optimized
variants like *δ-CRDTs* and *Add-Wins Observed-Remove Sets* avoid unbounded tombstone
growth via version vectors / causal context.)

---

## Vector Clocks & Version Vectors (Worked)

A **vector clock** is a map `node → counter`. Rules: on a local event, a node increments
its own entry; on send, it attaches its vector; on receive, it takes element-wise `max`
then increments its own entry. Partial order:
`V ≤ W` iff `∀i: V[i] ≤ W[i]`; `V < W` if `≤` and `≠`; **concurrent (`V ∥ W`)** if neither
`≤` the other.

Worked example (nodes A,B,C):
```
A: a1 [A1,B0,C0]  -- local
A: a2 [A2,B0,C0]  -- local
A --msg--> B
B recv:    [A2,B1,C0]   (max then ++B)
B: b1 ->   [A2,B2,C0]
C: c1 [A0,B0,C1]        -- independent, concurrent with everything on A/B so far
Compare [A2,B2,C0] vs [A0,B0,C1]: A2>A0 but C0<C1 -> neither dominates -> CONCURRENT (conflict)
```

**Version vectors** are the same mechanism applied to *object versions* for conflict
detection (Dynamo-style): each replica tracks a vector per key. On read, if two versions are
concurrent (`∥`), Dynamo returns **both as siblings** and the application (or an LWW/CRDT
policy) reconciles. If `V < W`, `W` supersedes `V`. **Dotted version vectors (DVV)** fix the
sibling-explosion / false-concurrency problem of plain version vectors under many concurrent
clients on one key. Vector clocks cost O(N) per stamp; production systems prune dormant
entries with timestamps.

---

## Linearizability Checking Intuition

**Linearizability** (Herlihy & Wing 1990): each operation appears to take effect
**atomically at some instant between its invocation and response**, and that order is
consistent with **real-time** (if op A returns before op B is invoked, A precedes B in the
linearization). It is a **local** (composable) and **non-blocking** property. Contrast:
**sequential consistency** drops the real-time constraint (only per-process order +ome total
order); **serializability** is about multi-object transactions, not single ops.

Checking intuition: given a concurrent history of invocations/responses, find a **total
order (a "linearization point" per op)** such that (1) it respects the real-time precedence
of non-overlapping ops, and (2) it is a legal sequential execution of the object's spec
(e.g., a register read returns the most recent write). Overlapping ops may be ordered either
way. The decision problem is **NP-complete in general** (Gibbons & Korach). Practical
checkers (Jepsen's **Knossos/Elle**) search the space with pruning: Knossos does a
linearization search with memoized partial states; **Elle** infers per-key version order
from values and checks the **transaction dependency graph for cycles** (a cycle = a
consistency anomaly), which scales far better. The interview takeaway: linearizability is
*falsified by exhibiting a read that returns a value impossible under any valid ordering* —
e.g., a read that sees an older value after a concurrent client already read a newer one.

---

## The Quorum & Timing Math

**Quorum intersection.** With `N` replicas, a write quorum `W` and read quorum `R`
guarantee read-your-writes / strong consistency iff:
- `W + R > N`  (every read quorum intersects every write quorum), AND
- `W > N/2`    (every two writes intersect — prevents split-brain / divergent writes).

Common choices: `N=3 → W=R=2` (tolerates 1 failure); `N=5 → W=R=3` (tolerates 2). A
**majority quorum** `⌊N/2⌋+1` satisfies both. Consensus protocols (Raft/Paxos) use the
majority quorum precisely so any two leaders' supporting sets overlap.

**Fault tolerance.** Crash-tolerant consensus tolerates `f` failures with `N = 2f+1`
(majority survives). **Byzantine** consensus (PBFT) needs `N = 3f+1` — quorums of size
`2f+1` so that two quorums intersect in `f+1`, guaranteeing ≥1 honest node in the overlap.

**Flexible Paxos (FPaxos).** Phase-1 quorum `Q1` and phase-2 quorum `Q2` need only satisfy
`Q1 + Q2 > N` (they need not both be majorities). Lets you shrink the steady-state accept
quorum at the cost of larger recovery quorums.

**φ-accrual failure detector.** Instead of a boolean up/down, it outputs a continuous
suspicion level `φ`. Maintain a sliding window of recent inter-arrival times of heartbeats;
fit a distribution (commonly normal/exponential) with mean `μ`, std `σ`. For time `t_now`
since the last heartbeat:
```
φ(t_now) = −log10( P_later(t_now − t_last) )
```
where `P_later(d) = 1 − F(d)` is the probability a heartbeat arrives *later* than delay `d`
under the fitted CDF `F`. As silence grows, `P_later → 0`, so `φ → ∞`. The application
chooses a threshold `Φ` (e.g., φ=8 ≈ 10⁻⁸ chance of false positive) to convert to a binary
decision — decoupling detection *speed* from *accuracy* and adapting to network jitter.
Used in Akka, Cassandra.

**Lease vs pause timing.** A lease of length `L` granted at local time `t` is only safe if
the holder stops trusting it by `t+L−ε` accounting for **clock drift** and **GC/VM
pauses**. The classic hazard: leader gets a lease, then suffers a **long GC pause >L**; the
lease expires, a new leader is elected, but the paused leader **wakes up still believing it
holds the lease** and serves a stale read or write. Lease safety therefore requires either
bounded pause/drift assumptions or a fencing mechanism downstream.

**Fencing tokens.** The robust fix (independent of timing assumptions): the lock/lease
service issues a **monotonically increasing token** with each grant. Every write to the
protected resource carries its token; the **storage layer rejects any write whose token is
less than the highest it has already seen**. So even if a paused old leader (token 33) wakes
and writes after a new leader (token 34) has acted, storage rejects 33. This turns a
timing-dependent correctness problem into a monotonicity check at the resource — the
canonical L7 answer to "how do you make distributed locking actually safe?"

---

## The Internals Questions That Separate L7

**Q1. Why does Raft forbid committing prior-term entries by replica count?**
Because of Figure 8: an old-term entry can sit on a majority yet still be overwritten by a
future leader whose log is "more up-to-date" via a higher-term entry at the same index.
Counting replicas would let you call it committed, then lose it. Raft commits prior-term
entries only **indirectly**, once a **current-term** entry above them reaches a majority;
that current-term entry's high term blocks any contender from winning and overwriting.

**Q2. Election restriction guarantees a leader has all committed entries — sketch it.**
A committed entry lived on a **majority**. A candidate needs votes from a **majority**. The
two majorities intersect in ≥1 voter that holds the committed entry. The vote is granted
only if the candidate's log is at least as up-to-date (`lastLogTerm`, then length). A
candidate missing the committed entry would lose to that voter's comparison, so it cannot
assemble a majority. Hence any winner has every committed entry. (This is the engine of
Leader Completeness.)

**Q3. Raft vs Multi-Paxos — what is genuinely different vs cosmetic?**
Cosmetic: both use a stable leader + majority + term/ballot epochs; steady state is one
round-trip. Genuinely different: (a) Raft logs are **gapless and contiguous** (consistency
check), classic Multi-Paxos allows **gaps and out-of-order** slots; (b) Raft folds leader
election and log-catchup into one mechanism (up-to-date vote check + AppendEntries backtrack),
Paxos separates them; (c) Raft's commit rule is restricted to current term — Paxos has no
such notion because each slot is its own instance.

**Q4. How do you serve a *linearizable* read without writing to the log?**
ReadIndex: capture `commitIndex` as `readIndex`, run **one heartbeat round to a majority** to
confirm still-leader (no newer leader exists), wait `lastApplied ≥ readIndex`, then read.
Lease reads skip the heartbeat but **assume bounded clock drift** and are unsafe under
pauses. And the leader must first commit a **no-op** on taking office to learn its real
commit index.

**Q5. Why is single-server membership change safe without joint consensus?**
When the cluster changes by exactly one server, **any majority of the old config and any
majority of the new config overlap** in at least one server (the sizes differ by one, so
their majorities can't be disjoint). That shared server prevents two simultaneous leaders.
Adding/removing more than one at a time breaks this, which is why multi-step changes need
joint consensus (C_old,new requires *both* majorities during the transition).

**Q6. Two clients each think they hold the lock. Walk the bytes that prevent corruption.**
Fencing tokens. The lease service hands out monotonically increasing tokens (client A: 33,
client B after re-grant: 34). Both clients send writes to storage carrying their token.
Storage persists the highest token seen; once it accepts B's token 34, A's later write with
33 is **rejected** (`33 < 34`). Correctness no longer depends on clocks, lease length, or
pause bounds — purely a monotonicity check at the resource.

**Q7. Why N=3f+1 for Byzantine but N=2f+1 for crash faults?**
Crash: a quorum is a majority `f+1` of `2f+1`; two majorities overlap, the overlap is honest
because nobody lies. Byzantine: up to `f` nodes lie. You need quorums of `2f+1` out of
`3f+1` so any two quorums intersect in `2f+1 − (N − (2f+1)) = f+1` nodes, guaranteeing at
least **one honest node** in every intersection — required to carry truth between rounds and
to outvote the `f` liars.

**Q8. Vector clocks return concurrent siblings — what does the system do, and what's the
trap?**
Concurrent (`V ∥ W`) means a genuine conflict; the store (Dynamo) returns both siblings for
application reconciliation (or applies LWW/CRDT merge). The trap is **sibling explosion**:
plain version vectors create false concurrency under many clients writing one key, blowing up
sibling count. **Dotted version vectors** fix this by tagging each write with a unique "dot",
precisely capturing causality so superseded versions are pruned.

**Q9. State-based vs op-based CRDT — what does each demand from the network?**
State-based (CvRDT): merge is a join (commutative/associative/idempotent), so the network may
**reorder, duplicate, and arbitrarily delay** — only eventual delivery is needed; cost is
shipping full state. Op-based (CmRDT): needs **reliable, exactly-once, causal broadcast** and
that concurrent ops commute; cheaper on the wire. Both achieve Strong Eventual Consistency.

**Q10. Why isn't a leader's local read automatically linearizable, and how is that subtle?**
A leader can be deposed by a partition and **not yet know it** (it hasn't received the new
leader's higher-term message). Reading its local state then can return a value already
superseded by the new leader — violating real-time ordering. ReadIndex's majority heartbeat
is what *proves* no newer leader has formed before answering; without it, "read from the
leader" is only sequentially, not linearizably, consistent.

---

## Memorize-Cold Internals Cheat Sheet

- **Raft persistent state:** `currentTerm`, `votedFor`, `log[]`. Leader volatile:
  `nextIndex[]`, `matchIndex[]`.
- **RequestVote grant rule:** higher/equal term + not yet voted + candidate log
  up-to-date (`lastLogTerm`, then length).
- **AppendEntries consistency check:** reject unless `log[prevLogIndex].term == prevLogTerm`;
  on conflict, truncate and append.
- **Raft commit rule:** advance `commitIndex` to N iff majority `matchIndex ≥ N` **and**
  `log[N].term == currentTerm`. (Figure-8 safety.)
- **Log Matching:** same (index,term) ⇒ same command ⇒ identical prefix.
- **Membership:** joint consensus C_old,new needs majorities of *both*; single-node change
  is safe because majorities overlap.
- **Linearizable read:** ReadIndex (majority heartbeat) or lease (needs bounded drift);
  no-op on term start.
- **Snapshot:** `lastIncludedIndex/Term` + state; InstallSnapshot for lagging followers.
- **Paxos phases:** Prepare(n)/Promise(n, acceptedN, acceptedVal) → Accept(n, v)/Accepted;
  proposer must re-propose highest acceptedVal seen.
- **Multi-Paxos:** Phase 1 once per leadership; Phase 2 per command.
- **Quorum:** `W+R>N` and `W>N/2`. Consensus = majority `⌊N/2⌋+1`. Crash `N=2f+1`,
  Byzantine `N=3f+1`.
- **Vector clock:** local ++, send attaches, recv = elementwise max then ++self;
  `∥` (neither ≤) = conflict.
- **CRDT:** CvRDT = join-semilattice merge (commutative/associative/idempotent);
  CmRDT = commuting ops + causal broadcast. OR-Set = unique add-tags, remove cancels only
  observed tags ⇒ add-wins. PN-Counter = two G-Counters, merge by max.
- **Fencing token:** monotonic token per grant; storage rejects `token < max_seen`. Beats
  lease+GC-pause races.
- **φ-accrual:** `φ = −log10(P_later(now − last_hb))`; threshold Φ tunes false-positive rate.
- **Linearizability:** atomic effect within [invoke, response], consistent with real-time;
  local + non-blocking; general checking is NP-complete (Knossos/Elle).

**Papers to name-drop precisely:** Raft (Ongaro & Ousterhout 2014, esp. §5.3 Log Matching,
§5.4 safety, §6 membership, §7 snapshots); Paxos (Lamport 1998/2001); Vector clocks (Lamport
1978; Fidge/Mattern 1988); CRDTs (Shapiro et al. 2011); φ-accrual (Hayashibara 2004);
Linearizability (Herlihy & Wing 1990); Dynamo (DeCandia et al. 2007) for version-vector
siblings; FLP impossibility (Fischer, Lynch, Paterson 1985) for "no deterministic async
consensus with even one crash" — which is *why* all the above rely on timeouts/randomization
for liveness while keeping safety unconditional.
