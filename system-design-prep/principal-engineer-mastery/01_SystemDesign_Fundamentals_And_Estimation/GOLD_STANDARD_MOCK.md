# Gold-Standard Mock Interview — System Design Fundamentals (Twitter-Scale Estimation + Framework, 30 min)

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Compressed 30-minute transcript. **Interviewer** probes in bold.
> **Focus:** Requirements → estimation → topology driven by numbers, not boxes-first design.

---

## 0. Framing — The 60-Second Script (2 min)

**Interviewer:** Design Twitter — posting tweets and reading a home timeline. 30 minutes. Go.

**Candidate:** Before I draw anything, I want to pin down what "good" means, because the architecture is downstream of the SLOs and access pattern, not the other way around. Let me do this in four phases: frame requirements, estimate capacity, draw the critical path only, then add components when a number forces them.

**Phase 0 — What "good" means:**
- Core use cases: **write a tweet**, **read home timeline**.
- I'm scoping out: search, DMs, ads, trends, media transcoding — unless you want them.

**Phase 1 — NFRs as numbers:**

| NFR | Assumption | Why it matters |
|-----|------------|----------------|
| DAU | **300M** | Anchors all QPS math |
| Read:write ratio | **10:1 requests, ~500:1 items** | 20 timeline loads vs 2 tweets/day = 10:1 at the *request* level; each load hydrates ~50 tweets → ~500:1 at the *item* level (what the cache tier feels) |
| p99 latency (timeline) | **< 200ms** | Drives fan-out vs precompute decision |
| Availability | **99.95%** (≈4.4h/yr) | Sets redundancy budget |
| Retention | **Forever** for tweets; **7-day hot** for timeline cache | Drives storage tiering |

**Interviewer:** Good assumptions. No search, no DMs. Estimate first, then design.

**Candidate:** Numbers before boxes. Always.

---

## 1. Estimation Math (8 min)

**Candidate:** I'll narrate every assumption. Challenge any input and I'll revise.

### Traffic (QPS)

**Writes (tweets):**
- 300M DAU × 2 tweets/day = **600M tweets/day**
- Average: `600M / 86,400s ≈ **7,000 write QPS**`
- Peak factor ~3× (events, time zones) → **~21,000 peak write QPS**

**Reads (timeline):**
- 300M DAU × 20 timeline loads/day = **6B reads/day**
- Average: `6B / 86,400s ≈ **70,000 read QPS**`
- Peak 3× → **~210,000 peak read QPS**

That's **10:1 at the request level** (6B reads vs 600M writes — derived from the stated behavior, not asserted). But each timeline load **hydrates ~50 tweets**, so the tweet store and cache tier see ~300B item-reads/day — an effective **~500:1** — which is why reads dominate everything downstream. *(Saying "100:1" while your own numbers compute to 10:1 is exactly the inconsistency an interviewer divides to find.)*

### Storage

**Per tweet:** ~500 bytes (text + metadata + IDs). With media, call it **2 KB average** (most tweets are text-only; media is in object store).

- Daily: `600M × 2 KB ≈ **1.2 TB/day**`
- Yearly raw: **~440 TB/yr**
- Replication ×3: **~1.3 PB/yr**
- Indexes (~2× overhead): **~2.6 PB/yr** total

**Takeaway:** Write volume is moderate; **read volume and storage growth** are the pressure points.

### Bandwidth

- Read (timeline-service tier, **IDs-only responses**): `210K QPS × 5 KB/timeline (50 tweet IDs + ranking metadata at ~100 B each) ≈ **1 GB/s** ≈ **8 Gbps**` — the timeline cache stores **IDs, not bodies**; clients hydrate tweet content from a separate denormalized tweet cache/CDN.
- Read (hydrated egress, the number people forget): 210K × 50 tweets × ~2 KB ≈ **21 GB/s ≈ 170 Gbps** fleet-wide once bodies + avatars are included — this is why the hydration tier sits behind its own cache + CDN, and why quoting only the IDs number understates egress by ~20×.
- Write: `21K QPS × 2 KB ≈ 42 MB/s` — negligible vs reads

### Memory (cache sizing)

- **Celebrity problem:** a user with 50M followers — fan-out-on-write is impossible (50M writes per tweet).
- **Active user working set:** say **50M users** generate most reads. Timeline cache: 50 tweets × 100 bytes × 50M users ≈ **250 GB** — fits in a distributed cache fleet.
- **Cold-start trap:** at 90% cache hit, DB sees 21K QPS. At 0% hit (flush), DB sees **210K QPS** — a **10× thundering herd**. I provision for the miss, not the steady state.

### Latency budget (200ms p99)

| Hop | Budget |
|-----|--------|
| Client → CDN/edge | 20ms |
| CDN miss → API gateway → feed service | 10ms |
| Feed service (cache hit) | 5ms |
| Feed service (cache miss, fan-out) | 80ms |
| Serialization + network | 15ms |
| **Headroom** | 70ms |

A cache miss with 50 parallel backend calls at p99 10ms each → fan-out p99 ≈ backend p99 (tail-at-scale) → **need precomputed timelines for most users**, not live fan-out.

**Interviewer:** Good. The celebrity problem — you flagged it. Now draw the system.

---

## 2. Architecture — Numbers Dictate Components (8 min)

**Candidate:** I add components only when a number forces them.

```
                         ┌──────────┐
                         │  Client  │
                         └────┬─────┘
                              │
                    ┌─────────▼─────────┐
                    │   CDN (static +   │  ← 8 Gbps read load; edge cache
                    │   timeline cache) │     for celebrity timelines
                    └─────────┬─────────┘
                              │
                    ┌─────────▼─────────┐
                    │   Load Balancer   │  ← stateless, anycast
                    └─────────┬─────────┘
                              │
              ┌───────────────┼───────────────┐
              ▼               ▼               ▼
        ┌──────────┐   ┌──────────┐   ┌──────────┐
        │ Tweet    │   │ Timeline │   │ User     │
        │ Service  │   │ Service  │   │ Service  │
        └────┬─────┘   └────┬─────┘   └────┬─────┘
             │              │              │
             ▼              ▼              ▼
        ┌──────────┐   ┌──────────┐   ┌──────────┐
        │ Tweet    │   │ Timeline │   │ User /   │
        │ Store    │   │ Cache    │   │ Graph    │
        │ (sharded │   │ (Redis)  │   │ Store    │
        │  SQL/NoSQL)   │ 250 GB   │   │          │
        └──────────┘   └──────────┘   └──────────┘
                              ▲
                              │ async
                        ┌─────┴─────┐
                        │  Fan-out  │  ← Kafka: tweet.created
                        │  Workers  │     → push to follower caches
                        └───────────┘
```

**Why each component exists (number-justified):**

1. **CDN** — 8 Gbps read load; edge serves cached timelines for popular/static content.
2. **Timeline Cache (Redis)** — 210K read QPS at < 5ms; DB alone can't serve that with 200ms p99.
3. **Fan-out Workers (Kafka)** — on tweet write, async push to follower timeline caches. Write path stays fast (~ack after durable write to tweet store + enqueue).
4. **Hybrid fan-out** — the celebrity math: user with 50M followers → fan-out-on-write = 50M cache writes. **Threshold:** followers > 100K → **fan-out-on-read** for that user; everyone else gets fan-out-on-write. This is the standard Twitter/Facebook trick.
5. **Tweet Store (sharded)** — 21K write QPS, 1.2 TB/day. Single-node Postgres dies. Shard by `tweet_id` (or `user_id` for user-tweet index).
6. **User/Graph Store** — follower relationships. Read-heavy, write on follow/unfollow. Separate from tweet store because access patterns differ.

**Write path:**

```
POST /tweet → Tweet Service → durable write to Tweet Store
                            → publish tweet.created to Kafka
                            → return 201 (< 50ms, user doesn't wait for fan-out)
Fan-out Workers → for each follower (if author.followers < 100K):
                    LPUSH tweet_id into follower's timeline cache (top 1000 tweets)
```

**Read path:**

```
GET /timeline → Timeline Service → check Timeline Cache
  HIT  → return top 50 tweet IDs → hydrate from Tweet Store (or denormalized cache)
  MISS → fan-out-on-read: query followee tweet lists → merge → cache → return
```

**Interviewer:** Pushback. Three fast ones.

---

## 3. Pushback Moments (8 min)

### Pushback 1 — "Just use a single SQL database. Why all this complexity?"

**Candidate:** I'd agree for the first year at 500 QPS and 200 GB total — a single replicated Postgres is the right default. But the math says **210K peak read QPS** and **1.2 TB/day writes** — a single primary dies on both IOPS and storage. My trigger to add complexity is when the numbers exceed one box: "working set > RAM → cache; write QPS > single-primary IOPS → shard; fan-out > synchronous budget → async queue." I can tell you the exact trigger for each tier. The principal move is agreeing single-DB is right *until the math says otherwise* — and the math says otherwise here.

### Pushback 2 — "Eventual consistency on timeline — users will notice stale tweets."

**Candidate:** I'd push back on "eventual everywhere" and concede on the part that matters. **Like counts and retweet counts** — eventual, even approximate (CRDT). Users don't notice a 30-second lag. **Read-your-own-writes for the author** — when I post a tweet, I must see it on my timeline immediately. That's a synchronous write to my own cache on the write path, before returning 201. **Followers** can see it eventually (fan-out async, typically sub-second). The consistency model is per-data-type, not system-wide. Defaulting everything to eventual loses the "I posted and don't see it" bug; defaulting everything to strong tanks availability.

### Pushback 3 — "Your estimate is probably 2× off."

**Candidate:** Expected and fine. Estimation targets the right **order of magnitude** and the right **bottleneck**, not two significant figures. A 2× miss on DAU (150M instead of 300M) gives 105K peak reads instead of 210K — still needs cache + fan-out, still can't be a single DB. A 2× miss doesn't change the architecture class. If you think my DAU is wrong, tell me which assumption to revisit and I'll recompute live. The purpose is to know *what breaks first*, not to nail the exact terabyte count.

### Pushback 4 — "Why not precompute everyone's timeline on a schedule?"

**Candidate:** Batch precompute (cron every N minutes) works for low-post-frequency users but fails for real-time expectations — a breaking-news tweet must appear in < 5 seconds, not at the next cron tick. The hybrid fan-out-on-write (async via Kafka) gives near-real-time for normal users without blocking the write path. I'd use batch precompute only as a **cache-warming** strategy for inactive users whose timelines are cold — not as the primary mechanism.

**Interviewer:** Availability. Three services each at 99.9%. What's the end-to-end availability of a timeline read that touches all three? And how do you fix it?

---

## 4. Failure & Composition (3 min)

**Candidate:** Serial dependency **multiplies**:

`0.999 × 0.999 × 0.999 = 0.998001` → **99.8%** (≈17.5 h/yr down) — *worse* than any single component.

**Fixes (in order of preference):**
1. **Make dependencies soft** — if the graph store is slow, serve a cached followee list (stale but available). Timeline read doesn't fail because one hop failed.
2. **Cache aggressively** — a cache hit removes tweet-store and graph-store from the critical path. Availability of a cache hit ≈ cache tier's 99.99%.
3. **Parallel redundancy** — two independent cache replicas; either suffices.
4. **Don't add hard dependencies** — every box in the series is a tax.

**Correlated failure caveat:** two AZs at 99.9% each ≠ 99.9999% if they share a deploy pipeline, config push, or control plane. Real availability is bounded by **shared fate**, not independence math. I'd enumerate operational SPOFs: deploy pipeline, DNS, config store, the team that owns schema migrations.

**Interviewer:** 60 seconds. Wrap.

---

## 5. Closing Recap

**Candidate:** Twitter at 300M DAU:

**Estimation drove every component:**
- 210K peak read QPS → CDN + distributed timeline cache (250 GB working set).
- 21K peak write QPS, 1.2 TB/day → sharded tweet store.
- Celebrity fan-out (50M writes/tweet) → hybrid: fan-out-on-write for normal users, fan-out-on-read for > 100K followers.
- 90% cache hit steady-state, but **provision for 0% hit** (thundering herd).

**Framework applied:**
- Requirements → numbers → topology. Not boxes-first.
- Consistency per data-type: read-your-own-writes for author, eventual for followers, approximate for counts.
- Availability composes multiplicatively on serial paths — cache and soft dependencies convert serial to parallel.
- Latency budget: 200ms p99 forces precomputed timelines, not live 50-call fan-out on every read.

**What I'd defer:** search, DMs, ads, media transcoding (→ object store + async pipeline). **What I'd start with:** single DB + cache, and I'd name the exact QPS/GB trigger to add sharding and Kafka.

**Interviewer:** Strong hire. Clean sequencing.

---

### Why this transcript reads as STRONG HIRE
- **Drove requirements → estimation → architecture** — never drew boxes first.
- **Every assumption stated**, every component justified by a number.
- **Flagged celebrity fan-out** and hybrid strategy with a concrete threshold (100K).
- **Cache cold-start / thundering herd** — provisioned for 0% hit, not steady-state 90%.
- **Availability composition math** with correlated-failure caveat.
- **Took pushback gracefully** — agreed single DB is right at small scale; defended complexity at this scale.
- **Per-data-type consistency** — not "eventual everywhere" or "strong everywhere."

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
