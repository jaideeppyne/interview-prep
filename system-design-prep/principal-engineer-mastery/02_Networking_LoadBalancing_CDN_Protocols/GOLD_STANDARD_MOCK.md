# Gold-Standard Mock Interview — Global News Site: HTTPS TTFB & Edge Delivery

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** TLS termination, CDN cache-key normalization, Mumbai→Virginia latency budget, HTTP/2 vs HTTP/3.

---

## 0. Framing & Scope (first 3 minutes)

**Interviewer:** You're the principal engineer for a global news site — think BBC or Reuters scale. Users in Mumbai are complaining that article pages feel slow. The metric you own is **HTTPS TTFB p95 < 400 ms worldwide**. Walk me through how you'd diagnose and design the delivery path.

**Candidate:** Before I draw boxes, I want to separate *what* we're measuring and *where* the budget goes, because "slow news site" usually means three different problems conflated: DNS, connection setup, and origin processing. Let me ask five questions, state assumptions, size the latency budget, then design the edge-to-origin path.

Five clarifiers:

1. **What is "article page"?** I'll assume **HTML document TTFB** for a dynamic-but-cacheable article shell — not the full LCP of images/ads. TTFB = time from navigation start to first byte of the HTML response over HTTPS.
2. **Personalization?** I'll assume **light personalization** — maybe a geo-specific headline module or A/B cookie — but the article body is the same for all readers. That matters enormously for CDN cacheability.
3. **Origin location?** I'll assume **primary origin in us-east-1 (Virginia)** with a multi-region read replica story later. The Mumbai complaint is our forcing function.
4. **Traffic shape?** Global, read-heavy, spiky on breaking news. I'll size for **500K concurrent readers at peak**, **~200K article RPS** fleet-wide at a major event.
5. **Security bar?** **HTTPS everywhere**, WAF at edge, no mixed content. TLS termination happens at the edge, not on the user's laptop path to Virginia.

**Interviewer:** Good. Assume dynamic HTML shell, lightly personalized, origin in Virginia, breaking-news spikes. TTFB is the SLO.

**Candidate:** My north star: **most article requests never cross the ocean**. Edge cache hit → sub-50 ms TTFB; edge miss → bounded origin fetch with a hard latency budget. I'll quantify that budget next.

---

## 1. Estimation — Latency Budget (Mumbai → Virginia)

**Candidate:** Let me build a **latency ledger** for the worst case (cache miss, cold connection) and the common case (cache hit).

**Physics — Mumbai to Virginia RTT:**
- Great-circle distance ~13,000 km. Speed-of-light in fiber ≈ **200,000 km/s** → one-way ~65 ms, **RTT ≈ 130 ms** minimum.
- Real routing, congestion, peering: **RTT p50 ~180–220 ms**, **p95 ~250–280 ms** Mumbai→Virginia. I'll use **200 ms RTT** for planning, **280 ms** for p95 stress.

**Cold HTTPS connection (cache miss, no connection reuse):**
| Stage | Cost (Mumbai user) | Notes |
|-------|-------------------|-------|
| DNS | 20–40 ms | Anycast DNS + low TTL for failover; cached after first lookup |
| TCP handshake | 1 RTT ≈ 200 ms | SYN → SYN-ACK → ACK |
| TLS 1.3 handshake | 1 RTT ≈ 200 ms | Full handshake; 0-RTT resumption on repeat |
| HTTP request → first byte | 1 RTT + origin ≈ 200 ms + 80 ms | Request to edge, edge fetches origin on miss |
| **Total cold miss** | **~680–720 ms** | Unacceptable for p95 < 400 ms |

**Edge cache HIT (connection warm, TLS resumed):**
| Stage | Cost | Notes |
|-------|------|-------|
| DNS | 0 ms (cached) | |
| TCP+TLS | 0 ms (reuse) or ~50 ms (0-RTT resumption) | Connection pooling at edge |
| Edge → response | 5–15 ms | Mumbai PoP serves from SSD/RAM |
| **Total cache hit** | **~15–50 ms** | Meets SLO easily |

**The design implication is blunt:** I need **>90% edge cache hit ratio** on article HTML globally, and on miss I need **origin shielding + stale-while-revalidate** so the user rarely pays the full round trip. A p95 TTFB < 400 ms globally is **impossible** if every Mumbai request goes to Virginia on a cold connection. It's **achievable** if the CDN does its job.

**Bandwidth sanity:**
- 200K RPS × 25 KB average HTML (compressed) ≈ **5 GB/s** egress. CDN absorbs ~90% → origin sees **~500 MB/s**. Manageable with horizontal origin pool + shield PoP.

**Interviewer:** Show me the architecture. Where does TLS terminate, and how do you cache "lightly personalized" HTML?

---

## 2. Architecture — Edge-First Delivery

**Candidate:**

```
  [User Mumbai] ──HTTPS──▶ [CDN PoP Mumbai] ──HTTPS──▶ [CDN Shield us-east]
        │                         │                           │
        │ TLS terminates HERE     │ cache HIT → 15ms TTFB     │ cache MISS only
        │ HTTP/2 or HTTP/3        │                           ▼
        │                         │                    [Origin Pool Virginia]
        │                         │                    ┌──────────────────┐
        │                         │                    │ L7 LB (ALB/Envoy) │
        │                         │                    │ → Article API     │
        │                         │                    │ → Render service  │
        │                         │                    └──────────────────┘
        │                         │
        └── DNS: GeoDNS / Anycast ──┘ routes to nearest PoP
```

**TLS termination at the CDN edge (Mumbai PoP):**
- User negotiates TLS with the **edge certificate** (CDN-managed, auto-renewed). The edge holds the private key; origin never sees the user's TLS session.
- Edge → origin uses a **separate TLS connection** (or mTLS in a stricter deployment) on the **backhaul**. User's 200 ms RTT to Virginia never happens on the hot path.
- **TLS 1.3 + session tickets** at edge: repeat visitors resume in **0-RTT** (~0–1 RTT). Breaking-news traffic is repeat-heavy (same users refreshing) — resumption matters.
- **Cipher choice:** AES-GCM or ChaCha20-Poly1305 (better on mobile ARM). I'll disable TLS 1.2 on the edge to shed an RTT.

**L7 load balancing at origin:**
- **Round-robin / least-connections** across stateless article-render pods. Sticky sessions are unnecessary — state is in cache/DB, not the pod.
- Health checks: `/healthz` every 5 s; eject unhealthy pods in < 15 s.
- **Connection pooling** from shield to origin: Envoy/NGINX keeps **warm keep-alive pools** (500–1000 conns per origin) so a cache miss doesn't pay TCP+TLS again on the backhaul.

**Interviewer:** You said "lightly personalized." CDNs cache by URL. How do you not poison the cache?

---

## 3. CDN Cache-Key Normalization

**Candidate:** This is the detail that makes or breaks news-site CDN design. If I cache on the raw URL + all cookies, **hit ratio ≈ 0%**. If I ignore personalization entirely, I serve wrong A/B variants. The answer is **deliberate cache-key normalization**.

**Cache key components (what participates in the hash):**
```
cache_key = normalize(
  host,                    # www.example.com
  path,                    # /world/2026/06/article-slug
  query_allowlist,         # ONLY: ?page=2, ?amp=1 — strip utm_*, fbclid, etc.
  Vary-normalized headers  # Accept-Encoding: br|gzip (separate cache entries)
)
```

**Explicitly EXCLUDED from cache key (normalized away):**
- `Cookie: session_id=...` — session is client-side hydration
- `Cookie: A/B=test_bucket_B` — handled via edge-side include or SSR split (below)
- `Authorization` — not on public articles
- Geo headers the CDN adds (`CloudFront-Viewer-Country`) — **included** only if content truly varies by country (e.g., embargoed region). Default: exclude.

**Personalization without cache busting — three patterns:**

1. **Edge Side Includes (ESI) / fragment caching:** Cache the **article body** as a shared fragment (cache key = slug only, TTL 60 s). Personalize a **tiny 2 KB shell** via async JS or an edge worker. TTFB is the fast fragment.

2. **Stale-While-Revalidate (SWR):** `Cache-Control: public, max-age=30, stale-while-revalidate=300, stale-if-error=3600`. On breaking news, the 30 s fresh window means origin gets hammered — I pair this with **cache pre-warming** on publish (CDN purge + push to shield). Users always get *something* in < 50 ms; background revalidation handles freshness.

3. **Vary header discipline:** If I must `Vary: Accept-Language`, I whitelist **two** languages at the edge, not 40. Every `Vary` dimension multiplies cache cardinality.

**Normalization example:**
```
Raw request:
  GET /world/article? utm_source=twitter &fbclid=abc
  Cookie: ab_bucket=B; session=xyz

Normalized cache key:
  GET /world/article
  (no cookies, no tracking params)
```
Tracking params stripped at the **CDN edge rule** before cache lookup. This alone often lifts hit ratio **30→85%**.

**Interviewer:** HTTP/2 vs HTTP/3. What do you pick for a news site and why?

---

## 4. HTTP/2 vs HTTP/3 — Protocol Choice

**Candidate:** I'd deploy **HTTP/3 (QUIC) at the edge, with HTTP/2 fallback** for legacy clients. Here's the reasoning with numbers.

**HTTP/2 over TCP (what most sites run today):**
- **Multiplexing:** many requests on one connection — critical for article pages with 80–120 assets (images, JS, ads). Without it, HTTP/1.1 needed 6 connections × (TCP+TLS) = painful on 200 ms RTT.
- **HPACK header compression:** saves 200–500 bytes per request on repeat visits. Small but free.
- **Problem — TCP head-of-line blocking:** one lost packet on the shared TCP connection **stalls all streams**. On lossy mobile networks (Mumbai 4G, 1–3% packet loss), one lost packet = 200 ms stall for *every* parallel asset. Article pages feel "janky" even if TTFB is fine.

**HTTP/3 over QUIC:**
- **Independent streams** — packet loss on stream 7 doesn't block stream 3. On 2% loss networks, **full-page load improves 15–30%** vs HTTP/2 (Google/Cloudflare published ranges).
- **0-RTT connection establishment** on resumption (with replay-risk caveats — safe for GET/idempotent article fetches).
- **Connection migration:** user switches Wi-Fi → LTE mid-read; QUIC connection ID persists. Huge for mobile news consumption.
- **Cost:** UDP sometimes blocked on corporate firewalls (~3–5% of enterprise users). Fallback to HTTP/2 is mandatory.

**What I'd NOT do:** enable HTTP/2 **Server Push** — it's deprecated in practice, wastes bandwidth on assets the browser cache already has, and complicates cache keys.

**Origin path:** edge-to-origin can stay **HTTP/2 over TCP** on a low-loss datacenter link. QUIC's win is on the **last mile**. I'd terminate QUIC at the CDN and convert to H2 on backhaul.

| Path | Protocol | Why |
|------|----------|-----|
| User → Edge | HTTP/3 (QUIC), H2 fallback | Lossy last mile, mobile-heavy |
| Edge → Shield → Origin | HTTP/2, TLS 1.3, keep-alive | Clean DC network, multiplexer sufficient |
| Origin internal | gRPC or H2 | Low latency service-to-service |

**Interviewer:** Pushback. Your cache-key normalization drops the A/B cookie. Product says that's unacceptable.

---

## 5. Pushback Moments

### Pushback 1 — "You can't strip our A/B cookie from the cache key."

**Candidate:** I won't strip the experiment from the *user experience* — I'll strip it from the *cache key* by changing *where* the experiment applies.

- **Option A (preferred):** Serve the **same cached article HTML** to everyone. Run the A/B variant in a **client-side experiment SDK** that fetches a small JSON config (separately cached, keyed by `ab_bucket`). The article body — 95% of bytes — is shared. TTFB unaffected.
- **Option B:** Split into **two cache variants** only if the experiment changes the HTML materially: `cache_key += ab_bucket` for values `{A, B}` — not per-user. Cardinality = 2, not 10M. Acceptable.
- **Where I'd refuse:** putting `session_id` or `user_id` in the cache key. That's per-user caching at the edge — operationally equivalent to no CDN.

I'd ask product: *does this experiment change the article text or just the surrounding chrome?* If chrome only, Option A. If text, Option B with bounded cardinality.

### Pushback 2 — "Why not terminate TLS at the origin and skip the CDN for 'security'?"

**Candidate:** Terminating at origin means every Mumbai user's TLS session traverses **200 ms RTT** before any byte is served. You cannot hit p95 TTFB < 400 ms. TLS at the edge is not less secure — it's the standard model:

- Edge cert is domain-validated/managed, auto-rotated.
- Edge → origin is **mTLS or TLS with IP-allowlist** on a private backhaul.
- The user's data is encrypted user→edge; the article is public content, not PII.
- **WAF, bot detection, rate limiting** run at the edge *because* TLS is terminated there. Moving TLS to origin moves DDoS traffic to Virginia too.

### Pushback 3 — "Stale-while-revalidate means users see old news. Journalists will revolt."

**Candidate:** SWR doesn't mean *stale forever* — it means **serve the last known good version instantly while fetching the new one in background**. For a 30 s `max-age` + 300 s SWR:

- Worst case staleness on a cache hit: **30 s** during normal ops. Breaking news: we **actively purge** on publish (`PURGE /world/article-slug` via CMS webhook) + pre-warm. Purge propagates globally in **< 5 s** with modern CDNs.
- The alternative — no SWR, hard miss on expiry — is a **thundering herd to Virginia** during a major event. That costs **700 ms TTFB** for every user at the moment they most need speed.
- I'd add a **`Cache-Control: no-cache` override** for a tagged subset ("live-blog" content type) — different content class, different caching policy. Not one-size-fits-all.

---

## 6. Failure Modes

**Interviewer:** CDN PoP in Mumbai goes offline. What happens?

**Candidate:**

1. **DNS failover / Anycast reroute:** user's next request hits **Singapore or Dubai PoP** — RTT adds ~30–50 ms, TTFB rises to ~60–80 ms on cache hit. Still under 400 ms. Anycast or GeoDNS with health-checked failover; TTL ~60 s.
2. **If ALL edge PoPs miss** (origin down): `stale-if-error=3600` serves last good copy. News site stays readable; CMS shows a banner "updates delayed." **Availability over freshness** — correct for a media site.
3. **Origin Virginia down:** shield PoP serves stale up to SWR window. Multi-region: **read replica in eu-west** promoted for article API; CDN origin DNS switched via health check. RTO target **< 5 min**; RPO **0** for published articles (immutable once published).
4. **TLS cert expiry at edge:** automated ACME renewal 30 days before expiry. Alert on cert < 14 days. Outage here is ops failure, not architecture — but I'd run **dual-cert overlap** during rotation.

**Interviewer:** Breaking news: one article gets 2M readers in 10 minutes. Walk me through the hot-URL problem.

**Candidate:** This is a **thundering herd on a single cache key** — the best problem to have.

- **Single URL = single cache key** → one PoP slot gets hot, but CDN **collapses requests** internally — origin sees **1 request per PoP per TTL window**, not 2M.
- **Origin shield** (tier-2 cache in Virginia): 300+ edge PoPs fan-in to **one shield** → origin sees **~1 req/30 s** for that article.
- **Pre-warm on publish:** CMS webhook triggers `PURGE + prefetch` to top 50 PoPs before the push notification goes out.
- **Surge capacity:** article render is stateless; HPA scales pods on RPS. Render target: **p99 < 50 ms** for cached-in-memory template; DB read is a single PK lookup by slug (~2 ms on read replica).

---

## 7. Observability & Wrap-Up

**Candidate:** Metrics I'd dashboard:

- **TTFB p50/p95/p99 by PoP and country** — the SLO.
- **CDN cache hit ratio** by content type (article vs homepage vs API).
- **Origin RPS** — should be < 10% of edge RPS.
- **TLS handshake rate** — high rate means poor connection reuse; investigate.
- **Origin fetch latency on miss** — separates CDN problems from origin problems.

**Interviewer:** 60-second recap.

**Candidate:** Global news TTFB is a **CDN problem, not an origin scaling problem**. TLS terminates at the **nearest PoP** (Mumbai), shedding 400+ ms of ocean-crossing RTT. **Cache-key normalization** — strip tracking params and session cookies, bounded A/B cardinality — targets **>90% edge hit ratio**. **Stale-while-revalidate + purge-on-publish** handles breaking news without thundering herds. **HTTP/3 on the last mile** for mobile lossy networks; HTTP/2 on the clean backhaul. On failure: Anycast failover to nearby PoP, `stale-if-error` for origin outages. The latency budget: **~30 ms on hit, < 400 ms on miss** with shielding — and physics says anything else requires caching, not faster fiber.

**Interviewer:** Strong hire. Thanks.

---

### Why this reads as STRONG HIRE
- Built a **latency ledger** with real RTT numbers, not hand-wavy "use a CDN."
- **Cache-key normalization** with concrete include/exclude rules — the principal-level CDN detail.
- **HTTP/2 vs HTTP/3** tied to packet-loss math and path-specific protocol choice.
- Took pushback with **bounded alternatives**, not dogma.
- Failure modes: PoP outage, origin down, hot URL — each with a numbered response.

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
