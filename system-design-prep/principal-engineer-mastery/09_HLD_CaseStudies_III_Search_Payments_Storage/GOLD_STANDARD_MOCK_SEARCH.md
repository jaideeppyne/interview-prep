# Gold-Standard Mock Interview — Design Typeahead / Autocomplete

> **Level:** FAANG Principal / Staff (L6/L7) System Design
> **Verdict modeled:** STRONG HIRE
> **Format:** Realistic transcript. **Interviewer** drives prompts and probes; **Candidate** responds in the first person as the ideal performer — structured, opinionated, trade-off-driven.
> **Focus:** Precomputed top-K, FST serving, scatter-gather sharding, tail latency at 50 shards.

---

**Interviewer:** Design a typeahead / autocomplete system — like Google's search box. User types, we return top suggestions in real time. Go.

**Candidate:** This is a **read-amplified, write-batched** system — 99.9% of traffic is lookups, updates are offline. The signature problem is **top-K completions per prefix at scale**: I will not walk a trie subtree at query time. I'll precompute, serve from memory, and engineer the tail latency of scatter-gather across shards. Let me scope, size, then commit.

**Interviewer:** Clarifiers?

**Candidate:**

1. **Suggestions from what?** Historical query logs + curated entries. I'll assume both.
2. **Personalization?** Global suggestions first; per-user history as a lightweight overlay — not a per-user trie.
3. **Trending?** Breaking queries must surface within minutes, not days.
4. **Latency target?** **<100ms p99 per keystroke**, including network.

**Interviewer:** Good. Global typeahead, trending matters, <100ms p99. 10 billion queries/day on the search box. Proceed.

**Candidate:** Assumptions:

- **Top-K = 5** suggestions per prefix.
- **Offline build** daily/hourly from query logs; **online serve** from precomputed structure.
- **FST (Finite State Transducer)** for compressed in-memory serving.
- **Shard by prefix** for horizontal scale; scatter-gather on query.
- **Trending overlay** merged at serve time for minute-freshness.

---

## Estimation

**Interviewer:** Size it.

**Candidate:**

**Query volume:**
- **10B queries/day** → 10B / 86,400 ≈ **~115K QPS average**.
- Keystroke-triggered typeahead: ~5 requests per completed search → **~575K typeahead QPS average**, peak **~2–3M QPS**.

**Data volume:**
- **500M distinct historical queries** in the corpus. After pruning to frequency ≥ 2: ~**50M queries** worth storing.
- Naive trie: ~50M × 20 chars × top-K pointers → **tens of GB uncompressed**. Manageable but tight.

**FST compression:**
- FST/DAWG shares suffixes across keys → **5–10× compression**. 50M queries → **~150M FST states × ~4 bytes** ≈ **~600 MB compressed structure**. Fits in RAM on **one machine** — but we shard for QPS, not storage.

**Sharding math:**
- Shard by **first 2 characters** (62² ≈ 3,844 prefix buckets). Even distribution → ~**130K QPS/shard** at peak. Too hot for one node.
- **50 shards** → ~**2,600 QPS/shard** at peak. Comfortable.

**Build pipeline:**
- Daily batch: 500M raw log lines → dedupe, count, prune → rebuild FST per shard → atomic swap. Build time: ~1–2 hours on a Spark cluster. Acceptable — suggestions can be hours stale for the stable layer.

Takeaway: storage fits one box; **QPS requires ~50 shards**; **tail latency of scatter-gather** is the operational risk.

---

## Architecture

**Interviewer:** Draw it.

**Candidate:**

```
  [User keystroke: "appl"]
        |
        v
  +------------------+
  |  Edge / CDN      |  cache hot prefixes ("a", "ap", "app")
  +--------+---------+
           |
           v
  +------------------+
  |  Typeahead       |  route by prefix → shard(s)
  |  Coordinator     |
  +--------+---------+
           |
     scatter to shard(s)
     +---+---+---+ ... +---+
     v   v   v         v
  [S0][S1][S2]  ...  [S49]   ← each holds FST blob + trending overlay
     |   |   |         |
     +---+---+---+ ... +---+
           |
      gather + merge
           |
           v
  +------------------+
  |  Return top-5    |  <100ms p99
  +------------------+

  OFFLINE (batch):
  [Query Logs] → [Spark Aggregation] → [FST Builder per shard]
       → [Object Store: immutable FST blobs] → atomic swap to serving fleet
       
  [Streaming (Flink)] → [Trending Overlay Map] → hot-swap every 1-2 min
```

**Query path for prefix "appl":**

1. Edge cache check — prefixes ≤3 chars are extremely hot ("a", "ap", "app" cover 40% of traffic). Cache hit → **<5ms**, done.
2. Coordinator hashes prefix → **shard(s)**. For a complete prefix, usually **one shard** owns it (shard = hash(first 2 chars)). Longer prefixes within that bucket are local.
3. **Scatter:** Send lookup to owning shard: "give me top-5 for prefix `appl`."
4. Shard walks its **FST** to the `appl` state, reads the **precomputed top-5 list** stored at that state. **O(|prefix|)** — 4 hops, microseconds.
5. Shard also checks **trending overlay** for prefix `appl` — a small in-memory hash map refreshed every 1–2 min.
6. **Merge:** `final_score = α × stable_score + β × trend_score`. Re-sort the union (≤10 items), return top-5.
7. **Gather:** Coordinator returns to client. Total: 1 shard lookup for most queries.

**Interviewer:** Why precomputed top-K at every node? Why not walk the subtree?

**Candidate:** Subtree of prefix "a" can be **millions of completions**. Walking it per keystroke at 3M QPS is suicide — millions of reads and a heap merge per request. **Precompute** moves that cost offline:

- **Build time:** Bottom-up merge. Each FST state's top-5 = merge of children's top-5 lists plus local terminals. O(nodes × K log K). Runs once daily.
- **Serve time:** O(|prefix|) walk + O(1) read of precomputed list. **~1 microsecond** vs. ~milliseconds.

I trade **build cost + freshness lag** (hours for stable layer) for **1000× cheaper hot path**. Trending overlay recovers minute-level freshness without rebuilding the FST.

---

## FST serving — why not a raw trie or Redis?

**Interviewer:** Why FST specifically?

**Candidate:**

| Structure | RAM for 50M queries | Lookup | Update |
|---|---|---|---|
| Raw trie with top-K pointers | ~15–30 GB | O(prefix) | Hard (in-place) |
| Flat hash map `prefix → [top5]` | ~8 GB | O(1) | Easy but huge |
| **FST/DAWG** | **~600 MB–2 GB** | O(prefix) | Immutable rebuild |

**FST wins on memory** — it shares suffixes across all keys. "apple", "application", "appliance" share the `appli` subtree. At 50M queries with heavy prefix overlap, compression is 5–10×.

**Immutable swap:** FST is built offline as a blob, mmap'd into serving process. Update = **atomic pointer swap** to new blob — zero downtime, no lock contention. Raw trie in Redis requires network hop + serialization.

**Interviewer:** **Pushback:** A flat `prefix → top5` map in Redis is simpler. Why FST?

**Candidate:** At 50M prefixes × 5 suggestions, the flat map is **~8 GB** of Redis RAM × replication across shards — expensive but workable. Lookup is O(1) hash. I'd use it for a prototype. FST is the production optimization when you want **single-digit GB serving footprint** and **sub-ms local lookup without network**. The principal answer: FST for cost and latency at 3M QPS; Redis hash map if team velocity matters more than $/request. Both share the same precompute insight — the data structure is an implementation detail; **precomputed top-K is the architectural decision**.

---

## Scatter-gather and tail latency at 50 shards

**Interviewer:** You said 50 shards. When does scatter-gather actually happen, and how do you handle tail latency?

**Candidate:** For a **complete prefix** like "appl", one shard owns it — **no scatter-gather**, single RPC. Scatter-gather happens for:

1. **Fuzzy/semantic suggestions** (out of scope today, but future).
2. **Multi-region** — query local region's shards, merge.
3. **Prefix spanning shard boundary** — rare with 2-char sharding; "appl" and "applica" are in the same shard.

So the tail-latency problem is really **50 shard replicas, fan-out to 1 shard with replication for HA** — and the general problem of **any request that touches multiple backends**.

**The math (tail-at-scale):**
- 1 shard, p50=5ms, p99=20ms. Query latency ≈ 20ms p99. Fine.
- If I ever need **fan-out to N shards**: query latency = **max** of N independent latencies.
- With 50 shards, p(each ≤ 20ms) = 0.99^50 ≈ **0.61** → **39% of queries hit at least one slow shard**. Query p99 >> 20ms.

**Defenses (the ones I'd actually deploy):**

1. **Minimize fan-out.** 2-char prefix sharding routes most queries to **1 shard**. This is the biggest win — don't scatter unless you must.

2. **Hedged requests.** If a shard hasn't responded in **p95 (say 15ms)**, send duplicate to a **replica**, take first responder. Cuts p99 dramatically at ~5% extra load.

3. **Tight deadlines + partial results.** For the rare multi-shard query: return after 80ms with whatever shards responded. Missing a shard's suggestions is acceptable; missing all is not.

4. **Edge caching of hot prefixes.** "a", "ap", "app", "g", "go" — top 1000 prefixes cover ~30% of traffic. **CDN cache, TTL 60s**. Never touches shards at all.

5. **Co-locate replicas** in the same AZ as the coordinator to avoid cross-AZ jitter.

**Quantified tail fix:**
- Without hedging, 50-shard fan-out p99 ≈ **per-shard p99.99 (~50–80ms)**.
- With hedging at p95: slow shard adds only hedge delay (~10ms), not full timeout. Query p99 drops to **~25–30ms**.

**Interviewer:** **Pushback 2:** Just put the whole FST on one big machine. 600 MB fits in RAM. Why 50 shards?

**Candidate:** One machine handles **~50–100K QPS** for an mmap'd FST lookup. At **3M QPS peak**, I need **30–60 nodes** for throughput, not storage. Sharding also gives **blast-radius isolation** — a bad deploy on shard 7 doesn't take down "ap*" suggestions globally. And it's the scaling path to **10B queries/day** growing 3×. I'd *start* with 8 shards and scale out as QPS demands; 50 is the peak-provisioned state.

---

## Trending overlay and logging cost

**Interviewer:** Stable suggestions are hours stale. Trending?

**Candidate:** Two-layer blend:

**Stable layer:** Daily FST rebuild from 30-day query frequency. "iphone" is always a top suggestion for "i" — slow, high-confidence.

**Trending layer:** Flink job computing **velocity** — count in last 5 min vs. baseline rate. Emits a small map: `{prefix → [{suggestion, trend_score}]}`. Refreshed every **1–2 minutes**. Map size: ~**10K hot prefixes × 5 suggestions × 50 bytes ≈ 2.5 MB**. Lives entirely in memory on each shard; hot-swapped.

**At query time:** Merge stable top-5 with trending matches for this prefix. Re-sort by blended score. Return top-5.

Result: **day-grade quality + minute-grade reactivity**, no FST rebuild.

**Logging cost:** 3M QPS × 5 keystrokes = **15M log events/sec** if we log every keystroke. Too expensive. **Sample 1–5%** of queries for long-tail frequency; use **count-min sketch** for approximate counts. Pre-aggregate at edge (per-minute rollups per prefix) before shipping to the batch pipeline. Head queries survive sampling fine (heavy-tailed distribution).

---

## Personalization without a per-user trie

**Interviewer:** Quick — per-user history?

**Candidate:** **Overlay, not fork.** Keep one global FST. Per-user: cache last **20 queries** in a tiny KV (or client-side). At serve time, if user's history matches current prefix, **boost those queries** in the merge step. Re-sort the ≤15-item union, return top-5. Personalization is **O(user_history × 1)**, not O(trie × users).

---

## Debouncing, cancellation, and the "fast typer" problem

**Interviewer:** User types "apple" — that's 5 requests in 500ms. You're wasting 4 of them.

**Candidate:** Two optimizations:

1. **Client-side debounce** — don't fire typeahead until 100ms pause in typing. Cuts requests ~60%. This is the biggest win and costs zero server work.
2. **Server-side request cancellation** — each request carries a `sequence_id`. When "appl" arrives, cancel in-flight "app" and "ap" queries. Coordinator drops stale responses. Prevents out-of-order: user typed "apple" but sees suggestions for "app" because that response arrived last.

For the cancelled requests, shards still did the work — but with O(prefix) FST lookup at ~1μs, the waste is negligible. At 3M QPS, debounce on the client is the real lever.

---

## Build pipeline failure and atomic deploy

**Interviewer:** FST rebuild fails halfway. You have a corrupt serving blob. Now what?

**Candidate:** **Immutable versioned blobs** in object store: `fst-shard-07/v20250609-1430.blob`. Build pipeline:

1. Spark job produces new blob per shard, validates (sanity: every prefix in test set returns non-empty top-K).
2. Upload to staging path. **Checksum verified.**
3. Serving fleet does **double-buffer**: mmap current blob, background-fetch new blob, **atomic pointer swap** on signal. Old blob unmapped after grace period.
4. If validation fails, old blob stays live. Zero downtime, zero corruption.

**Rollback:** Keep last 3 versions. Bad deploy (suggestions quality regression caught by A/B monitor) → swap pointer back in <30s.

---

## Ranking signals — what goes into the score?

**Interviewer:** How do you rank "apple" vs "apple store" vs "apple pie" for prefix "appl"?

**Candidate:** Offline score per (prefix, completion) pair:

```
score = w1 × log(global_frequency)
      + w2 × log(recent_7d_frequency)
      + w3 × click_through_rate
      + w4 × editorial_boost
```

- **global_frequency** — stable popularity from 30-day logs.
- **recent_7d_frequency** — captures seasonal drift without full rebuild.
- **CTR** — a suggestion users actually click ranks higher than one they skip.
- **editorial_boost** — curated entries (product launches, safety messages).

Weights tuned offline via click-model training. Top-K per node stores pre-sorted list by this score. Trending overlay adds a **velocity term** at serve time for breaking queries.

**Interviewer:** **Pushback 3:** CTR creates a rich-get-richer feedback loop. "appl" always shows "apple" and never surfaces "appliance."

**Candidate:** Real concern. Mitigations: (a) **exploration slots** — reserve 1 of 5 positions for a high-velocity but lower-CTR suggestion (multi-armed bandit). (b) **Diversity penalty** — downrank completions that are suffixes of an already-shown suggestion. (c) **Decay** — CTR computed over a rolling window, not all-time, so new queries can displace stale leaders. I'd ship pure frequency first, add CTR in v2 with exploration to avoid the monopoly.

---

## Closing recap

**Interviewer:** Wrap it up.

**Candidate:** **One breath:** Typeahead with **offline-precomputed top-K per FST state** (O(prefix) serve, no subtree walk), **50 prefix-sharded serving nodes** for 3M QPS, **edge caching** for ultra-hot prefixes, **trending overlay** for minute-freshness without rebuild, and **hedged requests + deadlines** to tame scatter-gather tail latency.

**Three trade-offs:**
1. **Precompute vs. freshness:** Stable layer is hours stale; trending overlay recovers minutes. Full real-time rebuild at 50M queries is too expensive for marginal gain.
2. **FST vs. flat map:** I accept build complexity for 5–10× RAM compression and mmap-speed serving.
3. **Fan-out vs. shard count:** More shards = more parallelism but worse tail if you scatter. I shard for QPS but route each query to **one shard** to keep tail flat.

**Interviewer:** Strong. Thanks.

**Candidate:** Thank you. With more time: **FST build pipeline** fault tolerance, **A/B testing** suggestion ranking, and **debouncing/cancellation** for in-flight requests as the user keeps typing.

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
