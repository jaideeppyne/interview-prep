# Gold-Standard Mock Interview — Design an S3-Class Object Store (L6/L7)

> **Focus:** Metadata plane, erasure coding EC(10,4), small-object problem.

---

**Interviewer:** Design a distributed object storage system like S3 — billions of objects, 11 nines durability. Go deep on metadata and how you store small objects.

**Candidate:** I'll split **data plane** (bytes) from **metadata plane** (names, ACLs, versioning) — that's the architectural spine. Data plane uses **erasure coding EC(10,4)** for cost; metadata is a **sharded key-value index**. The **small-object problem** forces a hybrid: inline metadata + data co-location below a threshold.

**Assumptions:**
- **100B objects**, exabyte-scale total bytes.
- **Object size:** power law — median **~12 KB**, mean **~2 MB** (vast small-object tail).
- **API:** PUT/GET/DELETE, list by prefix, multipart for large.
- **Durability:** 11 nines; availability 99.99%.

**Interviewer:** Metadata plane first.

**Candidate:**

**Metadata responsibilities:**
- Bucket → object key mapping
- Version chain, etag, size, storage class
- ACL / IAM policy pointer
- **Where bytes live** — `(volume_id, shard_id, offset)` or inline flag

**Architecture:**

```
Client ──► API Gateway (auth, rate limit)
              │
              ▼
        ┌─────────────┐
        │ Metadata     │  sharded SQL or custom KV
        │ Service      │  partition: hash(bucket,key)
        └──────┬──────┘
               │ lookup location
               ▼
        ┌─────────────┐
        │ Data Nodes   │  EC stripes + small-object bundles
        └─────────────┘
```

**Metadata shard key:** `hash(bucket + "/" + key) → shard_id`. Each shard:
- **SQL (Cockroach/Spanner)** for strong consistency on PUT/DELETE, or
- **RocksDB per shard** with Raft group (3 replicas) for S3-class systems.

**Object metadata record:**
```
ObjectMeta {
  bucket, key, version_id,
  size, etag, content_type,
  storage_tier: INLINE | BUNDLED | EC_STRIPED,
  location: { volume_id, bundle_id, offset } | { ec_group_id, stripe_index },
  created_at, is_delete_marker
}
```

**Hot path GET:** one metadata lookup (cacheable) → one data fetch (or inline return).

**List by prefix:** **not** full table scan. Maintain **separate prefix index** per bucket:
- **Dynamo-style:** `(bucket, key) → meta` supports range scan on key.
- Or **LSM tree** per bucket shard with prefix iterator.

**Versioning:** new PUT → new `version_id`, linked list `prev_version`. DELETE → tombstone delete marker (versioned delete semantics).

**Interviewer:** Data plane — EC(10,4). Explain placement and rebuild.

**Candidate:**

**EC(10,4):** 10 data shards + 4 parity shards = 14 fragments per **erasure group**. Tolerates **any 4 fragment losses** — rack, host, disk.

**Stripe sizing:** for object ≥ **2 MB**, split into **1 MB shards** (tunable). 10 MB object → 10 data shards (+ 4 parity), each shard ~1 MB.

**Placement policy (CRITICAL):**
- 14 fragments on **14 different fault domains** (racks/AZs).
- **No two shards of same group on same host.**
- Placement service assigns `ec_group_id → [node_1..node_14]`.

**Write path (large object):**
1. Buffer until 10 MB or end of object.
2. Compute 4 parity (Reed-Solomon, ISA-L).
3. Dispatch 14 fragments in parallel.
4. Metadata commit after **quorum ack** (10 of 14) — configurable; stricter = all 14.

**Read path:** fetch **any 10 of 14** fragments → reconstruct. **Rack-local read preference** — same AZ first for latency.

**Rebuild:** on disk failure, read 10 survivors, recompute missing shard, write to replacement node. **Background bandwidth cap** — rebuild storm after rack loss is the operational nightmare; throttle + prioritize nearly-degraded groups.

**Durability math:** 14-way spread + 4 parity → 11 nines achievable with independent disk failure rates; **audit** with checksum per shard (SHA-256).

**Interviewer:** Small-object problem — 12 KB median. Why is EC bad here, and what do you do?

**Candidate:** **The problem:** EC(10,4) has **14 fragments minimum** per object. A 12 KB object → 14 shards of ~1 KB each:
- **Metadata amplification:** 14× disk entries, 14× network ops on GET.
- **CPU:** Reed-Solomon on 12 KB — overhead dominates.
- **Tail latency:** wait for slowest of 14 reads for tiny object.

**Industry solution — tiered storage:**

| Tier | Size threshold | Storage |
|---|---|---|
| **INLINE** | < 4 KB | metadata record carries bytes inline (or adjacent tiny blob column) |
| **BUNDLED** | 4 KB – 256 KB | pack many objects into **append-only bundle file** on data node |
| **EC_STRIPED** | > 256 KB (or 2 MB) | full EC(10,4) |

**BUNDLED (the important one):**

```
Bundle file on volume (e.g. 64 MB append-only):
  [obj_a bytes][obj_b bytes][obj_c bytes]...
Index per bundle:
  obj_id → (bundle_id, offset, length)
```

**PUT small object:**
1. Metadata service assigns data node with **open bundle** capacity.
2. Append bytes to bundle; record `(offset, length)` in metadata.
3. Single disk write amortized across hundreds of small objects.

**GET small object:** metadata → `(bundle_id, offset, length)` → **one range read** — one disk seek if bundle cached.

**Bundle compaction:** when delete ratio high, background job rewrites live objects to new bundle, garbage-collects old — like LSM compaction.

**INLINE (<4 KB):** store in metadata row (Cockroach inline column, cap 4 KB). **Zero data node hop** — GET is metadata-only. Perfect for S3 "config blob" workloads.

**Threshold tuning:** 256 KB bundle cutoff where EC efficiency crosses small-object tax — validated by simulation on size distribution.

**Interviewer:** Multipart upload for 5 GB object.

**Candidate:**
- Client `InitiateMultipartUpload` → `upload_id`.
- Upload parts (≥5 MB each) → each part **EC-striped independently** as temporary objects.
- `CompleteMultipartUpload` → metadata commits **manifest** of part EC groups; optional **concatenation job** into single EC group for read efficiency on hot objects.

**Abort:** lifecycle rule deletes orphan parts after 7 days.

**Interviewer:** Consistency — PUT then GET immediately.

**Candidate:** **Read-after-write consistency** for new objects in same region — metadata commit is synchronous before 200 OK. **Cross-region:** eventual (replication lag).

**DELETE:** tombstone visible immediately; garbage collection async on data nodes.

**Interviewer:** LIST with prefix `photos/2026/` on 10M keys in bucket — how?

**Candidate:** **Never scan all shards.** Per-bucket **LSM index** or SQL:

```sql
SELECT key, version_id FROM objects
 WHERE bucket = ? AND key >= 'photos/2026/' AND key < 'photos/2027/'
 ORDER BY key LIMIT 1000;
```

Shard by `hash(bucket, key)` but **range queries** need either:
- **Co-locate bucket prefix ranges** on shard (bucket = shard for small tenants), or
- **Global secondary index** `(bucket, key) → shard_id` maintained synchronously on PUT.

Pagination: **continuation token** = last key seen; no offset pagination (keys inserted during list corrupt offsets).

**Interviewer:** Erasure coding vs 3× replication — when do you pick EC?

**Candidate:**

| Factor | 3× replication | EC(10,4) |
|---|---|---|
| Storage overhead | 3× | 1.4× |
| Rebuild traffic | 1× copy | 10 shards read to rebuild 1 |
| Read latency (cold) | 1 RTT | 10 RTTs (mitigated by cache) |
| Small objects | OK | Terrible |

**Rule:** EC for **>256 KB** cold storage class; **3× replication** for **hot** frequently-read head objects where read latency dominates. S3 Intelligent-Tiering is this policy automated.

**Interviewer:** Bundle compaction — when and how?

**Candidate:** Trigger when `deleted_bytes / bundle_size > 0.4` or bundle age > 30 days.

1. Read live objects from bundle index.
2. Append to new bundle sequentially.
3. Atomic metadata flip: `bundle_id_v2` replaces `bundle_id_v1`.
4. Delete old bundle file after grace period.

**GC must not delete** object if any metadata row still points — reference counting on bundle.

**Interviewer:** Durability audit — how do you prove 11 nines?

**Candidate:**
- **Background scrubber** — weekly read all shards, verify checksum, compare parity.
- **Silent corruption detection** — mismatch triggers rebuild from other shards.
- **Audit log** of fragment placements — prove 14 fault domains respected.
- Math: if disk AFR = 0.5%, independent failures across 14 drives → EC(10,4) achieves target with margin.

**Interviewer:** API — GET with range header on EC object.

**Candidate:** Client `Range: bytes=0-1048575` on 100 MB object:
1. Metadata → EC group, byte range maps to **shard subset** (often 2–3 shards for 1 MB range, not all 10).
2. **Short read** — fetch minimum shards needed to satisfy range after EC stripe math.
3. Return `206 Partial Content`.

Optimization: **stripe alignment** (1 MB) means range reads touch fewer shards — aligned with segment size.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **Separated metadata / data planes** — scale independently. *Trade-off:* two lookups on cold GET (mitigated by inline/bundle).

2. **EC(10,4) for large** — ~1.4× storage vs 3× replication, better durability per bit. *Trade-off:* rebuild bandwidth, 14-fragment read latency on cold.

3. **Three-tier small object handling** — inline / bundle / EC. *Trade-off:* bundle compaction complexity vs 14× amplification.

4. **Hash sharding metadata** — horizontal scale to 100B keys. *Trade-off:* cross-shard list rare; prefix index per bucket fixes LIST.

5. **Placement service** — fault-domain aware fragment layout. *Trade-off:* central planner vs deterministic crush-map (Ceph style).

**One-liner:** Metadata tells you whether bytes are inline, bundled with neighbors, or erasure-coded across 14 fault domains — never apply EC(10,4) to a 12 KB object.

**Interviewer:** Strong design.

**Candidate:** Thank you — object stores are an index problem wearing a parity-code jacket; the small-object tail is where naive EC dies.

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
