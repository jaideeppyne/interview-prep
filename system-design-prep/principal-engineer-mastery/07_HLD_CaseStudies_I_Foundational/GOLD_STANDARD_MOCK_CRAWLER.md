# Gold-Standard Mock Interview — Design a Web Crawler at Scale

> **Level:** FAANG Principal / Staff (L6/L7) System Design
> **Verdict modeled:** STRONG HIRE
> **Format:** Realistic transcript. **Interviewer** drives prompts and probes; **Candidate** responds in the first person as the ideal performer — structured, opinionated, trade-off-driven.
> **Focus:** Mercator URL frontier, robots.txt politeness, Bloom/SimHash dedup, DNS caching, estimation math.

---

**Interviewer:** Design a web crawler that can crawl billions of pages on the internet. Take it end to end.

**Candidate:** Classic foundational system — deceptively simple on the surface, brutal in the details. The interesting design isn't "fetch HTML and parse links"; it's **how you schedule work fairly across billions of URLs without getting banned, without re-crawling the same page forever, and without DNS melting your fleet**. Let me scope, size, then commit to the frontier design, dedup strategy, and the politeness layer — that's where crawlers live or die.

**Interviewer:** Clarifiers?

**Candidate:** Functional:

1. **Scope of content?** I'll assume HTML pages first; extensible to images/PDFs via a pluggable fetcher interface.
2. **Seed URLs?** Provided externally (sitemaps, curated lists, user submissions).
3. **Refresh?** Periodic recrawl with tunable freshness — news hourly, static pages weekly.
4. **Output?** Parsed text + metadata into a search-index pipeline; raw HTML to blob store for replay/debug.

Non-functional:

5. **Politeness** — respect `robots.txt`, per-host crawl delay, no hammering.
6. **Dedup** — URL-level and content-level (near-duplicates).
7. **Scale** — billions of unique URLs, fault-tolerant, horizontally scalable fetchers.
8. **Coverage vs freshness** — tunable; I'll design for both.

**Interviewer:** Good. Assume **1 billion pages/month** crawl target, average page **100 KB**, must respect robots, dedup at URL and content level. Go.

**Candidate:** Assumptions locked:

- **BFS-style frontier** with priority — DFS gets stuck deep in one site; BFS spreads coverage.
- **Mercator-style URL frontier** — prioritizer → per-host FIFO queues → politeness scheduler.
- **Bloom filter + sharded seen-set** for URL dedup at billions scale.
- **SimHash** for near-duplicate content detection.
- **Aggressive DNS caching** — resolution is a real latency and throughput bottleneck.
- **Stateless fetcher pool**; frontier persisted so crashes don't lose work.

---

## Estimation

**Interviewer:** Back-of-the-envelope.

**Candidate:**

**Crawl throughput:**
- 1B pages/month ÷ 30 days ÷ 86,400 sec ≈ **~385 pages/sec average**.
- Peak with 3× headroom ≈ **~1,200 pages/sec** sustained fetch rate.

**Bandwidth / storage:**
- 385 pages/s × 100 KB ≈ **~38 MB/s ingest** average, peak ~**115 MB/s**.
- 1B × 100 KB ≈ **~100 TB/month** raw HTML. Long-term I store **parsed text** (~20 KB/page) → **~20 TB/month** to the index pipeline; raw HTML in blob store with TTL.

**URL frontier size:**
- Billions of discovered URLs over time. Frontier entry ≈ **~200 bytes** (canonical URL + priority + metadata).
- 5B URLs × 200B ≈ **~1 TB** frontier state — must be **sharded and persisted** (Kafka/DB), not in-memory on one node.

**Dedup memory (Bloom filter):**
- 5B URLs, target false-positive rate 1% → Bloom filter ≈ **~6 GB** (roughly 10 bits/element). Fits in RAM across a small cluster; false positives cost an extra DB lookup, not a wrong crawl decision.

**DNS math (the sleeper bottleneck):**
- At 1,200 pages/sec, if every fetch hits DNS uncached: 1,200 lookups/sec.
- DNS RTT ~20–50ms → without cache, **~24–60 concurrent in-flight DNS queries minimum**, and resolver rate limits kick in around **~1K qps** per resolver IP.
- Real crawlers see **30–50% of fetch latency in DNS** on cold hosts. Aggressive caching drops effective DNS QPS to **~50–100/sec** — the difference between working and getting throttled by upstream resolvers.

Takeaway: average throughput is modest; **frontier scheduling, dedup at billions scale, and DNS** drive the architecture.

---

## Architecture

**Interviewer:** Draw it.

**Candidate:**

```
  [Seed URLs] ──▶ [URL Frontier]
                       │
         ┌─────────────┼─────────────┐
         │  Prioritizer │ per-host   │
         │  (importance)│ FIFO queues│
         └─────────────┼─────────────┘
                       │ politeness scheduler
                       ▼
              [Fetcher pool] ──▶ [DNS cache / resolver]
                       │
                       ▼
              [Robots.txt cache]
                       │
                       ▼
              [Content fetcher] ──▶ [HTTP client]
                       │
              ┌────────┴────────┐
              ▼                 ▼
        [URL extractor]    [Content parser]
              │                 │
              ▼                 ▼
        [URL filter/       [Dedup layer]
         normalize]         Bloom → seen-set
              │             SimHash (content)
              └──────▶ [URL Frontier]  (new URLs)
                       │
                       ▼
              [Storage: blob + Kafka → index pipeline]
```

**Happy path:**
1. Politeness scheduler picks the next eligible URL from a per-host queue.
2. Fetcher resolves host via **DNS cache** (miss → resolver, populate cache with TTL).
3. Check **robots.txt cache** for this host — allowed path? Crawl-delay?
4. HTTP GET with conditional headers (`If-Modified-Since`) for recrawls.
5. Parser extracts text + outlinks. **URL dedup** (canonicalize → Bloom → sharded seen-set). **Content dedup** (SimHash fingerprint).
6. New URLs → filter (traps, length caps) → frontier. Parsed doc → Kafka → search indexer.

---

## URL Frontier — Mercator politeness

**Interviewer:** This is the heart. Explain the frontier. How do you crawl 1,200 pages/sec but never exceed 1 req/sec per host?

**Candidate:** Two goals that fight each other: **throughput globally** vs **politeness per host**. Mercator's insight: separate them into layers.

**Layer 1 — Prioritizer:** Global priority queue by importance — PageRank proxy, freshness deadline, seed boost. News sites with `recrawl_by < now` bubble up. This is *what* to crawl next in the abstract.

**Layer 2 — Per-host FIFO queues:** Every URL is routed to `queue[hostname]`. Within a host, FIFO preserves BFS-ish ordering and prevents one deep path from starving others on the same domain.

**Layer 3 — Politeness scheduler (the key):** A single dispatcher maintains `next_eligible_time[host]`. It scans hosts whose delay has expired, picks one URL from that host's queue, hands it to a fetcher, sets `next_eligible_time[host] = now + crawl_delay`.

**Concrete example — 1,200 pages/sec, max 1 req/sec/host:**
- With 1,200 distinct hosts eligible simultaneously → 1,200 pages/sec, 1 req/sec each. ✓
- If only 50 hosts have work → max 50 pages/sec. Throughput is **host-parallelism-limited**, which is correct — you can't go faster without violating politeness.

**Per-host concurrency:** I'd cap at **1–2 concurrent connections per host** (some sites tolerate 2; default 1). Implemented as a semaphore per host in the scheduler.

**Interviewer:** **Pushback:** A global priority queue is simpler. Why three layers?

**Candidate:** A single global PQ ignores politeness — you'd pop `cnn.com/article/1`, then `cnn.com/article/2` back-to-back and hammer one host. You *could* add a delay after dequeue, but then high-priority URLs for busy hosts starve low-priority URLs for idle hosts, and you lose fairness. Mercator's per-host queues + politeness layer decouple **"what's important"** from **"when this host is available"**. The prioritizer feeds into per-host queues (not directly to fetchers), so importance is per-host local, and the global scheduler only picks among *eligible* hosts. It's more moving parts, but it's how production crawlers (Google, Bing) actually work.

**Interviewer:** How do you avoid the politeness scheduler becoming a bottleneck?

**Candidate:** It's O(number of eligible hosts), not O(total URLs). With a **min-heap keyed by `next_eligible_time`**, each dispatch is O(log H) where H = active hosts (~millions max, but only ~10K–100K have pending work at once). Fetchers are stateless workers pulling from a dispatch stream (Kafka topic `fetch-tasks`). The scheduler is a small fleet of 10–20 nodes, sharded by `hash(hostname)` so all URLs for a host hit the same scheduler shard — preserving ordering.

---

## robots.txt and politeness

**Interviewer:** Walk me through robots.txt. What if it's wrong or missing?

**Candidate:**

**Fetch & cache:** On first encounter with `example.com`, fetch `https://example.com/robots.txt`. Parse with a standard library (allow/disallow, crawl-delay, sitemap directives). Cache in a **per-host robots cache** (Redis/dedicated store) with TTL **24h** (or until a fetch returns 403/401 suggesting a policy change).

**Enforcement on every URL:**
1. Canonicalize URL → extract path.
2. Longest-prefix match against disallow rules for our User-Agent (`MyCrawler/1.0`).
3. If disallowed → mark URL `skipped:robots`, do not fetch. Still extract no links (we never fetched).
4. Honor `Crawl-delay: 2` → set this host's delay to **max(configured_default, robots_delay)**. Default 1 req/sec; if robots says 2s, we do 0.5 req/sec.

**Missing robots.txt (404):** Treat as **no restrictions** — standard behavior. Log it.

**robots.txt fetch fails (5xx/timeout):** **Conservative default** — use global default delay (1 req/sec), do **not** crawl aggressively. Retry robots fetch with backoff. I'd rather slow down than get IP-banned.

**Interviewer:** **Pushback 2:** robots.txt is advisory. Why not skip it for speed?

**Candidate:** Because getting blocked is an existential risk for a crawler at scale. One IP ban can cost **millions of pages/day** of coverage. robots.txt is the legal and operational contract with site owners. Skip it and your error rate isn't "some 403s" — it's **progressive IP/range blocks** that take days to recover. Speed without politeness is a crawler that stops crawling. The crawl-delay in robots is also a strong signal of fragile infrastructure — honoring it is cheaper than ops firefighting.

---

## Dedup — Bloom filter and SimHash

**Interviewer:** Billions of URLs. How do you avoid crawling the same URL twice and the same content under different URLs?

**Candidate:** Two distinct problems:

**URL dedup (exact):**

1. **Canonicalize** before hashing: lowercase scheme/host, strip default port, remove fragment (`#`), sort query params, resolve relative paths, punycode normalization.
2. **Bloom filter check** — if "definitely not seen," proceed. If "maybe seen" (false positive ~1%), confirm against the **sharded seen-set** (Cassandra/DynamoDB keyed by `hash(canonical_url)`).
3. On confirmed new URL: insert into seen-set, add to Bloom, enqueue to frontier.
4. Bloom is **in-memory per dedup shard**, rebuilt periodically from seen-set snapshots. False positives waste a DB lookup, not a fetch — acceptable.

**Why not just the DB?** 5B rows × point lookup at 1,200/sec = the seen-set is fine for confirms, but you can't afford a DB read on *every* discovered link (millions/sec during bursts). Bloom filters out **~99%** cheaply.

**Content dedup (near-duplicate):**

- Compute **SimHash** over extracted text (64-bit fingerprint).
- Query an **LSH index** bucketed by SimHash hamming distance ≤ 3.
- If near-match found → skip indexing, record `canonical_doc_id` alias.
- Catches mirror sites, `www` vs non-www duplicates, boilerplate-heavy templates.

**Interviewer:** Bloom filter false negatives?

**Candidate:** Bloom has **no false negatives** — if it says "not seen," it's definitely not in the set. Only false positives. So we never skip a genuinely new URL. Worst case: extra DB lookup. The risk is Bloom saturation if we never rebuild — I'd rebuild weekly from the authoritative seen-set, or use a **scalable Bloom / counting Bloom** if deletes matter (they mostly don't for crawlers — URLs are monotonically discovered).

**Interviewer:** **Pushback 3:** Why SimHash instead of MD5 of the page?

**Candidate:** MD5 is exact — `example.com/page` and `mirror.com/page` with identical text hash the same, but a page with an extra footer ad doesn't. SimHash is **locality-sensitive**: small text changes → small hamming distance. That's the right semantic for "is this page *essentially* the same content?" MD5 gives 0% near-duplicate detection; SimHash gives tunable similarity at 64-bit compactness. Cost: LSH index maintenance. Worth it at index scale where storing 30% duplicate docs wastes TB and degrades search quality.

---

## DNS cache bottleneck

**Interviewer:** You mentioned DNS is a bottleneck. Make it concrete.

**Candidate:** Every fetch to a **new host** needs resolution. At steady state, crawls are mostly recrawls of known hosts → cache hit rate **>95%**. But discovery bursts (millions of new links from a viral page) spike cold-host lookups.

**Without cache:**
- 1,200 fetches/sec, 40% cold hosts → **480 DNS qps**.
- Each lookup 30ms → 480 × 0.03 ≈ **14 concurrent resolver connections** just for DNS, and many resolvers rate-limit at 100–1K qps per IP.
- Fetch latency: 30ms DNS + 100ms HTTP = **130ms/page** → effective throughput collapses.

**With centralized DNS cache:**
- **Dedicated DNS resolver fleet** (not libc `getaddrinfo` per fetcher). Fetchers call `resolve(host)` on an internal service.
- Cache: **Redis/local LRU**, TTL = min(SOA TTL, cap at 1 hour). 10M host entries × ~100 bytes ≈ **~1 GB** — trivial.
- Cache hit rate 97% → **~36 DNS qps** to upstream. Latency on hit: **<1ms**. On miss: async prefetch, fetcher parks the URL back in queue with `retry_after=100ms`.

**Additional optimizations:**
1. **Prefetch DNS** when URLs are enqueued — resolve before the politeness slot fires.
2. **Per-host resolver connection pooling** — reuse TCP to upstream DNS.
3. **Negative caching** — NXDOMAIN cached too, prevents hammering bad hosts.

**Quantified:** DNS cache turns a **30–50% latency tax** into **<1%**. At 1,200 pages/sec, that's the difference between needing 200 fetchers vs 400.

---

## Traps, fault tolerance, freshness

**Interviewer:** Quick hits — spider traps, failures, recrawl.

**Candidate:** **Traps:** Infinite calendars (`/2024/01/01`, `/2024/01/02`…), session-ID URLs, CMS faceted search. Defenses: **max depth per domain** (e.g., 15 hops from seed), **max pages per domain** (e.g., 100K), URL length cap (2 KB), detect **low-content / high-link-ratio** pages and downrank. Trap detector runs at URL-filter stage before frontier insert.

**Fault tolerance:** Frontier in **Kafka** (durable log per shard). Fetcher checkpoints `last_fetched_offset`. Crash → another fetcher resumes. Fetched content in blob store is idempotent (overwrite by URL+fetch_id). **At-least-once fetch**, dedup makes indexing idempotent.

**Freshness:** Per-URL `next_crawl_time` based on change rate — `Last-Modified` / `ETag` stable → exponential backoff (daily → weekly → monthly). News domains override with fixed 1h recrawl. Prioritizer uses `next_crawl_time` as primary sort key.

---

## Closing recap

**Interviewer:** Wrap it up.

**Candidate:** **One breath:** A horizontally scaled crawler with a **Mercator three-layer frontier** (prioritizer → per-host FIFO → politeness scheduler) enforcing **1 req/sec/host** while sustaining **~1,200 pages/sec** via host parallelism; **robots.txt cached and enforced** with conservative defaults on failure; **Bloom-filter-fronted URL dedup** at billions scale plus **SimHash near-duplicate detection**; **centralized DNS cache** cutting resolution from 30% of latency to noise; output to **blob store + Kafka index pipeline** with trap limits and adaptive recrawl.

**Three trade-offs:**
1. **Mercator complexity vs single queue:** I pay three layers to decouple global priority from per-host fairness — without it, you get banned or starve coverage.
2. **Bloom false positives vs memory:** 1% FPR costs extra DB lookups; 0.1% FPR costs 2× Bloom memory. 1% is the sweet spot at 5B URLs.
3. **Conservative robots failure handling vs throughput:** On robots fetch failure, I slow down rather than assume allow — coverage loss from a ban is worse than crawling 10% slower for an hour.

**Interviewer:** Strong. Thanks.

**Candidate:** Thank you. With more time: **adaptive politeness** (back off on 429/503 automatically), **geo-distributed fetcher placement**, and the **exact Bloom rebuild strategy** during rolling deploys without a dedup window gap.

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
