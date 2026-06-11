# Mechanism Internals — Collaborative Editing, Scheduler, Object Storage

## Why This Matters In The Room

Class 20 systems are advanced because the hardest parts are correctness mechanisms, not boxes: edit convergence, scheduler ownership, and object durability. Principal candidates must explain the actual invariants.

## Collaborative Editing Internals

### OT correctness invariants

Operational Transformation must preserve:

- Convergence: same operations eventually produce same document state.
- Intention preservation: an operation still applies to the user's intended context.
- Causality preservation: operations generated after seeing another operation are ordered after it.

Naive index-based relay fails:

```text
Doc: AC
User A: insert B at 1 -> ABC
User B: insert X at 1 -> AXC
Raw relay can produce ABXC on one client and AXBC on another.
```

Server-side OT repair:

```text
1. Sequence A first: ins(B,1), rev R+1.
2. B arrives with base rev R.
3. Transform B against A: ins(X,1) -> ins(X,2).
4. Apply transformed op: ABXC.
5. Broadcast transformed op and authoritative revision.
```

### CRDT mechanics

CRDT text structures avoid positional collision by giving characters stable IDs.

```text
A(id=1) C(id=9)
B inserted between 1 and 9 with id=(siteA, counter5)
X inserted between 1 and 9 with id=(siteB, counter3)
Deterministic ID ordering converges without a central transformer.
```

Costs:
- per-character metadata,
- tombstones or compaction,
- harder memory management,
- easier offline/multi-master merge.

Decision rule:
- Server-mediated editor with bounded active collaborators: OT is lean and proven.
- Local-first, peer-to-peer, long offline editing: CRDT is usually better.

## Scheduler Internals

### Ownership invariant

For each schedule shard, exactly one active owner may claim due jobs at a time.

Use:
- shard ownership table with lease expiry,
- monotonic fencing token,
- owner heartbeat,
- idempotent job execution key.

Claim query shape:

```sql
UPDATE jobs
SET status = 'CLAIMED',
    owner_id = :worker,
    claim_token = :token,
    claimed_at = now()
WHERE job_id = :job
  AND status IN ('READY', 'RETRY')
  AND next_run_at <= now()
  AND (claim_expires_at IS NULL OR claim_expires_at < now());
```

### Effectively exactly-once scheduling

Schedulers usually cannot guarantee exactly-once side effects. The practical contract is:

- at-least-once triggering,
- idempotent job handler,
- dedupe key per logical fire,
- retries with bounded backoff,
- execution audit log,
- reconciliation for stuck/late jobs.

Logical fire key:

```text
job_id + scheduled_fire_time + schedule_version
```

### Misfire policy

If the scheduler was down from 10:00 to 10:20 and a job runs every minute, choose explicitly:

| Policy | Behavior | Use when |
|--------|----------|----------|
| Skip missed | Fire next future run only | dashboards, polling |
| Catch up all | Run all 20 missed fires | billing, compliance |
| Coalesce | Run once for the missed window | aggregation, reports |

## Object Store Internals

### Metadata/data-plane split

Metadata service owns:
- bucket/object namespace,
- version pointers,
- ACLs,
- object manifest,
- chunk placement,
- lifecycle policy.

Data plane owns:
- chunk upload/download,
- replication/erasure coding,
- checksum verification,
- repair.

Principal signal: metadata is the bottleneck for namespace and listing; data plane is the bottleneck for throughput and repair bandwidth.

### Erasure coding math

Example `10+4` Reed-Solomon:

```text
10 data fragments + 4 parity fragments = 14 total
Storage overhead = 14 / 10 = 1.4x
Can tolerate any 4 fragment failures.
```

Replication 3x:

```text
Storage overhead = 3.0x
Can tolerate 2 replica failures, depending on placement.
```

Trade-off:
- replication is faster and simpler for hot/small objects,
- erasure coding is cheaper for cold/large objects but repair reads/writes more fragments.

### Read-after-write semantics

Define per operation:

| Operation | Possible guarantee |
|-----------|--------------------|
| New object PUT | read-after-write consistency |
| Overwrite existing object | strong, eventual, or versioned |
| Delete | tombstone + version visibility rules |
| List | often weaker than point read |

Do not say "S3-like" without specifying overwrite/list behavior.

### Repair loop

1. Detect missing/corrupt fragment via heartbeat, scrub, checksum mismatch.
2. Prioritize by durability risk and object hotness.
3. Reconstruct from surviving fragments.
4. Write replacement fragment to a different failure domain.
5. Update placement metadata transactionally.
6. Rate-limit repair so customer traffic is not starved.

## Memorize-Cold Cheat Sheet

- OT transforms positional operations against unseen concurrent operations.
- CRDT assigns stable IDs and converges by merge, with metadata/tombstone cost.
- Scheduler guarantee is at-least-once trigger + idempotent effect, not magic exactly-once.
- Misfire policy must be explicit.
- Object store metadata plane and data plane scale differently.
- `10+4` erasure coding is `1.4x` storage overhead and tolerates 4 fragment failures.
- Read-after-write, overwrite, delete, and list can have different consistency guarantees.
