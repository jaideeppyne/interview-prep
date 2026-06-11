# CLASS 20 — HLD Case Studies IV: Collaborative Editing, Distributed Job Scheduler & Object Storage

> **Format:** ~4-hour deep dive. Three marquee systems, each driven by ONE *signature problem* where 60% of the interview signal lives. Skeleton per system: Requirements → Estimation → API → Data model → High-level diagram → **Signature deep dive** → Bottlenecks/failure → Trade-off recap.
> **Altitude:** L6/L7. The grader is not checking whether you can draw boxes; they are checking whether you can reason about *correctness under concurrency/failure*, quantify durability, and articulate *why* incumbents (Google Docs, GFS, Quartz) made the choices they did — and where you'd diverge in 2026.

---

## PART 0 — How to run a case-study interview at Principal level (10 min framing)

- **Drive the problem, not the checklist.** State the signature problem out loud in the first 3 minutes: "The hard part of Docs is concurrent edits converging; everything else is plumbing." This signals you know where the points are.
- **Quantify before you architect.** A number ("11 nines = 1 object lost per 10^7 over 10^7 years") earns more than a diagram.
- **Name real systems.** OT vs CRDT, GFS master vs HDFS NameNode HA, Quartz misfire policies. Specificity is the L7 tell.
- **Always close the loop on failure.** "What happens when the leader dies mid-fire?" is asked in every scheduler interview. Have the answer ready.

---
---

# SYSTEM 1 — COLLABORATIVE EDITING (Google Docs)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK.md`](GOLD_STANDARD_MOCK.md)

## 1.1 Requirements

**Functional**
- Multiple users edit the same document simultaneously; all converge to identical state.
- Real-time: remote keystrokes visible in <200 ms p95.
- Presence: live cursors, selections, participant list.
- Offline edit → reconnect → merge without data loss.
- Revision history / undo (per-user undo, not global).
- Access control (view/comment/edit), comments, suggestions.

**Non-functional**
- **Convergence (strong eventual consistency):** any two replicas that received the same set of ops are byte-identical.
- **Intention preservation:** the *effect* a user intended is preserved after concurrent transforms (the subtle part — convergence alone is not enough).
- Availability > strict consistency; edits never block on a global lock.
- Low tail latency; documents up to ~millions of characters.

**Explicitly out of scope to say aloud:** binary/rich-media merge, pixel-perfect rendering. Keep the model as a sequence of characters/elements.

## 1.2 Estimation

- 50M DAU, avg 3 docs/day open, 30 min/session → ~30M concurrent connections peak.
- Active keystroke rate per editor ~2 ops/s while typing; assume 5% actively typing at once → 30M × 0.05 × 2 = **3M ops/s** at the relay tier.
- Op size ~100 B on wire (op + metadata) → 300 MB/s ingress, fanned out to avg 2 collaborators → ~600 MB/s egress. Modest; the cost is **connections + CPU for transform**, not bandwidth.
- Storage: 2B docs × avg 50 KB snapshot + oplog. Oplog dominates active docs; compact to snapshots aggressively.
- **Connection memory:** 30M WS conns × ~10 KB state = 300 GB RAM across the edge fleet → ~3K edge servers at 10K conns each (realistic; pick a box that holds 50–100K conns to cut count).

## 1.3 API

```
WS  /doc/{id}/connect          -> opens session, returns {revision, snapshot, siteId}
WS  ->  submitOp {docId, baseRev, op, clientSeq}
WS  <-  ack {clientSeq, serverRev}
WS  <-  broadcast {op, serverRev, originSiteId}   // transformed for receiver
WS  <-  presence {siteId, cursorRange, name, color}
HTTP GET  /doc/{id}/snapshot?rev=N
HTTP GET  /doc/{id}/history
```
- `baseRev` = revision the client believed it was editing against. The server transforms the op against everything committed since `baseRev`. This single field is the heart of the OT protocol — call it out.

## 1.4 Data model

- **Document** = ordered sequence of elements (chars + style runs + embedded objects).
- **Operation** (OT): `retain(n) | insert(s) | delete(n)` — a *delta* that walks the document. Quill/ShareDB use exactly this "Delta" form.
- **Revision log:** append-only `(rev, transformedOp, siteId, timestamp)`. Source of truth for replay + history.
- **Snapshots:** materialized doc state every K revisions (e.g., every 100 or every 30 s) so a joiner doesn't replay the whole log.
- **Persistence stores:** metadata in a SQL/Spanner-like store; oplog + snapshots in a log store / blob store.

## 1.5 High-level architecture

```
   Client A                          Client B
   [editor + local OT engine]        [editor + local OT engine]
        |  WS (op, baseRev)               |  WS
        v                                 v
   +----------------------------------------------+
   |        Edge / WebSocket gateway              |  (sticky by docId)
   +----------------------------------------------+
                       |
              route by docId (consistent hash)
                       v
        +-------------------------------+
        |  Document Server (SEQUENCER)  |  single owner per active doc
        |  - holds in-mem doc state     |
        |  - serializes ops -> rev N    |
        |  - transforms vs concurrent   |
        +-------------------------------+
            |              |          \
        append oplog   snapshot     broadcast (transformed)
            v              v             to all sessions
     [Durable Oplog]  [Blob Snapshots]
     (Spanner/Bigtable/Kafka)
```

**Key architectural decision: the server is a SEQUENCER, not just a relay.** Each active document is owned by exactly one server process (routed by `docId` via consistent hashing + a lease). That server imposes a **total order** on operations. This collapses the hard N-replica OT problem into a star topology: every client only ever transforms against the *single authoritative server stream*, never against arbitrary peers. This is the trick that made Google Wave/Docs tractable.

## 1.6 SIGNATURE PROBLEM — Concurrent real-time edits converging correctly

### The core failure if you do nothing
Two users at the same `baseRev`:
- A: `insert("X")` at pos 2
- B: `delete(1)` at pos 2

Apply naively in different orders on different replicas → divergent documents AND wrong intent. We need a principled way to reconcile. Two families: **OT** and **CRDT**.

### 1.6.1 Operational Transformation (OT)

**Idea:** when op `b` arrives but was generated concurrently with op `a` that you've already applied, *transform* `b` against `a` to get `b'` that achieves B's intention in the new context.

The transform function `T(a, b) -> (a', b')` must satisfy the **TP1 (convergence) property**:
```
apply(apply(S, a), b') == apply(apply(S, b), a')
```
i.e., a-then-b' and b-then-a' reach the same state. Example for inserts at positions:
```
a = insert(posA, sA),  b = insert(posB, sB)
if posA < posB:  b' = insert(posB + len(sA), sB)   // shift B right
if posA > posB:  b' = insert(posB, sB), a' = insert(posA + len(sB), sA)
if posA == posB: break the tie by siteId (total order) -> deterministic
```
- **Insert vs delete, delete vs delete** each need their own transform case; deletes that overlap must clip ranges. Getting all 9 op-pair cases right is the hard, bug-prone core.
- **TP2 property** is required only when you transform along *different paths* (true peer-to-peer / no central order). TP2 is notoriously hard to satisfy — many OT systems are subtly broken under TP2. **Google Docs sidesteps TP2 entirely by using a central sequencer**, so it only ever needs TP1. *Say this in the interview — it's the #1 Principal-level signal here.*

**Client–server OT flow (Jupiter / Google Wave model):**
1. Client sends one op, holds it as "outstanding," and **buffers** subsequent local ops.
2. Client cannot send op #2 until the server acks op #1 (one outstanding op at a time → bounded transform state).
3. Server transforms the incoming op against any ops committed since the client's `baseRev`, assigns rev N, appends to oplog, broadcasts the transformed op.
4. Client transforms inbound server ops against its outstanding+buffered ops before applying locally.

This **Jupiter algorithm** keeps the transform context to a single dimension (client vs server) instead of N×N peers.

**Intention preservation vs convergence:** convergence = same final bytes. Intention preservation = the *operation does what the user meant* (e.g., "bold this word" still bolds *that* word even after others edited around it). A scheme can converge yet violate intention (e.g., both edits land but on the wrong text). OT transform functions are designed around intention, not just convergence — this distinction is a classic L7 probe.

### 1.6.2 CRDTs (Conflict-free Replicated Data Types)

**Idea:** redesign the data structure so concurrent operations *commute by construction* — no transform, no central order required. For text we need a **sequence CRDT**.

- **Logoot / LSEQ:** each character gets a dense, totally-ordered **position identifier** drawn from a tree of fractional positions (think "between 0.3 and 0.4 insert 0.35"). Inserts pick an ID strictly between neighbors; concurrent inserts at the same gap are ordered by appended `siteId`. IDs are globally unique and immutable → insertion order is decided by the IDs, not arrival order → commutative.
  - Pitfall: position IDs can grow unbounded under adversarial interleaving (the "identifier bloat" problem); LSEQ mitigates with an allocation strategy that alternates boundary direction.
- **RGA (Replicated Growable Array):** each element has a unique ID and a reference to the element it was inserted *after*. It's a linked structure resolved by `(timestamp, siteId)`. Used by Automerge-style systems.
- **Tombstones:** deletes can't physically remove an element (a concurrent insert may reference it). Mark deleted with a tombstone; the element ID lives on. → memory grows with edit history. **Garbage collection of tombstones** requires knowing all replicas have seen the delete (causal stability / version vectors) — the hard operational cost of CRDTs.

**Why Google Docs uses OT and many newer apps (Figma, Notion-ish, Apple Notes, Riak, Automerge, Yjs) use CRDTs:**

| Dimension | OT (Google Docs, ShareDB) | CRDT (Yjs, Automerge, RGA/Logoot) |
|---|---|---|
| Central server | Required (sequencer) for tractable TP1-only | Optional; true P2P / offline-first works |
| Algorithm complexity | Transform functions; TP2 brutal | Data-structure design; no transform |
| Metadata overhead | Tiny (op = delta) | Per-char IDs + tombstones (heavier) |
| Offline / long divergence | Awkward (rebasing long op chains) | Natural strength |
| Memory growth | Bounded (oplog compaction) | Tombstones grow; GC needed |
| Maturity when chosen | OT predates practical CRDT text (Docs ~2006) | CRDT text matured ~2016+ (RGA/Yjs) |

> **Principal-level signal #1:** "Google Docs chose OT because (a) it predates practical sequence CRDTs, (b) a central sequencer makes OT only need TP1, and (c) op-deltas keep wire/storage tiny. Modern offline-first/local-first apps prefer CRDTs because they tolerate arbitrary divergence and P2P without a sequencer — at the cost of tombstone GC and fatter per-element metadata. Neither is universally 'better'; the axis is *do you have a trustworthy central order, and how long can replicas diverge?*"

### 1.6.3 Presence & cursors
- Cursor = a position; after remote edits it must be **transformed exactly like an op** (a cursor is a degenerate `retain`). Forgetting to transform cursors is the #1 visible bug.
- Presence is ephemeral, high-churn, low-value-if-lost → ship it on a **separate, lossy channel** (don't durably log it; don't let it consume oplog revisions).

### 1.6.4 Persistence, offline, transport
- **Transport:** WebSocket (full duplex, low overhead). Fall back to long-poll/SSE. Heartbeats + idle eviction.
- **Offline sync:** client buffers ops locally; on reconnect it sends `baseRev` + buffered chain; server transforms the whole chain forward (OT) or merges by IDs (CRDT). CRDT shines here.
- **Compaction:** oplog → periodic snapshot; old ops archived. Joiner loads `snapshot@K` + tail ops.
- **Undo:** per-user undo = generate the *inverse* op, then transform it against everything that happened since → "selective undo," genuinely hard (another good probe).

## 1.7 Bottlenecks & failure modes
- **Single-owner doc server is a per-doc SPOF and scaling cap.** Mitigate: failover via lease (Chubby/etcd); on failover, new owner rebuilds in-mem state from `snapshot + oplog tail`. A doc's throughput is bounded by one core — fine (humans type slowly), but a 50-author live doc is a hot key.
- **Hot document** (10K viewers on a live-edited doc): fan-out amplification. Use a broadcast tree / pub-sub fan-out tier; separate read-only viewers (snapshot polling) from editors.
- **Thundering reconnect** after an edge node dies → rehydrate from snapshot, rate-limit reconnections.
- **Oplog unbounded growth** without compaction.

## 1.8 Trade-off recap
- Sequencer (total order) → turns N-way OT into client-vs-server (TP1 only). Trades P2P/offline purity for tractability.
- OT = small metadata, needs central order. CRDT = no central order, heavier metadata + GC.
- Strong eventual consistency, not linearizable — chosen deliberately for availability + responsiveness.

---
---

# SYSTEM 2 — DISTRIBUTED JOB SCHEDULER (cron-at-scale / Airflow / Quartz cluster)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_SCHEDULER.md`](GOLD_STANDARD_MOCK_SCHEDULER.md)

## 2.1 Requirements

**Functional**
- Schedule jobs: one-shot at time T, recurring (cron expr), and **DAG dependencies** (job B after A succeeds).
- Reliable firing near the scheduled instant (seconds-level accuracy typical; sub-second is a different, harder system).
- Retries with backoff; dead-letter on exhaustion.
- Pause/resume, backfill, cancel.
- Multi-tenant isolation & quotas.

**Non-functional**
- **No missed fires** (at-least-once delivery of the trigger).
- **Effectively exactly-once execution** via idempotency (true exactly-once is impossible across failures — be explicit).
- Horizontal scale to **100M+ scheduled jobs**, millions of fires/min.
- Survive node loss, leader loss, network partition, clock skew.

## 2.2 Estimation
- 100M registered schedules; say 10% fire each minute → 10M fires/min ≈ **167K fires/s**.
- Each fire = read schedule + enqueue + execute dispatch. Dispatch tier sized for 167K/s with headroom (3×) → ~500K ops/s queue throughput.
- Durable store rows: 100M schedules × ~1 KB = 100 GB metadata (fits in a sharded SQL / Cassandra easily). The execution history (idempotency keys, run records) dwarfs this — 167K/s × 86400 ≈ 14B run records/day → must TTL/partition aggressively.
- "Due-soon" working set: jobs firing in next minute ≈ 10M rows; keep in an in-memory time-wheel/heap, not scanned from disk each tick.

## 2.3 API
```
POST /jobs        {schedule: cron|at, payload, idempotencyKey, retryPolicy, dag?}
DELETE /jobs/{id}
POST /jobs/{id}/pause | /resume | /trigger-now
GET  /jobs/{id}/runs
// internal
worker  ->  claimDue(shard, now, lease=30s)  -> [runs]
worker  ->  ack(runId, status) | nack(runId, err)
```

## 2.4 Data model
- **Schedule:** `(jobId, ownerShard, cronExpr, nextFireTime, payloadRef, retryPolicy, state, version)`.
- **Run / Execution:** `(runId, jobId, scheduledTime, attempt, leaseOwner, leaseExpiry, status, idempotencyKey)`. `idempotencyKey = hash(jobId, scheduledTime)` → dedups duplicate fires.
- **DAG:** `(dagId, edges[], taskStates)`; a task becomes "ready" when all upstream deps are SUCCESS.
- **Index:** `nextFireTime` is the hot column — index/partition by it (a time-bucketed table or a priority structure).

## 2.5 High-level architecture
```
            +------------------+      leader election (etcd/ZK/Chubby)
            |  Scheduler Nodes |<-----------------------------------+
            |  (sharded by     |                                    |
            |   jobId hash)    |   each owns shards [0..N)           |
            +------------------+                                    |
              |  time-wheel / min-heap of nextFireTime (per shard)  |
              v                                                     |
        due jobs -> enqueue Trigger                                 |
              |                                                     |
        +-----v---------------------+        +----------------------+
        | Durable Trigger Queue     |        |  Metadata Store      |
        | (Kafka/SQS/Pulsar)        |        |  (Cassandra/Spanner) |
        +-----+---------------------+        +----------------------+
              |  at-least-once
       +------v-------+     +--------------+
       | Worker pool  |---->| Idempotency  |  (claim by key; CAS)
       | (execute)    |     | / dedup store|
       +------+-------+     +--------------+
              | result
        retry / DLQ / DAG-advance
```

## 2.6 SIGNATURE PROBLEM — Reliable, effectively-exactly-once scheduling across a fleet

The crux: **fire every job once, near its time, even as nodes die, clocks drift, and the leader changes.** Four sub-problems.

### 2.6.1 Triggering accurately: time-wheel vs priority queue
- **Min-heap / priority queue** keyed on `nextFireTime`: `O(log n)` insert, peek-min for next due. Simple; good when fires are spread out. Re-heapify cost under churn.
- **Hierarchical timing wheel** (Kafka's `Timer`, Linux kernel): array of buckets each = a time slot; advance a pointer per tick; jobs in the current bucket fire. `O(1)` insert/expire, `O(1)` per tick regardless of n. Hierarchical wheels (ms→s→min→hr) handle wide time ranges. **Preferred at scale** because per-tick cost is independent of how many jobs are scheduled.
- The in-memory wheel holds only the **due-soon window**; long-horizon jobs live in the durable store and are paged into the wheel as their fire time approaches (a "feeder" loads the next N minutes).

### 2.6.2 Ownership: leader election + sharded ownership
- A single leader scheduling everything is a throughput cap and SPOF. Instead: **partition the job keyspace into shards** (e.g., 4096 shards by `hash(jobId)`), and assign shards to scheduler nodes.
- Use **consistent hashing + a coordination service (etcd/ZooKeeper/Chubby)** to assign and **lease** shards. Each node holds leases on its shards; if a node dies, its leases expire and shards are reassigned (rebalance). This is "many leaders, one per shard," which scales linearly.
- **Fencing tokens:** every shard lease carries a monotonically increasing token. When a scheduler writes a fire to the queue / store, it includes the token; the store rejects writes with a stale token. This prevents a **zombie/partitioned old owner** from double-firing after it lost the lease but hasn't noticed (the classic split-brain bug). *Mentioning fencing tokens is a strong L7 signal.*

### 2.6.3 At-least-once + idempotency = effectively exactly-once
- The trigger pipeline is **at-least-once**: durable queue + ack; a fire is re-delivered if a worker dies before ack. Duplicates are inevitable.
- Achieve effective once-ness with an **idempotency key = hash(jobId, scheduledFireTime)**. Before executing, the worker does a conditional insert/`CAS` into a dedup store keyed by that key:
  - succeeds → this worker owns the execution.
  - already present (committed) → skip (someone ran it).
  - present-but-in-flight + lease expired → take over (the previous owner likely died).
- **The job's side effects must themselves be idempotent** when possible (e.g., "set status=PAID for order X" not "charge card again"). The scheduler can guarantee *at-most-one-successful-claim*, but cannot make a non-idempotent side effect safe. State this boundary explicitly.

### 2.6.4 Missed / late fires (misfire handling)
When a node was down or overloaded across a fire time, you must decide policy. **Quartz formalizes this as misfire instructions:**
- `FIRE_NOW` — fire once immediately and resume normal schedule.
- `IGNORE_MISFIRES` — fire all missed occurrences as fast as possible (catch-up/backfill).
- `DO_NOTHING` / `NEXT_WITH_REMAINING` — skip the missed ones, wait for the next scheduled time.
- Airflow's analog: `catchup=True/False` + `start_date` controls whether skipped intervals are backfilled.
- A **misfire threshold** (e.g., 60 s) defines "how late counts as missed." Beyond it, apply the policy; within it, just fire late.
- This is THE question that separates a real answer from a toy: "What happens to fires that should have happened while the owning node was dead for 5 minutes?" Have FIRE_NOW vs catch-up vs skip ready.

### 2.6.5 Clock skew
- Never trust wall clocks across nodes for ordering. Use **NTP-disciplined clocks** and accept bounded skew (tens of ms). For fire *accuracy* a few ms skew is harmless.
- For *correctness* (who owns a lease, fencing), rely on the coordination service's logical lease/token, not wall time. Use **monotonic clocks** for measuring lease durations locally (wall-clock jumps from NTP corrections must not expire leases early/late).
- If sub-second cross-node ordering is needed, you're in TrueTime/Spanner territory (bounded-uncertainty intervals + commit-wait) — call it out but usually out of scope for cron.

### 2.6.6 DAG dependencies
- Each task fires only when all upstream tasks are SUCCESS. Maintain a dependency counter / readiness set; on a task completing, decrement downstream counters and enqueue any that reach zero (Kahn-style topological progression).
- Failure semantics: fail-fast vs continue; `trigger_rule` (all_success, all_done, one_failed) — Airflow's model. Sensors/poke-vs-reschedule for external waits.

## 2.7 Bottlenecks & failure modes
- **Hot shard:** one tenant schedules 50M jobs all at `0 * * * *` → a shard melts at the top of the hour. Mitigate: **jitter/spread** fire times within a window; split hot shards; rate-limit per tenant; sub-shard by `hash(jobId, scheduledTime)`.
- **Thundering herd at round times** (everything fires at minute 0). Add deterministic per-job jitter.
- **Backpressure:** when workers can't keep up, the durable queue absorbs the burst; scheduler must throttle enqueue (bounded queue depth / token bucket) rather than OOM. Surface lag as a first-class metric.
- **Retry storms / DLQ:** exponential backoff + jitter + max attempts → **dead-letter queue** for manual/automated triage. Without backoff, a failing downstream gets hammered.
- **Leader loss mid-fire:** fencing tokens + idempotency cover the double-fire; lease expiry bounds the gap before a new owner picks up. The *missed* fires during the gap are handled by misfire policy.
- **Storage hotspot:** the `nextFireTime` index is a write/read hot path → time-bucket partitions, avoid a single monotonic index leader.

## 2.8 Trade-off recap
- Timing wheel (O(1) tick) > heap at scale; heap simpler at low scale.
- Sharded ownership + per-shard leases > single leader (scale + blast radius).
- At-least-once + idempotency key = the only realistic "exactly-once"; never claim true exactly-once.
- Misfire policy is a *product* decision (backfill vs skip), not just engineering.

> **Principal-level signal #2:** "I won't promise exactly-once — that's impossible across a crash boundary. I'll give at-least-once delivery with a `hash(jobId, scheduledTime)` idempotency key and fencing tokens on shard leases, which yields *effectively-once* execution provided side effects are idempotent. Missed fires during a node outage are governed by an explicit misfire policy (FIRE_NOW / catch-up / skip), and hot shards are tamed with deterministic jitter."

---
---

# SYSTEM 3 — OBJECT STORAGE (S3 / GFS / HDFS)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_OBJECT_STORE.md`](GOLD_STANDARD_MOCK_OBJECT_STORE.md)

## 3.1 Requirements

**Functional**
- PUT/GET/DELETE objects up to TBs, keyed by `bucket/key`.
- Multipart upload for large objects; range reads.
- Listing (prefix), versioning, lifecycle (tiering/expiry).
- Strong-read-after-write for new objects.

**Non-functional**
- **Durability ≥ 11 nines (99.999999999%)** — design target of S3.
- Availability ~4 nines; throughput scaling to exabytes, trillions of objects.
- Cheap at scale (commodity disks; erasure coding to cut overhead).
- Multi-tenant, encrypted at rest.

## 3.2 Estimation (durability math is the headline)
- **Replication (3×):** durability via independent failures. If annual disk failure rate ≈ 2% and repair is fast, the probability all 3 replicas die within a repair window is tiny — but 3× costs **200% storage overhead**.
- **Erasure coding (e.g., Reed–Solomon 6+3, "k=6 data, m=3 parity"):** object split into 6 data + 3 parity chunks across 9 failure domains; survives any **3** simultaneous losses. Overhead = 9/6 = **1.5× (50%)** vs 3× replication's 3× — same-or-better durability at half the cost. This is why S3/HDFS-EC/GFS-successors use EC for cold/large data.
- **Why "11 nines":** with EC across independent failure domains + fast background repair (re-encode a lost chunk from survivors), the expected annual object-loss probability is ~10^-11. Framing: "store 10 million objects and you'd expect to lose one once every 10,000 years." Memorize this sentence.
- Capacity: 1 EB / (avg 1 MB object) = 10^12 objects → metadata at ~0.5 KB/object = **500 TB of pure metadata** → metadata plane must itself be a sharded, scalable system (this is the real scaling story, not the bytes).

## 3.3 API
```
PUT    /{bucket}/{key}            (body, or initiate multipart)
GET    /{bucket}/{key}            (+ Range: bytes=...)
DELETE /{bucket}/{key}
POST   /{bucket}/{key}?uploads    -> uploadId
PUT    /{bucket}/{key}?partNumber=N&uploadId=...
POST   /{bucket}/{key}?uploadId=...   (complete: list of part ETags)
GET    /{bucket}?prefix=...&marker=...  (list)
```

## 3.4 Data model — the metadata/data plane split (THE foundational idea)
- **Data plane:** raw bytes, split into fixed-size **chunks/blocks** (GFS = 64 MB, HDFS = 128 MB default), stored on **chunkservers / datanodes** across racks. Bytes are immutable once written (append/overwrite = new chunks).
- **Metadata plane:** the namespace + chunk map: `key -> [chunkIds]`, `chunkId -> [replica locations]`, sizes, checksums, versions. Held by the **master (GFS) / NameNode (HDFS)**.
- This split is everything: metadata is small, hot, consistency-critical → keep it on a strongly-consistent, in-memory-able service. Data is huge, throughput-bound → stream it directly between client and chunkservers, **bypassing the master on the data path**.

## 3.5 High-level architecture (GFS / HDFS model)
```
   Client
     | 1. ask: where are chunks for /a/b/c ?
     v
  +-----------------------------+        +------------------+
  |  MASTER / NameNode          |        | Shadow / Standby |
  |  - namespace (in RAM)       |  edit  | NameNode (HA)    |
  |  - chunkId -> locations      |  log   |  + JournalNodes  |
  |  - leases, GC, rebalance     |------->|  (QJM quorum)    |
  +-----------------------------+        +------------------+
     | 2. returns chunk handles + replica locations
     v   (control plane only; small)
   Client -------- 3. read/write bytes directly -------->
     |                                                   |
     v                                                   v
  +-------------+   +-------------+   +-------------+   ...
  | Chunkserver |   | Chunkserver |   | Chunkserver |
  | (Datanode)  |   | (Datanode)  |   | (Datanode)  |
  +-------------+   +-------------+   +-------------+
      \__ heartbeats + block reports -> master __/
```

## 3.6 SIGNATURE PROBLEM — Durable, massively scalable blob storage

### 3.6.1 Why chunking
- Splitting a file into large fixed chunks (64–128 MB) means: (a) huge files span many servers → parallel I/O & no single-disk cap; (b) **metadata is per-chunk, not per-byte** → 64 MB chunk size keeps the master's metadata table small enough to hold the whole namespace **in RAM** (GFS's deliberate choice — large chunks minimize master memory & client-master round trips). Trade-off: tiny files waste a chunk's metadata slot (the "small files problem" that plagues HDFS).

### 3.6.2 Replication vs erasure coding
| | Replication (3×) | Erasure coding (e.g., RS 6+3) |
|---|---|---|
| Storage overhead | 200% (3×) | 50% (1.5×) |
| Failures tolerated | 2 | 3 (m parity) |
| Read cost (hot) | cheap (any replica) | cheap if all data chunks present |
| **Degraded read / repair** | copy 1 chunk | **read k chunks + recompute** (CPU + network heavy) |
| Best for | hot, small, latency-sensitive | cold, large, cost-sensitive |
- Hybrid in practice: write **3× replicated** for the hot path (fast, simple), then **background re-encode to EC** for cold data (HDFS Erasure Coding, S3 internally, Facebook f4). Say "hot 3× → cold EC" — that's the real-world answer.
- **Repair amplification** is EC's hidden cost: losing one chunk forces reading `k` other chunks across the network to reconstruct one. At fleet scale this repair traffic is a major capacity planning input (LRC — Local Reconstruction Codes, used by Azure/Windows Storage — adds local parity groups to cut repair reads).

### 3.6.3 The master/NameNode as SPOF — and its mitigations
The single master is the most-probed weakness. Mitigations:
- **Master is off the data path:** clients cache chunk locations and stream bytes directly to chunkservers, so the master handles only metadata ops → it's not a throughput bottleneck, only a metadata-ops and availability one.
- **In-memory metadata + operation log + checkpoints:** all mutations to the namespace are written to a **durable, replicated operation log** before being acked; periodic **checkpoints** bound recovery time. On restart, master = latest checkpoint + replay log tail.
- **HA / failover:** GFS had shadow masters (read-only, slightly stale). **HDFS HA** runs an **Active + Standby NameNode** sharing an edit log via a **quorum of JournalNodes (QJM)**; ZooKeeper-based **ZKFC** does automatic failover with fencing to prevent two active NameNodes (split-brain). The standby holds the full namespace in RAM and receives block reports → near-instant takeover.
- **HDFS Federation** scales the namespace horizontally by partitioning it across multiple independent NameNodes (each owns a subtree) — addresses the "one NameNode can't hold 10^12 objects' metadata in RAM" wall. S3 solved the same problem with a fully sharded, distributed key→metadata index (no single master at all) — that's the modern evolution beyond GFS.
- Chunk **location is NOT persisted authoritatively in the master** — it's reconstructed from chunkserver **block reports** at startup and kept fresh by heartbeats. This means the source of truth for "where is this chunk" is the chunkservers themselves, which simplifies master recovery.

### 3.6.4 Write path & consistency
- **Write (GFS):** master grants a **lease** to one replica = the **primary**; client pushes data to all replicas (pipelined along a chain to use full bandwidth), then sends a write request to the primary, which assigns a **serial order** and forwards it to secondaries → all replicas apply mutations in the same order. Ack only after all replicas confirm.
- **Consistency model:** GFS offered a deliberately *relaxed* model (record-append could leave duplicates/padding; concurrent writes "consistent but undefined") to favor throughput. **S3, since Dec 2020, provides strong read-after-write consistency for all operations** (a PUT is immediately readable; overwrite PUTs and DELETEs are strongly consistent) — a major upgrade clients had long wanted. Know that S3 was eventually-consistent historically and is now strongly consistent.
- **Checksums** per chunk/block detect bit-rot; the reading client verifies, and the system **scrubs** in the background, re-replicating/re-encoding corrupted chunks.

### 3.6.5 Durability in operation
- **Rack-aware placement:** replicas (or EC chunks) spread across distinct racks/AZs so a rack/PSU/switch failure can't take all copies. Failure-domain independence is what makes the 11-nines math *real* rather than theoretical.
- **Fast background re-replication:** when a chunkserver dies (missed heartbeats), the master enqueues under-replicated chunks for re-replication, prioritized by current replica count (a chunk down to 1 copy is repaired first). Repair speed is the dominant lever in the durability equation — faster repair → smaller window for a correlated second/third failure.

## 3.7 Bottlenecks & failure modes
- **Metadata hotspot / small-files problem:** millions of tiny objects bloat the namespace and exhaust master RAM. Mitigate: HAR/sequence files, larger objects, federation/sharded metadata.
- **List-after-write / prefix hotspots:** sequential keys (timestamps) hammer one metadata partition. Mitigate: hash-prefix keys (S3's old guidance) — modern S3 auto-partitions.
- **Hot object** (one viral object, all reads to its replicas): add read replicas / CDN in front; object stores pair with CDNs.
- **Correlated failures** (bad firmware batch, AZ power loss) defeat independence assumptions → spread across failure domains *and* gradual rollouts.
- **Repair storms:** a big chunkserver loss triggers massive re-replication that saturates network → throttle repair bandwidth, prioritize lowest-redundancy chunks.

## 3.8 Trade-off recap
- Metadata/data split → master stays small & strongly consistent; data streams direct.
- Large chunks → tiny metadata + sequential throughput; bad for small files.
- 3× replication (hot, simple, 200% cost) vs EC (cold, 50% cost, heavy repair).
- Single master SPOF bought simplicity; HA (QJM+ZKFC) and federation/sharded-index removed it over time.
- Durability is engineered via *failure-domain independence + fast repair*, then proven with the 11-nines arithmetic.

> **Principal-level signal #3:** "11 nines isn't a single trick — it's erasure coding (6+3) across independent failure domains, continuous checksum scrubbing, and prioritized fast re-replication that keeps the correlated-failure window small. The single-master design (GFS) is acceptable *because the master is off the data path*; the real evolution is HDFS HA/Federation and S3's fully sharded metadata index that removed the master as a scaling wall, while S3 also moved from eventual to strong read-after-write consistency in 2020."

---
---

## PART 4 — CROSS-CUTTING INTERVIEW DRILL-DOWN (12 Q&A)

**Q1 (Docs). Why does Google Docs need only TP1, not TP2?**
Because a central sequencer imposes a single total order; every client transforms only along the client↔server dimension (Jupiter), never along divergent peer paths. TP2 is required only when ops are transformed along *different* histories (true P2P). Avoiding TP2 is the whole reason for the sequencer.

**Q2 (Docs). A user is offline for an hour, types 500 ops, reconnects. What happens?**
Client holds `baseRev` + buffered op chain. On reconnect it streams the chain; the server transforms it forward against everything committed since `baseRev` and the client transforms inbound server ops against its outstanding buffer. With CRDTs there's no transform — merge by position IDs. Risk: huge rebase under OT; conflicts on deleted regions. This is where CRDTs (offline-first) win.

**Q3 (Docs). How do you stop tombstones from growing forever in a CRDT?**
GC requires *causal stability*: a tombstone can be physically removed only once every replica has observed the delete (tracked via version vectors). That needs membership knowledge and coordination — which is exactly the property CRDTs tried to avoid, so GC is the operational tax. Bounded membership (server-mediated) makes it tractable.

**Q4 (Scheduler). Prove you can't guarantee true exactly-once.**
A worker can execute the side effect and then crash before recording success; on retry you can't distinguish "did it run?" from "didn't run." The only safe construction is at-least-once delivery + an idempotency key + idempotent side effects = *effectively* once. Promising exactly-once is an automatic red flag.

**Q5 (Scheduler). The leader is network-partitioned but still thinks it owns shard 7 and fires jobs. How do you prevent double-fires?**
Fencing tokens: each lease has a monotonically increasing token; the new owner gets a higher token. The durable store/queue rejects any write carrying a stale token, so the zombie leader's fires are no-ops. Combined with the idempotency key, the system is safe.

**Q6 (Scheduler). 10M jobs all scheduled for `0 * * * *`. Top of the hour melts a shard. Fix?**
Deterministic jitter: spread each job's effective fire time across a window (`offset = hash(jobId) % windowSeconds`). Sub-shard hot keys by `hash(jobId, fireTime)`. Per-tenant rate limits. Backpressure via bounded queue + token bucket so the scheduler degrades gracefully rather than OOMing.

**Q7 (Scheduler). Node owning a shard was down 5 minutes; 5 fires were missed. What happens?**
Governed by misfire policy: FIRE_NOW (fire once, resume), catch-up/IGNORE_MISFIRES (replay all missed — Airflow `catchup=True`), or skip (DO_NOTHING / next scheduled). Misfire threshold defines "missed." It's a product decision, not a default.

**Q8 (Object). Why erasure coding over 3× replication, and what's the catch?**
Same/better durability at ~1.5× vs 3× storage. Catch = repair amplification: reconstructing one lost chunk requires reading `k` survivor chunks (CPU + cross-network), and degraded reads are slower. So: 3× for hot/small/latency-sensitive, EC for cold/large. LRC reduces repair reads.

**Q9 (Object). The GFS master is a single point of failure — defend the design.**
It's off the data path (clients stream bytes directly to chunkservers), so it's not a throughput bottleneck — only an availability concern, which is handled by an op-log + checkpoints for fast recovery and shadow/standby masters. HDFS later added Active/Standby NameNodes over a JournalNode quorum (QJM) with ZKFC fencing, and Federation/sharded metadata removed the RAM scaling wall.

**Q10 (Object). Walk the durability math for 11 nines.**
EC 6+3 across 9 independent failure domains tolerates 3 simultaneous losses; with ~2% AADFR and fast prioritized re-replication, the probability that a 4th independent failure hits the same stripe within the repair window is ~10^-11/object/year. Independence (rack/AZ spread) + repair speed are the two levers; checksums + scrubbing catch silent corruption.

**Q11 (Cross). Where does each system sit on the consistency spectrum, and why?**
Docs = strong eventual consistency (availability + responsiveness for human typing; convergence guaranteed). Scheduler = at-least-once + idempotency (can't afford missed fires; dedups duplicates). Object store = strong read-after-write now (S3 2020), historically eventual (GFS relaxed for throughput). Different points chosen for different cost/availability needs — articulating *why* each differs is the L7 move.

**Q12 (Cross). All three have a "single owner per unit" pattern. Compare.**
Docs: one sequencer per active document. Scheduler: one lease-holder per shard. Object store: one master per namespace (+ primary replica per chunk lease). Each trades a per-unit SPOF/throughput cap for *serialization simplicity*, then mitigates with leases + failover + fencing. The recurring lesson: serialize at the smallest viable unit, then make ownership cheaply recoverable.

---

## PART 5 — COMMON PITFALLS (say none of these)
1. **Docs:** claiming OT and CRDT "do the same thing" — they differ on central-order requirement, metadata cost, and offline behavior. Forgetting to transform *cursors*. Confusing convergence with intention preservation.
2. **Docs:** designing peer-to-peer OT without realizing you've signed up for TP2 (very hard / often buggy).
3. **Scheduler:** promising exactly-once. Forgetting fencing tokens (split-brain double-fire). Ignoring misfire/catch-up semantics. No jitter → thundering herd at round times.
4. **Scheduler:** scanning the durable store every tick instead of an in-memory time-wheel of the due-soon window.
5. **Object:** putting the master on the data path (instant bottleneck). Ignoring the small-files/metadata-RAM wall. Quoting 11 nines without independence + repair-speed reasoning. Forgetting checksums/scrubbing for bit-rot. Saying S3 is eventually consistent (stale post-2020).
6. **All:** drawing boxes without naming the signature problem; no numbers; no failure-path walkthrough.

---

## PART 6 — EXERCISES (do these before the mock)
1. **OT transform by hand:** write `T(a,b)` for all 9 pairs of {insert, delete, retain} and prove TP1 (`apply(apply(S,a),b') == apply(apply(S,b),a')`) for an insert/delete overlap case. Then state where TP2 would bite if you removed the sequencer.
2. **CRDT positions:** implement Logoot-style fractional position IDs; show how two concurrent inserts at the same gap order deterministically by siteId, and construct an interleaving that causes identifier bloat. Sketch how LSEQ mitigates it.
3. **Scheduler correctness:** design the `claimDue → execute → ack` protocol with idempotency key + lease + fencing token. Enumerate every crash point (before claim, after claim/before execute, after side-effect/before ack) and show no double *successful* execution.
4. **Durability spreadsheet:** given AADFR=2%, repair time = 30 min, compute approximate annual object-loss probability for 3× replication vs RS(6,3) vs RS(10,4). Identify which lever (overhead vs repair time vs tolerated failures) moves nines the most.
5. **Hot-shard / hot-doc / hot-object trifecta:** for each system, take the canonical hotspot (10M jobs at minute 0 / 1000-viewer live doc / one viral object) and write the mitigation, then quantify the residual risk and the cost of the mitigation.

---
*End of Class 20. Next: Class 21 — Leaderboard, Stock Exchange & Distributed Locking.*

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
