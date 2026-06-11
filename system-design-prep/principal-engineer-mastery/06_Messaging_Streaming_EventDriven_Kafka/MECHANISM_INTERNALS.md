# Messaging & Streaming — Mechanism Internals (L6/L7 Deep Reference)

> The "go one layer deeper" sheet. Assumes you already know what a topic/partition/consumer-group is. This is about the *machinery*: byte layouts, fetch protocols, epoch fences, 2PC control records, and the numbers that make or break a design review.

---

## Why This Matters In The Room

At L6/L7 the interviewer stops accepting "Kafka gives you durability and ordering" and starts probing *how*. The differentiator is whether you can answer: "A broker crashes mid-write — do you lose data? Why or why not?" and reason from segment files, ISR, and high-watermark mechanics rather than vibes.

- **You will be asked to defend a guarantee.** "Exactly-once" is a claim about idempotent producers + transactions + read_committed + sink 2PC working *together*. If you can't name the four pieces and where each breaks, you don't have EOS.
- **The data-loss question is universal.** `acks=all` + `min.insync.replicas` + `unclean.leader.election=false` is the canonical safe triple. Knowing *why* each is necessary (and the exact failure if you drop one) is table stakes.
- **Numbers anchor credibility.** "A partition does ~10s of MB/s; sequential disk + page cache + zero-copy is why a single broker can saturate a 10GbE NIC" reads very differently from "Kafka is fast."
- **The internals reveal scaling limits.** Partition count caps consumer parallelism; rebalance storms, `__consumer_offsets` hot partitions, and ISR shrink/expand thrash are the real operational failure modes — not throughput.

---

## Kafka Storage Internals

**Log = ordered, append-only sequence of records, split into segments.** A partition directory (`topic-0/`) contains:

- **Segment files** `.log` — the actual records. Rolled when `segment.bytes` (default **1 GiB**) is hit or `segment.ms` (default 7 days) elapses. Filename = base offset of first record, zero-padded: `00000000000000368769.log`.
- **Offset index** `.index` — sparse map of `relative_offset → physical_byte_position`. One entry per `index.interval.bytes` (default **4 KB** of log), so it's *sparse*: ~hundreds of entries per GiB segment. Memory-mapped. Lookup = binary search in index to nearest-below entry, then linear scan in `.log`.
- **Time index** `.timeindex` — `timestamp → relative_offset`, enables `offsetsForTimes()` and time-based retention.
- **Transaction index** `.txnindex` — aborted transaction ranges, used by read_committed consumers to skip aborted records.
- **Leader epoch checkpoint** `leader-epoch-checkpoint` — `(epoch → start_offset)` for truncation logic (see replication).

**Record batch format (v2 / magic byte 2).** Records are stored in *batches*, not individually. Batch header carries: baseOffset, batchLength, partitionLeaderEpoch, magic, CRC, attributes (compression codec, transactional flag, control flag), lastOffsetDelta, firstTimestamp, maxTimestamp, **producerId (PID)**, **producerEpoch**, **baseSequence**. Inside: records delta-encoded against the batch (offsetDelta, timestampDelta, key, value, headers). Compression is *per-batch* — the whole batch is one compressed blob, which is also why the broker can do zero-copy: it never decompresses to serve a fetch.

**Log append path:**
1. Producer sends a `ProduceRequest` with one or more batches (already compressed).
2. Leader validates (CRC, sequence numbers for idempotence), assigns offsets, appends to the active segment via `FileChannel.write` → goes into OS **page cache** (not fsync'd by default).
3. Updates the index if `index.interval.bytes` crossed.
4. Acks per `acks` setting. Durability comes from **replication**, not fsync — Kafka deliberately relies on `acks=all` across replicas rather than `flush.messages=1`.

**Page cache + zero-copy `sendfile`.** This is *the* performance story. Writes land in page cache; reads for consumers caught up to the tail are served *from* page cache. On fetch, Kafka calls `sendfile(2)` — kernel copies bytes directly from page cache to the NIC socket buffer, **bypassing user space entirely** (no read into JVM heap, no re-copy). Saves 2 copies + 2 context switches per transfer. This only works because the on-disk format == the on-wire format. Lagging consumers that read cold data force disk reads and evict hot pages — the classic "one slow consumer hurts everyone" cache-pollution problem.

**Retention vs compaction:**
- **Time/size retention** (`cleanup.policy=delete`): delete whole segments older than `retention.ms` (default 7 days) or beyond `retention.bytes`. Never deletes the active segment.
- **Log compaction** (`cleanup.policy=compact`): retains the *latest* value per key. The **log cleaner** thread runs over "dirty" segments, builds an offset-map of key→latest-offset, and rewrites segments keeping only the latest record per key. A **tombstone** (key with `null` value) marks a delete; it's retained for `delete.retention.ms` (default 24h) so consumers have a window to observe the delete, then purged. Compaction guarantees: a consumer reading from offset 0 sees at least the final state of every key. `__consumer_offsets` and most CDC/changelog topics use compaction.

---

## Replication Internals

**Leader/follower model.** Each partition has 1 leader + N-1 followers. *All* reads and writes go through the leader (followers exist for durability + failover, not read scaling — until KIP-392 fetch-from-follower for rack locality). Followers are just *consumers* of the leader: they issue `FetchRequest`s in a tight loop.

**ISR (In-Sync Replica set).** The subset of replicas caught up to the leader. A follower is in ISR if it has fetched up to the leader's log end within `replica.lag.time.max.ms` (default **30s**). If a follower stalls (GC, slow disk, network), the leader removes it from ISR after the timeout — recorded in metadata. When it catches up, it's re-added. **ISR shrink/expand thrash** under load is a real alert.

**High-watermark (HW).** The offset up to which *all* ISR members have replicated. **Consumers can only read up to the HW** — never uncommitted (un-replicated) records. The leader advances HW once the slowest ISR follower acks. This is what makes `acks=all` durable: an ack means "in every ISR member's log," and the HW guarantees a consumer never sees a record that could vanish on leader failure.

**`acks` semantics:**
- `acks=0` — fire and forget, no durability.
- `acks=1` — leader's local log only; **data loss window** if leader dies before followers replicate.
- `acks=all` (`-1`) — all ISR members. Combined with `min.insync.replicas` this is the durable mode.

**`min.insync.replicas` (default 1, set to 2 for safety).** If ISR size drops below this, the leader **rejects produces** with `NotEnoughReplicas`. With RF=3, `min.insync.replicas=2`, `acks=all`: you tolerate 1 broker loss with zero data loss *and* stay available. Lose 2 → producers blocked (CP choice).

**Leader epoch + log truncation (the KIP-101 fix).** Pre-0.11, followers truncated to the leader's HW on becoming follower, which under specific crash interleavings caused **silent log divergence / data loss** (two logs with the same offset but different records). Fix: every leadership change bumps the **leader epoch** (monotonic int). Each record batch is stamped with the leader's epoch. On recovery a follower issues an `OffsetsForLeaderEpoch` request: "what's the last offset of epoch E?" The leader answers, and the follower truncates to exactly the divergence point — not blindly to HW. This deterministically resolves which log is canonical.

**Unclean leader election.** If all ISR replicas are dead and `unclean.leader.election.enable=true`, an *out-of-sync* replica can become leader — recovering availability but **discarding records the dead leader had that this replica never received** → data loss. Default is **false** (CP): partition stays offline until an ISR member returns. Setting it true is an explicit AP trade you must call out.

---

## Producer Internals

**Batching + linger.** The producer accumulates records per-partition in a `RecordAccumulator` of `batch.size` (default 16 KB) buffers. `linger.ms` (default 0) is the max time to wait to fill a batch before sending — raising it to 5–100ms trades latency for throughput + compression ratio. A batch ships when full *or* linger expires. `buffer.memory` (default 32 MB) caps total unsent buffering; exhausting it blocks `send()` for `max.block.ms`.

**`max.in.flight.requests.per.connection`** (default 5). >1 enables pipelining but, *without* idempotence, a retry of an earlier request after a later one succeeded can **reorder**. With idempotence on, ordering is preserved even at 5 in-flight (broker uses sequence numbers to reject/reorder).

**Idempotent producer (PID + sequence numbers).** Enabled via `enable.idempotence=true` (default true since 3.0). On init the producer gets a **Producer ID (PID)** from the broker. Each (PID, partition) has a monotonic **sequence number** starting at 0. The leader tracks the last 5 sequence numbers per PID/partition. On a batch:
- `seq == last+1` → accept.
- `seq <= last` (a **duplicate** from a retry) → ack as success but **don't re-append** → dedup.
- `seq > last+1` (a **gap**) → `OutOfOrderSequence` error.

This gives **exactly-once *per partition* within a single producer session** — defeats the "ack lost on the wire, producer retries, record written twice" failure. It does *not* span sessions or partitions; that's what transactions add.

**Transactions (EOS across partitions, and read-process-write atomicity).** Configured with a `transactional.id`. Adds a **Transaction Coordinator** (a broker, chosen by hashing transactional.id into `__transaction_state`):

1. `initTransactions()` — coordinator fences any prior producer with the same transactional.id by **bumping the producer epoch**. Zombie producers (old epoch) get `ProducerFenced`. This is the cross-session fencing idempotence lacks.
2. `beginTransaction()` — local.
3. As the producer writes to partitions, it registers each partition with the coordinator (`AddPartitionsToTxn`).
4. For read-process-write, `sendOffsetsToTransaction()` writes consumer offsets *into the transaction* (to `__consumer_offsets`) so input-offset-commit and output-produce are atomic.
5. `commitTransaction()` → **two-phase commit**:
   - **Phase 1:** coordinator writes `PREPARE_COMMIT` to `__transaction_state`.
   - **Phase 2:** coordinator writes a **control record** (a `COMMIT` marker, a special batch with the control flag set) to *every* partition the txn touched, then writes `COMPLETE_COMMIT` to its state log.
   - Control records are invisible to applications but tell consumers the txn outcome.

**`read_committed` isolation.** A read_committed consumer:
- Buffers records and only delivers up to the **Last Stable Offset (LSO)** — the offset before the earliest still-open transaction. Open transactions *block* consumption of everything after them (a long-running txn = consumer lag, even if later txns committed).
- Uses the `.txnindex` (aborted txn ranges) to **filter out aborted records** entirely.
- `read_uncommitted` (default) ignores all of this and delivers everything up to HW.

EOS = idempotent producer (no dup within session) + transactions (atomic multi-partition + offset commit + fencing) + read_committed (don't read aborted/uncommitted) + an idempotent or transactional **sink**. Drop any one and "exactly once" becomes "at least once with extra steps."

---

## Consumer Group Internals

**Group Coordinator.** A broker (selected by hashing `group.id` into a `__consumer_offsets` partition) that manages membership, rebalances, and stores committed offsets.

**Join/rebalance protocol:**
1. **FindCoordinator** → locate the group's coordinator.
2. **JoinGroup** — all members send; coordinator picks the first as **group leader**, returns the full member list + subscriptions to it.
3. The leader (a *client*, not the broker) runs the **partition assignor** locally and returns the assignment in **SyncGroup**; the coordinator distributes each member its slice.
4. **Heartbeats** (`heartbeat.interval.ms`, default 3s) keep membership alive. Miss for `session.timeout.ms` (default 45s) → member evicted → rebalance. `max.poll.interval.ms` (default **5 min**) — if `poll()` isn't called within it (slow processing), the member is considered dead and leaves.

**Eager vs cooperative (incremental) rebalancing:**
- **Eager** (`RangeAssignor`, `RoundRobinAssignor`): **stop-the-world** — *every* member revokes *all* partitions, then everyone rejoins and gets a fresh assignment. A rebalance halts the whole group's consumption. Adding one consumer to a 100-partition group pauses all 100.
- **Cooperative / incremental** (`CooperativeStickyAssignor`, default in Streams; KIP-429): rebalance in two passes — members keep partitions they'll retain and only **revoke the specific partitions being reassigned**. Unaffected partitions keep flowing. Massively reduces rebalance impact for large/elastic groups. **Static membership** (`group.instance.id`, KIP-345) goes further: a member that restarts within `session.timeout.ms` keeps its assignment with **no rebalance at all** — critical for rolling restarts.

**Offset commit semantics:**
- **Auto-commit** (`enable.auto.commit`, every `auto.commit.interval.ms`=5s) — commits in `poll()`; can commit offsets for records *not yet processed* → **at-most-once risk** on crash, or reprocessing → at-least-once depending on timing. Fine for tolerant workloads, dangerous otherwise.
- **Manual** `commitSync` / `commitAsync` — commit *after* processing for **at-least-once**. To approach exactly-once outside Kafka transactions, store offset + result **atomically in the same external store** (transactional outbox / offset-in-sink pattern).
- Committed offset = **next offset to read** (last processed + 1).

**`__consumer_offsets`.** Internal compacted topic, default **50 partitions**, RF 3. Key = `(group, topic, partition)`, value = `(offset, metadata, timestamp)`. Compaction keeps the latest commit per key. A hot consumer group (very frequent commits) can make one of these 50 partitions a hotspot.

**Assignment strategies:**
- **RangeAssignor** (default, per-topic): assigns contiguous partition ranges per topic — can **skew** (consumer 0 gets the extra partition of every topic).
- **RoundRobinAssignor**: round-robins all partitions across all members — balanced but full reshuffle on change.
- **StickyAssignor / CooperativeStickyAssignor**: balanced *and* minimizes movement between rebalances (preserves prior assignment where possible).

---

## KRaft vs ZooKeeper Metadata

**ZooKeeper era (legacy).** ZK stored cluster metadata: broker registration, topic/partition config, ACLs, and the **controller election** (one broker is controller, elected via an ephemeral ZK znode). Problems: metadata changes propagate as ZK watches + full `UpdateMetadata`/`LeaderAndIsr` RPC fan-out; **controller failover** requires reading all metadata back from ZK (slow with 100Ks of partitions — minutes); two systems to operate, separate security models, and a hard ceiling around ~200K partitions/cluster.

**KRaft (KIP-500, production-ready 3.3, ZK removal in 4.0).** Metadata lives in an internal **`@metadata` log** managed by a **Raft quorum of controllers**. Key shifts:
- Metadata is an **event-sourced log**; brokers are *followers* that replay it and cache state. No more full-snapshot fan-out — brokers apply deltas.
- **Controller failover is near-instant**: the new controller already has the metadata log (it's a quorum member), no ZK re-read.
- Scales to **millions of partitions**; recovery and metadata propagation are an order of magnitude faster.
- Single system, single security/config model. Controllers can be dedicated or co-located.

Talking point: KRaft turns metadata into "Kafka eating its own dog food" — the same replicated-log primitive that powers topics now powers the control plane.

---

## Flink Checkpoint Internals

**Chandy-Lamport with barriers (asynchronous snapshots).** Flink injects **checkpoint barriers** into the source streams at the `JobManager`'s checkpoint coordinator's request. A barrier carries a checkpoint ID and flows *with* the data through the DAG. When an operator receives barrier-n on all its input channels, it snapshots its state (to the **state backend**, e.g. RocksDB → durable store like S3/HDFS) and forwards barrier-n downstream. When all sinks ack barrier-n, the checkpoint is complete and durable. The snapshot is **asynchronous** — operators upload state in the background while continuing to process.

**Barrier alignment (aligned vs unaligned):**
- **Aligned** (classic): an operator with multiple inputs that receives barrier-n on input A **buffers** further A-records until barrier-n arrives on input B (it "aligns" the barriers). Guarantees the snapshot reflects exactly "all records before barrier-n, none after" → clean **exactly-once**. Cost: under **backpressure**, alignment buffering stalls — checkpoints can take minutes or time out.
- **Unaligned** (KIP-equivalent FLIP-76): the operator snapshots **immediately** on the first barrier and includes the **in-flight buffered records** (the data between barriers) *as part of the checkpoint state*. Decouples checkpoint duration from backpressure → fast, reliable checkpoints under load, at the cost of larger checkpoint size. Use when backpressure is causing checkpoint failures.

**Exactly-once sink via 2PC (`TwoPhaseCommitSinkFunction`).** Flink's end-to-end EOS to an external system:
- On each checkpoint, the sink **pre-commits** (writes data to a transaction / staging area but doesn't make it visible) — Phase 1.
- When the checkpoint **completes** (coordinator notifies all operators), the sink **commits** the transaction → data becomes visible — Phase 2.
- On failure before commit, Flink restores from the last checkpoint and the pre-committed-but-uncommitted transactions are **aborted**. Kafka sink uses Kafka transactions; the `transaction.timeout.ms` must exceed max checkpoint interval + recovery, or transactions expire and you lose data.

**Watermark generation + propagation.** A **watermark(t)** asserts "no event with timestamp ≤ t will arrive after this." Sources (or a `WatermarkStrategy`) emit watermarks, typically `maxSeenTimestamp - boundedOutOfOrderness` (e.g. allow 5s lateness). Watermarks flow downstream like barriers. At an operator with **N inputs, the output watermark = min of all input watermarks** (you can't claim completeness past your slowest source). Watermarks **fire event-time windows and timers**. Events later than the current watermark are **late** — dropped or routed to a **side output**. A single stalled/idle partition holds back the min-watermark and **stalls all event-time progress** → the `withIdleness` setting marks idle sources so they stop dragging the min down.

---

## Throughput & Sizing Math

**Single partition throughput.** A partition is the unit of parallelism *and* ordering, served by one leader thread. Realistic sustained: **~10 MB/s** conservative, up to several×10 MB/s on good hardware. **Partition count = max consumer parallelism** in a group (idle consumers beyond partition count).

**Partition count sizing.** Rule of thumb: `partitions = max(target_throughput / per_partition_throughput, target_consumer_parallelism)`. E.g. 500 MB/s target ÷ 10 MB/s ≈ **50 partitions** minimum. But don't over-shard: each partition = open file handles, memory, replication overhead, and longer controller/rebalance times. Old ZK ceiling ~**4K partitions/broker**, ~200K/cluster; KRaft pushes to millions.

**Replication overhead.** RF=3 means **3× write amplification** and 3× storage. A 100 MB/s ingest topic = 300 MB/s of disk write + cross-broker replication traffic. NIC matters: 10 GbE ≈ 1.25 GB/s theoretical.

**Storage / retention.** `bytes_stored = ingest_rate × retention × RF`. 100 MB/s × 7 days × 3 = 100e6 × 604800 × 3 ≈ **181 TB**. This is why retention is a first-class cost lever.

**Consumer lag math.** `time_to_drain = lag_messages / (consume_rate − produce_rate)`. If producers outpace consumers, lag grows unbounded → add partitions + consumers (in lockstep — consumers > partitions is wasted).

**Index sizing.** Sparse offset index ≈ one 8-byte entry per `index.interval.bytes` (4 KB) → ~**2 MB of index per 1 GiB segment**. Memory-mapped, cheap.

**Latency budget (p99).** Producer linger + batching (0–100ms) + replication to ISR (acks=all adds the slowest follower RTT) + consumer poll interval. `acks=all` typically adds single-digit to low-tens of ms vs `acks=1`.

---

## The Internals Questions That Separate L7

**Q1. A producer sends a record, the leader appends it and acks (`acks=1`), then the leader crashes before any follower replicated it. What happens?**
The record is **lost**. With `acks=1` the ack only proves the leader's local log. On failover, a follower (which never got the record) becomes leader; its log end is *before* that record. The producer got a success it can't rely on. Fix: `acks=all` + `min.insync.replicas=2` so an ack means "in ≥2 logs," and HW never advances past un-replicated data, so no consumer ever saw it either.

**Q2. Walk me through how leader epochs prevent the log-divergence data loss that plain HW-based truncation caused.**
Pre-KIP-101, a follower rejoining truncated to the leader's HW. Under a crash where a follower had records past the HW that the new leader lacked (or vice versa), both logs could end up with the *same offset holding different records* — silent divergence. With leader epochs, each batch is stamped with the epoch of the leader that wrote it. On rejoin the follower asks `OffsetsForLeaderEpoch(E)` → "last offset you had for epoch E." It truncates to exactly that boundary, deterministically discarding only records from epochs the new leader never committed. The epoch acts as a fence between leadership regimes.

**Q3. Idempotent producer guarantees exactly-once. True or false — and scope it precisely.**
False as stated. It guarantees **no duplicates per (PID, partition) within a single producer session**, via monotonic sequence numbers the leader dedups against (last-5 cache). It does **not** survive a producer restart (new PID), does **not** span partitions, and does **not** make multi-partition writes atomic. For those you need **transactions** (transactional.id → stable PID across sessions, producer-epoch fencing of zombies, control records for atomic multi-partition commit). "Exactly once" end-to-end also needs read_committed and an idempotent/transactional sink.

**Q4. Explain the two-phase commit in a Kafka transaction and what a `read_committed` consumer does with it.**
The Transaction Coordinator first writes `PREPARE_COMMIT` to `__transaction_state` (phase 1, the durable decision), then writes a **COMMIT control record** to every partition the transaction wrote to (phase 2), then `COMPLETE_COMMIT`. Control records are special batches invisible to apps. A read_committed consumer only delivers up to the **Last Stable Offset** (before the oldest open txn) and uses the partition's `.txnindex` to skip aborted records. Consequence: a long-open transaction blocks read_committed consumers from advancing past it even if later txns committed — a real latency trap.

**Q5. Why does eager rebalancing hurt, and how does cooperative rebalancing fix it without sacrificing correctness?**
Eager rebalance is stop-the-world: every member revokes *all* partitions and rejoins, so the entire group halts consumption for the rebalance duration — adding one consumer to a 200-partition group pauses all 200. Cooperative (incremental, KIP-429) does two rounds: members keep partitions they'll retain and revoke only the partitions actually moving; unaffected partitions never stop. Correctness holds because a partition is never owned by two members simultaneously — the revoke completes before the new owner takes it. Static membership avoids the rebalance entirely for restarts within session timeout.

**Q6. How does zero-copy work and what breaks it?**
Kafka serves fetches with `sendfile(2)`: the kernel DMA-copies bytes straight from **page cache** to the **socket buffer**, skipping the JVM heap and saving 2 copies + 2 context switches. It works because on-disk format == on-wire format and batches are stored already-compressed. It **breaks** when: (a) TLS is on (encryption forces data through user space — measurable throughput hit), (b) the consumer reads cold data not in page cache (disk seek + cache pollution evicting hot tail pages, hurting other consumers), or (c) broker-side re-compression/format conversion for old-client compatibility.

**Q7. Walk a Flink job's end-to-end exactly-once on failure.**
Barriers flow from sources through the DAG; each operator snapshots state to the durable backend on receiving aligned barrier-n and forwards it. Sinks pre-commit external transactions on checkpoint (phase 1). When the coordinator confirms checkpoint-n complete, sinks commit (phase 2). On failure, Flink restores all operator state from the last *completed* checkpoint and replays sources from the offsets in that checkpoint; pre-committed-but-uncommitted sink transactions are aborted. Net: every record's effect appears exactly once downstream. Gotcha: Kafka sink `transaction.timeout.ms` must exceed checkpoint interval + recovery, else transactions expire → loss.

**Q8. Aligned vs unaligned checkpoints — when do you switch, and what do you trade?**
Aligned buffers faster inputs until barriers meet on all channels, so the snapshot is a clean "everything before the barrier" cut → smaller checkpoints, clean exactly-once. But under backpressure the alignment buffering stalls and checkpoints time out. Unaligned snapshots immediately on the first barrier and persists the **in-flight buffered records** as part of state, decoupling checkpoint time from backpressure → reliable checkpoints under load, at the cost of larger checkpoint size and more state to restore. Switch to unaligned when backpressure is causing checkpoint failures; keep aligned when checkpoints are healthy and you want minimal state.

**Q9. With N input channels carrying different watermarks, what's the operator's output watermark and why does one idle partition stall the job?**
Output watermark = **min over all input watermarks** — you can't assert completeness up to time t until *every* source confirms it. An idle (no-data) partition never advances its watermark, so the min stays pinned and **event-time windows/timers never fire** across the whole job. Fix: `withIdleness(timeout)` marks a source idle so it's excluded from the min computation, letting active sources drive progress. The trade is that a truly-late record from a "temporarily idle" source may be dropped.

**Q10. RF=3, `min.insync.replicas=2`, `acks=all`. Two brokers holding replicas of a partition die. What happens to producers and consumers, and what's the recovery?**
ISR drops to 1 < min.insync.replicas=2, so the leader **rejects produces** with `NotEnoughReplicas` — the partition is write-unavailable (CP choice: consistency over availability). Consumers can still read up to HW. Recovery: bring a failed broker back; it re-fetches from the leader, catches up within `replica.lag.time.max.ms`, rejoins ISR → ISR=2 → produces resume. If you'd enabled `unclean.leader.election`, you'd instead trade this for availability by promoting an out-of-sync replica and accepting data loss.

---

## Memorize-Cold Internals Cheat Sheet

| Mechanism | Key fact / number |
|---|---|
| Segment roll | `segment.bytes` 1 GiB / `segment.ms` 7d; filename = base offset |
| Offset index | sparse, 1 entry / `index.interval.bytes` 4 KB; mmap'd binary search |
| Record batch | v2; carries PID, producerEpoch, baseSequence; per-batch compression |
| Durability source | replication via `acks=all`, **not** fsync |
| Zero-copy | `sendfile` page cache → NIC; broken by TLS / cold reads / format conversion |
| Compaction | latest value per key; tombstone retained `delete.retention.ms` 24h |
| ISR lag timeout | `replica.lag.time.max.ms` = 30s |
| High-watermark | min replicated offset across ISR; consumers read ≤ HW only |
| Safe durable triple | `acks=all` + `min.insync.replicas=2` (RF=3) + unclean election off |
| Leader epoch | bumped per leadership change; `OffsetsForLeaderEpoch` → exact truncation point |
| Unclean election | default **false** (CP); true = AP + data loss |
| Idempotence scope | per (PID, partition), per session; last-5 seq dedup |
| Seq number rules | `=last+1` accept; `≤last` dedup-ack; `>last+1` OutOfOrderSequence |
| Transactions | transactional.id → stable PID + epoch fencing; coordinator in `__transaction_state` |
| Txn 2PC | PREPARE_COMMIT → COMMIT control records to partitions → COMPLETE_COMMIT |
| read_committed | delivers ≤ Last Stable Offset; `.txnindex` filters aborted |
| Producer batching | `batch.size` 16 KB, `linger.ms` 0, `buffer.memory` 32 MB |
| max.in.flight | 5; safe ordering only with idempotence on |
| Group timeouts | heartbeat 3s, session 45s, max.poll.interval 5 min |
| Rebalance | eager = stop-the-world; cooperative (KIP-429) = incremental; static membership = no rebalance on restart |
| Committed offset | = last processed + 1 (next to read) |
| `__consumer_offsets` | 50 partitions, compacted, RF 3 |
| Assignors | Range (skew), RoundRobin (balanced/reshuffle), CooperativeSticky (default Streams) |
| KRaft | metadata in `@metadata` Raft log; instant controller failover; millions of partitions |
| Flink snapshot | Chandy-Lamport barriers; async upload to state backend |
| Aligned vs unaligned | aligned = clean cut, stalls under backpressure; unaligned = persists in-flight, fast under load |
| Flink EOS sink | TwoPhaseCommit: pre-commit on checkpoint, commit on completion notification |
| Watermark merge | output = **min** of input watermarks; idle partition stalls → `withIdleness` |
| Partition throughput | ~10 MB/s conservative; = max consumer parallelism |
| Storage sizing | ingest × retention × RF (100 MB/s × 7d × 3 ≈ 181 TB) |
