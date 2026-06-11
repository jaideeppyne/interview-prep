# Gold-Standard Mock Interview — Instagram Feed Storage at Scale

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** Hot celebrity shard, write hot-spotting, sharding strategy, LSM vs B-tree storage engine choice.

---

## 0. Framing & Scope

**Interviewer:** Design the storage layer for Instagram's home feed — specifically how you store, index, and serve feed posts for 500M DAU. I'm going to push on the celebrity problem and your storage engine choice.

**Candidate:** Feed storage is really two problems: **write path** (fan-out on post) and **read path** (pull the feed). Let me clarify scope, size it, then design the data model, sharding, and engine — and I'll call out where celebrities break naive sharding.

Clarifiers:

1. **Feed model?** I'll assume **hybrid fan-out** — fan-out-on-write for normal users (≤ 5K followers), fan-out-on-read for celebrities (> 1M followers). Pure write-fan-out for everyone doesn't scale; pure read-fan-out is too slow for normal users.
2. **Consistency?** **Eventual consistency** on feed reads is acceptable — seeing a post 2–5 s late is fine. **Strong consistency** on post creation (once published, it must not be lost).
3. **Post content?** Metadata in the feed store; media blobs in object storage (S3). I'll design the **feed timeline index**, not the blob tier.
4. **Retention?** Feed shows last **~90 days / 3,000 posts** per user. Older posts archived to cold storage.
5. **Delete/edit?** Posts can be deleted (tombstone); edits are rare — new version row, not in-place update.

**Interviewer:** Hybrid fan-out, eventual read consistency, strong write durability. Go.

---

## 1. Estimation

**Candidate:**

**Write volume:**
- 500M DAU × 0.5 posts/day ≈ **250M posts/day** ≈ **~3K posts/sec average**, **~30K posts/sec peak** (events, holidays).
- Each post triggers fan-out writes for normal users. Average follower count ~200, but distribution is **heavy-tailed** — median user has 150 followers, celebrities have 100M+.

**Fan-out write math (normal user, 200 followers):**
- 3K posts/sec × 200 fan-out writes = **600K timeline writes/sec average**.
- Peak: 30K × 200 = **6M writes/sec** — this is why we **cannot** fan-out for celebrities.

**Celebrity post (100M followers):**
- Fan-out = **100M rows inserted**. At 50K inserts/sec per shard, that's **33 minutes** and **~4 GB** of feed rows (100M × 40 B/row). Unacceptable.
- **Threshold:** fan-out-on-write for users with **< 10K followers**; fan-out-on-read for **≥ 10K** (the "celebrity threshold"). ~99.5% of users are normal; ~0.5% are "celebrities" by this definition.

**Storage per user timeline:**
- Row: `(user_id, post_id, author_id, timestamp, score)` ≈ **40 bytes** + indexes.
- 3,000 posts × 40 bytes ≈ **120 KB/user** hot timeline.
- 500M users × 120 KB ≈ **60 TB** active timeline data (before replication).
- With RF=3: **~180 TB**. Manageable with sharding.

**Read volume:**
- 500M DAU × 10 feed opens/day × 20 posts/open ≈ **100B feed reads/day** ≈ **~1.2M reads/sec average**, **~5M/sec peak**.

**Interviewer:** Data model and sharding. How do you partition without hot shards?

---

## 2. Data Model & Access Patterns

**Candidate:**

**Tables (conceptual — could be Cassandra wide-column or custom LSM):**

```
# Fan-out-on-write timeline (per recipient)
timeline_by_user
  PK: (user_id, bucket)        # bucket = timestamp >> 20 (group ~12 days)
  CK: post_timestamp DESC, post_id
  Columns: author_id, post_type, media_ref

# Posts by author (for celebrity read-fan-out + profile)
posts_by_author
  PK: (author_id, bucket)
  CK: post_timestamp DESC, post_id
  Columns: caption_hash, media_ref, visibility

# Follow graph (separate service, but relevant)
follows_by_user
  PK: user_id
  CK: followee_id
  Columns: followed_at
```

**Access patterns drive the model:**
- **Read feed (normal user):** `SELECT * FROM timeline_by_user WHERE user_id=? AND bucket IN (?) ORDER BY post_timestamp DESC LIMIT 20` — single-partition read, O(20) rows.
- **Write post (normal author):** insert into `posts_by_author` + fan-out N inserts into N recipients' `timeline_by_user`.
- **Read feed (follows a celebrity):** merge-on-read: fetch user's pre-computed timeline + fetch celebrity's recent posts from `posts_by_author`, merge by timestamp in the app/feed-service.

**Indexes:**
- Primary access is by `(user_id, time)` — the PK *is* the index. No secondary index needed for the hot path.
- **No global secondary index on `author_id`** across all users — that would be a scatter-gather nightmare. `posts_by_author` is a separate table keyed by author.

---

## 3. Sharding Strategy

**Candidate:** I shard by **`user_id` (recipient for timeline, author for posts)** using a fixed slot scheme — **4096 slots**, `slot = hash(user_id) mod 4096`, slots mapped to physical nodes via consistent hashing.

**Why shard by user_id:**
- Feed read = single-user lookup → **one shard, one hop**. No scatter-gather on the dominant read path.
- Fan-out write touches **many shards** (one per recipient) — unavoidable, but async via a message queue.

**Hot celebrity shard problem — there are actually TWO distinct "hot shard" failures:**

### Problem A: Celebrity as *author* (write hot spot)
When `@taylor` posts, `posts_by_author[taylor_id]` lands on **one shard**. That shard gets a burst of writes (one row — fine) but a **sustained read storm** — millions of followers merge-read her posts.

**Mitigation:**
1. **Dedicated shard override:** top ~500 celebrities get **explicit shard pinning** to nodes with 3× normal RAM and read replicas. Control-plane table maps `celebrity_id → dedicated_shard_group`.
2. **Aggressive caching:** celebrity `posts_by_author` pages cached in a **distributed cache** (Redis) with 30 s TTL. 100M followers × 0 reads/sec to storage = **~0** on the shard for reads.
3. **Read replicas:** 5–10 read replicas for celebrity author shards; feed-service reads from replicas.

### Problem B: Celebrity as *recipient* (the subtle one)
If we fan-out-on-write to a celebrity's own timeline, **one celebrity follower posting** creates one row on the celebrity's shard. But if a celebrity *follows* 500 normal people, their timeline shard gets **500× normal write rate** from fan-out — **write hot-spotting**.

**Mitigation:**
- Celebrities are **always fan-out-on-read** for their inbound timeline. Their timeline shard receives **only their own posts**, not fan-out from others.
- When `@taylor` opens her feed, the feed-service does merge-on-read like any user following celebrities — but she follows few accounts, so it's fast.

### Problem C: Normal user follows 3 celebrities
Merge-on-read fetches 3 celebrity post lists (cached) + 1 timeline read. **4 parallel reads, merge in feed-service** — ~15 ms p99.

**Rebalancing:**
- Slots migrate in **chunks of 64 slots** with dual-write during migration.
- **Celebrity slots are never auto-rebalanced** onto shared hardware — manual placement.

**Interviewer:** LSM or B-tree? Pick one and defend it. I'll push back.

---

## 4. Storage Engine — LSM vs B-Tree

**Candidate:** I'd choose an **LSM-tree engine** (Cassandra/ScyllaDB/RocksDB-backed) for the feed timeline store. Here's the trade-off with numbers.

| Dimension | B-Tree (Postgres) | LSM (Cassandra/Scylla) | Feed workload fit |
|-----------|-------------------|------------------------|-------------------|
| Write throughput | ~10–50K rows/sec/node (random I/O) | **~100–200K rows/sec/node** (sequential append) | Fan-out = write burst → **LSM wins** |
| Read latency | **~1–5 ms** predictable (tree descent) | ~2–15 ms (memtable + SSTable + Bloom) | Feed read = 20 rows, tolerable |
| Write amplification | Moderate (page rewrites) | Higher (compaction) | Acceptable — rows are small (40 B) |
| Range scan by time | Excellent (clustered index) | Excellent (partition key + clustering key) | Tie |
| Horizontal scale | Sharding is manual (Citus, Vitess) | **Native** partition-aware | **LSM wins** |

**Why NOT B-tree/Postgres for this tier:**
- **600K fan-out writes/sec** at average load requires **~60+ Postgres nodes** with careful partitioning and still hits **vacuum/bloat** pain on append-heavy tables.
- Postgres shines for **transactional, read-heavy, complex queries** — our feed store has **no joins, no cross-row transactions**, append-mostly writes, key-range reads. Wrong tool.

**Why LSM fits:**
- Fan-out writes are **append-only inserts** into `(user_id, time)` — the sweet spot for LSM memtable → SSTable flush.
- Small rows (40 B) mean **low space amplification** even with compaction rewriting data 10×.
- **Bloom filters** on SSTables: 20-row read checks 1–2 SSTables, ~99% "not here" in one probe.

**Where I'd use B-tree:** the **social graph** (follows, blocks) and **user profile** — lower write volume, needs transactional integrity ("follow" is a consistency-sensitive edge). Postgres/Aurora for graph, LSM for feed.

**Compaction tuning for feed:**
- **Size-tiered compaction** for `timeline_by_user` — write-heavy, read recent data (hot SSTables at top).
- **TTL compaction** — rows older than 90 days auto-expire (native Cassandra TTL), no manual purge job.
- Monitor **read amplification** — if p99 > 20 ms, switch to **leveled compaction** on celebrity shards only (heterogeneous compaction policy).

**Interviewer:** Write hot-spotting during fan-out — 6M writes/sec peak. How do you not melt the cluster?

---

## 5. Write Path & Write Hot-Spotting

**Candidate:**

**Async fan-out via Kafka:**
```
Post Service → Kafka topic "fanout" (partitioned by recipient_id)
             → Fan-out Workers (consumer group, 500 workers)
             → LSM store (timeline_by_user)
```

1. **Post creation is synchronous and durable:** write to `posts_by_author` + publish to Kafka. User sees "posted" in **< 100 ms**. Fan-out is async.
2. **Kafka absorbs the burst:** 6M writes/sec peak. Kafka cluster throughput is ~10^6+ msgs/sec class; per-partition ceiling is ~10^5/s generous. With 200 partitions that's **30K msgs/sec/partition** — well within per-partition headroom.
3. **Fan-out workers batch inserts:** group 100 timeline inserts per recipient shard into one **batch write** (Cassandra `UNLOGGED BATCH` within a partition, or RocksDB `WriteBatch`). Reduces round trips 100×.
4. **Backpressure:** if consumer lag > 30 s, feed-service serves slightly stale feed (adds "loading latest posts" indicator). **Never blocks the post API.**

**Write hot-spotting on a single shard (many recipients on same shard):**
- 4096 slots / 200 nodes ≈ **20 slots/node**. Probability many fan-out recipients land on same shard is expected.
- **Per-shard write limiter:** if a shard exceeds **80K writes/sec**, fan-out workers **throttle** that shard's consumers (token bucket). Lag redistributes across seconds. Feed is eventually consistent — 5 s delay is fine.
- **Slot splitting:** if a slot is persistently hot (dense user_id region), split into 2 sub-slots and migrate half.

**Interviewer:** Pushback. My team knows Postgres. Why not Citus-sharded Postgres with a B-tree?

---

## 6. Pushback Moments

### Pushback 1 — "Just use Postgres/Citus. We know it."

**Candidate:** For the **follow graph and user profiles**, yes — Postgres. For the **feed timeline at 600K+ writes/sec**, I'd push back with math:

- Citus shard maxes ~**30–50K writes/sec** per worker in practice for narrow-row inserts.
- 600K / 40K = **15 minimum shards**, each with replicas — ~45 nodes, plus coordinator overhead, plus **VACUUM on a 60 TB append-heavy table** that never stops.
- Every fan-out insert is a **cross-shard transaction** if you're not careful — Citus distributed writes need **2PC** or careful colocation. Our recipients are on different shards by design.
- **Ops cost:** autovacuum tuning at this scale is a full-time job. LSM compaction is the same problem but **designed for append workloads**.

I'd propose: **Postgres for graph + profiles (team's strength), Scylla/Cassandra for feed (engine's strength)**. Polyglot persistence with a clear boundary — feed-service talks to both.

### Pushback 2 — "Eventual consistency on feed — users will see ghost posts or miss posts."

**Candidate:** Let me be precise about the consistency **per operation**:

| Operation | Consistency | User-visible effect |
|-----------|-------------|---------------------|
| Post creation | **Strong** (durable in `posts_by_author` before ack) | "Posted" means stored |
| Fan-out delivery | **Eventual** (Kafka lag, typically < 3 s) | Followers see post within seconds |
| Feed read | **Eventual** (may not include just-fanned-out post) | Refresh shows it |
| Delete | **Strong tombstone** (delete marker synced before ack) | Deleted post disappears within TTL window |

The failure mode users fear — "I posted and nobody ever sees it" — is prevented by **Kafka retention + fan-out retry + dead-letter with alerting**. Lag is bounded, not unbounded.

The failure mode we *accept* — "friend sees my post 3 s late" — is **semantically invisible** in a social feed. I'd *not* accept it for DMs or payment ledger.

### Pushback 3 — "Merge-on-read for celebrities is slow. 100 celebrity follows = 100 reads."

**Candidate:** Correct — so we **cap merge-on-read fan-in**:

- Feed generation reads **precomputed timeline** (fan-out writes from normal accounts) + **max 5 celebrity merge reads** per feed page.
- If a user follows > 5 celebrities, we **precompute a celebrity-merged cache** nightly (or on celebrity post via stream processor) into a `timeline_celebrity_merged` table. Amortize the merge cost.
- 100 celebrity follows is an edge case (< 0.01% of users). Don't optimize the p99.9 for 99.99% of users.

---

## 7. Failure Modes & Wrap-Up

**Interviewer:** Shard node dies. What happens?

**Candidate:**
1. **RF=3:** another replica serves reads immediately. Write path fails over to replica promotion in **< 10 s** (Cassandra hinted handoff / repair).
2. **Fan-out consumer lag spikes** during failover — feeds are seconds stale, not down.
3. **Celebrity shard failure:** read replicas absorb traffic; cache layer serves stale celebrity posts (`stale-if-error`). Alert page — celebrity downtime is front-page news.
4. **Kafka down:** post API still works (writes to `posts_by_author`), fan-out pauses, feeds stale. Kafka is **multi-AZ, RF=3, min ISR=2**. Post creation never depends on fan-out completing.

**Interviewer:** 60-second recap.

**Candidate:** Instagram feed storage is **write-amplified** (fan-out) and **read-simple** (single-user timeline fetch). **Hybrid fan-out:** write for normal users (< 10K followers), read-merge for celebrities. **Shard by user_id** into 4096 slots; celebrities get dedicated shards + aggressive caching to kill hot-spot reads. **LSM engine** for the timeline — 600K+ append writes/sec, time-range reads, native horizontal scale; **B-tree/Postgres** for the social graph where transactions matter. Writes are **async via Kafka** with batching and per-shard backpressure; reads are **eventually consistent** with < 5 s fan-out lag. The design fails gracefully: stale feeds, not missing posts.

**Interviewer:** Strong hire.

---

### Why this reads as STRONG HIRE
- **Quantified fan-out math** — proved celebrity write-fan-out is impossible with real numbers.
- **Three distinct hot-shard problems** (author, recipient, merge) — not a generic "consistent hashing" answer.
- **LSM vs B-tree** with workload-mapped trade-off table and polyglot boundary.
- Write hot-spotting mitigations: async Kafka, batching, per-shard throttle — operational depth.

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
