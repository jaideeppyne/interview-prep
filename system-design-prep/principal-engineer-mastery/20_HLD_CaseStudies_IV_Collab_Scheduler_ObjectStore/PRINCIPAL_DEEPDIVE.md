# Principal Deep-Dive IV — Collaborative Editing, Distributed Scheduler, Object Storage

> ELITE L6/L7 interview material. One level above the standard answer. Concrete systems, real numbers, sharp tradeoffs. No padding.

---

## The 60-Second Whiteboard Script (per system)

**Collaborative Editing (Google Docs).** "The signature problem is *concurrent intention preservation under a shared linear sequence*: two users insert at the same logical position offline, and we must converge to one document that preserves both intentions without a lock. I'll frame the core choice up front — Operational Transformation (OT) transforms operations against concurrent ones via a central server that linearizes history (Google Docs/Jupyter approach), versus CRDTs that attach immutable position identifiers so ops commute and need no transform server (Figma/Apple Notes approach). The whole design hinges on that: OT buys compact operations and a clean server-authoritative model at the cost of a hard-to-verify transform function (TP1/TP2 properties); CRDTs buy peer-to-peer convergence and offline robustness at the cost of per-character metadata and tombstones. Everything else — presence, cursors, undo, persistence — is plumbing around that core."

**Distributed Job Scheduler.** "The signature problem is *exactly-once execution of triggers under failure, with bounded skew and no single owner becoming a bottleneck or SPOF*. A scheduler is deceptively a consensus problem: who owns a job at trigger time, and how do we guarantee a missed fire is caught up exactly once when a node crashes mid-execution? I'll separate the *trigger plane* (durable timer wheel / time-sharded queue, leader-elected owners) from the *execution plane* (idempotent, at-least-once workers keyed by an execution token). The honest position: end-to-end exactly-once doesn't exist across a network — we get at-least-once delivery plus idempotent effects, which equals exactly-once *side effects*. The hard parts are clock skew, rebalancing job ownership without double-fire during a leader handoff, and hot-tenant isolation."

**Object Storage (S3 / GFS).** "The signature problem is *eleven nines of durability at exabyte scale with a metadata plane that doesn't melt under small-object count*. The core architecture is a metadata/data-plane split: a keymap service maps object name → placement, and a separate storage fleet holds the bytes, protected by erasure coding rather than naive 3x replication — e.g., EC(10,4) ≈ 40% overhead vs RS(6+3) ≈ 50% vs 3× replication ≈ 200% — at equal or better durability. The two failure modes a principal must name: (1) the metadata plane (GFS single master, S3 keymap) becoming the scaling and availability bottleneck, and (2) the small-file problem — millions of tiny objects exploding metadata and wasting erasure-coding stripe efficiency. Durability is a math problem; availability is an architecture problem; cost is an encoding problem."

---

## Killer Follow-Up Questions & Model Answers

**1. What exactly makes an OT transform function *correct*, and why is that hard?**
Correctness = convergence + intention preservation. Formally you need property **TP1** (transformation property 1): for concurrent ops a,b, `transform(a, b)` applied after b yields the same state as `transform(b, a)` applied after a — i.e., `a∘T(b,a) ≡ b∘T(a,b)`. For systems that reorder ops along different paths (peer-to-peer, no central linearization) you also need **TP2**: transforming against a sequence is independent of order. TP2 is notoriously hard — many published OT algorithms had TP2 bugs for years (the dOPT puzzle). Google Docs sidesteps TP2 by forcing a **single server that linearizes all ops** (every client op is transformed against the authoritative server history only), so you only need TP1. That's the real reason Docs is server-authoritative: it collapses the correctness burden from TP2 to TP1.

**2. Walk the canonical intention-violation example.** Doc = "abc". User1 deletes char at index 0 ("a"). User2 inserts "X" at index 2. Naively, U2's insert index is now stale after U1's delete (everything shifted left by 1). Transform must adjust U2's index from 2→1 so "X" lands between the same neighbors the user intended. Insert-vs-insert at the same index needs a deterministic tie-break (usually site-ID priority) so both servers/clients agree who goes left. Get the tie-break asymmetric and you violate TP1.

**3. Why do CRDTs avoid the central transform server, and what do they pay?**
A sequence CRDT (RGA, LSEQ, Logoot, Treedoc, or Yjs's YATA) gives every inserted element a **globally-unique, densely-orderable position identifier** (e.g., a fractional index or a path in a dense tree, plus a site-ID/clock for tie-break). Because positions are immutable and totally ordered, concurrent inserts/deletes **commute** — apply in any order, converge to the same sequence. No transform, no central linearizer, works peer-to-peer and offline. The cost: (a) **metadata per element** — each character carries an ID that can grow (LSEQ identifiers lengthen under adversarial insert patterns), (b) **tombstones** — deletes can't free the slot immediately because a concurrent op may reference it, so you keep a gravestone until causal stability lets you GC, (c) **GC needs a version-vector watermark** across all replicas to prove no in-flight op references the tombstone. Figma stores a CRDT-like tree per document precisely to get offline + multiplayer without a transform server.

**4. Sequence-CRDT interleaving anomaly — what is it and does it matter?**
When two users concurrently type two words at the same position, some CRDT algorithms (notably early LSEQ/Logoot allocation strategies) can **interleave the characters** — "HELLO"+"WORLD" converges to "HWEOLRLLOD" — which is correct by convergence but a garbage *intention*. YATA (Yjs) and RGA were designed to avoid interleaving by anchoring runs to a left-origin and breaking ties so a contiguous insertion run stays contiguous. The principal point: convergence ≠ good UX. You must pick a CRDT whose conflict resolution preserves contiguity of runs.

**5. How does an offline edit converge after a 3-day disconnect?**
OT: the client buffers ops with its last-known server revision; on reconnect it ships them, the server transforms them against everything that happened in those 3 days, and acks with rebased ops. Risk: huge transform fan-out and the client must transform incoming server ops against its outstanding buffer (client-side OT). CRDT: simply merge — each offline op already carries immutable position IDs and a causal clock, so the merge is a set union plus tombstone reconciliation; order-independent, no rebase. This is why offline-first products (Notes, Linear, Figma) lean CRDT. The catch for CRDT: a 3-day offline buffer of fine-grained ops can be large; you compress with run-length encoding of contiguous inserts.

**6. Scheduler: exactly-once vs at-least-once — what do you actually promise?**
You promise **at-least-once trigger delivery + idempotent execution = effectively-once side effects**. True exactly-once delivery is impossible (the two-generals problem: the ack can be lost after the job ran). Mechanism: each scheduled fire generates a deterministic **execution token** = hash(jobId, scheduledFireTime). Workers do a conditional write (`PUT IF NOT EXISTS` on the token in a dedup store / `INSERT ... ON CONFLICT DO NOTHING`) before running; a duplicate fire hits the existing token and no-ops. Idempotency is the contract you push to the job *payload* too (downstream effects keyed by the same token).

**7. Missed-fire / catch-up semantics — node was down across the trigger time.**
Define a **misfire policy** per job (Quartz formalizes this): `FIRE_NOW` (run once immediately), `RESCHEDULE_NEXT` (skip the missed slot, wait for next), or `RUN_ALL_MISSED` (backfill every slot — dangerous for a cron that fired hourly during a 6-hour outage = 6 stampeding runs). Default should be "fire once, then resume schedule" to avoid thundering backfill. Implementation: on recovery, the owner scans jobs whose `nextFireTime < now` and applies the policy; the execution token (keyed by scheduledFireTime, not wall-clock-now) prevents a recovering node and a failed-over node from both firing the same slot.

**8. Leader election, sharded job ownership, and rebalancing without double-fire.**
Shard the job space by `hash(jobId) mod N` into partitions; each partition has one **owner** elected via a lease in a consensus store (etcd/ZooKeeper/Chubby). The owner holds a **time-bounded lease** (say 10s, renewed every 3s). During rebalance/handoff the danger is split-brain double-fire: old owner thinks it still owns the shard while new owner takes over. Fix with **fencing tokens** — every lease grant carries a monotonically increasing epoch; the execution store rejects writes with a stale epoch. Combined with the dedup token, even a zombie old owner that fires can't double-execute: its write is fenced *or* deduped. Rebalance on membership change via consistent hashing so only 1/N of shards move.

**9. Clock skew in a scheduler — why it's lethal and how to bound it.**
A job set for 09:00:00 fires when the *owner's* clock says 09:00. If owner A's clock is +400ms and the failover owner B is -300ms, on handoff a 700ms window can double-fire or skip. Mitigations: (a) run NTP/chrony, target <50ms skew, and treat schedule precision as ±1s, not millisecond; (b) for ordering, never trust wall clocks for correctness — use the execution token to dedup so skew only affects *timing*, not *correctness*; (c) for sub-second precision SLAs use a hardware/TrueTime-style bounded-uncertainty clock and wait out the uncertainty window (Spanner's commit-wait analog). Principal framing: **decouple timing accuracy from execution correctness** — skew should degrade punctuality, never duplicate effects.

**10. Hot job / hot tenant — one tenant schedules 10M jobs all at 00:00 UTC.**
Two problems: trigger-time stampede and tenant noisy-neighbor. Fixes: (a) **jitter/smearing** — spread fires across a window (add `hash(jobId) mod windowMs`) so 00:00 cron jobs don't synchronize; this is exactly why cloud cron docs warn against `0 * * * *` for everyone. (b) **per-tenant rate limiting and fair queuing** (weighted fair queue or token bucket per tenant) on the execution plane so one tenant can't starve others. (c) Shard the hot tenant across more partitions (sub-shard by jobId, not just tenantId) so a single hot key doesn't pin one owner. (d) Backpressure: if execution queue depth exceeds threshold, defer low-priority fires and surface lag metrics.

**11. S3 durability via erasure coding — show the math vs replication.**
3x replication: store 3 copies, **200% overhead**, survives 2 simultaneous losses. Reed-Solomon **EC(k,m)** splits an object into k data + m parity shards across k+m fault domains; survives any **m** losses. Common: **EC(10,4)** → 14 shards, overhead = 4/10 = **40%**, survives 4 losses (vs 3x's 2). So EC gives *more* fault tolerance at *one-fifth* the overhead. Durability nines: with independent shard annual failure and fast repair, P(losing >m of k+m before repair) is astronomically small. Azure uses LRC (Local Reconstruction Codes) — EC(12,2,2): 12 data, 2 local + 2 global parity = local groups so a single-shard repair reads few shards, not all 12, cutting repair bandwidth. That repair-bandwidth tradeoff is the real EC design axis (MSR codes, regenerating codes minimize it).

**12. GFS master is a SPOF — how do you mitigate without rewriting to a sharded master?**
GFS master holds all metadata **in memory** (64MB chunks → ~64 bytes metadata/chunk keeps it tractable). Mitigations as deployed: (a) **operation log replicated** to multiple remote machines + checkpoints; master restart replays log. (b) **Shadow masters** — read-only replicas that serve stale-but-available reads during master outage (they lag the primary log). (c) Fast failover: an external monitor restarts the master from the replicated log + checkpoint in seconds. The architectural lesson (and why Colossus replaced GFS): the single master caps you at ~tens of millions of files and chokes on small files — Colossus shards metadata across a BigTable-like store. Naming this evolution *is* the L7 answer.

**13. Why split metadata plane from data plane at all?**
Different scaling, consistency, and durability profiles. Metadata: small, hot, needs strong consistency and fast point lookups (key → placement, ACLs, versions); scale by sharding a KV store (S3 keymap, Colossus on BigTable/Spanner). Data: huge, write-once-read-many, needs throughput and erasure-coded durability, scales by adding dumb storage nodes. Splitting lets you (a) cache/optimize metadata independently, (b) move bytes without touching the index, (c) keep the control path off the data path so a 5GB GET never blocks a metadata lookup. The clients talk to metadata to get placement, then stream bytes **directly** from chunkservers/storage nodes — keeping the master/keymap out of the bulk data flow is the single most important GFS design decision.

**14. Object-store consistency — read-after-write, and what changed in 2020.**
Historically S3 was **eventually consistent** for overwrites/deletes and read-after-write only for new-object PUTs (and even that had a caching caveat if you'd done a GET/HEAD on the key first, caching a 404). In Dec 2020 S3 went **strongly read-after-write consistent for all operations** (GET/LIST included) at no perf cost. How: the keymap is made strongly consistent so a successful PUT updates the index transactionally before ack; subsequent GET resolves through the authoritative keymap. The principal point: strong consistency lives in the **metadata plane** — you make the index linearizable; the immutable data shards never need consistency because objects are versioned/immutable, you just flip the pointer atomically.

**15. Large-object multipart upload — why and how.**
A single PUT of a 5TB object can't stream reliably (one TCP failure restarts the whole thing; also S3 caps single PUT at 5GB). **Multipart upload**: initiate → upload parts in parallel (each 5MB–5GB, own ETag) → complete (server stitches by part number). Benefits: parallel throughput across connections, **retry only the failed part**, pause/resume, and upload before knowing total size. Server holds parts as independent erasure-coded blobs and on `complete` writes a manifest mapping part-number → blob; GET with Range reads only the relevant parts. Abandoned multiparts leak storage → lifecycle rule to abort incomplete uploads after N days.

**16. The small-file problem — millions of 4KB objects.**
Erasure coding a 4KB object into EC(10,4) makes 14 sub-1KB shards — terrible IO efficiency, and per-object metadata now dominates (the *index*, not the data, is your cost). GFS/Colossus and S3 both suffer. Fixes: (a) **packing/coalescing** — Facebook Haystack/f4 pack many small photos into large append-only volumes with an in-memory index, so one large file holds millions of needles; f4 then erasure-codes the big volume, not each photo. (b) for the metadata plane, shard the index (Colossus) instead of an in-memory master. (c) push clients toward larger objects or tar-style bundling. The general principle: **amortize per-object fixed costs by aggregating small objects into large erasure-coded containers.**

---

## Interviewer Pushback → Your Defense

**1. "Just use a lock per document — why all this OT/CRDT complexity?"**
A lock kills concurrency (the entire point of collaborative editing is simultaneous typing) and serializes round-trips at network latency per keystroke. OT/CRDT let N users edit the same paragraph at once with optimistic local application and async convergence. Locking is correct but unusable; it's not collaborative editing, it's turn-taking.

**2. "CRDTs converge automatically — so they're strictly better than OT, ship CRDT."**
Convergence ≠ correct intention (interleaving anomaly) and ≠ free. CRDT metadata/tombstone overhead can be 2–10x the payload for fine-grained text; OT operations are compact and Docs-scale-proven. For a centralized, always-online server-authoritative product, OT-with-single-server is *simpler to reason about* (TP1 only). Choose by topology: peer-to-peer/offline-first → CRDT; centralized server → OT is defensible.

**3. "Exactly-once? Just retry until you get an ack."**
Retry-until-ack gives at-least-once and double-executes when the *ack* is lost after the side effect committed. You cannot close that gap with retries alone — you need idempotency (dedup token) on the effect. I'll promise effectively-once via idempotency, not exactly-once delivery, and I'll say so explicitly because claiming true exactly-once is a red flag.

**4. "Your scheduler leader is a bottleneck."**
The leader owns only *its shard's* trigger plane, not all jobs — N shards = N independent leaders. The leader also only emits fires; the heavy execution is on a horizontally-scaled stateless worker pool. The consensus store (etcd) handles only lease renewals (low write rate), not per-fire traffic.

**5. "3x replication is dead simple and disks are cheap — skip erasure coding."**
At exabyte scale 200% overhead vs 40% is a multi-hundred-million-dollar hardware and power difference, and EC gives *higher* fault tolerance (survive 4 vs 2). The cost is repair bandwidth and CPU for encode/decode — which we bound with local-reconstruction codes. At small scale, sure, replicate; at S3 scale, EC is non-negotiable. (S3 uses replication for hot/small and EC for the bulk — *graceful*: it's not all-or-nothing, you tier by object size and access pattern.)

**6. "Strong consistency in S3 must cost latency."**
AWS shipped strong read-after-write in 2020 with no latency or cost change because the consistency lives in the metadata index, which was already a fast authoritative KV lookup — they made that lookup linearizable rather than reading through a lagging cache. The data plane (immutable shards) needs no coordination. Strong consistency is cheap when your data is immutable and only the pointer flips.

**7. "Why not just store documents as text blobs and diff them?"**
Whole-document diffing loses concurrent intention (last-writer-wins on the blob clobbers the other user) and can't do real-time character-level merge or cursors. You need *operations*, not snapshots, to preserve who-did-what concurrently. Snapshots are for persistence/checkpointing, not for the live merge.

**8. "Misfire backfill: just replay everything missed — be safe."**
Replaying all missed fires for an hourly job after a 6-hour outage = 6 simultaneous stampeding executions that can overwhelm downstream and produce nonsensical results (6 "send daily report" emails). Default to fire-once-then-resume; make RUN_ALL_MISSED opt-in per job for jobs where every slot truly matters (billing accrual), guarded by the dedup token so the failover doesn't compound it.

**9. "Tombstones grow forever — your CRDT will bloat."**
GC tombstones once causally stable: maintain a version vector watermark across replicas; when every replica has seen the delete (min of all replicas' clocks past the op), no future op can reference the tombstone, so it's safe to compact. The cost is the watermark requires all replicas to report in — a permanently-offline replica blocks GC, so we bound it with a max-offline eviction policy. Graceful: bloat is a tunable, not a wall.

---

## L5 vs L7 Answer Deltas

**1. OT correctness.**
L5: "The server transforms operations so they don't conflict."
L7: "Single-server linearization reduces the correctness burden from TP2 to TP1; TP2 bugs plagued P2P OT for a decade, which is *why* Docs is server-authoritative — it's a deliberate complexity-reduction architecture choice, not an accident."

**2. CRDT cost.**
L5: "CRDTs merge automatically."
L7: "CRDTs trade a transform server for per-element position metadata and tombstone GC governed by a causal-stability watermark; I'd pick CRDT only for offline/P2P and accept the metadata bloat, mitigated by run-length compression and the interleaving-safe YATA variant."

**3. Exactly-once.**
L5: "We'll use exactly-once delivery."
L7: "Exactly-once delivery is impossible across a network (lost-ack problem); I deliver at-least-once and make effects idempotent via a deterministic execution token keyed on (jobId, scheduledFireTime), so duplicates no-op via conditional-write dedup."

**4. Scheduler ownership.**
L5: "A leader assigns jobs to workers."
L7: "Sharded leases with fencing tokens (monotonic epoch) prevent split-brain double-fire during handoff; the execution store rejects stale-epoch writes, so a zombie old owner is fenced *and* deduped — defense in depth across the timing/correctness boundary."

**5. Durability.**
L5: "We replicate three times for durability."
L7: "I erasure-code EC(10,4) for 40% overhead surviving 4 losses, tier to replication for hot/small objects, and pick LRC to bound repair bandwidth; durability nines come from fast repair shrinking the unrecoverable-window, not from copy count."

**6. GFS master.**
L5: "Replicate the master for HA."
L7: "Replicated op-log + checkpoints + shadow masters give availability, but the in-memory single master caps file count and dies on small files — which is exactly why Colossus shards metadata over BigTable. I'd name that evolution and when I'd reach for it."

**7. Consistency.**
L5: "S3 is eventually consistent."
L7: "S3 has been strongly read-after-write since Dec 2020 by making the keymap linearizable while keeping data shards immutable — strong consistency is free when only an atomic pointer flip is involved and the bytes never mutate."

---

## Numerical Drills (worked)

**Drill 1 — Erasure-coding overhead & durability nines.**
Compare 3x replication vs EC(10,4) for 1 EB (10^18 bytes) of stored user data.
- 3x: raw stored = 3 EB. Overhead = 200%. Survives 2 shard losses.
- EC(10,4): 14 shards per stripe, raw = 1 EB × 14/10 = **1.4 EB**. Overhead = 40%. Survives **4** losses.
- Hardware saving: 3.0 − 1.4 = **1.6 EB** fewer raw bytes — at ~$15/TB/yr fully loaded that's 1.6×10^6 TB × $15 ≈ **$24M/yr** saved, while *increasing* fault tolerance from 2→4.
- Durability sketch: model shard annual failure rate p and a repair window short enough that P(>4 of 14 fail within window) ≪ P(>2 of 3). With independent failures and hours-scale repair, EC(10,4) comfortably clears **11 nines** (1−1e-11) annual object durability — the design lever is *repair speed* (shrink the window) far more than k/m, because durability ∝ how fast you re-encode after a loss. LRC further helps by making single-shard repair read ~6 shards instead of 10, raising repair throughput.

**Drill 2 — Scheduler throughput & shard count.**
Target: 1 billion scheduled jobs, peak 200K fires/sec, each fire = 1 dedup conditional-write + 1 enqueue.
- Worker side: if a worker does 2K dedup-writes/sec, need 200K/2K = **100 worker instances** at peak; add 50% headroom → ~150.
- Trigger plane: shard so no single owner exceeds, say, 5K fires/sec. 200K / 5K = **40 shards minimum**; round up to 64 (power of two for clean consistent-hash splits) so each owns ~3.1K fires/sec with headroom and tolerates a 2x hot-shard skew before rebalancing.
- Storage of 1B job definitions at ~1KB each = **1 TB** of metadata → fits a sharded KV (64 shards × ~16GB), in-RAM-cacheable hot set.
- Lease store (etcd) write load = 64 shards × renew every 3s = ~21 writes/sec — trivial; etcd handles ~10K writes/sec, so consensus is *not* the bottleneck. This is the number that kills the "leader is a bottleneck" pushback.

**Drill 3 — Doc edit fan-out & latency.**
A doc with 50 concurrent active editors; one user types at 5 keystrokes/sec.
- Per-keystroke server work: receive op → transform against pending (typically 0–few concurrent ops) → persist to op-log → fan-out to other 49 clients. Fan-out = 49 messages/keystroke.
- Aggregate at 50 editors × 5 kps = 250 ops/sec in; broadcast = 250 × 49 ≈ **12.25K messages/sec** out per doc — trivial for one server, so a doc lives on a single owning server (sticky routing) which also conveniently gives the single-server OT linearization for free.
- Latency budget for "feels real-time": local echo is **0ms** (optimistic apply), remote convergence target **<100ms** P50 — dominated by RTT (client→server→client), so co-locate the doc's server near the editing cluster's region and keep transform CPU <1ms/op. The op-log uses group-commit for throughput, but the client ACK fires only after the op is durably appended to a replicated quorum (see GOLD_STANDARD_MOCK). On owner crash, clients replay un-ACKed ops from their local buffer.

---

## Curveballs & "Extend the Design"

**1. Add rich-text formatting (bold/comments/tables) to the OT/CRDT doc.**
Now ops aren't just insert/delete chars — you have attribute ops over ranges. Use a **delta/interval** model (Quill Delta, Yjs XML fragments): formatting is an op type that transforms against insert/delete (an insert inside a bold range inherits or splits the attribute). Tables/embeds become tree-CRDT nodes, not linear sequence — the doc is a hybrid: tree of blocks, each block a sequence CRDT. Comments anchor to character IDs (CRDT) so they survive concurrent edits; in OT, anchors must be transformed too — a common bug source.

**2. End-to-end encrypted collaborative editing.**
The server can't transform ops it can't read → OT (needs server to read ops) breaks. This forces **CRDT**, since merge is structural and can run client-side; server becomes a dumb encrypted-op relay + storage. You lose server-side rebase but gain E2EE. (This is roughly why E2EE collab products are CRDT-based.)

**3. Scheduler must support 1-second-precision *and* 1-year-out schedules together.**
Two-tier timer: a coarse durable store (sharded KV sorted by fireTime) for far-future jobs, and a **hierarchical timing wheel** in memory for the near horizon (next few minutes). A promotion job pulls due-soon jobs from the durable tier into the wheel. The wheel gives O(1) tick for sub-second precision; the KV holds billions of far jobs cheaply. Kafka and Netty use exactly this hierarchical-wheel pattern.

**4. Make object storage multi-region with strong consistency.**
Strong cross-region read-after-write requires synchronous metadata replication (consensus across regions) → adds cross-region RTT to every PUT ack (~100ms+). Most systems instead offer **async cross-region replication (CRR)** with eventual consistency across regions and strong consistency *within* a region. If you truly need global strong consistency, put the keymap on Spanner-style TrueTime with commit-wait and accept the latency; name the tradeoff explicitly.

**5. A job's execution itself must be exactly-once *including external side effects* (charge a credit card).**
Push idempotency to the external system: the execution token becomes the **idempotency key** passed to the payment API (Stripe-style idempotency keys). The scheduler can't make a non-idempotent external call exactly-once; it can only guarantee it passes the same key so the *external* system dedups. If the external system has no idempotency support, you need a saga/outbox with a local committed record before the call and reconciliation after.

**6. 100M users open the same viral doc read-only.**
Split read path: the live OT/CRDT collab path stays small (only active editors on the owning server); read-only viewers get a **periodically snapshotted, CDN-cached** rendered version (every few seconds) — they don't join the op stream. Promote a viewer to editor only on edit intent. This is a read/write-plane split mirroring the object-store metadata/data split.

**7. Tenant wants "run this job, but never two instances overlapping even across schedules."**
Add a per-job **concurrency lease**: before execution acquire a job-scoped lock (TTL'd) in the dedup store; if held, skip or queue this fire. This is distinct from the per-fire dedup token — it's a *mutual-exclusion across fires* guarantee (Quartz's `@DisallowConcurrentExecution`). Lease TTL must exceed max job runtime or a long-running job's lease expires and a second instance starts — so couple it with a heartbeat-renewed lease.

---

## Instant Red Flags (and the fix)

- **"We'll guarantee exactly-once delivery."** → Impossible across a network. Say at-least-once + idempotent effects via dedup token. *(This is the single most common L5 tell.)*
- **"CRDTs are just better, always use them."** → Ignores metadata/tombstone cost and interleaving; OT-single-server is simpler for centralized products. Pick by topology.
- **"Replicate 3x for durability."** at exabyte scale → ignores 200% overhead; lead with erasure coding + tiering.
- **"The master/leader replicates so it's fine."** → misses that a *single* in-memory master caps file count and dies on small files; name Colossus/sharded metadata.
- **"Just retry on failure."** without idempotency → double execution on lost ack.
- **"Wall-clock timestamps order our events."** → clock skew; use logical tokens for correctness, NTP only for punctuality.
- **"S3 is eventually consistent"** (stated as current fact) → wrong since Dec 2020; it's strongly read-after-write.
- **"Lock the document."** → not collaborative editing; serializes per-keystroke RTT.
- **"Backfill all missed cron fires."** as default → thundering-herd stampede; fire-once-resume by default.
- **"Erasure-code every object including 4KB ones."** → small-file IO/metadata blow-up; pack small objects (Haystack/f4) first.
- **"Store the whole doc and diff on save."** → loses concurrent intention; operate on ops, not snapshots.
- **"One global queue of all jobs."** → hot-tenant/SPOF; shard by hash and fair-queue per tenant.

---

## Memorize-Cold Cheat Sheet

**OT vs CRDT**

| Axis | OT (Operational Transformation) | CRDT (sequence: RGA/YATA/LSEQ) |
|---|---|---|
| Convergence mechanism | transform concurrent ops against history | immutable position IDs make ops commute |
| Needs central server? | Effectively yes (linearize → only TP1 needed) | No — P2P / offline native |
| Correctness burden | TP1 (single-server) / TP2 (P2P, hard) | none beyond ID ordering |
| Op size / metadata | compact ops, low metadata | per-element ID + tombstones (bloat) |
| Offline | needs rebase on reconnect | trivial set-merge |
| Pitfall | TP2 bugs, transform complexity | interleaving anomaly, tombstone GC |
| Used by | Google Docs, Jupyter, Etherpad | Figma, Yjs/Automerge, Apple Notes, Linear |
| Pick when | centralized, always-online, server-authoritative | offline-first, P2P, or E2EE |

**Scheduler guarantees**
- Delivery: **at-least-once** (exactly-once impossible). Effect: **effectively-once** via dedup token = hash(jobId, scheduledFireTime), conditional-write.
- Ownership: sharded leases (etcd/ZK/Chubby) + **fencing tokens** (monotonic epoch) → no split-brain double-fire.
- Misfire: default **fire-once-then-resume**; RUN_ALL_MISSED opt-in, dedup-guarded.
- Clock: NTP for punctuality (±1s), logical tokens for correctness — **decouple timing from correctness**.
- Hot tenant: jitter/smear fire times, per-tenant fair queue + rate limit, sub-shard hot keys.
- Far+near horizon: durable sorted KV (far) → **hierarchical timing wheel** (near).

**Erasure coding vs replication**
- 3x replication: 200% overhead, survive 2 losses, simple, cheap repair.
- EC(10,4): 40% overhead, survive 4 losses, costs repair bandwidth/CPU.
- LRC (e.g., Azure 12+2+2): local parity → single-shard repair reads few shards, not all k.
- Durability nines driven by **repair speed** (shrink unrecoverable window), not copy count.
- Tier: replicate hot/small, EC bulk/cold. Pack small files (Haystack/f4) before EC.

**GFS / S3 architecture**
- Metadata/data-plane split. Clients hit metadata for placement, stream bytes **directly** from storage nodes.
- GFS: single in-memory master (~64B/chunk, 64MB chunks), replicated op-log + checkpoints + shadow masters; caps file count → **Colossus** shards metadata over BigTable.
- S3: keymap (object→placement), **strongly read-after-write since Dec 2020** (linearizable index, immutable shards).
- Multipart upload: parallel parts, retry-failed-part-only, stitch on complete; lifecycle-abort incompletes.
- Small-file problem: pack into large append-only volumes + in-memory index, then EC the volume.
