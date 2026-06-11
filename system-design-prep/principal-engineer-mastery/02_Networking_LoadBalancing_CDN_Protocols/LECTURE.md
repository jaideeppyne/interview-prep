# Class 02 — Networking, Load Balancing, CDN & Protocols

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: own the path a request takes from a user's device to your code and back. At principal level you must explain *why* a design uses gRPC vs REST vs WebSocket, how an L7 LB differs from L4, what consistent hashing buys you, and how a CDN cuts a 150 ms RTT to 10 ms.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 30 min | Transport: TCP/UDP/TLS/QUIC, connection costs |
| B | 30 min | HTTP/1.1 → 2 → 3; caching headers |
| C | 35 min | Application protocols: REST, gRPC, GraphQL, WebSocket, SSE, polling |
| D | 25 min | DNS deep dive |
| E | 45 min | Load balancing: L4 vs L7, algorithms, topologies, GSLB |
| F | 25 min | Consistent hashing (full) |
| G | 25 min | Proxies, API gateway, service mesh |
| H | 30 min | CDN deep dive + latency math |
| I | 15 min | Edge security (DDoS, WAF, mTLS) |
| — | 20 min | Exercises |

---

## A. Transport layer — what every design rides on

### TCP vs UDP

| | TCP | UDP |
|--|-----|-----|
| Connection | Connection-oriented (3-way handshake) | Connectionless |
| Reliability | Ordered, retransmitted, ack'd | Best-effort, no ordering |
| Congestion/flow control | Yes | No |
| Head-of-line blocking | Yes (one lost segment stalls the stream) | No |
| Use | HTTP, RPC, DB connections | DNS, video/voice (RTP), QUIC, gaming, metrics |

**TCP 3-way handshake** (SYN → SYN-ACK → ACK) costs **1 RTT** before any data. **TLS 1.2** adds **2 more RTTs**; **TLS 1.3** cuts it to **1 RTT** (and **0-RTT** resumption for repeat clients). On a 150 ms cross-continent RTT, a cold HTTPS connection can cost **300–450 ms before the first byte** — which is *why* connection reuse (keep-alive, pooling), TLS session resumption, and edge termination matter so much.

> **Principal-level signal:** when someone says "the API is slow," ask whether it's per-request *connection setup* (fix with pooling/keep-alive/HTTP2 multiplexing) or *processing* time. They have totally different fixes.

### Congestion control & HOL blocking

TCP's congestion control (slow start, AIMD; algorithms like Cubic, BBR) ramps throughput gradually — short connections never reach full speed, another reason to reuse them. **Head-of-line blocking**: because TCP guarantees order, one lost packet stalls *all* multiplexed streams on that connection — the core problem HTTP/2-over-TCP still has and **HTTP/3 (QUIC over UDP)** solves.

### QUIC / HTTP3

QUIC runs over UDP, integrates TLS 1.3 (1-RTT or 0-RTT setup), provides **independent streams** (no cross-stream HOL blocking), and supports **connection migration** (keep a session as a phone switches Wi-Fi → cellular, since the connection ID isn't the IP:port tuple). Used by Google, YouTube, Cloudflare.

### Connection pooling & keep-alive

Reuse established (and TLS-negotiated) connections across requests. A pool caps concurrent connections to a backend, avoids handshake cost, and protects the backend. Sizing: Little's Law (Class 01) — pool size ≥ `arrival_rate × service_time`.

---

## B. HTTP across versions

| | HTTP/1.1 | HTTP/2 | HTTP/3 |
|--|----------|--------|--------|
| Transport | TCP | TCP | QUIC/UDP |
| Multiplexing | No (1 req/conn at a time; pipelining broken) | Yes (streams over one TCP conn) | Yes (independent streams) |
| HOL blocking | App-level | Removed at app level, **remains at TCP** | Removed entirely |
| Header compression | None | HPACK | QPACK |
| Server push | No | Yes (largely deprecated) | Yes |
| Setup | TCP+TLS | TCP+TLS | 1-RTT / 0-RTT |

**Workaround history:** HTTP/1.1's one-request-at-a-time forced hacks — domain sharding, sprite sheets, concatenation. HTTP/2 multiplexing made those obsolete.

### Caching headers that matter

- `Cache-Control: max-age=3600, public/private, no-store, immutable` — the primary lever.
- `ETag` + `If-None-Match` → **conditional GET**, server returns **304 Not Modified** (saves body bytes).
- `Last-Modified` + `If-Modified-Since` — weaker validator.
- These power browser caches *and* CDN caches. Static asset strategy: long `max-age` + content-hashed filenames (`app.3f9a.js`) so a new deploy = new URL = instant cache bust.

---

## C. Application protocols — the decision that shapes the API

| Protocol | Model | Payload | Best for | Avoid when |
|----------|-------|---------|----------|------------|
| **REST/HTTP** | Request/response, resource-oriented | JSON (text) | Public APIs, CRUD, broad compatibility | High-throughput internal RPC, streaming |
| **gRPC** | RPC over HTTP/2, Protobuf | Binary (compact, schema'd) | Internal microservice-to-service, low latency, streaming | Browser-direct (needs grpc-web proxy), human-debuggability |
| **GraphQL** | Query language, single endpoint | JSON | Client-driven field selection, mobile (avoid over/under-fetch), many BFF screens | Simple CRUD, caching-heavy (harder), unbounded query cost |
| **WebSocket** | Full-duplex persistent TCP | Any | Chat, live updates, collaborative editing, gaming | Simple request/response; stateful conn cost |
| **SSE** | Server→client one-way stream over HTTP | text/event-stream | Live feeds, notifications, progress (server push only) | Bidirectional needs |
| **Long polling** | Client holds request until data | JSON | Push-ish over plain HTTP, legacy compatibility | High-frequency updates (overhead) |

**Polling spectrum:**
- **Short polling:** client asks every N seconds. Simple, wasteful, laggy.
- **Long polling:** server holds the request open until data or timeout, then client re-requests. Near-real-time over plain HTTP; ties up a connection.
- **SSE:** true server push, auto-reconnect, but one-directional and text-only.
- **WebSocket:** full duplex, lowest latency, but you own connection lifecycle, scaling (sticky/route by connection), and heartbeats.

> **Principal-level signal:** justify the protocol from the **interaction pattern and scale**, not fashion. "Internal fan-out service mesh → gRPC for binary efficiency + streaming + schema evolution. Browser chat → WebSocket. Mobile screen aggregating 6 resources → GraphQL/BFF to cut round trips. Public partner API → REST for ubiquity." Mention **Protobuf schema evolution** (backward/forward compatible field numbering) as an ops win for gRPC.

---

## D. DNS deep dive

**Resolution flow** (recursive): browser cache → OS cache → recursive resolver (ISP/8.8.8.8) → root NS → TLD NS (`.com`) → authoritative NS for the domain → returns A/AAAA. Cached at each layer per **TTL**.

**Record types:** `A` (IPv4), `AAAA` (IPv6), `CNAME` (alias), `NS` (delegation), `MX` (mail), `TXT` (verification/SPF), `SOA`.

**Design uses of DNS:**
- **GeoDNS / latency-based routing:** return different IPs by client location → route users to the nearest region.
- **Anycast:** the *same* IP announced from many locations; BGP routes the user to the nearest one. Used for DNS resolvers and CDN edges.
- **DNS-based load balancing / failover:** rotate/return healthy endpoint IPs.

**Limits:** DNS LB is **coarse** — TTL caching means changes propagate slowly (clients ignore low TTLs), no per-request awareness of server load, no health granularity. Use it for *region/coarse* routing, not fine-grained balancing. Low TTL = more lookups (latency) vs faster failover — a trade-off.

---

## E. Load balancing

### L4 vs L7

| | L4 (transport) | L7 (application) |
|--|----------------|------------------|
| Sees | IP + port, TCP/UDP | Full HTTP: URL, headers, cookies, body |
| Routing | By connection (NAT/passthrough) | Content-based (path `/api` vs `/img`), host, cookie |
| Cost/perf | Very fast, low overhead | More CPU (parses requests), TLS termination |
| Features | Fast failover, simple | Path routing, sticky sessions, retries, rewrites, auth, rate limit |
| Examples | AWS NLB, LVS, IPVS | AWS ALB, Nginx, HAProxy(L7), Envoy |

### Algorithms

- **Round robin** — simple; ignores load/heterogeneity.
- **Weighted round robin** — bigger boxes get more.
- **Least connections** — send to the least-busy; good for long-lived/variable requests.
- **Least response time** — least connections + latency.
- **IP/consistent hash** — same client → same backend (sticky without cookies; cache affinity).
- **Power of two choices (P2C)** — pick 2 backends at random, route to the less loaded. Near-optimal with O(1) state; avoids the herding of "always pick global min." A favorite principal-level answer.

### Health checks, sticky sessions, topology

- **Active health checks** (LB pings `/healthz`) + **passive** (eject after N failures). Distinguish **liveness** (process up) from **readiness** (ready to serve — warmed caches, DB reachable).
- **Sticky sessions** (cookie/IP affinity) — needed for in-memory session state, but they hurt even balancing and complicate deploys. Prefer **stateless app servers + external session store** so any LB target works.
- **LB as SPOF:** the LB itself must be redundant — active-active pair with a floating/virtual IP (VRRP/keepalived) or a managed LB across AZs. **GSLB** (global server load balancing) via GeoDNS/anycast routes across regions; in-region LBs distribute locally.
- **Direct Server Return (DSR):** responses bypass the LB back to the client — great for high-bandwidth (video) where return traffic ≫ request traffic.

```
              GeoDNS / Anycast  (global)
                     │
        ┌────────────┼────────────┐
     Region A     Region B     Region C
        │
   ┌────┴────┐  active-active LB pair (VRRP floating IP)
   │  L7 LB  │
   └────┬────┘
   ┌────┼────┬────┐  health-checked pool
  app  app  app  app   (stateless; session in Redis)
```

---

## F. Consistent hashing (must be able to draw it)

**Problem:** with `server = hash(key) % N`, changing N (add/remove a node) remaps **almost every key** — catastrophic for a cache (mass misses) or a shard map (mass data movement).

**Consistent hashing:** map both **servers** and **keys** onto a ring `[0, 2^32)`. A key is owned by the **first server clockwise**. Adding/removing a node only remaps keys **between it and its predecessor** — on average **K/N keys move**, not all of them.

```
        0 / 2^32
          ●  S1
    K3 ◦      ◦ K1   → K1 belongs to S2 (next clockwise)
   S4 ●        ● S2
      ◦ K2      
        S3 ●
```

**Virtual nodes:** each physical server is placed at **many** ring positions (e.g., 100–200 vnodes). This (a) **smooths load** (avoids one server owning a huge arc) and (b) makes **rebalancing even** when nodes join/leave (load redistributes from/to many peers, not one neighbor). Heterogeneous capacity → assign more vnodes to bigger boxes.

**Where it's used:** distributed caches (memcached client routing), Dynamo/Cassandra partitioning, sharded databases, LB sticky routing. **Math:** with V vnodes per node and N nodes, load imbalance shrinks ~`1/√V`. Rebalancing on node failure moves ~`1/N` of data, spread across survivors.

> **Principal-level signal:** mention that consistent hashing alone doesn't give replication — you replicate to the **next R distinct physical nodes clockwise** (Dynamo's "preference list"), skipping vnodes of the same physical host.

---

## G. Proxies, API gateway, service mesh

- **Forward proxy** — sits in front of *clients* (corporate egress, caching, anonymization).
- **Reverse proxy** — sits in front of *servers* (Nginx/Envoy): TLS termination, caching, compression, LB, request routing. The LB is usually a reverse proxy.
- **API gateway** — the front door for an API: **auth/authz, rate limiting, request routing, request/response transformation, response aggregation (BFF), API key management, observability**. Centralizes cross-cutting concerns so services stay focused. Risk: becomes a fat SPOF/bottleneck — keep it thin, make it horizontally scalable, and don't put business logic in it.
- **Service mesh** (Istio/Linkerd with Envoy **sidecars**): moves service-to-service concerns — **mTLS, retries, timeouts, circuit breaking, load balancing, traffic shifting (canary), telemetry** — out of app code into a sidecar proxy next to each service. **Data plane** = sidecars; **control plane** = config/policy. Trade-off: per-pod proxy adds latency (~ms) and operational complexity; justified at large microservice counts.

```
 client ─▶ [API Gateway] ─▶ svc A [sidecar] ⇄ mTLS ⇄ [sidecar] svc B
                              ▲                              ▲
                              └────── control plane (policy, certs) ──────┘
```

---

## H. CDN deep dive

A CDN is a globally distributed set of **edge PoPs** (points of presence) caching content close to users.

**Why it works (latency math):** suppose a user in Mumbai hits an origin in Virginia: RTT ≈ 220 ms, and TLS + TCP setup ≈ 3 RTTs ≈ 660 ms before first byte. With a CDN edge in Mumbai (RTT ≈ 10 ms), a cache hit serves in ~10–30 ms — a **>10× improvement**, plus it offloads the origin. The speed of light in fiber is ~200,000 km/s → ~5 µs/km one-way; you *cannot* beat distance, so you **move the content closer**.

- **Pull (origin-pull):** edge fetches from origin on first miss, then caches per TTL. Simple, self-healing; first user pays the miss.
- **Push:** you proactively upload content to edges. Good for predictable big launches (game patch, video premiere); you manage invalidation.
- **Cache invalidation:** TTL expiry, explicit purge, or **versioned URLs** (content hash) — the last avoids invalidation entirely.
- **Origin shield:** an intermediate cache layer so many edges don't all stampede the origin on a miss — collapses requests.
- **Dynamic content acceleration:** even uncacheable content benefits from CDN — TLS terminated at edge, optimized backbone routing edge→origin, connection reuse.
- **Edge compute** (Cloudflare Workers, Lambda@Edge): run logic (auth, A/B, personalization, redirects) at the edge for ms-latency.

**What to put on a CDN:** images, video segments (HLS/DASH chunks), JS/CSS, fonts, downloads, API responses that are cacheable. **Cache key** design (vary by device/locale?) and **cache-hit ratio** are the metrics to watch.

---

## I. Edge security

- **DDoS mitigation:** anycast absorbs/spreads volumetric attacks; rate limiting and SYN-cookies at the edge; scrubbing centers. L3/4 (volumetric) vs L7 (application-layer, e.g., expensive query floods) need different defenses.
- **WAF (Web Application Firewall):** rules against SQLi/XSS/known bad patterns at the edge.
- **mTLS:** mutual cert auth for service-to-service (zero-trust internal).
- **Rate limiting at the edge / gateway:** token bucket per API key/IP — cheaper to reject at the edge than deep in the stack (full design in Class 07).
- **TLS termination location:** at edge (lowest latency, CDN sees plaintext) vs end-to-end (re-encrypt edge→origin for sensitive traffic).

---

## Common pitfalls

1. Choosing a protocol by hype, not interaction pattern/scale.
2. Forgetting the LB itself is a SPOF.
3. Sticky sessions instead of externalizing state — then deploys/scaling break.
4. `hash % N` for cache/shard routing → mass remap on scaling. Use consistent hashing.
5. Ignoring connection-setup cost (TLS/TCP) when diagnosing latency.
6. Treating a CDN as "for images only" — it also accelerates dynamic + terminates TLS.
7. Putting business logic in the API gateway, making it a fat SPOF.
8. Setting DNS TTL too low (lookup overhead) or too high (slow failover) without thinking.

---

## Interview drill-down Q&A

1. **"REST vs gRPC for internal microservices?"** gRPC: binary Protobuf (smaller, faster), HTTP/2 multiplexing + streaming, strong schema/codegen and evolution. REST: human-debuggable, universal, better browser/CDN caching. Internal high-throughput → gRPC; public/partner → REST.
2. **"WebSocket vs SSE vs long polling for a live feed?"** One-way server→client → SSE (simple, auto-reconnect). Bidirectional/low-latency (chat) → WebSocket. Legacy/firewall constraints → long polling. Weigh persistent-connection scaling cost.
3. **"Why does consistent hashing beat modulo hashing?"** Modulo remaps ~all keys when N changes; consistent hashing moves only ~K/N. Critical for caches (avoid mass miss) and resharding.
4. **"Purpose of virtual nodes?"** Even load distribution and even rebalancing on join/leave; supports heterogeneous capacity.
5. **"L4 vs L7 load balancer trade-off?"** L4 faster/cheaper, connection-level; L7 content-aware (path/host/cookie routing, retries, TLS, rate limit) at higher CPU cost.
6. **"How do you make the load balancer not a SPOF?"** Redundant active-active pair with VRRP floating IP, across AZs; managed multi-AZ LB; GSLB across regions.
7. **"How does a CDN reduce latency for dynamic, uncacheable content?"** TLS termination + connection reuse at the edge and optimized backbone routing edge→origin cut RTT and handshake costs even with 0% cache hit.
8. **"What is head-of-line blocking and which version fixes it?"** A lost segment stalls all multiplexed streams; HTTP/2 fixes app-level but not TCP-level; HTTP/3 (QUIC/UDP) fixes it fully with independent streams.
9. **"Power-of-two-choices — why not just least-connections globally?"** Global least-connections needs accurate global state and can herd new load onto one 'minimum' node; P2C samples 2 at random and picks the lighter — near-optimal with O(1) state.
10. **"Sticky sessions — when and what's the cost?"** When server holds in-memory per-user state; cost = uneven load, harder failover/deploys. Prefer stateless + external session store.
11. **"TLS 1.3 vs 1.2 handshake?"** 1.3 = 1-RTT (0-RTT resumption) vs 1.2's 2-RTT; meaningful on high-RTT links and at scale.
12. **"How do you route a global user base to the nearest region?"** GeoDNS/anycast for coarse region selection + in-region L7 LBs; health-based failover to the next region.

---

## Practice exercises

1. Design the request path for a global news site: 95% static articles, 5% personalized. Specify CDN strategy, cache headers, which LB tier does what, and the protocol for the live-comments widget.
2. You have a 50-node memcached fleet routed by `hash % 50`. You need to add 10 nodes during peak traffic without a thundering-herd miss storm. Redesign the routing and explain the migration.
3. Compute the time-to-first-byte for a cold HTTPS request over a 180 ms RTT link (TCP + TLS 1.3), then show how edge termination + a warm pool reduces it.
4. Choose protocols for: (a) a multiplayer game, (b) a stock-ticker dashboard, (c) a partner billing API, (d) an internal recommendations service called 100k/s. Justify each.
5. Design GSLB + failover for a 3-region service so that an entire region outage degrades gracefully. What does DNS TTL need to be, and what's the trade-off?

---

## Further reading

- *High Performance Browser Networking*, Ilya Grigorik (free online) — TCP/TLS/HTTP2/QUIC, the canonical text.
- DDIA Ch. 8 (the trouble with distributed systems — networks).
- Cloudflare & Google blogs on QUIC/HTTP3, anycast, BBR.
- "The Power of Two Choices in Randomized Load Balancing," Mitzenmacher.
- Envoy / Istio docs (service mesh architecture).
- AWS ELB/ALB/NLB and CloudFront architecture docs.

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
