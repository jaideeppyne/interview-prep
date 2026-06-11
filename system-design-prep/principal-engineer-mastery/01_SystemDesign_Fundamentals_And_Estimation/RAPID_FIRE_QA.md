# Rapid-Fire Q&A: System Design Fundamentals & Capacity Estimation
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff (L6/L7) reflexive-recall flashcard bank. Each answer = exactly what to say out loud. Memorize the numbers.

## Framework

**Q [must]:** What are the canonical steps of a system design interview?
**A:** Clarify requirements & scope → functional + non-functional requirements → back-of-envelope estimation → API/data model → high-level architecture → deep-dive on 1-2 components → identify bottlenecks & trade-offs → wrap-up. Drive it; don't wait to be steered.

**Q [must]:** First thing you do before drawing a single box?
**A:** Clarify scope and constraints: who are the users, what's the read/write ratio, expected QPS and DAU, latency targets, consistency needs, and what's explicitly out of scope. Get agreement on the problem before solving it.

**Q [must]:** How do you scope a deliberately open-ended prompt like "design Twitter"?
**A:** Narrow to a tractable core: pick the 2-3 features that matter (post tweet, home timeline, follow), state assumptions out loud, and defer the rest as "out of scope unless we have time." Interviewer is testing prioritization.

**Q [must]:** At L6/L7, what separates a Staff answer from a senior answer?
**A:** Driving the conversation, naming trade-offs explicitly with numbers, knowing where the bottleneck is before building it, and connecting design choices to business/org impact. You set the agenda; you don't just answer questions.

**Q [must]:** How much time on estimation vs architecture in a 45-min interview?
**A:** ~5 min clarify, ~5 min estimation, ~10 min high-level design, ~15-20 min deep-dive, ~5 min wrap-up/bottlenecks. Estimation should be fast and load-bearing, not a vanity exercise.

**Q [must]:** What's the purpose of back-of-envelope estimation?
**A:** To decide architecture: does it fit on one box or need 1000? Single DB or sharded? Cache or not? Numbers drive the design; if your estimate doesn't change a decision, you over-invested in it.

**Q [must]:** How do you handle "I don't know that technology" mid-interview?
**A:** State the abstract requirement it satisfies (e.g., "a CDC stream"), name one concrete example you do know, and reason from first principles. Never bluff specifics you'll get cross-examined on.

**Q [must]:** What should your final wrap-up cover?
**A:** Recap the design, call out the biggest bottleneck and how you'd scale past it, list what you'd monitor, and name 2-3 things you'd do differently with more time/scale. Shows operational maturity.

**Q [must]:** How do you decide what to deep-dive on?
**A:** Pick the component with the most interesting trade-offs or the likely bottleneck — usually the data store, the fan-out path, or the hot-path cache. Ask the interviewer if they have a preference.

**Q [must]:** Functional vs non-functional requirements — one-line distinction?
**A:** Functional = what the system does (post a tweet, search). Non-functional = how well it does it (latency, availability, scalability, durability, consistency). NFRs drive the hard architecture decisions.

## NFRs

**Q [must]:** Name the core non-functional requirements.
**A:** Scalability, availability, latency/performance, durability, consistency, reliability/fault-tolerance, security, maintainability, and cost. Prioritize 2-3; you can't max all of them.

**Q [must]:** Difference between reliability and availability?
**A:** Availability = fraction of time the system is up and serving (uptime %). Reliability = probability it performs correctly without failure over a duration (MTBF). You can be available but unreliable (returns wrong answers).

**Q [must]:** Difference between durability and availability?
**A:** Durability = once acknowledged, data is never lost (e.g., 11 nines on S3). Availability = you can reach the data right now. Data can be durable but temporarily unavailable.

**Q [must]:** What does "11 nines of durability" (S3) mean concretely?
**A:** 99.999999999% — expected loss of one object per ~10,000 years for 10 million objects. Durability is about not losing data, achieved via replication + erasure coding across AZs.

**Q [must]:** Scalability — vertical vs horizontal, one-liner?
**A:** Vertical = bigger box (simple, has a ceiling, single point of failure). Horizontal = more boxes (no hard ceiling, needs statelessness/sharding/coordination). At scale you go horizontal.

**Q [must]:** What makes a service horizontally scalable?
**A:** Statelessness (push session/state to a shared store), so any instance can serve any request and you can add capacity behind a load balancer. State is the enemy of scale-out.

**Q [must]:** Define throughput vs latency.
**A:** Throughput = requests served per unit time (QPS). Latency = time to serve one request. They're related via Little's Law but not the same; you can have high throughput with high latency (batching).

**Q [must]:** Why measure latency at percentiles, not averages?
**A:** Averages hide tail pain; a few slow requests dominate user experience and SLAs. You quote p50, p95, p99, p99.9 — the tail is where users suffer and where fan-out amplifies.

**Q [must]:** What's a sensible default latency budget for a user-facing API?
**A:** p99 under ~200-300ms end-to-end for interactive; sub-100ms feels instant. Budget gets split across hops, so each microservice often gets a single-digit-to-low-tens ms slice.

**Q [must]:** What does "consistency" mean as an NFR, briefly?
**A:** How quickly and uniformly all readers see the latest write — from strong (linearizable, read-your-writes everywhere) to eventual (converges later). It directly trades against availability and latency.

**Q [must]:** How do you turn a vague NFR like "highly available" into a number?
**A:** Ask for the target nines or derive from business cost of downtime: "Is 99.9% (8.7h/yr) acceptable, or do we need 99.99% (52min/yr)?" Pin it to a number you can architect against.

## Availability Math

**Q [deep]:** Downtime per year for 99.9%?
**A:** ~8.77 hours/year (~43.8 min/month, ~10.1 min/week). "Three nines."

**Q [deep]:** Downtime per year for 99.99%?
**A:** ~52.6 minutes/year (~4.4 min/month). "Four nines."

**Q [deep]:** Downtime per year for 99.999%?
**A:** ~5.26 minutes/year (~26 sec/month). "Five nines" — extremely expensive, usually only telco/infra.

**Q [deep]:** Downtime per year for 99%?
**A:** ~3.65 days/year (~7.2 hours/month). "Two nines."

**Q [deep]:** Downtime per year for 99.95%?
**A:** ~4.38 hours/year (~21.9 min/month). Common DB/managed-service SLA tier.

**Q [deep]:** Two components in series (both must work), each 99.9% — combined availability?
**A:** Multiply: 0.999 × 0.999 ≈ 0.998 → ~99.8%. Series dependencies multiply, so availability degrades with each hop.

**Q [deep]:** Two redundant components in parallel (either works), each 99% — combined?
**A:** 1 − (0.01 × 0.01) = 1 − 0.0001 = 99.99%. Redundancy multiplies the failure probabilities, raising availability.

**Q [deep]:** Why does adding microservices in the critical path hurt availability?
**A:** Series availability multiplies: 10 services each at 99.9% → 0.999^10 ≈ 99.0%, i.e. ~3.6 days/yr down. Each dependency is a tax; remove them from the hot path or make them async.

**Q [deep]:** General formula for series vs parallel availability?
**A:** Series: A = ∏ Aᵢ (product). Parallel/redundant: A = 1 − ∏ (1 − Aᵢ). Series multiplies uptimes; parallel multiplies downtimes.

**Q [deep]:** Availability formula in terms of MTBF/MTTR?
**A:** A = MTBF / (MTBF + MTTR). You raise availability by increasing time-between-failures or, more practically, slashing time-to-recover.

**Q [deep]:** Cheaper lever for availability — fewer failures or faster recovery?
**A:** Faster recovery (lower MTTR) — automated failover, health checks, fast rollback. You can't prevent all failures; you can make them short and boring.

**Q [deep]:** What's a single point of failure (SPOF) and how do you find them?
**A:** Any component whose failure takes down the system — single DB primary, one LB, one AZ. Trace every request path; anything with no redundant peer is a SPOF.

**Q [deep]:** How does multi-AZ vs multi-region affect availability targets?
**A:** Multi-AZ protects against datacenter/rack failure (gets you ~99.95-99.99%). Multi-region protects against regional outage and is required for the highest nines + disaster recovery, at higher cost/complexity.

**Q [deep]:** Why might 5 nines be the wrong goal?
**A:** Cost grows superlinearly with each nine, and your dependencies (DNS, cloud, third-party APIs) may not offer it. Often better to target 4 nines and invest the rest in fast recovery and graceful degradation.

**Q [deep]:** Does an SLA of 99.99% mean the system is actually that available?
**A:** No — SLA is the contractual promise (with penalties); actual availability is measured. SLOs are set tighter than the SLA to leave margin before you breach the contract.

## SLA / SLO / SLI / Error Budgets

**Q [must]:** Define SLI, SLO, SLA in one breath.
**A:** SLI = the measured metric (e.g., % of requests under 300ms). SLO = the internal target for that SLI (e.g., 99.9%). SLA = the external contract with consequences if breached. SLI ≤ SLO ≤ SLA strictness.

**Q [must]:** Give a good SLI for a request-serving API.
**A:** "Proportion of valid requests served successfully under 300ms," measured at the load balancer. Good SLIs are ratios of good events to total events, measured close to the user.

**Q [must]:** What is an error budget?
**A:** 1 − SLO. At 99.9% SLO you have 0.1% = ~43.8 min/month of allowed failure. It's a quantified budget for risk you can "spend" on releases and experiments.

**Q [must]:** How does an error budget change team behavior?
**A:** Budget remaining → ship fast, take risks. Budget exhausted → freeze features, focus on reliability. It converts the dev-vs-SRE reliability fight into a shared, data-driven decision.

**Q [must]:** Error budget for 99.95% monthly?
**A:** 0.05% of ~30 days ≈ ~21.9 minutes/month of allowed downtime/errors.

**Q [must]:** Why set the SLO stricter than the SLA?
**A:** Margin: you want to detect and react before you breach the customer-facing contract and pay penalties. Common to run SLO a nine or fraction tighter than the SLA.

**Q [must]:** What's a "burn rate" in error-budget alerting?
**A:** How fast you're consuming the error budget relative to uniform spend. A 14.4x burn rate over 1h burns ~2% of a 30-day budget — fast-burn alerts page; slow-burn alerts ticket.

**Q [must]:** Why use multi-window multi-burn-rate alerts?
**A:** To page on real, sustained problems (fast burn over short + long window) while avoiding noise from brief blips. Google SRE recommends pairing a short and long window for each burn-rate threshold.

**Q [must]:** Should you SLO every metric?
**A:** No — pick a few user-centric SLIs (availability, latency, correctness, freshness). Too many SLOs dilute focus and none get defended. SLOs should reflect what users actually feel.

**Q [must]:** What's the right number of nines for an internal best-effort batch job?
**A:** Often none/low — match the SLO to user expectations. Over-engineering availability for a thing nobody notices when it's down is wasted budget. Tie targets to consequence.

## Estimation

**Q [must]:** Seconds in a day, for QPS math?
**A:** 86,400 ≈ ~100,000 (use 10^5). So 1M events/day ≈ ~12 QPS; 1B/day ≈ ~12,000 QPS average.

**Q [must]:** Quick rule: X requests/day → average QPS?
**A:** Divide by ~86,400, or shortcut: requests/day ÷ 100,000 ≈ QPS (then nudge up). 1M/day ≈ ~12 QPS average.

**Q [must]:** How do you convert average QPS to peak QPS?
**A:** Multiply by a peak factor of ~2-10x depending on diurnal/spiky traffic; ~2-3x is a safe default. Provision for peak, not average.

**Q [must]:** Powers of 2 for storage: 2^10, 2^20, 2^30, 2^40?
**A:** 2^10 = KB (~10^3), 2^20 = MB (~10^6), 2^30 = GB (~10^9), 2^40 = TB (~10^12), 2^50 = PB (~10^15). Each step is ~1000x.

**Q [must]:** Estimate storage for 1B users × 1KB profile each.
**A:** 1B × 1KB = 10^9 × 10^3 = 10^12 bytes = 1 TB. Add replication ×3 → ~3 TB, plus indexes/overhead.

**Q [must]:** How do you estimate write throughput in bytes/sec?
**A:** writes/sec × avg record size. E.g., 10,000 writes/sec × 1KB = 10 MB/s; over a year ≈ 10MB/s × 3.15×10^7 s ≈ ~315 TB/yr (before replication).

**Q [must]:** Seconds in a year, rounded?
**A:** ~3.15 × 10^7 (32 million). Useful for "per year" storage growth math.

**Q [must]:** Estimate Twitter-style daily timeline reads: 200M DAU, each loads timeline 5x/day.
**A:** 200M × 5 = 1B reads/day ≈ ~12,000 QPS average, ~24-36k QPS peak. Reads dominate writes ~100:1, so design for read fan-out / caching.

**Q [must]:** How do you handle read-heavy vs write-heavy in estimation?
**A:** Compute both QPS separately and state the ratio. Read-heavy → cache + replicas + fan-out-on-write. Write-heavy → sharding, write-optimized store (LSM/Cassandra), fan-out-on-read.

**Q [must]:** Rule of thumb for memory per machine you can assume?
**A:** Commodity server: ~64-256 GB RAM, ~tens of TB SSD, ~10-40 Gbps NIC. Use round numbers (~128GB RAM, 1 Gbps usable) to estimate how many machines you need.

**Q [must]:** How much can one cache node (Redis) realistically hold/serve?
**A:** ~10s of GB usable per node, ~100k+ ops/sec single-threaded. For more, shard across nodes; state node count in your estimate.

**Q [must]:** Estimate fan-out write cost: a celebrity with 100M followers posts once.
**A:** Naive fan-out-on-write = 100M timeline inserts per tweet — infeasible at write time. Hybrid: fan-out for normal users, fan-out-on-read (pull) for celebrities. This is the classic Twitter answer.

**Q [must]:** How do you estimate number of shards needed?
**A:** Total data ÷ per-shard capacity, AND total QPS ÷ per-shard QPS — take the max. Then add headroom (~2x) for growth and hotspots.

**Q [must]:** What's a clean way to present estimates to the interviewer?
**A:** State assumptions, round aggressively to powers of 10, compute QPS + storage + bandwidth, then translate to a decision ("so we need ~10 DB shards and a cache tier"). Numbers must drive a choice.

**Q [must]:** Bandwidth estimate for serving 1M images/sec at 200KB each?
**A:** 1M × 200KB = 200 GB/s = 1.6 Tbps — clearly a CDN job, not origin. The number itself tells you the architecture (offload to edge).

**Q [must]:** How precise should estimates be?
**A:** Order-of-magnitude. The goal is the right number of zeros to make a decision, not accuracy. Round 86,400→100k, 365→400, 1024→1000. Speed and correct conclusions beat precision.

## Latency Numbers

**Q [must]:** L1 cache reference latency?
**A:** ~0.5-1 ns. The fastest thing; register/L1 is essentially free relative to everything else.

**Q [must]:** Branch mispredict / L2 cache reference?
**A:** Branch mispredict ~3-5 ns; L2 cache ~4-7 ns. Still sub-10ns CPU-local.

**Q [must]:** Main memory (RAM) reference latency?
**A:** ~100 ns. ~100x slower than L1; this is the baseline "fast" for anything not in cache.

**Q [must]:** Mutex lock/unlock latency?
**A:** ~25 ns (uncontended). Cheap, but contention can explode it under load.

**Q [must]:** Compress 1KB with a fast compressor?
**A:** ~1-3 microseconds (~3,000 ns). Compression is cheap relative to network/disk — often worth it to cut bandwidth.

**Q [must]:** Send 1KB / read 1MB sequentially over 1 Gbps network?
**A:** 1KB over 1Gbps ≈ ~10 microseconds; 1MB over network ≈ ~10 ms (depends on link). Round-trip dominates for small payloads.

**Q [must]:** Read 1MB sequentially from RAM vs SSD vs disk?
**A:** RAM ~3-10 µs (or ~250µs in classic numbers), SSD ~100-200 µs, spinning disk ~1-2 ms (20-50x slower than SSD). Sequential is far cheaper than random.

**Q [must]:** SSD random read latency?
**A:** ~16-150 µs (~0.1 ms). ~1000x faster than a disk seek; this is why SSDs killed random-IO bottlenecks.

**Q [must]:** Disk seek latency (spinning)?
**A:** ~3-10 ms. Random disk IO is the classic killer; one seek ≈ thousands of memory accesses.

**Q [must]:** Round trip within the same datacenter?
**A:** ~0.5 ms (500 µs). Intra-DC network is cheap; cross-service calls inside a DC are fine in moderation.

**Q [must]:** Round trip CA → Netherlands → CA (cross-continent)?
**A:** ~150 ms. Bounded by speed of light; no caching trick beats physics, so put data near users (edge/CDN/regional replicas).

**Q [must]:** Typical cross-region (US-East to US-West) RTT?
**A:** ~60-80 ms. Enough that synchronous cross-region writes hurt; prefer async replication or regional write paths.

**Q [must]:** Why memorize the latency numbers at all?
**A:** To sanity-check designs instantly: "that's 3 disk seeks per request at 10ms each = 30ms, too slow — add a cache." They turn vague intuition into defensible decisions.

**Q [must]:** Speed-of-light floor for latency?
**A:** ~5 µs per km **one-way** in fiber (~200,000 km/s in glass, ~2/3 of c) → **~10 µs per km round trip**. NYC↔London (~5,500 km) ⇒ ~28 ms one-way, **~55 ms RTT physical floor** regardless of your stack.

**Q [must]:** Rough ordering: memory, SSD, disk, network RTT same-DC, cross-country?
**A:** RAM 100ns ≪ SSD 100µs ≪ same-DC RTT 500µs ≈ disk seek few-ms ≪ cross-country 150ms. Each tier is ~100-1000x; design to stay in the fastest tier you can.

## Laws & Queueing

**Q [must]:** State Little's Law.
**A:** L = λ × W: average number in system = arrival rate × average time in system. Concurrency = throughput × latency. It's exact, distribution-free, and steady-state.

**Q [must]:** Use Little's Law: 10,000 QPS, 50ms avg latency — how many in-flight requests?
**A:** L = 10,000 × 0.05 = 500 concurrent requests. So you need a thread/connection pool sized around that (plus headroom).

**Q [must]:** How does Little's Law size a thread pool?
**A:** Threads needed ≈ throughput × latency. If each request blocks 200ms and you want 1,000 QPS, you need ~200 concurrent workers. Cutting latency cuts required concurrency.

**Q [must]:** State Amdahl's Law.
**A:** Speedup ≤ 1 / (s + (1−s)/N), where s = serial fraction, N = processors. The serial portion caps max speedup at 1/s no matter how many cores.

**Q [must]:** Amdahl: if 10% of work is serial, max speedup with infinite cores?
**A:** 1/0.10 = 10x. The serial 10% is a hard ceiling — parallelism has diminishing returns; attack the serial fraction.

**Q [must]:** What's the practical lesson of Amdahl's Law for system design?
**A:** Find and eliminate serial bottlenecks (locks, single coordinator, shared sequence generator) before adding machines. Scaling out a serial-bound system wastes money.

**Q [must]:** State the Universal Scalability Law (USL) and what it adds over Amdahl.
**A:** C(N) = N / (1 + α(N−1) + βN(N−1)): α = contention (serialization), β = coherency/crosstalk cost. Unlike Amdahl, USL's β term makes throughput peak then *decline* with more nodes.

**Q [must]:** What does the USL coherency term (β) model in real systems?
**A:** The cost of nodes coordinating/sharing state — cache coherence, distributed locks, gossip. It's why adding servers can make a system slower past a point (retrograde scaling).

**Q [must]:** What does the USL predict that naive scaling misses?
**A:** There's an optimal number of nodes; beyond it, coordination overhead dominates and throughput drops. More machines is not monotonically better — measure and find the peak.

**Q [must]:** Why does latency explode as utilization approaches 100% (queueing theory)?
**A:** Queue wait ∝ ρ/(1−ρ) for M/M/1; as utilization ρ→1, wait time → ∞. At 80% you're already in trouble; the knee is sharp.

**Q [must]:** What's the M/M/1 expected response time formula?
**A:** W = 1/(μ−λ), where μ = service rate, λ = arrival rate. As λ→μ, W→∞. Utilization ρ = λ/μ; keep it well below 1.

**Q [must]:** Rule of thumb for target utilization to keep tail latency sane?
**A:** Keep average utilization around ~50-70%; above ~80% the queueing tail blows up. The remaining headroom absorbs bursts and prevents cascading latency.

**Q [must]:** Why do more servers (parallel queues, M/M/c) help tail latency a lot?
**A:** Pooling servers (single queue, many workers) smooths variance — c servers at the same total utilization have dramatically lower wait than c independent M/M/1 queues. Shared queues beat sharded queues for latency.

**Q [must]:** What is "head-of-line blocking" and where does it bite?
**A:** A slow request at the front of a queue stalls everything behind it — HTTP/1.1 connections, single-threaded handlers, Kafka partition consumers. Fix with multiplexing (HTTP/2), more partitions, or out-of-order processing.

**Q [must]:** Why is batching a throughput-vs-latency trade-off?
**A:** Batching amortizes per-op overhead (fewer syscalls/round-trips) raising throughput, but adds wait time to fill the batch, raising latency. Tune batch size/linger to the SLO.

## Tail Latency

**Q [must]:** What is the "tail at scale" problem (Dean & Barroso)?
**A:** With fan-out to many servers, overall latency is governed by the slowest responder, so rare per-server slowness becomes common at the request level. p99 of components → p50+ of the aggregate.

**Q [must]:** Fan-out math: a request hits 100 servers, each with p99 = 1s. Odds the request is slow?
**A:** P(at least one slow) = 1 − 0.99^100 ≈ 63%. So ~63% of requests see a ≥1s component — the tail dominates at scale. This is why p99 of leaves becomes the median experience.

**Q [must]:** Name the main tail-tolerance techniques.
**A:** Hedged requests (send to a second replica after a delay, take first), tied requests (cancel the loser), request reissue, micro-partitioning, selective replication of hot data, and load-aware routing. Tolerate variability instead of eliminating it.

**Q [must]:** What are hedged requests?
**A:** After waiting ~p95 of expected latency, send a duplicate to another replica and use whichever returns first. Cuts the tail dramatically for ~5% extra load — Dean's go-to technique.

**Q [must]:** What are tied requests?
**A:** Send the request to two replicas simultaneously, each tagged with the other's identity; the first to start cancels its twin. Lower tail than hedging with less wasted work.

**Q [must]:** Common causes of tail latency in a single server?
**A:** GC pauses, queueing behind big requests, background tasks (compaction, log rotation), CPU/cache contention, power-state transitions, and shared-resource interference ("noisy neighbors").

**Q [must]:** How does GC cause tail latency and how do you mitigate it?
**A:** Stop-the-world pauses freeze the process for ms-to-100s-of-ms. Mitigate with low-pause collectors (ZGC/Shenandoah, ~sub-ms), off-heap data, smaller heaps, or routing around a node during its pause.

**Q [must]:** Why is p99.9 sometimes the metric that matters most?
**A:** With high fan-out and high request volume, p99.9 of a component becomes a routine occurrence for full requests; for high-fan-out services you often SLO on p99.9 or even p99.99.

**Q [must]:** How do you protect tail latency under overload?
**A:** Load shedding (drop excess early), admission control, request prioritization, concurrency limits, and backpressure. Better to fast-reject some than to let queues melt everything down.

**Q [must]:** What is a "retry storm" and how do you prevent it?
**A:** Synchronized retries after a blip amplify load and prolong the outage. Prevent with exponential backoff + jitter, retry budgets (cap retries as % of traffic), and circuit breakers.

**Q [must]:** Why add jitter to backoff?
**A:** To desynchronize clients so retries don't all hit at the same instant (thundering herd). Full jitter (random between 0 and the backoff window) is the AWS-recommended default.

**Q [must]:** What is a circuit breaker and its states?
**A:** A proxy that stops calling a failing dependency. States: Closed (normal), Open (fail fast, don't call), Half-Open (probe with a few requests to test recovery). Prevents cascading failures.

## Caching

> **Cross-ref only** — canonical treatment in [Module 04 — Caching](../04_Caching_And_Distributed_Cache/LECTURE.md). Review here for spaced repetition; do not treat as primary source.

**Q [must]:** Cache-aside vs read-through — difference?
**A:** Cache-aside: app checks cache, on miss reads DB and populates cache (app owns the logic). Read-through: cache library fetches from DB on miss transparently. Aside is most common and most flexible.

**Q [must]:** Write-through vs write-back vs write-around?
**A:** Write-through: write cache+DB synchronously (consistent, slower writes). Write-back: write cache, flush to DB async (fast, risk of loss). Write-around: write DB only, skip cache (avoids polluting cache with write-only data).

**Q [must]:** What is a cache stampede / thundering herd and the fix?
**A:** A hot key expires and thousands of concurrent misses hammer the DB simultaneously. Fix with request coalescing/single-flight, probabilistic early expiration, or locking so one request repopulates.

**Q [must]:** What's the typical cache hit ratio you aim for and why it matters?
**A:** ~90-99% for hot read paths. The DB must survive the miss rate: 1M QPS at 99% hit = 10k QPS to DB; at 90% = 100k QPS — a 10x difference in backend load.

**Q [must]:** Eviction policies: LRU vs LFU vs TTL?
**A:** LRU evicts least-recently-used (good for temporal locality), LFU evicts least-frequently-used (good for stable popularity), TTL expires by age (good for freshness/bounded staleness). Often combined.

**Q [must]:** Where do you place caches in the stack?
**A:** Client/browser, CDN/edge, load-balancer, in-app local cache, distributed cache (Redis/Memcached), DB buffer pool. Cache as close to the user as correctness allows.

## Consistency

> **Cross-ref only** — canonical treatment in [Module 05 — Distributed Systems](../05_Distributed_Systems_Theory_Consensus_Consistency/LECTURE.md).

**Q [deep]:** State the CAP theorem precisely.
**A:** Under a network *partition*, you must choose between Consistency (linearizable) and Availability; you cannot have both. When there's no partition, you can have both C and A.

**Q [deep]:** What does PACELC add to CAP?
**A:** If Partitioned, trade Availability vs Consistency; Else (normal operation), trade Latency vs Consistency. PACELC captures that even without partitions, strong consistency costs latency.

**Q [deep]:** Strong vs eventual consistency, one line each.
**A:** Strong: every read returns the latest write (linearizable), at cost of latency/availability. Eventual: replicas converge over time, reads may be stale, but you get availability and low latency.

**Q [deep]:** What is read-your-writes consistency?
**A:** A client always sees its own prior writes (even if others see stale data). Implemented via sticky sessions, routing reads to the primary, or version tracking. Important for UX after a user edits something.

**Q [deep]:** Monotonic reads — what guarantee?
**A:** Once you've seen a value, you never see an older one (no going back in time). Prevents the "refresh and my comment disappears" bug across replicas.

**Q [deep]:** What is causal consistency?
**A:** Operations causally related (happens-before) are seen in order by all; concurrent ops may be seen in any order. Strongest consistency achievable while staying available under partitions.

**Q [deep]:** What is quorum (R + W > N) and why it matters?
**A:** With N replicas, if read-quorum R + write-quorum W > N, reads and writes overlap on at least one node, guaranteeing the latest write is seen. Tune R/W for read- vs write-latency.

**Q [deep]:** Quorum config for fast reads vs fast writes (N=3)?
**A:** Fast reads: R=1, W=3 (writes slow, reads cheap). Fast writes: W=1, R=3. Balanced/strong: R=2, W=2 (R+W=4>3). You trade which path eats the latency.

**Q [deep]:** What does "linearizability" guarantee that "serializability" doesn't?
**A:** Linearizability = real-time ordering of single-object operations (recency). Serializability = transactions appear in *some* serial order (no recency guarantee). Strict serializability = both.

**Q [deep]:** When is eventual consistency clearly acceptable?
**A:** Like counts, view counts, feeds, DNS, product catalogs — staleness of seconds is invisible and availability matters more. Use strong only where correctness demands it (balances, inventory, auth).

## Trade-offs

**Q [deep]:** Latency vs consistency — how do you frame the trade?
**A:** Strong consistency requires coordination (quorum/consensus/cross-region round-trips) which adds latency; eventual consistency serves locally and fast. Choose per data type, not per system.

**Q [deep]:** Latency vs durability trade-off?
**A:** Synchronous replication to multiple AZs before ack = durable but slower; async = fast ack but a window of potential loss on failure. Pick based on how bad data loss is for that write.

**Q [deep]:** Cost vs availability — how do you reason at L7?
**A:** Each nine roughly multiplies infra cost (redundancy, multi-region, standby capacity). Quantify cost of downtime per minute vs cost of the nine; stop where marginal cost exceeds marginal value.

**Q [deep]:** Normalization vs denormalization trade-off?
**A:** Normalize for write integrity and storage efficiency; denormalize for read performance (avoid joins/fan-out) at the cost of update complexity and storage. Read-heavy systems denormalize.

**Q [deep]:** SQL vs NoSQL — the honest one-liner?
**A:** SQL for strong consistency, complex queries/joins, transactions; NoSQL for horizontal scale, flexible schema, and simple access patterns at massive write volume. Choose by access pattern, not hype.

**Q [deep]:** Sync vs async processing — when async?
**A:** Async (queue/event) when the work can tolerate delay, must absorb bursts, or decouples a slow dependency from the user path. Sync when the user needs the result now and it's fast.

**Q [deep]:** Push (fan-out-on-write) vs pull (fan-out-on-read) for feeds?
**A:** Push precomputes timelines (fast reads, expensive writes, bad for celebrities); pull assembles at read time (cheap writes, slower reads). Hybrid: push for most, pull for high-fan-out accounts.

**Q [deep]:** Polling vs long-polling vs WebSockets vs SSE?
**A:** Polling: simple, wasteful. Long-poll: fewer empty responses. SSE: server→client stream over HTTP. WebSocket: full-duplex, best for chat/real-time but stateful and harder to scale. Match to update frequency.

**Q [deep]:** Stateless vs stateful services — default and exception?
**A:** Default stateless for easy horizontal scale and failover; accept statefulness only when locality is essential (in-memory game state, connection-bound streams) and then plan for sharding + sticky routing.

**Q [deep]:** Strong vs eventual for a "likes" counter at scale — what do you say?
**A:** Eventual: use approximate/aggregated counters (sharded counters, async rollup, even HyperLogLog for uniques). Nobody needs an exact real-time like count; trading precision buys massive scale.

**Q [deep]:** How do you trade accuracy for scale on cardinality/counting?
**A:** Probabilistic data structures: HyperLogLog for unique counts (~2% error, KBs of memory for billions), Bloom filters for membership, Count-Min Sketch for frequency. Exactness is expensive; approximate when tolerable.

**Q [deep]:** When do you choose a message queue vs a log (Kafka)?
**A:** Queue (SQS/RabbitMQ) for task distribution with per-message ack and deletion; log (Kafka) for ordered, replayable, multi-consumer streams with retention. Replay/ordering → log; simple work distribution → queue.

**Q [deep]:** Idempotency — why and how?
**A:** Retries and at-least-once delivery cause duplicates; idempotency keys / dedup tables make repeated operations safe (same result, no double-charge). Essential for any retryable write path.

**Q [deep]:** At-least-once vs exactly-once delivery — the real talk?
**A:** True exactly-once over a network is generally impossible; you get at-least-once delivery + idempotent processing, which is effectively-once. Don't promise exactly-once without idempotency.

**Q [deep]:** Synchronous cross-region writes — why avoid and what instead?
**A:** They pay ~60-150ms RTT per write and couple availability across regions. Prefer single-region write ownership with async replication, or conflict-free types (CRDTs) for multi-master.

**Q [deep]:** Coarse vs fine-grained services — the trade?
**A:** Fine-grained (microservices) gives independent scaling/deploys but multiplies network hops, availability tax, and operational overhead. Don't split until the org/scale demands it — premature microservices are a classic L6 anti-pattern.

**Q [deep]:** How do you trade development speed vs scalability early-stage?
**A:** Start with a modular monolith + managed services; scale-out the bottleneck component only when data proves it. Premature distributed architecture buys complexity you don't need yet — a Staff-level judgment call.

## Bottlenecks & Scaling

**Q [must]:** What's usually the first bottleneck in a naive design?
**A:** The single database — reads and writes on one primary. First moves: add read replicas, add a cache, then shard writes. State this proactively before being asked.

**Q [must]:** Read replicas vs sharding — what each solves?
**A:** Replicas scale *reads* and add availability (but lag, and don't help writes). Sharding scales *writes* and storage by partitioning data (but adds cross-shard query/transaction pain). Different problems.

**Q [must]:** How do you pick a shard key?
**A:** High cardinality, even distribution, and aligned with the dominant query (so most queries hit one shard). Avoid keys causing hotspots (e.g., timestamp, celebrity ID) or scatter-gather.

**Q [must]:** What is a hotspot/hot shard and how do you fix it?
**A:** One shard/key getting disproportionate traffic (celebrity, trending item). Fix with key salting, splitting the hot key, dedicated replicas, or caching the hot item. Even hashing isn't enough if one key is hot.

**Q [must]:** Why consistent hashing for sharding?
**A:** Adding/removing a node remaps only ~1/N of keys instead of nearly all (as with mod-N hashing), minimizing data movement and cache invalidation on resize. Virtual nodes smooth the distribution.

**Q [must]:** How do you scale a database write path past one primary?
**A:** Shard by key (range/hash), use multi-leader or leaderless for write availability, batch/coalesce writes, and offload to write-optimized stores (Cassandra/LSM). Eventually move heavy writes off the relational primary.

**Q [must]:** Load balancer algorithms — name three and when.
**A:** Round-robin (uniform requests), least-connections (varying request cost), consistent-hash/sticky (cache locality or stateful sessions). Power-of-two-choices is a great default for tail latency.

**Q [must]:** What is "power of two choices" load balancing?
**A:** Pick two random servers, route to the less-loaded one. Exponentially better tail-load distribution than random for almost no cost — avoids the herding of pure least-loaded.

**Q [must]:** How do you prevent cascading failure across a fleet?
**A:** Circuit breakers, bulkheads (isolate resource pools), timeouts everywhere, load shedding, backpressure, and capacity headroom. Contain the blast radius so one failure doesn't take the rest down.

**Q [must]:** What's a bulkhead pattern?
**A:** Isolate resources (thread pools, connection pools) per dependency/tenant so one slow/failed dependency can't exhaust shared capacity and sink everything. Borrowed from ship compartments.

**Q [must]:** Why are timeouts mandatory on every network call?
**A:** Without them, a slow dependency exhausts threads/connections and cascades into total failure. Set timeouts below the caller's own SLO, and pair with retries + circuit breakers.

**Q [must]:** How do you set a timeout value sensibly?
**A:** Slightly above the dependency's p99/p99.9 (so you don't kill healthy-but-slow requests) but below your own latency budget. Too tight = false failures; too loose = thread exhaustion.

**Q [must]:** What's the role of backpressure?
**A:** Signal upstream to slow down when downstream is saturated (bounded queues, rejection, flow control) instead of building unbounded queues that blow up latency and memory. Fail fast, don't buffer forever.

**Q [must]:** When do you introduce a CDN and what does it solve?
**A:** For static/cacheable content and geographically distributed users — it cuts latency (edge proximity) and offloads origin bandwidth. Essential once you're serving images/video/JS at scale.

**Q [must]:** How do you scale stateful connections (millions of WebSockets)?
**A:** Horizontal connection-gateway tier with sticky routing, a pub/sub backplane (Redis/Kafka) to route messages between gateways, and connection-count-based load balancing. Size gateways: **~50–100K connections/box** (conservative JVM baseline; tuned epoll/Go reaches ~300–500K). State which node holds which connection.

**Q [must]:** What's your go-to answer for "how would you scale this 10x"?
**A:** Re-run the estimation at 10x, find the component that breaks first (usually DB or fan-out), and apply the next scaling lever (cache → replicas → shard → async → regionalize). Show you re-derive, not guess.

## Monitoring & Operations

**Q [must]:** What are the "four golden signals"?
**A:** Latency, Traffic, Errors, Saturation. Google SRE's core dashboard for any service — if you monitor only four things, monitor these.

**Q [must]:** What are the RED and USE methods?
**A:** RED (services): Rate, Errors, Duration. USE (resources): Utilization, Saturation, Errors. RED for request-driven services, USE for hardware/resources like CPU, disk, network.

**Q [must]:** Why monitor saturation specifically?
**A:** It's the leading indicator — queue depth/utilization rises before latency and errors spike. Saturation tells you you're about to fail; errors tell you that you already did.

**Q [must]:** What's the difference between monitoring and observability?
**A:** Monitoring = known dashboards/alerts for known failure modes. Observability = ability to ask new questions about unknown failures (high-cardinality traces/logs/metrics). At scale you need observability, not just monitoring.

**Q [must]:** Why distributed tracing in a microservice design?
**A:** To follow one request across services and find which hop owns the latency/error. Without trace IDs propagated end-to-end, debugging tail latency in a fan-out system is guesswork.

**Q [must]:** What's the operational value of graceful degradation?
**A:** Serve a reduced experience (stale cache, default ranking, dropped non-critical features) instead of failing entirely when a dependency is down. Protects core availability and user trust during incidents.

**Q [must]:** What's a sensible deployment strategy to protect SLOs?
**A:** Canary/progressive rollout with automated rollback on SLI regression, behind feature flags. Limits blast radius and lets the error budget gate the release pace.
