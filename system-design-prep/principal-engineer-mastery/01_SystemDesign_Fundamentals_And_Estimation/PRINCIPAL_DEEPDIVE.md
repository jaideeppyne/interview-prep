# Principal Deep-Dive: System Design Fundamentals & Capacity Estimation

> Interview-only, L6/L7 supplement. Assumes you already know the basics. Every line is meant to win a round.

---

## The 60-Second Whiteboard Script

The opening monologue. Say roughly this, out loud, before drawing anything. It signals seniority because it imposes structure on an ambiguous problem and front-loads the *hard* questions.

**Phase 0 — Frame (10s):** "Before I design, I want to pin down what 'good' means here, because the architecture is downstream of the SLOs and the access pattern, not the other way around."

**Phase 1 — Functional scope (10s):** State the 2-3 core use cases and *explicitly defer* the rest. "Core: write a post, read a timeline. I'm scoping out search, ads, and DMs unless you want them — say so and I'll re-budget." Naming what you cut is the L7 move.

**Phase 2 — NFRs as numbers, not adjectives (15s):** "I need four numbers from you or I'll assume them: read:write ratio, p99 latency target, availability target, and data retention." Then state defaults: "I'll assume 100:1 read:write, p99 < 200ms, 99.95% (≈4.4h/yr), 90-day hot retention." Adjectives like "highly available" are a red flag; convert to nines immediately.

**Phase 3 — Back-of-envelope (15s):** Compute QPS, storage/day, peak factor, and whether it fits in RAM. One number drives every later decision (e.g., "30 TB/day means we're disk/IO-bound, not CPU-bound — that decides the whole storage tier").

**Phase 4 — Draw the critical path only (10s):** Client → LB → stateless service → data tier. Everything else (cache, queue, CDN) gets *added when a number forces it*, narrated as "this 50k QPS read load exceeds a single Postgres, so here's where cache enters."

**The meta-signal:** principal candidates design *the SLO and the estimation first*, then let the numbers dictate components. Junior candidates draw boxes first and justify later. Drive from requirements → numbers → topology, and say so.

---

## Killer Follow-Up Questions & Model Answers

**1. "Your three services are each 99.9%. What's the availability of a request that touches all three, and how do you fix it?"**
Serial dependency multiplies: 0.999³ ≈ 99.8% (≈17.5 h/yr down) — worse than any single component. Fixes: remove the dependency from the critical path (make calls async/best-effort), add redundancy so each tier is 99.9% *after* failover (parallel: 1−(1−0.999)² = 99.9999%), or cache/degrade so a downstream failure doesn't fail the request. The principal point: **availability composes multiplicatively on serial paths and via the complement on parallel paths** — architect to convert serial into parallel-or-optional.

**2. "Two AZs each 99.9%. You said the system is 99.9999%. Why is that wrong?"**
Because 1−(1−0.999)² assumes *independent* failures. AZs share fate: same region control plane, same deploy pipeline, same config push, same DNS. Correlated failure dominates — your real availability is closer to min(component, shared-fate-probability), not the independence math. Model the correlation coefficient explicitly; a bad config push is ~100% correlated and instantly collapses redundancy. **Independence is an assumption you must defend, not assume.**

**3. "You blew your error budget in week 2 of the quarter. Now what — as a policy, not a vibe?"**
Error budget = (1 − SLO) × time; for 99.9% that's ~43.8 min/month. Burning it triggers a *pre-agreed* policy: freeze feature launches, redirect the on-call/team to reliability work, and require error-budget sign-off to ship. The point isn't punishment — it's that the SLO is a *contract* that converts reliability from opinion into a release-gating number. I'd also use multi-window burn-rate alerts (e.g., 14.4× over 1h *and* 6× over 6h) so we page on fast burns, not slow noise.

**4. "Why do you cap utilization at ~70%? Why not 90% — isn't that wasted hardware?"**
Queueing. From M/M/1, latency scales as 1/(1−ρ). At ρ=0.7, the wait-time multiplier is ~3.3×; at 0.9 it's 10×; at 0.95 it's 20×. The knee is sharp and nonlinear — past ~0.7-0.8, p99 explodes for a tiny throughput gain, and you have no headroom to absorb a traffic spike or an instance loss. The "wasted" 30% *is* the latency SLO and the failover budget. For multi-server (M/M/c) you can run hotter, which is exactly why pooling/sharing helps.

**5. "Use Little's Law to size a thread pool / connection pool. Walk the math."**
L = λ × W. If you serve 5,000 req/s and each request holds a worker for 20ms (W=0.02s), concurrency L = 5000 × 0.02 = 100 in-flight — so ~100 threads/connections minimum, plus headroom for tail latency and GC pauses (size to p99 W, not mean, → maybe 150). If downstream W jumps to 200ms under stress, L jumps to 1000 and you exhaust the pool → cascading failure. **Pool size must be derived from λ×W at the tail, and you must bound queue depth so backpressure kicks in before collapse.**

**6. "10% of your request path is inherently serial. What's the max speedup from parallelizing the rest, and the lesson?"**
Amdahl: speedup ≤ 1/(s + (1−s)/N). With s=0.1, as N→∞, ceiling = 1/0.1 = **10×**, full stop — infinite cores buy you 10×. Lesson: attack the serial fraction (locks, the single coordinator, the one synchronous validation), not the parallel part. At scale, USL is worse: it adds a *coherency* term (cross-node coordination) that makes throughput *peak then decline* — adding nodes past the peak makes you slower. So I cap fan-out and minimize shared state.

**7. "Durability and availability — you keep saying them together. Distinguish, and tell me which you'd sacrifice."**
Availability = can I serve the request *now* (measured in nines of uptime). Durability = once acked, will the data *survive* (measured in nines of not-losing-it, e.g., S3's 11 nines). They trade differently: I'll sacrifice availability for durability on a payments ledger (refuse the write if I can't replicate it to quorum — better to error than lose money), but sacrifice durability for availability on a cache or click-stream (serve stale/lose a few events to stay up). **The SLA conversation must separate them; conflating them is a classic L5 tell.**

**8. "How do you pick consistency per data type in one product?"**
Per-data-type, not system-wide — that's the whole skill. Account balance → strong/linearizable (read-after-write, no stale). Username availability → strong on the write (uniqueness), eventual on reads. Like count → eventual, even approximate (CRDT counter). Timeline/feed → read-your-writes for the author, eventual for everyone else. Session → strong within a region, async cross-region. I draw a table: data → consistency → and the *cost* (latency/availability) I'm paying for it. Defaulting everything to strong is over-engineering; defaulting everything to eventual loses money.

**9. "p99 of one backend call is 10ms. You fan out to 100 of them and wait for all. What's the user-facing p99?"**
Tail-at-scale (Dean & Barroso). If each call independently has a 1% chance of exceeding 10ms, the probability *all 100* stay under is 0.99¹⁰⁰ ≈ 37% — so ~63% of requests hit at least one slow call, and your service p99 is dominated by the backend's p99.9+, not its p99. Fixes: hedged requests (send a duplicate after p95, take first), tied requests, reduce fan-out width, or make the slowest few optional (return partial). **Mean latency is irrelevant at fan-out; the tail is the system.**

**10. "Give me peak QPS and storage with zero numbers provided — first principles."**
Anchor to a known population. "DAU ≈ 100M (state assumption). Each user does ~20 reads + 2 writes/day — that's a 10:1 read:write ratio *by construction*. Writes = 200M/day ÷ 86,400s ≈ 2,300 write QPS average. Apply a peak factor of ~3× for diurnal/event spikes → ~7,000 peak write QPS. Reads = 2B/day ≈ 23K average / ~70K peak read QPS. If each read *hydrates* ~50 items (a feed page), item-level reads are ~1.2M/s peak — say which level you're quoting. Each write ~1KB → 200GB/day → ~73TB/yr raw, ×3 replication = ~220TB/yr." Every assumption stated, every multiplier named, and the ratio *derived from the stated behavior, never asserted independently of it*. **Confidence with explicit assumptions beats precision with hidden ones.**

**11. "When would you tell me NOT to scale this, and refuse to add a queue/cache/shard?"**
When the numbers don't justify it. If peak is 500 QPS and 200GB total, a single replicated Postgres on a big box handles it for years — adding Kafka, a cache tier, and sharding adds failure modes, on-call load, and consistency bugs for zero benefit. The principal move is to **right-size to the actual load plus a defined growth horizon (say 10×), and name the trigger metric that would justify the next tier.** Over-engineering is a competence signal failure, not a safety choice.

**12. "Where's the single point of failure in what you drew, including the things that aren't boxes?"**
Beyond the obvious singletons: the config/secrets store, DNS, the service-discovery control plane, the deploy pipeline (a bad rollout is a global SPOF), the shared CI cert, the one team that owns the schema migration, and the *quorum coordinator* (ZooKeeper/etcd) — if it's a single ensemble, it's shared fate across everything. Principal answer enumerates *operational and organizational* SPOFs, not just hardware.

**13. "Your cache has a 90% hit rate. The DB sits behind it. What QPS must the DB sustain, and what happens on a cold cache?"**
At 100k read QPS, 90% hit → DB sees 10k QPS steady-state. But on cache flush/restart, hit rate → 0%, DB momentarily sees 100k QPS — a **10× thundering herd** it was never provisioned for. So I size the DB for the cold-start spike or add request coalescing / single-flight + staggered cache warming. **Steady-state capacity is a trap; provision for the cache-miss transient.**

**14. "Estimate the bandwidth out of one server streaming 4K video to clients, and tell me what breaks first."**
4K ≈ 25 Mbps/stream. A 25 Gbps NIC ÷ 25 Mbps = ~1,000 concurrent streams *if* NIC-bound. But you'll hit the disk/origin read throughput or the CDN egress cost wall first: at 1,000 streams × 25 Mbps × continuous, that's 25 Gbps × ~$0.05/GB egress ≈ thousands of dollars/hour from one box. **The first bottleneck is rarely CPU — it's NIC, then disk IOPS, then egress dollars.** That's why video is a CDN/edge problem, not an origin-scaling problem.

---

## Interviewer Pushback → Your Defense

**1. "Just use a single SQL database, why complicate it?"**
Agree it's the right *default*, then defend the boundary: "Correct for the current 500 QPS — I'd start there. My trigger to move is when the write set exceeds a single primary's IOPS or the working set exceeds RAM; I'll show the math so we both know when that day comes." You win by agreeing *and* naming the trigger.

**2. "Eventual consistency is fine everywhere, users won't notice."**
Push back precisely: "True for the like-count, false for the balance and for read-your-own-writes — if a user posts and doesn't see their post, that's a perceived data-loss bug and a support ticket. I'll use eventual where it's invisible and read-your-writes where the *author* is the reader." Concede the 80%, hold the 20% that matters.

**3. "Your latency budget is too conservative, 70% utilization wastes money."**
Defend with the knee: "The 30% is the SLO and the failover headroom — at 90% util a single instance loss pushes the survivors to 95%+ and p99 doubles. But you're right that it's expensive; the *fix* is sharing — a larger M/M/c pool runs safely hotter than many small M/M/1 pools, so I'd consolidate rather than over-provision."

**4. "Why are you spending time on capacity math? Just autoscale."**
"Autoscaling reacts in minutes; a traffic spike or a cache flush hits in seconds, and you can't autoscale a stateful primary or a quorum. The math tells me the *floor* I must always run and the *transients* autoscaling can't catch. Autoscaling handles the slope, not the cliff."

**5. "You don't need a queue here."** *(They're right — change your answer.)*
"You're correct — I added it reflexively. With 500 QPS and synchronous semantics, a queue adds latency, ordering bugs, and an extra failure mode for no throughput benefit. I'll drop it and call it directly; I'd only reintroduce it if writes become bursty beyond the DB's absorb rate." *(Gracefully reversing on weak evidence is a strong signal, not a weak one.)*

**6. "Strong consistency everywhere is safer, why risk eventual?"** *(Partially concede.)*
"Safer for correctness, costlier for availability — by CAP/PACELC, strong cross-region means I sacrifice availability on partition *and* latency in steady state. For the ledger that's the right trade; forcing it on the feed would tank p99 and availability for no user-visible benefit. I'll be strong where money or uniqueness is involved and relax elsewhere — and I'll write the table so the trade is explicit."

**7. "Your estimate is off by 2x from the real number."**
"Expected and fine — estimation targets the right *order of magnitude* and the right *bottleneck*, not two sig figs. A 2× miss doesn't change that this is IO-bound and needs sharding past ~X. If you want, I'll tighten the assumption you think is wrong — which input do you want me to revisit?" Defend the *purpose* of the estimate, not the digits.

**8. "Why not just add more servers to go faster?"** *(Change/refine via USL.)*
"Past a point that makes it *slower*. Under the Universal Scalability Law, the coherency cost of coordinating N nodes eventually dominates and throughput peaks then declines. So I cap the cluster at the modeled peak and attack contention instead of adding nodes — more boxes is the wrong lever once you're near the USL peak."

**9. "Multi-region active-active — just do it for availability."**
"It buys availability but imposes either conflict resolution or cross-region consensus latency (~70-150ms RTT inter-continent) on every strong write. For read-heavy data, active-active read / single-region write is cheaper and simpler. I'd only go full active-active write if the SLO demands surviving a full region loss *with* sub-100ms writes — and then I'm signing up for CRDTs or a Spanner-class system. Let's check the SLO actually requires it before paying that."

---

## L5 vs L7 Answer Deltas

**1. Prompt: "Make it highly available."**
- L5: "I'll add a load balancer and run multiple instances across AZs."
- L7 adds: "I'll target a specific number — 99.95% — derive the error budget (4.4h/yr), and check for *correlated* failure: the LB, config push, and deploy pipeline are shared-fate, so multi-AZ instances don't get me independence. Real availability is bounded by the least-redundant shared component."

**2. Prompt: "Estimate the storage."**
- L5: "Users × posts × size, roughly N terabytes."
- L7 adds: replication factor, index overhead (~1.5-3×), hot vs cold tiering, retention policy, compression ratio, and the *consequence*: "this number says working set exceeds RAM, so we're cache-miss-bound, which dictates the storage engine choice."

**3. Prompt: "How will you handle the read load?"**
- L5: "Add a cache in front of the database."
- L7 adds: hit-rate assumption *and the cold-start/thundering-herd transient*, cache invalidation strategy, single-flight coalescing, and "what's the DB QPS at 0% hit rate" — provisioning for the miss, not the steady state.

**4. Prompt: "What latency can you achieve?"**
- L5: "Around 50ms average."
- L7 adds: "Average is the wrong metric — I commit to a p99/p99.9 under fan-out. With width-100 fan-out, my p99 is driven by the backend's p99.9, so I'll hedge requests and bound tail with deadlines. I'll show the tail-at-scale math."

**5. Prompt: "Pick a consistency model."**
- L5: "Strong consistency to be safe" or "eventual for scale."
- L7 adds: a per-data-type table mapping each entity to a consistency level *and its cost in latency/availability via PACELC*, defending why uniformity is the wrong default.

**6. Prompt: "How many servers do you need?"**
- L5: "Take QPS divided by per-server QPS."
- L7 adds: Little's Law for concurrency, the 70% utilization cap from queueing, N+1 (or N+2) for failover headroom, peak factor over average, and the Amdahl/USL ceiling that says past some N you stop gaining — so the answer is a *range with a saturation point*, not a single divide.

**7. Prompt: "Walk me through scaling this over 3 years."**
- L5: "We'll add shards and caches as we grow."
- L7 adds: explicit growth model (e.g., 2×/yr → ~8× in 3yr), the *trigger metrics* that gate each architectural step, the migration plan (online resharding, backfill, dual-write/read), and an explicit statement of when to *stop* — "we over-engineer if we build for 8× on day one; build for 2× with a clean seam to the next tier."

---

## Numerical Drills (worked)

**Drill 1 — Twitter-style timeline: fan-out write storage & QPS.**
Assume 300M DAU, avg user follows 200, posts 0.5/day. Writes = 150M posts/day ÷ 86,400 ≈ 1,740 post QPS avg, ×3 peak ≈ **5,200 peak post QPS**. Fan-out-on-write: each post is copied to all followers' timelines → 150M × 200 = **30B timeline writes/day** = ~347k QPS avg, ~1M peak. Each entry ~300 bytes (tweet_id + meta) → 30B × 300B = **9 TB/day** of timeline fan-out, ×3 replication = 27 TB/day.
*Design consequence:* 1M peak timeline-write QPS is the dominating cost, and celebrities (10M+ followers) create write hot-spots that blow the budget — so you **hybrid**: fan-out-on-write for normal users, fan-out-on-read (pull) for celebrities, merged at read time. The number directly forces the hybrid architecture.

**Drill 2 — Pool sizing & saturation via Little's Law + queueing.**
Service handles 8,000 req/s; downstream mean service time 15ms, p99 40ms. Concurrency at mean: L = 8000 × 0.015 = **120**. At p99 service time: 8000 × 0.040 = **320**. Size the pool to ~320 + margin. Now check utilization: if each box runs 200 threads and serves 200/0.015 ≈ 13,300 req/s theoretical, at 8,000 it's ρ ≈ 0.6 — safe. But if downstream degrades to 60ms, capacity drops to 200/0.06 ≈ 3,300/s < 8,000 → ρ > 1 → **unbounded queue, collapse**.
*Design consequence:* set the pool from tail W, bound the queue depth, and add a concurrency limiter so excess load is shed (load-shedding) rather than queued into a death spiral.

**Drill 3 — Availability composition with correlation.**
Service path: API (99.95%) → Auth (99.9%) → DB (99.95%). Independent serial: 0.9995 × 0.999 × 0.9995 = 0.99800 ≈ **99.80%** → ~17.5 h/yr down — already below a "three nines" promise. Add a read replica for the DB tier in parallel: DB tier → 1−(1−0.9995)² ≈ 99.99997%. New path ≈ 0.9995 × 0.999 × 0.9999999 ≈ **99.85%** → ~13 h/yr — a modest 0.05% gain, and that's the *ceiling* of DB work, because **Auth at 99.9% contributes 8.8 h/yr by itself and is now the binding constraint**. Further DB investment is wasted effort.
*Design consequence:* always find the *weakest serial link* before adding redundancy elsewhere; here, cache Auth tokens (make Auth optional on the hot path) to lift the floor. Also: if Auth and DB share a region, the correlated-failure floor is ~99.9% regardless of replicas.

**Drill 4 — CDN offload, origin sizing, and egress cost.**
Video platform: 50M streams/day, avg 10 min each at 5 Mbps. Total bytes = 50M × 600s × 5 Mbit/s ÷ 8 = 50M × 375 MB = **18.75 PB/day** delivered. If CDN offloads 95%, origin serves 5% = ~940 TB/day ÷ 86,400 ≈ 10.9 GB/s ≈ **87 Gbps sustained origin egress** — needs ~4× 25Gbps NICs or a multi-origin tier. Egress cost at CDN ~$0.02/GB on 18.75 PB = **$375k/day** ≈ $137M/yr.
*Design consequence:* the cost number, not the throughput, is the real design driver — it justifies negotiating committed CDN contracts, building edge caches, per-title encoding (cut bitrate 20% = save ~$27M/yr), and tiered storage. A 5% origin-offload miss (90% vs 95%) *doubles* origin infra — so cache hit-rate is a first-class SLO.

---

## Curveballs & "Extend the Design"

**1. "Now it must survive a full region outage with RPO=0."**
RPO=0 means zero data loss → synchronous cross-region replication or a consensus system (Spanner/quorum spanning regions). That imposes inter-region RTT (~70-150ms) on every write. Either accept the write-latency hit, or relax to RPO≈seconds with async replication + a documented data-loss window. State the trade explicitly; RPO=0 + low write latency + region survival is the impossible triangle.

**2. "Add GDPR right-to-be-forgotten."**
Hard deletes across replicas, backups, caches, search indexes, and analytics derivatives within the legal window. Architecturally: avoid spreading PII (tokenize/pseudonymize, keep PII in one deletable store), use crypto-shredding (delete the per-user key → ciphertext is dead) for immutable logs/backups where physical deletion is infeasible.

**3. "Same design, but now it's a payments ledger."**
Switch defaults: strong/linearizable writes, double-entry invariants, idempotency keys on every mutation (exactly-once semantics via dedup), and durability > availability (refuse on quorum loss). No eventual consistency on balances; reconciliation jobs; immutable append-only ledger with audit.

**4. "Make every read sub-10ms globally."**
Reads must be served from the edge → geo-replicate read replicas to every region/edge, accept eventual consistency cross-region, and pin writes to a home region with read-your-writes via sticky routing or version tokens. Sub-10ms globally is incompatible with strong global consistency — say so.

**5. "Traffic just went 50×, today, no warning (viral/celebrity event)."**
Steady-state autoscaling won't catch it. Pre-provisioned headroom + aggressive load-shedding + caching of the hot object + request coalescing. For the celebrity write hot-spot, switch that entity to fan-out-on-read. Degrade gracefully: serve stale, queue non-critical writes, shed lowest-value traffic first (defined priority tiers).

**6. "Add exactly-once processing on the event pipeline."**
True exactly-once delivery is impossible; achieve effectively-once via idempotent consumers + dedup store (keyed by event id) or transactional outbox + idempotent sink. Be precise: "at-least-once delivery + idempotent processing = effectively-once," and bound the dedup window with the storage cost it implies.

**7. "Now the analytics team wants real-time aggregates off the same writes."**
Don't double-read the OLTP store. Transactional outbox or CDC (e.g., Debezium) → stream → real-time aggregation (Flink/streaming), with approximate sketches (HyperLogLog for uniques, Count-Min for top-K) to bound memory. Separate the OLTP and OLAP paths so analytics load can never threaten the serving SLO.

---

## Instant Red Flags

- **Describing NFRs as adjectives** ("scalable, highly available, fast") with no numbers. *Fix:* convert every adjective to a target number (nines, p99 ms, QPS, RPO/RTO) in the first two minutes.
- **Drawing boxes before computing a single number.** *Fix:* QPS + storage + "does it fit in RAM" before any component appears.
- **Quoting mean/average latency.** *Fix:* always speak in p99/p99.9, especially under fan-out.
- **Multiplying availability assuming independence.** *Fix:* name the shared-fate components; correlated failure sets the real floor.
- **Defaulting the whole system to one consistency model.** *Fix:* per-data-type table with the cost of each choice.
- **Running components at 90-100% utilization "for efficiency."** *Fix:* cite the queueing knee; cap ~70% on M/M/1, justify hotter only for pooled M/M/c.
- **Over-engineering for 1000× on day one** (Kafka + sharding + multi-region for 500 QPS). *Fix:* right-size with a named growth horizon and trigger metrics.
- **Sizing for steady-state cache hit rate**, ignoring cold-start thundering herd. *Fix:* provision DB for the miss transient + single-flight.
- **Conflating durability with availability.** *Fix:* state both as separate numbers and which you'd sacrifice.
- **Treating "add more servers" as monotonic.** *Fix:* cite Amdahl ceiling / USL peak — scaling has a turning point.
- **No load-shedding / backpressure story.** *Fix:* bounded queues + concurrency limiter + priority shedding before collapse.
- **Ignoring the deploy/config pipeline as a SPOF.** *Fix:* call out that a bad rollout is a correlated, global failure mode; staged rollout + fast rollback.

---

## Memorize-Cold Cheat Sheet

**Latency numbers:** the **single canonical table lives in [`MECHANISM_INTERNALS.md`](MECHANISM_INTERNALS.md)** — memorize it there; this file deliberately does not duplicate it (three slightly-different tables is how candidates memorize contradictions).

Rules of thumb that never change: RAM reference (~100 ns) is ~**1000×** faster than an SSD random read (~100 µs), which is ~**100×** faster than an HDD seek (~10 ms); same-DC RTT ~0.5 ms; cross-country US ~70 ms; cross-continent ~150 ms; same-region/AZ RTT <1 ms.

**Nines → downtime:**
| Availability | Down/year | Down/month | Down/day |
|---|---|---|---|
| 99% | 3.65 days | 7.3 h | 14.4 min |
| 99.9% | 8.77 h | 43.8 min | 1.44 min |
| 99.95% | 4.38 h | 21.9 min | 43 s |
| 99.99% | 52.6 min | 4.38 min | 8.6 s |
| 99.999% | 5.26 min | 26.3 s | 0.86 s |

*(Monthly column uses the 30.44-day average month — same basis as LECTURE and RAPID_FIRE. If an interviewer uses a 30-day month they'll get 43.2 min; say which basis you're using.)*

**Powers of 2 / data sizes:** 2^10≈1K, 2^20≈1M, 2^30≈1B (GB), 2^32≈4.3B (IPv4 space), 2^40≈1T. One ASCII char=1B; UUID=16B; typical row w/ index ~1.5-3× raw.

**Time:** 1 day = 86,400 s ≈ 10^5 s. So **1M events/day ≈ ~12 QPS**; 1B/day ≈ ~11.6k QPS. Memorize: 1B/day ÷ 86,400 ≈ 11,574/s.

**Throughput anchors:** single Postgres ~5-10k simple writes/s; Redis ~100k+ ops/s/node; Kafka ~MB/s to GB/s per broker; 1 Gbps NIC ≈ 125 MB/s; modern NIC 25/100 Gbps.

**Queueing factors (M/M/1, wait multiplier 1/(1−ρ)):**
| ρ (utilization) | Latency multiplier |
|---|---|
| 0.5 | 2× |
| 0.7 | 3.3× |
| 0.8 | 5× |
| 0.9 | 10× |
| 0.95 | 20× |
| 0.99 | 100× |
→ Target ~0.7 for M/M/1; M/M/c pools tolerate higher ρ (consolidation wins).

**The laws:**
- **Little's Law:** L = λ × W (concurrency = arrival rate × time-in-system). Sizes pools, queues, in-flight requests. Size to tail W.
- **Amdahl's Law:** speedup ≤ 1/(s + (1−s)/N); ceiling = 1/s as N→∞. Serial fraction caps everything.
- **USL (Gunther):** C(N) = N / (1 + α(N−1) + βN(N−1)); α=contention, β=coherency. Throughput *peaks then declines* — adding nodes can slow you.
- **Availability composition:** serial = ∏ pᵢ; parallel/redundant = 1 − ∏(1−pᵢ). Independence assumed — defend it.
- **CAP / PACELC:** on Partition choose C or A; Else (normal ops) trade Latency vs Consistency. Real systems live in PACELC's "else."
- **Tail-at-scale:** P(no slow call) = (1−p)^fanout. At p=1%, width 100 → ~37% clean → service p99 ≈ backend p99.9. Hedge/tie requests.
- **Error budget:** (1 − SLO) × window. 99.9%/month = ~43.8 min. Burn-rate alerts: page on fast burn (e.g., 14.4× / 1h).
- **Universal estimation flow:** population → per-user actions → /86,400 → ×peak factor (~2-3×) → ×replication → ×index overhead → fit-in-RAM? → pick bottleneck (CPU/mem/IO/NIC/$).
