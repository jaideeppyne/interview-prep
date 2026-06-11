# Mechanism Internals — Fundamentals & Capacity Estimation

> Single source of truth for latency, availability, and queueing numbers used across the corpus.
> Other modules cross-link here; do not duplicate conflicting figures elsewhere.

---

## Canonical Latency Table (Jeff Dean, rounded)

| Operation | Latency | Note |
|-----------|---------|------|
| L1 cache reference | 0.5 ns | |
| Branch mispredict | 5 ns | |
| L2 cache reference | 7 ns | |
| Mutex lock/unlock | 25 ns | |
| Main memory (RAM) reference | 100 ns | single cache line |
| Compress 1 KB (Snappy) | 1–3 µs | |
| Send 1 KB over 1 Gbps network | ~10 µs | |
| Read 1 MB sequentially from RAM | ~20–50 µs | modern DDR4/5 at 20–50 GB/s (the classic 2012 table says 250 µs at 4 GB/s — quote the modern figure and say which era you're using) |
| SSD random read | ~16–100 µs | |
| Read 1 MB sequentially from SSD | ~50–150 µs | NVMe; always slower than RAM sequential |
| Round trip within same datacenter | ~0.5 ms | |
| Cross-AZ RTT (same region) | ~0.5–1 ms | cloud/region dependent |
| Read 1 MB sequentially from disk (HDD) | ~1–5 ms | |
| Disk seek (HDD) | ~5–10 ms | |
| Round trip CA ↔ Netherlands | ~150 ms | speed of light bound |

**Mental model:** RAM single-line ref (~100 ns) ≠ 1 MB sequential (~20–50 µs) — different access patterns, both faster than any SSD. Same-DC RTT (~0.5 ms) dominates in-memory ops.

---

## Availability Composition

### Series (request must pass all components)
```
A_total = A₁ × A₂ × A₃
Three services at 99.9% each: 0.999³ = 0.998001 ≈ 99.8% (~17.5 h/yr down)
```

### Parallel (any one replica suffices — **only if failures are independent**)
```
A_total = 1 − (1−A₁)(1−A₂)
Two 99.9% replicas: 1 − 0.001² = 99.9999%
```
Correlated failure (shared deploy, config, region control plane) collapses this math — model correlation explicitly.

### Downtime budget

| Availability | Downtime / year |
|--------------|-----------------|
| 99.9% (three nines) | 8.77 h |
| 99.99% (four nines) | 52.6 min |
| 99.999% (five nines) | 5.26 min |

---

## Queueing (M/M/1)

Utilization ρ = λ/μ. Wait-time multiplier ≈ 1/(1−ρ).

| ρ (utilization) | Latency multiplier |
|-----------------|-------------------|
| 0.50 | 2× |
| 0.70 | 3.3× |
| 0.80 | 5× |
| 0.90 | 10× |
| 0.95 | 20× |

**Design target:** ~60–70% utilization for latency-sensitive paths. The "wasted" headroom is the SLO and failover budget.

### Little's Law
```
L = λ × W
Concurrency in flight = arrival rate × mean service time
Example: 5,000 req/s × 0.02 s = 100 in-flight workers minimum
Size pools to p99 W, not mean W.
```

### Amdahl's Law
```
Speedup ≤ 1 / (s + (1−s)/N)
s = serial fraction. With s=0.1, max speedup = 10× regardless of N.
```

---

## Standard QPS Conversions

| Events/day | Avg QPS (÷ 86,400) | Round for mental math |
|------------|-------------------|----------------------|
| 1 B | 11,574/s | ~12k/s |
| 500 M | 5,787/s | ~6k/s |
| 100 M | 1,157/s | ~1.2k/s |

Peak ≈ 2–10× average depending on traffic shape.

---

## Durability vs Availability (S3 example)

- **Durability:** 11 nines (99.999999999%) — data not lost once acknowledged.
- **Availability:** S3 Standard (always ≥3 AZs — there is no "single-AZ Standard") is **designed for 99.99%** with an **SLA of 99.9%**; One Zone-IA (single AZ) is designed for 99.95% with an SLA of 99%.
- **Design target vs SLA:** the SLA is the contractual floor (with payout penalties and headroom below the engineering target). Quoting the design target as "the SLA" is a precision slip an AWS-savvy interviewer will catch.

Do not conflate durability with availability — and do not conflate design targets with SLAs.

---

## Tail-at-Scale

If p99 of one dependency is 1 s and you fan out to N backends and wait for all:
```
P(at least one slow) = 1 − (1 − 0.01)^N
N=50 → ~39% of requests hit ≥1 slow backend at 1% slow rate
N=100 → ~63%
```
Mitigations: hedged requests, partial quorum, reduce fan-out, async aggregation.