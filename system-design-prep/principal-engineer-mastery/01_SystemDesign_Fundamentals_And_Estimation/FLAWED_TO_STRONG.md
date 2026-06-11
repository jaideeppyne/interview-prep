# Flawed to Strong — System Design Fundamentals & Estimation

Use these drills after reading the mock. Each weak answer is a quote interviewers actually hear; the pushback is what they say next.

---

## Drill 1: Fake precision in server count

**Weak answer:**

> We need exactly 823 servers for this service.

**Why it fails:**

Back-of-the-envelope math is for **order-of-magnitude and bottleneck identification**, not decimal precision. "823" signals you optimized the wrong thing and can't defend your assumptions.

**Interviewer pushback:**

> Walk me through the assumptions. If DAU is 2× what you assumed, which number moves first — and by how much?

**Strong repair:**

State assumptions explicitly (DAU, peak multiplier, bytes/request, CPU per request). Compute a **range** ("~500–800 app servers at 70% util, dominated by fan-out I/O, not CPU"). Name the binding constraint and headroom policy (N+2, 60–70% steady-state target).

**One-sentence lesson:**

Round aggressively, label every assumption, and name the bottleneck — precision without bounds is noise.

---

## Drill 2: Series availability with 0.999³

**Weak answer:**

> Each service is 99.9% available, so the chain is 99.9% too — three nines end to end.

**Why it fails:**

Components **in series multiply unavailability**: 0.999³ ≈ **0.997** → ~**99.7%**, not 99.9%. Each dependency is a tax; you cannot stack three "three-nines" services and still promise three nines.

**Interviewer pushback:**

> You have API → Auth → DB in series. Auth is your weakest link at 99.9%. How many hours of downtime per year does that chain actually buy you?

**Strong repair:**

Compute series: multiply availabilities (or add downtime budgets). Call out Auth as binding (~8.8 h/yr from that hop alone). Fixes: make downstream calls async/best-effort, cache/degrade, or add parallel redundancy *within* a tier (1 − (1−p)²) — and defend **independence** (shared deploy pipeline defeats redundancy).

**One-sentence lesson:**

Serial paths multiply failure; redundancy only helps when failures are independent.

---

## Drill 3: Fan-out tail math — N=50 vs N=100

**Weak answer:**

> I fan out to 50 backends in parallel, so user p99 is roughly the average backend latency.

**Why it fails:**

At fan-out width *N*, the probability at least one backend is slow is **1 − (1 − p_slow)^N**. At 1% slow tail per backend: N=50 → ~39% of requests hit a slow peer; N=100 → ~**63%**. The backend p99 becomes close to the user-facing **median**.

**Interviewer pushback:**

> Each of your 100 timeline shards has p99 = 10ms. Your feed service waits for all 100. What's the user's p99 — 10ms?

**Strong repair:**

Quote tail-at-scale: user p99 ≈ slowest-of-N, not mean. Mitigations: **hedged requests**, partial-quorum responses (return when 95/100 reply), reduce fan-out depth, precompute timelines. Always speak in **p99/p99.9**, never average.

**One-sentence lesson:**

Under fan-out, the tail is the system — width 100 turns a 1% backend anomaly into a coin flip for every user.

---

## Drill 4: Conflating S3 durability with availability

**Weak answer:**

> We store backups on S3 — 11 nines of durability means 11 nines of availability.

**Why it fails:**

S3 advertises **11 nines durability** (data not lost once stored) but **99.9% SLA availability** (Standard) — designed target ~99.99%. A system can be momentarily unreachable yet lose nothing, or vice versa for a cache.

**Interviewer pushback:**

> S3 has a regional outage for 20 minutes. Did we lose data, miss our availability SLO, or both?

**Strong repair:**

Separate the axes: durability = replication + ack policy + erasure coding; availability = uptime / (uptime + downtime). For backups, durability is the win; for hot-path reads, design around S3 latency and outage windows (multi-region, cached metadata, retry with backoff).

**One-sentence lesson:**

Durability and availability are different contracts — conflating them is how you promise the wrong SLO.

---

## Drill 5: Silently mixing peak and average QPS

**Weak answer:**

> 600M tweets/day → 600M / 86,400 ≈ 7,000 QPS, so one Postgres primary handles it.

**Why it fails:**

7,000 is **average**; peak is typically **2–3×** (~15–21K). Worse, you mixed write QPS with read fan-out (100:1 → ~600K–1.5M read QPS peak). Sizing on average while designing for peak load is a 3× underestimate.

**Interviewer pushback:**

> Black Friday is 3× your daily average. Your cache is sized for 7K. What happens at minute 3?

**Strong repair:**

Compute **avg and peak separately** for reads and writes. Label each: "6K avg write QPS, ~15K peak; 600K avg read QPS, ~1.5M peak." Size caches, connection pools, and shard count on **peak × headroom**, not average.

**One-sentence lesson:**

Always show avg and peak side by side — silently mixing them is the fastest way to undersize by 3×.

---

## Drill 6: Ignoring same-DC RTT in the latency budget

**Weak answer:**

> The in-memory lookup is 100ns, so our API p99 is sub-microsecond.

**Why it fails:**

A single same-datacenter **round trip is ~0.5ms** — ~5,000× slower than a RAM reference. Real requests traverse network hops, serialization, queuing, and fan-out. 100ns is one cache-line read, not an end-to-end path.

**Interviewer pushback:**

> Your service does one Redis round trip and one DB round trip, both in the same AZ. What's the floor on p50 latency?

**Strong repair:**

Build a **latency budget per hop**: client → LB (~1ms) → service → Redis RTT (~0.5–1ms) → DB RTT (~1–5ms) → fan-out. Co-locate hot paths, batch where possible, and dread cross-region synchronous calls (~70–150ms RTT).

**One-sentence lesson:**

Same-DC RTT dominates in-memory ops — budget in milliseconds per hop, not nanoseconds per lookup.

---

## Drill 7: RAM vs SSD vs disk ordering wrong

**Weak answer:**

> SSD is faster than RAM for sequential reads, so we'll read directly from SSD and skip the cache.

**Why it fails:**

The canonical ordering is **RAM (~100ns) ≪ SSD random read (~16–100µs) ≪ HDD seek (~5–10ms) ≪ cross-region RTT (~70–150ms)**. Sequential 1MB from RAM (~250µs) still beats SSD sequential (~50–150µs) for hot data. SSD wins on cost-per-GB, not latency vs RAM.

**Interviewer pushback:**

> Your working set is 200GB and you have 64GB RAM. Walk me through what happens on a cache miss for a feed page.

**Strong repair:**

Cache the **hot working set** in RAM (or Redis); SSD/disk for cold/archive. On miss, pay the SSD penalty once, then promote to cache. Size cache to hit ratio target (e.g., 95% of reads <1ms from RAM).

**One-sentence lesson:**

Know the latency ladder by heart — each tier is ~100–1000× slower than the one above it.

---

## Drill 8: "Highly available" without composition math

**Weak answer:**

> We'll make it highly available by adding replicas.

**Why it fails:**

Replicas help only with **independent failures, correct failover routing, and defined RTO/RPO**. Three AZs with 70% steady-state util lose one AZ → survivors run at **70% ÷ 2/3 ≈ 105%** — overload, not comfortable headroom.

**Interviewer pushback:**

> You run N+1 across 3 AZs at 70% utilization. One AZ dies. Can you serve traffic without shedding?

**Strong repair:**

Compute failover headroom: after losing 1/3 of fleet, util = steady ÷ surviving fraction. Pre-provision **N+2**, load-shedding tiers, and cache warming. Distinguish series vs parallel availability; name correlated-failure modes (bad deploy everywhere).

**One-sentence lesson:**

Availability is math plus failover behavior — replicas without headroom math just move the outage to the remaining AZs.