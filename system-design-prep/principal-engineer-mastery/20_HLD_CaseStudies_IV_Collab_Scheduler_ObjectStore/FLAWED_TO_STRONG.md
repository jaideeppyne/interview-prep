# Flawed to Strong — Collaborative Editing, Scheduler, Object Store

Use these drills after reading the mocks. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: OT as a dumb relay

**Weak answer:**

> Clients send edits; the server broadcasts them to peers.

**Why it fails:**

Concurrent positional ops on different replicas diverge — two users at the same `baseRev` produce different documents without transformation.

**Interviewer pushback:**

> User A inserts at pos 2 while User B deletes at pos 2 — what does each replica show?

**Strong repair:**

Server is a **sequencer**: impose total order, transform each op against ops since client's `baseRev` (TP1), append to oplog, broadcast transformed op; clients buffer until ack (Jupiter model).

**One-sentence lesson:**

Collaborative editing needs either OT with a sequencer or CRDTs — broadcast alone does not converge.

## Drill 2: "We need TP2 for OT"

**Weak answer:**

> Implement full peer-to-peer OT with transform along every path.

**Why it fails:**

TP2 is notoriously hard; most P2P OT implementations are subtly broken; Google Docs deliberately avoids it.

**Interviewer pushback:**

> Why does Google Docs only need TP1?

**Strong repair:**

Central sequencer collapses N×N peer transforms to client↔server only; every client transforms against the single authoritative stream, never divergent peer histories — say this explicitly in the interview.

**One-sentence lesson:**

The sequencer is not just scaling — it sidesteps TP2 and makes OT tractable.

## Drill 3: Scheduler exactly-once jobs

**Weak answer:**

> The scheduler guarantees exactly-once execution.

**Why it fails:**

A crash after side effects but before ack cannot be distinguished from no execution — exactly-once across a crash boundary is impossible.

**Interviewer pushback:**

> Leader dies after firing a payment job but before marking it done. What happens?

**Strong repair:**

At-least-once delivery with `hash(jobId, scheduledTime)` idempotency key, explicit **misfire policy** (FIRE_NOW / catch-up / skip), deterministic jitter against thundering herds, and audit log.

**One-sentence lesson:**

Schedulers promise at-least-once plus idempotent workers — call it "effectively-once," not exactly-once.

## Drill 4: Shard lease without fencing

**Weak answer:**

> Each scheduler shard holds an etcd lease; only the lease holder scans its jobs.

**Why it fails:**

A zombie old owner can double-fire after partition heals — the split-brain bug the scheduler mock warns about; lease alone does not stop a paused process.

**Interviewer pushback:**

> Old leader's lease expired but it hasn't noticed — can it still enqueue a fire?

**Strong repair:**

Attach monotonic **fencing token** (etcd mod revision) to every fire write; downstream queue/DB rejects stale tokens; combine with idempotency key so duplicate fires are no-ops.

**One-sentence lesson:**

Lease picks the owner; fencing token stops the zombie from doing harm.

## Drill 5: Object store as DB BLOB rows

**Weak answer:**

> Store file bytes in Postgres rows with replication.

**Why it fails:**

Won't scale to petabytes; couples metadata consistency with byte throughput; no chunk placement or repair semantics.

**Interviewer pushback:**

> How do GFS/S3 actually split responsibilities?

**Strong repair:**

**Metadata plane** (namespace, chunk map, permissions) on strongly-consistent service; **data plane** as fixed-size content-addressed chunks on object/chunk servers; clients stream bytes directly to data plane, bypassing metadata on reads/writes.

**One-sentence lesson:**

Object stores always split small hot metadata from huge cold bytes.

## Drill 6: "11 nines" handwave

**Weak answer:**

> Replicate 3× and we get eleven nines durability.

**Why it fails:**

A slogan without math; interviewers probe whether you understand correlated failure and repair windows — the missing MTTDL derivation flagged for this folder.

**Interviewer pushback:**

> Put a number on it — what does 11 nines mean for 10 million objects?

**Strong repair:**

Frame as design target: EC 6+3 across independent failure domains, continuous checksum scrub, prioritized fast re-replication; "10M objects → expect ~1 loss per 10,000 years" after repair-speed assumptions; master off data path so throughput isn't metadata-bound.

**One-sentence lesson:**

Durability is failure-domain independence plus fast repair, then you earn the right to quote nines.

## Drill 7: Master on the data path

**Weak answer:**

> All reads and writes go through the metadata master.

**Why it fails:**

Master becomes throughput bottleneck; GFS/HDFS deliberately stream bytes client ↔ chunkserver directly.

**Interviewer pushback:**

> Then what is the master actually for?

**Strong repair:**

Master/NameNode holds namespace + chunk→location map; client fetches locations then streams to chunkservers; master handles metadata ops, lease/grants, repair orchestration — not byte proxying.

**One-sentence lesson:**

The master is a metadata brain, not a data pipe — that's why single-master GFS was viable.

## Drill 8: Erasure coding everywhere

**Weak answer:**

> Use Reed–Solomon EC for all data — half the storage of 3× replication.

**Why it fails:**

Ignores **repair amplification**: reconstructing one lost chunk reads k survivors over the network; degraded reads are slower — EC's hidden cost.

**Interviewer pushback:**

> When do you keep 3× replication instead?

**Strong repair:**

3× for hot/small/latency-sensitive; EC (6+3) for cold/large; rack-aware placement; throttle repair bandwidth; LRC for cheaper local reconstruction — match encoding to access pattern.

**One-sentence lesson:**

EC buys storage efficiency; replication buys read latency and repair simplicity — pick per tier.