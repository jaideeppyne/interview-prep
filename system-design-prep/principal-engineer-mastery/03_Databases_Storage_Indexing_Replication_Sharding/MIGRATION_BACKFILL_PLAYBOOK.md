# Migration and Backfill Playbook

Principal interviews often become brownfield: the system already exists and must change safely. Use this playbook when moving schemas, stores, indexes, partition keys, or event contracts.

## The Safe Migration Shape

1. Define invariant and rollback target.
2. Add new schema/store/index in parallel.
3. Dual-write or write-through from the old path.
4. Backfill historical data.
5. Shadow-read and compare.
6. Gradually route reads to the new path.
7. Freeze writes briefly only if the invariant requires it.
8. Monitor mismatch, latency, error rate, cost, and lag.
9. Cut over.
10. Keep old path until rollback window expires.
11. Remove old path with an ADR and explicit owner.

## Dual-Write Risk

Dual-write can create divergence:

```text
write old succeeds
write new fails
caller sees success
systems diverge
```

Safer options:

- transactional outbox,
- change-data-capture from old source,
- idempotent replay into new store,
- single writer that records migration status,
- reconciliation job with mismatch budget.

## Backfill Mechanics

Backfill must be:

- idempotent,
- resumable,
- rate-limited,
- checkpointed,
- observable,
- safe against source-of-truth changes during the run.

Checkpoint example:

```text
table: backfill_checkpoint
job_name
partition_id
last_processed_key
rows_processed
mismatches
updated_at
status
```

## Shadow Compare

Compare old and new reads before serving users from the new path.

Metrics:

- mismatch rate,
- missing row/object count,
- stale version count,
- p50/p95/p99 read latency,
- write amplification,
- backfill lag,
- error rate by partition.

Set a cutover threshold:

```text
Cut over only when mismatch_rate < 0.01% for 7 days
and p99 latency regression < 20%
and no critical partitions have lag > 10 minutes.
```

## Online Schema Change

Safe order:

1. Add nullable column / new table.
2. Deploy code that can read old and new.
3. Start writing new field.
4. Backfill old rows.
5. Deploy code that requires new field.
6. Add constraint after validation.
7. Drop old field later.

Never:

- add a non-null column with no default to a hot table without planning,
- backfill unthrottled,
- build a huge index without understanding lock/IO impact,
- remove old code in the same deploy as cutover.

## Partition-Key Migration

Hard because data must move and query routing changes.

Plan:

- create new partition map,
- write new records to new partitioning,
- replay old records to new partitioning,
- route reads through a resolver that knows old/new location,
- compare results,
- cut traffic by tenant/range/cohort,
- keep repair job until no old partitions are read.

## Rollback Questions

Answer these before migration:

- What if the new store is slower?
- What if mismatch rate spikes?
- What if backfill corrupts data?
- What if dual-write fails for 1% of writes?
- What if a customer requests deletion during backfill?
- How long is the rollback window?
- Who owns cleanup?

## Interview Sound Bite

```text
I would not big-bang the migration. I would add the new path in parallel, feed it through CDC/outbox, backfill idempotently with checkpoints, shadow-compare old and new reads, cut over gradually with rollback thresholds, and keep reconciliation running until the old path is retired.
```
