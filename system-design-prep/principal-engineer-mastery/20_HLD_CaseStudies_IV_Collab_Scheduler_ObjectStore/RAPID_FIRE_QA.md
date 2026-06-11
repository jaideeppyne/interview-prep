# Rapid-Fire Q&A — Collaborative Editing, Distributed Job Scheduler, Object Storage
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff HLD flashcard bank. Read the **Q**, answer aloud, then check the **A**. Answers are deliberately terse — expand them in the room.

---

## Collaborative Editing

**Q [must]:** What core problem does a real-time collaborative editor solve?
**A:** Letting many users concurrently mutate one shared document and have every replica converge to the same state, despite arbitrary network ordering and latency.

**Q [must]:** Why can't you just send raw character offsets between clients?
**A:** Concurrent edits shift offsets; an insert at index 5 on one client invalidates the index another client computed before seeing that insert, so naive offsets corrupt the doc.

**Q [must]:** What is Operational Transformation (OT) in one sentence?
**A:** A technique that transforms an incoming operation against concurrent operations it didn't see, adjusting its parameters (e.g. position) so applying it yields a convergent result.

**Q [must]:** State the OT correctness properties TP1 and TP2.
**A:** TP1: for two concurrent ops, transforming each against the other and applying in either order yields the same state. TP2: transformation functions compose consistently regardless of the order multiple concurrent ops are transformed against each other.

**Q [must]:** Why is TP2 notoriously hard?
**A:** It must hold for *any* combination/order of 3+ concurrent ops; getting it wrong causes subtle divergence, which is why most production OT systems sidestep it with a central server that linearizes ops.

**Q [must]:** How does Google Docs avoid needing TP2?
**A:** A central server imposes a total order on operations, so clients only ever transform against a known linear history — pairwise TP1 suffices, no TP2 required.

**Q [must]:** What is a CRDT?
**A:** A Conflict-free Replicated Data Type: a data structure whose merge operation is commutative, associative, and idempotent, so replicas converge regardless of message order or duplication — no transformation needed.

**Q [must]:** Contrast the OT and CRDT mental models.
**A:** OT keeps simple data (a string) and adds smart transformation logic. CRDT keeps dumb merge logic and pushes complexity into rich metadata-bearing data structures (unique IDs per element).

**Q [must]:** Name a sequence CRDT used for text.
**A:** RGA (Replicated Growable Array), Logoot, LSEQ, Treedoc, or Yjs's YATA — all assign each character a globally unique, totally-orderable position identifier.

**Q [must]:** How does a sequence CRDT decide character ordering?
**A:** Each char gets a unique position ID (often a fractional/dense path between neighbors plus a site ID tiebreaker); ordering the IDs reconstructs the text deterministically on every replica.

**Q [must]:** What is the "interleaving" problem in text CRDTs?
**A:** When two users concurrently insert runs of text at the same spot, some CRDT algorithms interleave the characters into garbage; YATA and Fugue are designed specifically to avoid interleaving.

**Q [must]:** Why do CRDTs need tombstones?
**A:** A deleted element can't be physically removed immediately because a concurrent operation may still reference it; you mark it deleted (tombstone) so merges remain well-defined.

**Q [must]:** What's the cost of tombstones and how is it mitigated?
**A:** Unbounded metadata growth — the doc never shrinks. Mitigations: garbage-collect tombstones once all replicas have acknowledged (causal stability), or periodically compact via a coordinated snapshot.

**Q [must]:** When is it safe to GC a tombstone?
**A:** When you can prove no future operation from any replica can causally reference it — typically when the deletion is in the causal past of every replica's known frontier (causal stability).

**Q [must]:** OT vs CRDT: which is more bandwidth/memory efficient on the wire?
**A:** OT — operations are tiny (op + position). CRDTs carry per-element unique IDs and tombstones, so the same edit history costs more storage and bandwidth.

**Q [must]:** OT vs CRDT: which better supports peer-to-peer / offline-first?
**A:** CRDT — it converges without a central sequencer, so true P2P and long offline merges work naturally; classic OT leans on a central server for sane ordering.

**Q [must]:** Which approach do Google Docs and Etherpad use?
**A:** OT with a central server (Google Docs uses a Jupiter-style OT; Etherpad uses changeset-based OT).

**Q [must]:** Which real systems use CRDTs?
**A:** Figma, Apple Notes, Redis (CRDT-based active-active), Automerge and Yjs libraries, Riak — favored where offline/P2P or library-embeddable convergence matters.

**Q [must]:** What is the Jupiter algorithm?
**A:** A client-server OT model where each client maintains a 2D state space against the server; the server transforms ops against the client's unacknowledged history, reducing the general OT problem to pairwise transforms.

**Q [must]:** Describe the server's role as a "sequencer" in collaborative editing.
**A:** It receives ops, assigns a monotonic revision number (total order), transforms each against ops the sender hadn't seen, applies it, and broadcasts the canonical transformed op + revision to all clients.

**Q [must]:** What is the "relay" responsibility distinct from the sequencer?
**A:** Relaying is fanning out the authoritative op stream to all connected clients (often via WebSocket/pub-sub); sequencing is assigning the canonical order. They can be the same node or split for scale.

**Q [must]:** How does a client reconcile its optimistic local edits with server acks?
**A:** It applies edits locally immediately, sends them, and buffers unacknowledged ops; when the server returns transformed ops, the client transforms its pending buffer against them and rebases local state.

**Q [must]:** What happens when a client reconnects after being offline in an OT system?
**A:** It sends its queued local ops with its last-known revision; the server transforms them against everything that happened since and replays the missed authoritative ops back to the client.

**Q [must]:** Why is convergence after long offline periods easier with CRDTs?
**A:** Because merge is order-independent, two divergent doc states just merge — no need to replay or transform a long linear op history against a moving server frontier.

**Q [must]:** What is causal ordering and why does collaborative editing need it?
**A:** Operations have happens-before relationships (an insert then its formatting); delivering them out of causal order breaks intent. Vector clocks or version vectors enforce causal delivery.

**Q [must]:** Vector clock vs Lamport clock for collab editing — when each?
**A:** Lamport gives a total order (enough when a central server linearizes). Vector clocks capture true concurrency/causality, needed for P2P CRDT merges and detecting concurrent ops.

**Q [must]:** How do you handle rich formatting (bold, headings) in OT/CRDT?
**A:** Model formatting as attribute spans/marks tied to positions or as separate attribute ops; CRDTs use mark/anchor types (e.g. Peritext) so formatting boundaries merge sensibly.

**Q [must]:** What is Peritext?
**A:** A CRDT design for rich text that represents formatting as marks anchored between characters, so concurrent edits and overlapping format ranges merge without losing intent.

**Q [must]:** How does cursor/presence ("see other users' cursors") work?
**A:** Ephemeral, non-persisted awareness state broadcast over the same relay channel; cursors are tied to CRDT/OT anchors so they shift correctly as text changes, and expire on disconnect.

**Q [must]:** How do you persist a collaborative doc efficiently?
**A:** Periodic snapshots of materialized state plus an append-only op/changeset log since the last snapshot; replay log onto snapshot to recover, and compact old logs after snapshotting.

**Q [must]:** How do you scale a single hot document to thousands of editors?
**A:** Most use cases cap concurrent editors; for huge audiences, shard by document to a single owning server (sticky session), batch/coalesce ops, and downgrade most users to read-only/streaming.

**Q [must]:** Why route all edits for one doc to a single server (document affinity)?
**A:** A single owner gives a trivially correct total order and in-memory state without distributed consensus per keystroke; you only need consensus for failover, not steady state.

**Q [must]:** What happens when the document-owning server crashes?
**A:** Reassign ownership via leader election/lease; the new owner loads the latest snapshot + op log, and clients resync from their last acked revision — buffered local ops are replayed/transformed.

**Q [must]:** How do you bound latency for keystroke broadcast?
**A:** Optimistic local apply (0ms perceived), op batching every ~few ms, regional edge relays, and keeping the doc state in memory on the owning node.

**Q [must]:** What consistency model does a converged collaborative editor provide?
**A:** Strong eventual consistency: replicas that have received the same set of ops are in the same state, and all replicas converge once all ops are delivered.

**Q [must]:** Can OT and CRDT be combined?
**A:** Yes — some systems use CRDTs for the core sequence convergence but OT-style server linearization for performance, or use CRDTs only for offline merge while a server sequences online edits.

**Q [must]:** What's a key failure mode of OT in production?
**A:** A single bug in a transformation function silently diverges replicas; it's hard to test exhaustively, which is why correctness proofs and central linearization are emphasized.

**Q [must]:** What's a key failure mode of CRDTs in production?
**A:** Metadata bloat (tombstones, position IDs) degrading memory/perf over a doc's lifetime, plus subtle interleaving/anchor bugs in rich text.

---

## Job Scheduler

**Q [must]:** What is a distributed job scheduler responsible for?
**A:** Reliably triggering jobs (cron/one-shot/dependency-driven) at the right time, dispatching them to workers, tracking execution state, retrying failures, and surviving node loss.

**Q [must]:** What are the major components of a job scheduler?
**A:** A durable job/schedule store, a scheduler/dispatcher that decides what runs now, a queue, a worker pool/executor, and a state/result tracker — often plus a coordinator for HA.

**Q [must]:** Push vs pull dispatch to workers — trade-offs?
**A:** Push: scheduler assigns jobs to specific workers (low latency, needs load awareness). Pull: workers pull from a queue (natural load balancing and backpressure, slightly higher latency). Pull is more common at scale.

**Q [must]:** How does the scheduler find jobs "due now" efficiently?
**A:** Index schedules by next-run time (a min-heap, a time-bucketed DB index, or timing wheels); poll the earliest bucket rather than scanning all jobs.

**Q [must]:** What is a timing wheel and when use it?
**A:** A circular array of time-slot buckets; advancing a pointer fires the bucket's timers in O(1) amortized. Great for huge numbers of short-horizon timers with bounded resolution.

**Q [must]:** Why do you need leader election in a job scheduler?
**A:** To ensure exactly one node decides which jobs fire (avoiding duplicate triggers) while keeping standbys ready for failover; the leader owns the "tick."

**Q [must]:** How is leader election typically implemented?
**A:** Via a consensus/lease system — ZooKeeper/etcd/Consul ephemeral nodes or a fenced lease, or a DB row lock with TTL; the holder is leader and must renew before the lease expires.

**Q [must]:** What is a fencing token and why does it matter for leadership?
**A:** A monotonically increasing token issued with each lease; downstream services reject operations carrying a stale token, preventing a paused-then-resumed old leader from acting (split-brain protection).

**Q [must]:** Why is "exactly-once execution" generally impossible?
**A:** Network/crash uncertainty means you can't atomically run a side-effecting job and record that it ran; you get at-least-once or at-most-once delivery and approximate exactly-once *effects* via idempotency.

**Q [must]:** So how do you achieve exactly-once *effects*?
**A:** At-least-once delivery + idempotent job execution: each job carries a unique idempotency key, and the worker dedupes/no-ops on repeats so re-delivery doesn't double-apply side effects.

**Q [must]:** What is an idempotency key in this context?
**A:** A stable unique identifier for a logical execution (e.g. jobId+scheduledFireTime); workers record it in a dedup store and skip if already processed.

**Q [must]:** How do you make a non-idempotent action (charge a card) safe under retries?
**A:** Wrap it with an idempotency key the downstream service honors, or use a transactional outbox / dedup table so the same key never charges twice even if the job runs twice.

**Q [must]:** What is the "missed fire" problem?
**A:** The scheduler was down/overloaded when a job was due. On recovery you must decide per-policy: run immediately, skip, run only the most recent, or run all missed occurrences.

**Q [must]:** Name common misfire policies.
**A:** Fire-now-and-proceed (run once now), reschedule-next (skip missed), fire-all-missed (backfill each), and ignore. Quartz formalizes these as misfire instructions.

**Q [must]:** How do you detect a missed fire?
**A:** Persist each schedule's nextFireTime; on startup/tick the leader finds schedules whose nextFireTime is in the past and applies the misfire policy.

**Q [must]:** Why must schedule state be durable, not in-memory?
**A:** A crash must not lose pending triggers or in-flight job state; durability lets a new leader resume exactly where the old one left off and apply misfire handling.

**Q [must]:** How do you prevent two workers from running the same job concurrently?
**A:** Lease/lock the job at dispatch (atomic claim with a visibility timeout, like SQS), or a unique-constraint insert keyed by (jobId, fireTime) so the second claim fails.

**Q [must]:** What is a visibility timeout / lease and why time-bound it?
**A:** When a worker claims a job it becomes invisible for a duration; if the worker dies without acking, the lease expires and another worker can retake it — bounding stuck jobs.

**Q [must]:** How do you handle a worker that hangs mid-job?
**A:** Lease expiry re-queues the job (so it must be idempotent), plus heartbeats let the scheduler proactively detect the dead worker and reassign sooner.

**Q [must]:** What retry strategy do you use for failed jobs?
**A:** Bounded retries with exponential backoff + jitter, a max-attempt cap, and a dead-letter queue for poison jobs to avoid infinite retry storms.

**Q [must]:** Why add jitter to backoff?
**A:** To prevent thundering-herd synchronization where many failed jobs retry at the exact same instant and overwhelm the downstream again.

**Q [must]:** What is a dead-letter queue (DLQ)?
**A:** A holding queue for jobs that exhausted retries or are unparseable; they're parked for manual inspection/replay instead of blocking or looping forever.

**Q [must]:** How do you support job dependencies (run B after A succeeds)?
**A:** Model jobs as a DAG; track completion state and trigger downstream nodes when all upstream dependencies reach success — this is what Airflow/Dagster do.

**Q [must]:** How does a DAG scheduler avoid re-running already-completed upstream tasks on retry?
**A:** Per-task state (success/failed/skipped) is persisted; on rerun only failed/downstream tasks execute, and completed tasks are short-circuited.

**Q [must]:** How do you horizontally scale the dispatch layer?
**A:** Shard the schedule space (by jobId hash or time range) across multiple scheduler partitions, each with its own leader, so no single node owns all timers.

**Q [must]:** How do you avoid clock skew causing wrong fire times across nodes?
**A:** Use NTP/PTP-synced clocks, treat the leader's clock as authoritative for ticks, and tolerate small skew with grace windows; never assume perfectly synced wall clocks.

**Q [must]:** Where do time zones and DST bite a scheduler?
**A:** Cron in local time can skip or double-fire jobs around DST transitions; store schedules with explicit tz, compute next-fire in that tz, and define DST-gap/overlap behavior.

**Q [must]:** At-least-once vs at-most-once for triggering — which is the safe default?
**A:** At-least-once (never silently drop a job) combined with idempotent execution; at-most-once risks losing critical jobs, which is usually worse than a deduped duplicate.

**Q [must]:** How do you guarantee a job is durably enqueued before acking the scheduling request?
**A:** Write the schedule/trigger to durable storage (or a transactional outbox) in the same transaction as accepting it, so a crash right after ack can't lose it.

**Q [must]:** What's the transactional outbox pattern here?
**A:** Write the "job to dispatch" row in the same DB transaction as the business state change; a separate relay reliably moves outbox rows to the queue, giving atomic state+dispatch.

**Q [must]:** How do you handle very high-cardinality schedules (millions of cron jobs)?
**A:** Partition/shard by job key, store next-fire-time indexed in a scalable DB, use time-bucketed polling, and keep only near-term timers in memory rather than all of them.

**Q [must]:** How do you prioritize jobs?
**A:** Multiple priority queues or a priority field with weighted fair dispatch; ensure low-priority starvation is bounded (aging) so cheap jobs eventually run.

**Q [must]:** How do you handle long-running vs short jobs in the same system?
**A:** Separate worker pools/queues by expected duration so long jobs don't head-of-line-block short ones, and tune visibility timeouts/heartbeats per pool.

**Q [must]:** How do you make the scheduler observable?
**A:** Track per-job state transitions, fire latency (scheduled vs actual), success/failure/retry counts, queue depth, and lease expirations; alert on rising misfires and DLQ growth.

**Q [must]:** What happens to in-flight jobs during a leader failover?
**A:** They're owned by workers, not the leader, so they keep running; the new leader rebuilds dispatch state from durable storage and resumes ticking — leases protect against double-claim.

**Q [must]:** How do you test exactly-once-effects behavior?
**A:** Inject duplicate deliveries, crash workers mid-execution, expire leases, and assert the dedup/idempotency layer produces the same final side-effect count.

**Q [must]:** Quartz, Airflow, Kubernetes CronJob, Temporal — one-line each.
**A:** Quartz: embeddable JVM scheduler with misfire policies. Airflow: DAG-based batch orchestration. K8s CronJob: container cron with concurrency policies. Temporal: durable workflow execution with built-in retries/idempotency.

**Q [must]:** What concurrency policies does K8s CronJob offer and why?
**A:** Allow, Forbid, Replace — to control what happens when a new run is due while the previous is still running (overlap, skip, or kill-and-replace).

**Q [must]:** How does Temporal give "exactly-once" feel?
**A:** Durable event-sourced workflow state + deterministic replay + automatic activity retries with idempotency; the workflow code resumes precisely after crashes without re-running completed activities.

---

## Object Storage

**Q [must]:** How does object storage differ from block and file storage?
**A:** Objects are immutable-ish blobs with rich metadata in a flat namespace, accessed via HTTP API (PUT/GET by key). Block = raw volumes; file = POSIX hierarchy. Object trades POSIX semantics for massive scale and durability.

**Q [must]:** What are S3's core abstractions?
**A:** Buckets (namespaces) containing objects (key → blob + metadata); the key is a flat string (slashes are convention, not real directories), accessed over a REST API.

**Q [must]:** Separate the metadata plane from the data plane — why?
**A:** Metadata (key→location, size, ACLs) is small, hot, and needs fast indexed lookup; data is huge and write-once-read-many. Splitting lets each scale/optimize independently and keeps the index cheap.

**Q [must]:** What lives in the metadata plane of an object store?
**A:** The key-to-chunk-location mapping, object size, checksum, version, ACLs/policies, storage class, and timestamps — typically in a sharded, replicated KV/DB.

**Q [must]:** What lives in the data plane?
**A:** The actual object bytes, split into chunks/blocks and spread across storage nodes (disks) with replication or erasure coding for durability.

**Q [must]:** How do large objects get stored?
**A:** Split into fixed-size chunks/parts (multipart upload); each part is independently placed, checksummed, and durably stored, then stitched via the metadata manifest.

**Q [must]:** Why multipart upload?
**A:** Parallel upload of parts, resumability (retry only the failed part), and support for objects larger than a single request can carry; parts are committed atomically at completion.

**Q [must]:** Replication vs erasure coding — the core trade-off?
**A:** Replication: simple, fast reads/recovery, but 3x storage overhead. Erasure coding: ~1.3–1.5x overhead for the same durability, but recovery is CPU/network-heavy (must read k chunks to reconstruct).

**Q [must]:** Explain (k, m) erasure coding.
**A:** Split data into k data chunks, compute m parity chunks; any k of the (k+m) chunks reconstruct the object, tolerating up to m simultaneous chunk losses. Storage overhead = (k+m)/k.

**Q [must]:** Give a concrete EC example and its overhead.
**A:** Reed-Solomon (10,4): 10 data + 4 parity = 14 chunks, tolerates 4 losses, overhead 1.4x — vs 3x for 3-way replication at comparable or better durability.

**Q [must]:** Why does erasure coding hurt small objects or low latency?
**A:** A read may need to fetch/decode k chunks across nodes, and recovery rebuilds by reading k chunks — expensive. Replication serves a read from one replica. So hot/small data often uses replication, cold/large uses EC.

**Q [must]:** How do you reason about durability ("eleven nines")?
**A:** Model annual disk failure rate, number of replicas/parity, and repair (MTTR) time; compute probability that enough copies are lost before repair. More redundancy and faster repair push durability toward 99.999999999%.

**Q [must]:** Why does faster repair (MTTR) matter as much as redundancy?
**A:** Durability depends on the chance of losing all copies *within the repair window*; halving repair time roughly squares your safety margin, since fewer overlapping failures can occur.

**Q [must]:** How do you spread chunks for fault tolerance?
**A:** Place replicas/EC chunks across independent failure domains — different disks, hosts, racks, power, and availability zones — so a single domain failure can't take all chunks.

**Q [must]:** What's a placement/failure domain?
**A:** A set of components sharing a failure cause (a rack's power, a host, an AZ); the placement algorithm ensures no two redundant chunks live in the same domain.

**Q [must]:** How are objects located given a key (no central giant map per object)?
**A:** Either a sharded metadata index (S3-style) or algorithmic placement (Ceph's CRUSH) that hashes the key to placement groups, avoiding a per-object lookup.

**Q [must]:** What is consistent hashing's role in object storage?
**A:** Maps keys/chunks to nodes so adding/removing a node only remaps a small fraction of data; virtual nodes balance load and smooth rebalancing.

**Q [must]:** What consistency model does S3 provide today?
**A:** Strong read-after-write consistency for PUTs and DELETEs of objects (since 2020); earlier it was eventually consistent for overwrites/deletes.

**Q [must]:** How do you delete safely with versioning?
**A:** A delete creates a delete marker (tombstone) rather than removing data; prior versions remain retrievable until explicitly purged or lifecycle-expired.

**Q [must]:** How does lifecycle/tiering work?
**A:** Policies transition objects between storage classes (hot → infrequent → cold/archive) and expire them by age, balancing cost vs access latency automatically.

**Q [must]:** How do you verify integrity of stored bytes?
**A:** Per-chunk checksums (CRC/MD5/SHA) stored with metadata; verify on read, and run background scrubbers that re-read and re-checksum to catch silent bit rot, repairing from redundancy.

**Q [must]:** What is a background scrubber/anti-entropy process?
**A:** A continuous job that re-reads chunks, validates checksums, and rebuilds any corrupted/missing chunk from replicas/parity before failures accumulate.

**Q [must]:** Now GFS — what's its architecture?
**A:** A single master holding all metadata, many chunkservers storing 64MB chunks (3x replicated), and clients that ask the master for chunk locations then read/write directly from chunkservers.

**Q [must]:** Why a single GFS master, and what's the SPOF concern?
**A:** Single master simplifies consistency of metadata and chunk placement, but it's a single point of failure and a scaling bottleneck for metadata ops.

**Q [must]:** How does GFS mitigate the single-master SPOF?
**A:** Operation log replicated to shadow/backup masters, periodic checkpoints, fast failover to a replica, and keeping the master off the data path (clients talk to chunkservers directly) to limit its load.

**Q [must]:** Why does GFS keep the master off the data path?
**A:** So the master only handles metadata/location lookups (cheap, cacheable by clients), while bulk data flows directly client↔chunkserver — preventing the master from being a throughput bottleneck.

**Q [must]:** Why 64MB chunks in GFS?
**A:** Large chunks reduce metadata volume (fewer entries in the master), reduce client-master interactions, and suit large sequential reads/writes typical of its workload.

**Q [must]:** How does GFS handle chunkserver failure?
**A:** The master detects via missing heartbeats, marks replicas lost, and re-replicates affected chunks from surviving copies back to the desired replication factor.

**Q [must]:** How does GFS keep the master's metadata recoverable?
**A:** All mutations append to an operation log (replicated + flushed before acking), with periodic checkpoints; on restart the master replays the log from the last checkpoint.

**Q [must]:** Contrast HDFS NameNode with the GFS master.
**A:** Same single-metadata-server design; HDFS adds High Availability with active/standby NameNodes sharing edits via a quorum journal (JournalNodes) and ZooKeeper-driven failover to remove the SPOF.

**Q [must]:** How does HDFS HA avoid split-brain between two NameNodes?
**A:** ZooKeeper failover controllers + fencing ensure only the active NameNode writes to the shared edit journal; the journal quorum rejects writes from a fenced/old active.

**Q [must]:** What's the write pipeline in GFS/HDFS?
**A:** Client streams data to the first replica, which forwards down a chained pipeline to the others; data flow is decoupled from the control/commit ordering for throughput.

**Q [must]:** How is read throughput scaled in these systems?
**A:** Clients read directly from the nearest replica chunkserver/datanode (rack-aware), and the metadata server only serves locations, so reads parallelize across the cluster.

**Q [must]:** Why is object storage append/immutable-friendly rather than random-write?
**A:** Immutable objects/chunks simplify replication, caching, dedup, and consistency; random in-place writes would complicate every copy and checksum, so updates are write-new-version.

**Q [must]:** How do you handle hot keys / hot objects?
**A:** Cache via CDN/edge, add read replicas for popular objects, and randomize/shard key prefixes to avoid index hotspots in the metadata layer.

**Q [must]:** Why can S3 key naming affect performance historically?
**A:** Index partitioning keyed on prefixes meant sequential/common prefixes concentrated load on one partition; randomized prefixes spread requests (less critical after S3's auto-scaling index).

**Q [must]:** How do you support range reads / partial GETs?
**A:** Chunk-aligned storage + a manifest lets the system map a byte range to specific chunks and return only those, avoiding fetching the whole object.

**Q [must]:** How do you garbage-collect orphaned data chunks?
**A:** Lazy/async GC: deletes mark objects in metadata; a background reconciler later frees chunks no longer referenced by any live version, similar to GFS's deferred chunk reclamation.

**Q [must]:** Why deferred (lazy) deletion instead of immediate?
**A:** It's simpler and safer under concurrency/failures (no in-line distributed delete), tolerates accidental deletes via grace windows, and batches reclamation efficiently.

---

## Cross-cutting

**Q [curveball]:** Tombstones appear in CRDTs, object stores, and DBs — what's the common pattern?
**A:** A logical "deleted" marker that must persist until it's provably safe to physically remove (all replicas/readers have seen it), trading temporary space for correct distributed deletion.

**Q [curveball]:** Idempotency keys recur across schedulers and object PUTs — why?
**A:** In any at-least-once system, the same request may arrive twice; a stable key lets the receiver dedupe so retries are safe without double side-effects.

**Q [curveball]:** Leader election shows up in schedulers, GFS master HA, HDFS — what's the invariant?
**A:** Exactly one authoritative actor at a time for a critical decision, with fencing tokens/leases to prevent a stale former leader from causing split-brain.

**Q [curveball]:** Why does separating control plane from data plane recur (GFS, object store, collab sequencer/relay)?
**A:** The control/metadata path is small and consistency-sensitive; the data/throughput path is large. Splitting lets you make control strongly consistent and the data path massively parallel.

**Q [curveball]:** Snapshot + log appears in collab editing, schedulers, and GFS — name the pattern.
**A:** Event sourcing / log-structured durability: persist an append-only operation log plus periodic materialized snapshots; recovery = load snapshot then replay the tail.

**Q [curveball]:** When do you choose strong consistency vs strong eventual consistency?
**A:** Strong (linearizable) when correctness needs a single truth now (leader, balances); strong eventual (CRDT/object replicas) when availability/partition tolerance and offline merges matter more than instantaneous agreement.

**Q [curveball]:** How does CAP frame these three systems?
**A:** Collab CRDTs choose AP (converge later). A scheduler's leader path is CP (correct ordering over availability). Object stores blend: metadata often CP, replicated data favors availability with eventual/strong tuning.

**Q [curveball]:** What's the recurring durability lever across object storage and replication?
**A:** Redundancy (replicas or parity) × independent failure domains × fast repair (low MTTR); durability is the probability you repair before redundancy is exhausted.

**Q [curveball]:** Why do all three lean on monotonic ordering (revisions, fire-times, versions)?
**A:** A monotonic sequence gives a deterministic, restartable notion of "what happened and in what order," enabling dedup, resume-after-crash, and convergence.

**Q [curveball]:** Backpressure shows up in queues, relays, and uploads — how do you apply it?
**A:** Bound buffers/in-flight work, signal slow-down (pull-based consumption, 429s, lease limits) so producers throttle instead of overwhelming downstream and losing data.

**Q [curveball]:** What's the unifying theme of these three designs?
**A:** Decompose into a small strongly-consistent coordination core plus a large horizontally-scaled execution/storage tier, and make every operation safe to retry via idempotency, leases, and durable logs.
