# Class 01 — System Design Fundamentals & Capacity Estimation

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: install the *method* you'll reuse in every later class. By the end you can take any vague prompt ("design Twitter"), drive it to a crisp scope, quantify it, and produce a defensible architecture with stated trade-offs — the actual thing being scored.

---

## 0. Session plan (4 hours)

| Block | Time | Topic |
|------|------|-------|
| A | 35 min | What's evaluated at L6/L7 + the interview framework |
| B | 30 min | Functional vs non-functional requirements; scoping |
| C | 45 min | NFRs in depth: availability math, SLA/SLO/SLI, durability, consistency |
| D | 50 min | Back-of-the-envelope estimation (5 worked examples) |
| E | 30 min | Laws: Little's, Amdahl's, USL, queueing & tail latency |
| F | 30 min | Building-blocks map + worked mini-design (TinyURL at altitude) |
| — | 20 min | Exercises |

---

## A. What a principal-level system design round actually tests

Most candidates think the interview tests *knowledge of components*. At L4/L5 that's largely true. At **L6 (Principal/Staff) and above, knowledge is table stakes** — what's scored is **judgment under ambiguity** and **the ability to drive**.

The interviewer is silently grading on these axes:

| Signal | Mediocre (L4) | Strong (L6/L7) |
|--------|---------------|----------------|
| **Scoping** | Starts drawing boxes immediately | Spends 5 min nailing scope, states what's *out* of scope |
| **Quantification** | "We'll need a big database" | "1.2 M writes/s peak → at 1 KB/record that's ~1 TB/day, so we shard" |
| **Trade-offs** | Lists components | Names the *tension* (consistency vs availability here) and *picks*, with a reason |
| **Depth-on-demand** | Hand-waves the DB | Can explain LSM compaction, quorum math, or Raft when pushed |
| **Failure thinking** | Happy path only | Designs for node loss, partition, hot keys, retries, backpressure |
| **Driving** | Waits to be asked | Sets the agenda, manages the clock, says "let me come back to X" |
| **Operability/cost** | Ignores it | Talks monitoring, rollout, $/month, on-call burden |

> **Principal-level signal:** You are being interviewed for someone who will set technical direction for *other* senior engineers. Demonstrate that you reason from first principles, make explicit assumptions, and change your mind gracefully under new information. The interviewer *will* push back on a correct answer just to see if you fold or defend.

### The repeatable framework (use it every single time)

```
1. Requirements   (5–8 min)  Functional + non-functional. Pin the scope.
2. Estimation     (5 min)    QPS, storage, bandwidth → sizes the design.
3. API / contract (3–5 min)  The interface drives the data model.
4. High-level     (8–10 min) Boxes + data flow. Happy path end to end.
5. Data model     (5 min)    Schema, access patterns, choose storage.
6. Deep dive      (10–15 min) Interviewer picks (or you pick) 1–2 components.
7. Bottlenecks    (5–8 min)  Scale, hotspots, failure, single points of failure.
8. Wrap           (2 min)    Recap trade-offs, what you'd do with more time.
```

Keep this on the corner of the whiteboard. **Announce the framework** ("I'll start with requirements and estimation, then sketch high-level, then we can deep dive wherever you want") — that itself is a driving signal.

---

## B. Functional vs Non-Functional Requirements

**Functional requirements (FRs)** = *what the system does*. Verbs. "User can post a tweet", "followers see it in their feed".

**Non-functional requirements (NFRs)** = *how well it does it*. Adjectives + numbers. "Feed loads in <200 ms p99", "99.99% available", "no tweet is ever lost".

> The single most common failure mode: candidates dive into FRs and never quantify NFRs — so they can't justify any later decision. **NFRs are what force the interesting design.** A read-heavy, eventually-consistent, 100 M-DAU system looks nothing like a strongly-consistent 10 K-user one.

### Clarifying-questions playbook

Ask these, every time, in ~2 minutes:

- **Scope:** "Which features are in scope? Can I treat X as out of scope?"
- **Scale:** DAU/MAU, reads vs writes ratio, peak vs average, growth.
- **Read/write profile:** "Is this read-heavy (feed) or write-heavy (logging)?"
- **Consistency:** "Is it OK if a user briefly sees stale data, or must it be strongly consistent (money, inventory)?"
- **Latency target:** "What p99 are we targeting for the core action?"
- **Availability target:** "Is this a 99.9% or 99.99% system? Any planned-downtime budget?"
- **Durability:** "Can we ever lose data? (analytics samples vs financial ledger)"
- **Geography:** single-region or global? compliance (GDPR data residency)?

Then **state your assumptions out loud and write them down**. Example: "I'll assume 300 M DAU, 100:1 read:write, p99 < 200 ms for feed, 99.99% availability, eventual consistency acceptable for the feed but strong for the follow graph."

---

## C. Non-functional properties in depth

### Scalability

- **Vertical (scale up):** bigger machine. Simple, but ceilinged by hardware and a single failure domain. Good early; never the principal-level final answer for web scale.
- **Horizontal (scale out):** more machines. Requires statelessness at the app tier and partitioning at the data tier. The default for FAANG scale.
- **Stateless services** scale trivially behind a load balancer. **Stateful services** (databases, caches) are the hard part — that's where sharding/replication live.

### Availability — and the math you must know

Availability = `uptime / (uptime + downtime)`. Memorize the **"nines" → downtime** table:

| Availability | Downtime / year | Downtime / month | Class |
|--------------|-----------------|------------------|-------|
| 99%   ("two nines")   | 3.65 days | 7.2 h | toy |
| 99.9% ("three nines") | 8.77 h | 43.8 min | basic web |
| 99.99% ("four nines") | 52.6 min | 4.38 min | serious product |
| 99.999% ("five nines")| 5.26 min | 26 s | telco / payments core |

**Series vs parallel composition** (this is a frequent deep-dive):

- Components **in series** (request must pass through all): availabilities **multiply**. Three 99.9% services in a chain → 0.999³ ≈ **99.8%** (~17.5 h/yr down). *Adding dependencies lowers availability.*
- Components **in parallel / redundant** (any one suffices): unavailabilities multiply. Two 99% replicas → `1 − 0.01² = 99.99%`. *Redundancy raises availability.*

> **Principal-level signal:** when asked "how do we get to four nines?", reason from this: reduce serial dependencies, add redundancy (N+1 / N+2), remove single points of failure, and ensure failures are *independent* (different AZs, no shared fate). Correlated failure (one bad config pushed everywhere) defeats redundancy — call that out.

### SLA vs SLO vs SLI (know the distinction cold)

- **SLI (Indicator):** a measured number. e.g. `proportion of requests served < 200 ms`, or `successful requests / total`.
- **SLO (Objective):** your *internal* target on an SLI. e.g. "99.9% of requests succeed over 28 days."
- **SLA (Agreement):** the *contractual external* promise, with penalties. Usually looser than the SLO (you give yourself headroom). e.g. SLA 99.5% to customers, SLO 99.9% internally.
- **Error budget** = `1 − SLO`. At 99.9% you have **0.1% = ~43 min/month** to "spend" on risky deploys, experiments, incidents. When the budget is exhausted, you freeze risky changes. This reframes reliability as a *budget*, not a goal of zero — a key SRE idea.

### Durability vs Availability (don't conflate them)

- **Availability** = can I reach it *right now*. **Durability** = once acknowledged, is the data *never lost*.
- S3 advertises **11 nines of durability** (99.999999999%) but far fewer nines of availability: S3 Standard (always stored across **≥3 AZs**) is **designed for 99.99% availability with an SLA of 99.9%**; One Zone-IA (single AZ) is designed for 99.95% with an SLA of 99%. The **design-target vs SLA gap** is itself a principal-level talking point — the SLA is the contractual floor with headroom, not the engineering target. A system can be momentarily unreachable yet lose nothing.
- Durability comes from **replication + write acknowledgment policy** (how many replicas must persist before you ACK) and **erasure coding** for cold storage.

### Latency vs Throughput

- **Latency** = time per operation (p50/p99/p999). **Throughput** = ops per second.
- They trade off via queueing: pushing throughput toward capacity *explodes* latency (see §E). Design to a **utilization target** (often ~60–70%), not 100%.

### Consistency (preview — full treatment in Class 05)

Spectrum from **strong/linearizable** (every read sees the latest write; costs latency & availability under partition) to **eventual** (replicas converge "eventually"; cheap, available). At principal level you choose *per-data-type*: strong for the money ledger, eventual for the like-count.

### Cost & maintainability

Always-on principal lens: every replica, every region, every "just cache it" has a **dollar and operational cost**. The best design is the *simplest one that meets the NFRs* — not the most impressive. Maintainability = can a new engineer reason about it, can it be observed, can it be evolved.

---

## D. Back-of-the-envelope estimation

The goal isn't precision — it's **order-of-magnitude** to size the design and justify decisions.

### Powers you must have memorized

| Power of 2 | ≈ Power of 10 | Name |
|-----------|---------------|------|
| 2^10 | 10^3  | Thousand (KB) |
| 2^20 | 10^6  | Million (MB) |
| 2^30 | 10^9  | Billion (GB) |
| 2^40 | 10^12 | Trillion (TB) |
| 2^50 | 10^15 | (PB) |

**Time:** 1 day ≈ **86,400 s ≈ 10^5 s** (round to 100k for mental math). 1 month ≈ 2.5 M s. 1 year ≈ 3.15×10^7 s.

### Latency numbers every engineer should know (Jeff Dean's table, rounded)

> **Canonical source:** [`MECHANISM_INTERNALS.md`](MECHANISM_INTERNALS.md) — use these numbers consistently across all modules.

| Operation | Latency | Note |
|-----------|---------|------|
| L1 cache reference | 0.5 ns | |
| Branch mispredict | 5 ns | |
| L2 cache reference | 7 ns | |
| Mutex lock/unlock | 25 ns | |
| Main memory (RAM) reference | 100 ns | |
| Compress 1 KB (Snappy) | 1–3 µs | |
| Send 1 KB over 1 Gbps network | ~10 µs | |
| Read 1 MB sequentially from RAM | ~250 µs | bandwidth-limited; single cache-line ref ≈ 100 ns |
| SSD random read | ~16–100 µs | |
| Read 1 MB sequentially from SSD | ~50–150 µs | |
| Round trip within same datacenter | ~0.5 ms | |
| Read 1 MB sequentially from disk (HDD) | ~1–5 ms | |
| Disk seek (HDD) | ~5–10 ms | |
| Round trip CA ↔ Netherlands | ~150 ms | speed of light bound |

> Mental model: **RAM is ~100,000× faster than a network round trip across the world; SSD is ~1000× faster than HDD seek; same-DC RTT (~0.5 ms) dominates a fast in-memory op (~100 ns).** This is *why* we cache, co-locate, and dread cross-region synchronous calls.

### Worked Example 1 — Twitter-scale write & storage

Assume **300 M DAU**, each posts **2 tweets/day** on average, tweet = **300 bytes** text + metadata.

- Writes/day = 300 M × 2 = **600 M tweets/day**.
- Avg write QPS = 600 M / 10^5 s ≈ **6,000 writes/s**. Peak ≈ 2–3× avg → **~15,000 writes/s**.
- Storage/day = 600 M × 300 B = **180 GB/day** of text. Over 5 years ≈ 180 GB × 365 × 5 ≈ **~330 TB** (text only). With indexes/replication (×3) → **~1 PB**. → *You will shard; a single node won't hold this.*
- Reads: feed is read-heavy, say 100:1 → **~600 K reads/s avg**, peak ~1.5 M/s → *caching + fan-out strategy is mandatory.*

### Worked Example 2 — Photo service storage & bandwidth

Assume **500 M users**, **10% upload daily**, avg photo **1.5 MB** (after compression), plus a thumbnail 50 KB.

- Uploads/day = 50 M × 1.55 MB ≈ **~77 TB/day** ingest.
- Upload QPS = 50 M / 10^5 ≈ **500 uploads/s** avg, peak ~1500/s.
- Ingest bandwidth at peak = 1500 × 1.5 MB ≈ **2.25 GB/s ≈ 18 Gbps**. → multiple upload servers + object store (S3-like), *not* a relational blob column.
- Reads: photos viewed ~20× more than uploaded → 20 × 1,500/s **peak** uploads = **~30 K peak reads/s** (20 × 500/s = ~10 K avg) → **CDN is non-negotiable** to offload origin and cut latency. *(Show the step and label avg vs peak — silently mixing them is how estimates drift 3×.)*

### Worked Example 3 — Chat app (WhatsApp-like) connections & QPS

**500 M DAU**, avg **40 messages sent/user/day**, message ≈ 100 B.

- Messages/day = 500 M × 40 = **20 B/day** → 20 B / 10^5 ≈ **200 K msgs/s** avg, peak ~500 K/s.
- Concurrent connections: if 10% online at peak → **50 M persistent WebSocket connections**. A single box holds ~50–100 K connections → need **~500–1000 connection servers**. → *connection management & a presence/routing layer become the core problem.*
- Storage/day = 20 B × 100 B = **2 TB/day** (before media). Retention policy matters enormously to cost.

### Worked Example 4 — Cache sizing (80/20 rule)

For the Twitter read load above (~600 K reads/s), suppose **20% of tweets generate 80% of reads** and we cache hot tweets.

- Daily distinct tweets read hot ≈ 20% × 600 M ≈ 120 M; cache the most recent/hot subset, say keep **last 24h hot set of ~50 M tweets** × 300 B ≈ **15 GB** → fits in a small Redis cluster. A **>90% hit ratio** turns 600 K DB reads/s into ~60 K — a 10× backend reduction. This is the arithmetic that justifies the cache tier.

### Worked Example 5 — How many app servers?

Each app server handles ~**8,000 req/s** of light work (measured, not guessed). Peak read+write ≈ 1.5 M/s. Servers = 1.5 M / 8 K ≈ **~190**, add N+2 redundancy and headroom (60% util target) → **~320 servers across ≥3 AZs**. *Always convert load to a machine count; it grounds the design and the cost.*

> **Principal-level signal:** narrate the math, round aggressively, and **immediately translate each number into a design consequence** ("…so a single DB can't hold this → shard by user_id"). Numbers with no consequence are noise.

---

## E. The laws that govern scale

### Little's Law

`L = λ × W` — average number of in-flight requests `L` = arrival rate `λ` × average time in system `W`.

Use it to size **concurrency / thread pools / connection pools**: if you serve λ = 10,000 req/s and each takes W = 20 ms, then L = 10,000 × 0.02 = **200 concurrent requests** in flight → your pool/threads must support ≥200 or requests queue. Inverted: a pool of 200 threads at 20 ms each caps you at 10,000 req/s.

### Queueing theory intuition (M/M/1)

As utilization ρ → 100%, **wait time → ∞**. Approximate response time grows like `1/(1−ρ)`:

```
ρ = 0.5  →  factor 2x      ρ = 0.8  →  5x
ρ = 0.7  →  ~3.3x          ρ = 0.9  →  10x      ρ = 0.95 → 20x
```

This is *why* you target ~60–70% utilization and why a small traffic bump can cause a latency cliff. Tail latency (p99) degrades far faster than the mean.

### Amdahl's Law (limits of parallelism)

Speedup `S(N) = 1 / ( (1−p) + p/N )` where `p` = parallelizable fraction. If 5% is serial (p = 0.95), max speedup as N→∞ is `1/0.05 = 20×` no matter how many machines. → **The serial part (locks, a single coordinator, a global counter) caps your scale.** Hunt it down.

### Universal Scalability Law (USL)

Real systems get *worse* past a point: adds a **coherency/coordination cost** term (cross-node chatter) on top of Amdahl's contention term. Throughput rises, plateaus, then **declines** as you add nodes because coordination overhead dominates. Principal-level takeaway: **more nodes is not always more throughput** — shared-state coordination (distributed locks, chatty consensus) can make a bigger cluster slower.

### Tail latency & why averages lie

- A service that's 200 ms p50 can be 2 s p99. If a single user request **fans out to 100 backends and waits for all**, the user sees roughly the **p99 of the slowest of 100** — so p99 tail latency becomes the *common* case at fan-out. (1 − 0.99^100 ≈ 63% of requests hit at least one slow backend.)
- Mitigations: **hedged/backup requests**, tail-tolerant timeouts, request **fan-out with quorum** (return when 95 of 100 reply), and reducing fan-out depth. Always quote **p99/p999, never the average**.

---

## F. The building blocks (course map) + a worked mini-design

### The standard toolbox (one line each — each is a later class)

- **Load balancer** — distributes traffic, health-checks, removes SPOF (Class 02).
- **CDN** — caches static/media at the edge near users (Class 02).
- **API gateway** — auth, rate-limit, routing, aggregation (Class 02).
- **Cache (Redis/Memcached)** — sub-ms reads, offload DB (Class 04).
- **Relational DB** — strong consistency, transactions, joins (Class 03).
- **NoSQL (KV / wide-column / document)** — horizontal scale, flexible schema (Class 03).
- **Object/blob store (S3)** — large immutable files, 11-nines durable (Class 09).
- **Message queue / log (Kafka/SQS)** — decouple, buffer, async, stream (Class 06).
- **Search index (Elasticsearch)** — full-text, inverted index (Class 09).
- **Coordination (ZooKeeper/etcd)** — leader election, config, locks (Class 05).
- **Stream processor (Flink/Spark)** — real-time aggregation (Class 06, 09).

### Worked mini-design: TinyURL at altitude (demonstrates the framework)

**1. Requirements.** FR: shorten a long URL → short code; redirect short → long; optional custom alias + expiry; analytics (out of scope for now). NFR: redirect must be **very low latency** and **highly available** (it's read-dominated, on the critical path of someone's click); generation can be slightly slower; **read:write ≈ 100:1**.

**2. Estimation.** Say 100 M new URLs/month → ~40 writes/s avg. Reads at 100:1 → ~4,000 reads/s avg, peak ~10 K/s. Storage: 100 M/mo × 5 yr × 500 B ≈ **3 TB** → fits a sharded KV or even a single beefy DB with replicas; *redirect latency, not storage, is the real constraint* → cache + CDN.

**3. API.**
```
POST /urls            { longUrl, customAlias?, ttl? } -> { shortCode }
GET  /{shortCode}     -> 301/302 redirect to longUrl
```

**4. Key generation (the interesting bit).** Options:
- **Hash(longUrl) → base62, take 7 chars** — risk collisions; need collision check.
- **Counter + base62 encode** — a distributed unique counter (Class 07 covers ID generation: Snowflake / ticket-server ranges). Base62 over 7 chars = 62^7 ≈ **3.5 trillion** codes — plenty.
- Pre-generate a **key pool** with a separate service to make writes O(1) and collision-free.

**5. Data model.** `shortCode (PK) -> longUrl, createdAt, ttl, ownerId`. Access is point-lookup by `shortCode` → **KV store is ideal**; consistency on write is fine, reads can be cached aggressively.

**6. High-level + read path.**
```
        ┌─────┐   ┌──────────────┐   ┌────────┐
client ─┤ CDN ├──▶│ LB / Gateway ├──▶│ App svc│
        └─────┘   └──────────────┘   └───┬────┘
            cache 301s at edge           │ cache-aside
                                    ┌─────▼─────┐   miss   ┌──────────┐
                                    │  Redis    │────────▶ │ KV Store │
                                    └───────────┘          │ (sharded)│
                                                           └──────────┘
```
Redirects are immutable → cache them at the **CDN/edge** and in Redis → most reads never touch the DB → trivially scales to 10 K+/s with single-digit-ms latency.

**7. Bottlenecks/failure.** Hot code (a viral link) → CDN + Redis absorb it. KV store sharded by `shortCode` (consistent hashing) → no single shard is a SPOF; replicate each shard. Counter service for IDs must not be a SPOF → pre-allocated ranges per app node (no per-write coordination → no serial bottleneck, per Amdahl).

**8. Wrap.** "Strong consistency isn't needed for redirects; I optimized the read path with edge+Redis caching, made writes collision-free with pre-allocated ID ranges, and removed the counter as a serial bottleneck. With more time I'd add analytics via an async Kafka pipeline and per-link rate limiting."

> Notice: requirements → numbers → API → data model → diagram → failure → trade-off recap. **That sequence is the deliverable.** Components are interchangeable; the *method* is what's graded.

---

## Common pitfalls (avoid these)

1. Drawing boxes before stating numbers — you can't justify anything.
2. Quoting averages instead of p99.
3. "Just add a cache" with no hit-ratio reasoning or invalidation story.
4. Designing only the happy path; no failure/partition/hot-key discussion.
5. Over-engineering: five-nines + global multi-region for a system that needs three-nines and one region. Match design to NFRs.
6. Treating consistency as binary instead of per-data-type.
7. Silent assumptions — always say them aloud and write them down.
8. Not driving — waiting for the interviewer to ask the next question.

---

## Interview drill-down Q&A

1. **"Three services each 99.9% in series — overall availability?"** ≈ **99.7%** (0.999³ = 0.997003 — each nine of unavailability roughly adds: 3 × 0.1% ≈ 0.3% down). Dependencies in series multiply and *reduce* availability.
2. **"How do you get from 99.9% to 99.99%?"** Reduce serial deps, add independent redundancy (different AZs), remove SPOFs, faster failure detection + automated failover, ensure failures are uncorrelated.
3. **"What's the difference between an SLO and an SLA?"** SLO = internal target on an SLI; SLA = external contractual promise (with penalties), usually looser. Error budget = 1 − SLO.
4. **"Your service fans out to 50 backends and waits for all; each has a 1% slow tail (p99 = 1 s). User latency?"** Dominated by the tail — 1 − 0.99^50 ≈ **39%** of user requests hit at least one slow backend (at 100 backends it's ~63%): the backend p99 becomes close to the user-facing *median* at high fan-out. Use hedged requests / partial-quorum responses / reduce fan-out.
5. **"Why not run servers at 95% CPU to save money?"** Queueing: at ρ=0.95 latency is ~20× the unloaded time; no headroom for spikes/failover. Target ~60–70%.
6. **"5% of the workload is a serial global lock. Ceiling on speedup?"** Amdahl: 1/0.05 = 20×, regardless of machine count. Eliminate the serial section.
7. **"Estimate storage for 1 B users' profile photos at 2 MB each."** 1 B × 2 MB = 2 PB raw; ×replication(3) = 6 PB → object store + CDN, tiered storage for cold.
8. **"Difference between durability and availability?"** Durability = data not lost once acked (replication/erasure coding); availability = reachable now. S3: 11 nines durable; availability 99.9–99.99% depending on storage class.
9. **"Read-heavy vs write-heavy — how does it change the design?"** Read-heavy → caching, read replicas, fan-out-on-write, CDN. Write-heavy → LSM storage, partitioning, async/batched writes, write buffering (Kafka).
10. **"How many concurrent requests in flight at 50 K req/s, 40 ms each?"** Little's Law: 50,000 × 0.04 = 2,000 concurrent → size pools/threads accordingly.
11. **"When is vertical scaling the right call?"** Early-stage, low traffic, strong-consistency single-node DB where sharding complexity isn't yet justified; or for a stateful component where horizontal is genuinely hard. Know its ceiling.
12. **"How do you pick a consistency level?"** Per data type: strong for money/inventory/auth; eventual for counts/feeds/recommendations. Justify by user impact of staleness.

---

## Practice exercises (timed, 45 min each)

1. **Estimate** the daily storage, write QPS, and peak read QPS for an Instagram-like service: 1 B users, 5% post daily, avg post = 1 image (2 MB) + 200 B metadata, read:write = 50:1. Convert each number into one concrete design consequence.
2. A service has a frontend (99.95%), an auth service (99.9%), and a DB (99.99%) all on the critical path. Compute end-to-end availability and propose two changes to reach 99.99%.
3. You must serve 1 M req/s at p99 < 50 ms; each request does one 5 ms cache read (95% hit) or one 30 ms DB read (5% miss). Estimate effective p99 and the number of app + cache + DB nodes needed.
4. Pick a system you use daily. Write its FRs, NFRs (with numbers), and the top 3 trade-offs its designers must have made.
5. Redesign the TinyURL mini-design for **10× traffic** and a **new requirement: per-link click analytics in near-real-time**. What changes, and why?

---

## Further reading

- *Designing Data-Intensive Applications*, Kleppmann — Ch. 1 (reliability/scalability/maintainability).
- Google *SRE Book* — Ch. 3 (Embracing Risk: error budgets), Ch. 4 (SLOs).
- Jeff Dean, "Numbers Everyone Should Know" / "Building Software Systems at Google."
- Neil Gunther, *Guerrilla Capacity Planning* (USL).
- Alex Xu, *System Design Interview Vol. 1*, Ch. 1–2 (framework + estimation).
- Brendan Gregg, *Systems Performance* (Little's Law, queueing, utilization).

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
