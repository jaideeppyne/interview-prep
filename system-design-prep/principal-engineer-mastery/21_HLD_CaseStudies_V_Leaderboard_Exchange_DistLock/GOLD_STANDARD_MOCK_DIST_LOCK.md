# Gold-Standard Mock Interview — Distributed Locks (ZooKeeper/etcd) (L6/L7)

> **Focus:** Fencing tokens, Redlock critique.

---

**Interviewer:** Design distributed mutual exclusion for a microservices fleet — inventory decrement, leader election, cron singleton. Compare Redis Redlock vs ZooKeeper/etcd. I want fencing tokens and an honest Redlock critique.

**Candidate:** I'll recommend **ZooKeeper/etcd ephemeral sequential nodes** for correctness-critical locks, explain **fencing tokens** as the missing piece in naive TTL locks, and critique **Redlock** precisely — not "Redis bad" but *which failure modes remain*.

**Use cases:**
1. **Inventory lock** — one buyer wins last item; must not oversell under partition.
2. **Leader election** — one scheduler instance active.
3. **Short critical sections** — <10s, no long-held locks.

**Interviewer:** ZooKeeper/etcd approach.

**Candidate:**

**Lock acquisition (etcd v3):**
```
1. CREATE lock_key with TTL lease (e.g. 10s)
   If key exists → watch and retry
2. OR: ephemeral sequential znode pattern:
   /locks/inventory/seq0000000421  (ephemeral + sequential)
3. Acquire = lowest sequence among ephemeral children
4. Hold lock while session alive + heartbeat renews lease
5. Release = DELETE znode or let session expire on crash
```

**etcd transaction (modern):**
```go
txn := client.Txn(ctx)
txn.If(clientv3.Compare(clientv3.CreateRevision(lockKey), "=", 0)).
    Then(clientv3.OpPut(lockKey, holderID, clientv3.WithLease(leaseID))).
    Else(clientv3.OpGet(lockKey))
resp, _ := txn.Commit()
```

**Why it works:**
- **CP system** — quorum commit before ack; no split-brain on lock grant under partition minority.
- **Fencing via revision / create_revision** — monotonic cluster-wide.

**Fencing token:**

When lock granted, return **`fencing_token = create_revision`** (or ZK sequence number). **Downstream storage must reject writes with stale token:**

```sql
-- Monotonic fence rejects *stale* holders (fence < current).
-- Per-write token table allows idempotent retry by the *same* holder
-- (re-submitting write_id W1 when fence is already 5 must succeed, not fail).
UPDATE inventory SET qty = qty - 1, fence = :new_fence
 WHERE sku = :sku AND qty > 0
   AND (fence < :new_fence
        OR EXISTS (SELECT 1 FROM applied_writes
                   WHERE sku = :sku AND fence = :new_fence AND write_id = :write_id));

INSERT INTO applied_writes (sku, fence, write_id)
 VALUES (:sku, :new_fence, :write_id)
 ON CONFLICT (sku, fence, write_id) DO NOTHING;
```

Or object store:
```
if (stored_fence > request.fence) REJECT;           // stale lock holder
if (stored_fence == request.fence && !isNewWriteId(request.write_id)) {
    if (alreadyApplied(request.write_id)) return OK; // idempotent retry
    REJECT;                                         // same fence, different op — shouldn't happen
}
apply mutation; stored_fence = request.fence; record write_id;
```

**Scenario without fencing (THE BUG):**
1. Client A acquires lock, fence=5, starts slow GC pause.
2. Lock lease expires; Client B acquires, fence=6, decrements inventory to 0, releases.
3. Client A wakes, still *thinks* it holds lock, decrements → **oversell**.

**Fencing token:** A's write carries fence=5; storage has fence=6 → **rejected**. Oversell prevented even though A believed it held the lock.

**Rule:** **Lock without fencing downstream is incomplete.** TTL locks always risk delayed process; fencing is the fix.

**Interviewer:** Redlock — Salvatore's algorithm. Five Redis nodes, quorum. What's wrong with it?

**Candidate:** I'll be precise — Redlock improves on single-node Redis lock but **does not provide the same guarantees as etcd** under certain real failures, and **does not include fencing by default**.

**Redlock algorithm (summary):**
1. Get timestamp T1.
2. Try `SET key NX PX ttl` on **N independent** Redis masters (typically 5), with same value (UUID).
3. Quorum Q = N/2+1 successes within validity window.
4. Lock acquired if quorum AND `(T1 + validity - now) > 0`.
5. Release with Lua compare-and-del on value.

**Critique points (Martin Kleppmann debate + practice):**

**1) Not a CP lock service.** Redis is **AP** — with 5 nodes, any two quorums of 3 **must intersect**, so "disjoint majorities" is impossible. The real failure is **timing**: a client believes it holds the lock after a GC pause or clock drift while the TTL has already expired and another client acquired. Redlock's validity window assumes **bounded process pause** and roughly synchronized clocks — fragile under stop-the-world GC.

**2) No native fencing token tied to durable consensus.** The random UUID identifies the holder but **storage doesn't monotonically reject stale holders** unless you **build fencing yourself** — e.g., incrementing token in a strongly-consistent store anyway, at which point use that store for the lock.

**3) `DEL` on expiry race:** holder slow, key expires, B acquires, A finishes and `DEL` via Lua — Lua checks value, OK. But A's **business write** may still happen without storage-side fence — same oversell bug.

**4) Operational fiction of "independent nodes."** Shared network, shared power — correlated failure invalidates independence assumption.

**5) When Redlock is acceptable:**
- **Best-effort coordination** — cache refresh, non-critical dedup.
- **Idempotent side effects** already — lock is optimization not safety.
- **Short TTL + fencing downstream** you add manually via central token service.

**When NOT acceptable:**
- **Inventory / money / leader election affecting exactly-once dispatch** — use etcd/ZK or DB `FOR UPDATE`.

**Interviewer:** Compare side by side for inventory decrement.

**Candidate:**

| Aspect | etcd/ZK | Redlock |
|---|---|---|
| Consensus | Quorum on lock record (CP) | Independent AP nodes + TTL |
| Fencing | `create_revision` natural | Manual; not built-in |
| Delayed process | fence rejects stale write | **oversell risk** without fence |
| Latency | ~5–15ms | ~2–5ms single round |
| Ops complexity | ZK ensemble | Redis cluster many masters |

**My design for inventory:**
```
Acquire: etcd lock + fencing_token
Decrement: SQL with fence check (shown above)
Release: etcd delete on success; on failure still release
```

**Leader election:** etcd `election` API or ZK `/election` sequential ephemeral — **same fencing** — followers ignore scheduler with stale epoch.

**Interviewer:** Redis enthusiasts — "we use Redlock fine." Response?

**Candidate:** "Show me your **storage-side fence** or **idempotent exactly-once effect** layer. If inventory row rejects `fence < current`, Redlock is a **performance lock**, not your correctness root — and that's fine if acknowledged. If the lock *is* the correctness root, Redlock alone is a known gap under pause+partition."

**Interviewer:** Lock granularity — per SKU vs global.

**Candidate:** **`lock:inventory:{sku}`** — parallel checkouts different SKUs. Hot SKU serializes — correct. **Don't** global lock store.

**Watchdog:** extend lease in background thread only while work progresses; if thread dies, stop extend — expire in 10s.

**Interviewer:** ZooKeeper sequential ephemeral pattern — walk through two contenders.

**Candidate:**

```
Client A creates /locks/inv/seq0000000042  (ephemeral)
Client B creates /locks/inv/seq0000000043  (ephemeral)

Children: [seq0000000042, seq0000000043]
A holds lock (lowest seq)

B watches predecessor seq0000000042
A releases (delete or session die) → B notified → B acquires
```

**Fairness:** FIFO by sequence — no starvation. **Ephemeral:** process death → znode vanishes → lock released without explicit unlock (crash safety).

**Interviewer:** etcd lease renewal — what if renew RPC stalls 15s, lease TTL 10s?

**Candidate:** Lock lost; another client may acquire. **Your code must handle `ErrLeaseNotFound` on renew** — stop all fenced writes immediately. Pattern:

```go
go func() {
    ch, _ := client.KeepAlive(ctx, leaseID)
    for range ch { /* tick */ }
    onLeaseLost()  // cancel context, abort in-flight work
}()
```

**Never assume lock held after failed renew** — even if local mutex says you own it.

**Interviewer:** Read-write lock variant — many readers, one writer on config blob.

**Candidate:** ZK: **shared lock** (`/rwlock/read-0001` many, `/rwlock/write` one). Writer waits for all readers gone. etcd: fewer native primitives — use **revision-based optimistic read** (read fence = current revision) + exclusive write lock for mutations. For **read-heavy config**, skip locks — use **immutable versioned blobs** + atomic pointer swap; readers never block.

**Interviewer:** DB `SELECT FOR UPDATE` vs etcd — when is DB enough?

**Candidate:** **Single Postgres primary**, low QPS, transactional inventory in same DB:

```sql
BEGIN;
SELECT qty FROM inventory WHERE sku = ? FOR UPDATE;
UPDATE inventory SET qty = qty - 1 WHERE sku = ? AND qty > 0;
COMMIT;
```

**Simpler than distributed lock** — row lock *is* the mutex. Use etcd when: lock spans **multiple stores**, **multiple services**, or **leader election** where DB row is awkward. **Don't reach for ZK if you're already in one ACID transaction.**

**Interviewer:** Implement fencing in a document store (Mongo).

**Candidate:**

```javascript
// Reject strictly stale tokens; allow idempotent retry via write_id ledger.
db.inventory.updateOne(
  { sku: "ABC", $or: [
      { fence: { $lt: fencingToken } },
      { fence: fencingToken, _pendingWrite: writeId }  // same holder retry
    ]},
  { $inc: { qty: -1 }, $set: { fence: fencingToken } }
)
db.applied_writes.updateOne(
  { sku: "ABC", fence: fencingToken, writeId },
  { $setOnInsert: { appliedAt: new Date() } },
  { upsert: true }
)
// matchedCount === 0 → stale fence or duplicate different-op at same token, reject
```

Same invariant: **monotonic fence on the protected document.**

**Interviewer:** Redlock extension — add fencing via a "token service."

**Candidate:** Compromise pattern:
1. Redlock acquire → get UUID.
2. Call **strongly-consistent token service** (etcd/Spanner): `INCR global_fence` → return 847293.
3. Business write carries 847293.
4. Storage rejects lower fences.

**Honest assessment:** step 2's etcd is doing the real safety work; Redlock becomes **optimization to reduce token service load** — rarely worth the complexity. If you have etcd for tokens, **use etcd for the lock too**.

**Interviewer:** Session lock vs lease lock — clarify.

**Candidate:**
- **Session lock (ZK ephemeral):** tied to TCP session; dies on disconnect — great for **process-bound** work.
- **Lease lock (etcd TTL):** survives brief network blip if renew resumes — better for **long jobs** with watchdog. Pick based on **max pause tolerance** vs **crash detection speed**.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **etcd/ZK for correctness locks** — CP grant. *Trade-off:* latency, ensemble ops.

2. **Fencing tokens mandatory at storage** — lock is advisory; storage is authoritative. *Trade-off:* every service must implement fence check.

3. **Redlock = faster, weaker** — OK with idempotency + fencing elsewhere; not alone for money/inventory.

4. **Per-resource lock granularity** — throughput. *Trade-off:* many keys in etcd.

5. **Lease + watchdog** — crash safety. *Trade-off:* clock/pause sensitivity without fence.

**One-liner:** A distributed lock is only an optimization unless the resource you're protecting understands monotonic fencing tokens — Redlock skips that lesson; etcd gives you the token for free via revision.

**Interviewer:** Strong. Thanks.

**Candidate:** Thank you — the Kleppmann point isn't "never Redis"; it's "locks expire, processes don't, so storage must fence."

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
