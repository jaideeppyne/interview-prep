# Networking, Load Balancing, CDN & Protocols — Principal Deep Dive

> Interview-only supplement. Assumes you already know what TCP, TLS, a load balancer, and a CDN *are*. This is about the deltas that separate an L7 answer from an L5 one: the second-order effects, the numbers, and the failure modes.

## The 60-Second Whiteboard Script

When asked "walk me through what happens when a user hits your service," do NOT start at the load balancer. Start at the client and narrate the request path as a *sequence of latency-and-failure budgets*:

1. **DNS resolution** — "Client resolves `api.example.com`. I assume a warm OS/browser cache; cold miss is 1 RTT to recursive resolver, possibly more on cache-miss chains. I run GeoDNS/anycast NS so the answer is region-local. TTL is a deliberate knob — short TTL buys failover speed, costs resolution latency and QPS at my authoritative tier."
2. **Transport + crypto setup** — "TCP+TLS1.3 is 2 RTT cold (1 SYN, 1 handshake), 1 RTT with TLS resumption, 0-RTT for idempotent GETs with early-data replay risk. Over QUIC it's 1 RTT cold / 0-RTT resumed, and no TCP head-of-line blocking. At p99 over a 100ms-RTT mobile path this is the dominant cost, not my server."
3. **Edge / CDN** — "First hop is a PoP. Static and cacheable dynamic content terminates here; cache-key design decides my hit ratio, which decides my origin egress bill."
4. **L7 ingress** — "TLS terminates at the edge or a dedicated L7 tier; from there it's HTTP/2 or HTTP/3 to origin over a warm, pooled, mTLS connection."
5. **LB → service** — "L4 ECMP/Maglev spreads connections; L7 does path/header routing, retries, outlier ejection. Algorithm matters at tail — I default to P2C-EWMA, not round-robin."
6. **Return path** — "Where does the bytes-heavy response flow? If it's large, I want DSR or edge-origin shielding so the LB isn't a bandwidth bottleneck."

The tell of seniority: you frame every hop as *a budget you're spending and a failure domain you're isolating*, and you name where the bottleneck actually is (almost always RTT × round-trips for small payloads, bandwidth for large ones), not where the diagram is busiest.

## Killer Follow-Up Questions & Model Answers

**Q1. "Your consistent-hash ring rebalances fine, but one shard is hot. Fix it without re-sharding."**
Consistent hashing gives you *even key placement*, not *even load* — keys aren't uniformly popular. Use **consistent hashing with bounded loads (CHWBL)**: cap each node at `(1+ε)·mean_load`; when a key hashes to a full node, probe forward on the ring to the next node under cap. ε≈0.25 keeps placement near-optimal while guaranteeing no node exceeds 1.25× mean. This is exactly what Vimeo/Google's `ketama+bounded-load` and Envoy's `MAGLEV`+overflow do. Without bounding, a single celebrity key pins a node regardless of ring quality.

**Q2. "Why virtual nodes? What breaks without them?"**
With N physical nodes and one hash position each, the ring arc lengths are a sample of N uniform points — variance is huge, so load can be 2–3× skewed at small N, and removing a node dumps its *entire* arc onto exactly one neighbor. Virtual nodes (100–200 per physical node) make each node's total ownership the sum of many small arcs → load concentrates by law of large numbers, and a node's departure scatters its keys across *all* survivors, not one. Cost: more ring metadata and slightly more lookup/log(V·N) work.

**Q3. "Round-robin vs least-connections vs power-of-two-choices — give me the math."**
Random placement of `m` balls into `n` bins gives max load ≈ `m/n + Θ(√(m·ln n / n))` and, in the heavy-tail "n balls n bins" case, **Θ(ln n / ln ln n)** — the classic result. **Power-of-two-choices** (pick 2 backends at random, send to the less loaded) collapses max load to **ln ln n / ln 2 + Θ(1)** — exponentially better, near-flat. P2C gets ~95% of the benefit of full least-connections while needing only *local, stale* load info, so it scales across many independent LBs that can't share global state. Pure least-connections needs accurate global counts and can *herd* (every LB picks the same "least" node simultaneously). P2C-EWMA (Twitter Finagle, Envoy `LEAST_REQUEST` with `choice_count`) is the principal-default answer.

**Q4. "Head-of-line blocking — compare HTTP/1.1, /2, /3."**
Three distinct HOL layers: (a) **HTTP/1.1**: application-level — one request per connection at a time, so browsers open 6 connections/host as a hack. (b) **HTTP/2**: fixes app-level HOL via multiplexed streams, but everything rides one TCP connection, so a *single lost segment* stalls *all* streams until retransmit — TCP HOL blocking, worse on lossy mobile than even HTTP/1.1's parallel sockets. (c) **HTTP/3 over QUIC**: independent per-stream delivery; a lost packet only stalls the stream(s) whose bytes it carried. Net: H2 wins on clean links, H3 wins on lossy/high-RTT links. Don't claim H2 is strictly better — that's an L5 error.

**Q5. "gRPC bidi stream — server is slow, client keeps sending. What stops you from OOMing?"**
HTTP/2 flow control: per-stream and per-connection `WINDOW_UPDATE` credit. The slow reader stops sending `WINDOW_UPDATE`, the sender's window hits zero, writes block — backpressure propagates to the app via the stream not being writable. But gRPC's default 64KB initial window throttles high-BDP links, so you tune `InitialConnWindowSize`/`InitialWindowSize` (often to a few MB) for throughput. Critically: flow control only bounds *in-flight bytes*, not *queued application messages* — if your app eagerly drains the stream into an unbounded channel/queue, you've defeated it. Backpressure must reach the producer, e.g. block `stream.Send()` or use reactive `request(n)` semantics.

**Q6. "Anycast for failover — what's the catch?"**
Anycast gives you fast, BGP-driven regional failover for *stateless or connectionless* traffic (DNS, QUIC initial, DDoS absorption) essentially for free. Catches: (a) **No per-flow guarantee** — a routing/BGP reconvergence mid-connection can re-pin a TCP flow to a different PoP, breaking it; fine for UDP/DNS, dangerous for long TCP. (b) Failover granularity is **BGP withdrawal time** (seconds to tens of seconds), not sub-second. (c) You can't do *weighted* or *fine-grained* steering — it's whatever the internet's shortest-AS-path decides, so a nearby-but-overloaded PoP still wins. Mitigation: anycast to the edge for the handshake, then hand off to unicast/stable addressing for the session (what Cloudflare/Fastly effectively do).

**Q7. "Why is DNS a *coarse* load balancer, and what's the right TTL?"**
DNS LB only distributes at *resolution time*, returns a small set of A/AAAA records, and you have zero control over which one the client picks or how long it caches. Resolvers and stub caches ignore short TTLs, so a "drained" record keeps getting traffic for minutes. TTL trade-off: **low TTL (30–60s)** = faster failover/re-steer, but more QPS on authoritative servers and added resolution latency on cache miss; **high TTL (hours)** = cheap and fast for clients but you can't move traffic quickly. Use DNS for *coarse geo/region steering* and let an L4/L7 LB inside the region do the real balancing. Never rely on DNS for health-based failover under tight RTOs.

**Q8. "Where do you terminate TLS — edge, LB, or service? Defend it."**
It's a security-vs-latency-vs-ops triangle. **Terminate at the edge/PoP**: best latency (handshake happens close to user, then warm pooled connection to origin), but plaintext or re-encrypted inside your network — acceptable only if the edge-to-origin path is itself trusted/encrypted. **Terminate at L7 LB**: central cert management, WAF, observability; one extra hop. **Pass-through / terminate at service (mTLS end-to-end)**: required for zero-trust/regulated data, but you lose L7 routing at the LB (it can only do SNI-based L4) and pay handshake CPU per service. Principal answer: **terminate at edge for the user (latency), re-encrypt with mTLS edge→origin (security)** — you get both, at the cost of double crypto. Never leave it plaintext on the wire just because it's "internal."

**Q9. "CDN cache hit ratio is 80%. Walk me through pushing it to 95% and what it's worth."**
Hit ratio is dominated by **cache-key design**, not cache size. Strip cache-irrelevant query params and headers from the key (tracking params, `Accept-Encoding` normalization to a few buckets, cookie stripping). Use **cache-key normalization + URL canonicalization**; segment by device class instead of full UA. Economics: origin egress and origin compute scale with *miss rate*, so going 80%→95% miss rate drops from 20%→5% — a **4× reduction in origin traffic and bill**, not 1.18×. That non-linearity is the whole point. Add **tiered/shield caching** (regional parent caches) so PoP misses hit a warm parent, not origin — turns the long tail of misses into near-hits and protects origin from thundering herds on TTL expiry (use stale-while-revalidate + request coalescing).

**Q10. "At what point does WebSocket connection count force an architecture change?"**
Each WS is a *stateful, long-lived* connection pinned to one server — you've turned a stateless tier into a stateful one. Problems start once you approach per-box limits — **state your stack**: tuned epoll/Go/Netty (~30–50 KB/conn) → **~300–500K** idle sockets/box; conservative JVM/Netty → **~50–100K** (canonical baseline from Class 01 Example 3). FD limits and ~tens of KB kernel+app memory per connection bind you; load *balances by connection count, not request rate*, so a freshly deployed box stays empty while old boxes are saturated (no natural rebalancing without forced reconnects). Forcing function: when you need to **broadcast/fan-out** or route a message to a user whose connection lives on an arbitrary box, you now need a **connection-registry + pub/sub backplane** (Redis/Kafka, or a sharded presence service). That's the architecture change — gateway tier holds the sockets, a separate routing fabric moves messages. Also: deploys require connection draining; consider SSE or long-poll if you only need server→client.

**Q11. "Service mesh adds a sidecar hop. Justify the latency."**
A sidecar (Envoy/Linkerd-proxy) adds roughly **0.5–2ms p50 and a few ms at p99 per hop**, plus memory per pod. You justify it only when the alternative — reimplementing mTLS, retries, circuit breaking, outlier ejection, and uniform telemetry in every service in every language — costs more in reliability and eng-time than the latency. For a 3-hop call chain that's ~6 sidecar crossings; if your SLO is 200ms that's noise, if it's 5ms it's fatal. Principal nuance: for ultra-low-latency paths use **mesh for control-plane policy + observability but bypass the data-plane proxy** (or use eBPF/ambient-mesh / Cilium to drop the per-pod sidecar). Don't put a mesh on a hot path just for consistency.

**Q12. "mTLS everywhere — what actually changes vs TLS + a firewall?"**
mTLS authenticates *both* ends cryptographically, so identity is the workload (SPIFFE/SVID), not the IP — this is the core of zero-trust: no implicit network trust, every call authn'd and authz'd regardless of source. vs firewall/network-perimeter: firewalls trust *position* (inside the VPC = trusted), which collapses on lateral movement after one breach. Cost: cert issuance/rotation at scale (short-lived certs, automated by the mesh/SPIRE), handshake CPU, and debugging is harder. The real work isn't the TLS — it's the **identity issuance + rotation + revocation** plumbing.

**Q13. "DSR — when and why?"**
**Direct Server Return**: response bypasses the LB and goes straight to the client (LB rewrites L2/MAC or tunnels, server answers with VIP as source). Use it when responses are **much bigger than requests** (video, file download, large API payloads) — the LB only carries the small inbound path, so a single LB scales to many× more egress bandwidth. Constraints: typically L4 only (LB never sees the response, so no L7 logic, no response inspection/WAF, harder health/conn tracking), needs servers configured with the VIP on loopback and often same-L2-segment or tunneling. Google's Maglev + DSR-style return is how they push terabits through commodity LBs.

**Q14. "Retries are amplifying an outage. What's your retry policy?"**
Naive per-hop retries multiply load multiplicatively across a call graph (3 hops × 3 retries = 27× origin load during the exact moment it's failing). Principal controls: (a) **retry budgets** — cap retries to e.g. 10% of requests, not N-per-request (Finagle/Envoy `retry_budget`); (b) **exponential backoff + full jitter**; (c) **retry only at one layer** (usually the edge or the immediate caller), never every layer; (d) **circuit breakers + outlier ejection** so you stop sending to a dying node; (e) deadline/budget propagation so a retried call inherits the *remaining* deadline, not a fresh one. The failure mode you're preventing is **retry storms / metastable collapse**.

## Interviewer Pushback → Your Defense

1. **"Just use round-robin, it's simpler."** → "Round-robin ignores request cost and backend state; one slow backend or one heavy request skews tail latency and RR keeps feeding it. P2C is barely more code and fixes the tail. I'll keep RR only for truly uniform, stateless, equal-cost workloads."

2. **"HTTP/3 is the future, use it everywhere."** → *(graceful change)* "Agreed it wins on lossy/mobile links and I'd default to it at the *edge*. But for **intra-datacenter** traffic — low loss, low RTT — QUIC's userspace processing burns more CPU than kernel TCP for no HOL benefit, so I'll keep HTTP/2 over TCP east-west. Let me revise: H3 north-south, H2 east-west."

3. **"Terminate TLS at the LB and use plaintext internally, it's faster."** → "I won't ship plaintext on the wire even internally — that's the assumption that turns one breach into total compromise. I'll terminate at the edge for latency but re-encrypt with mTLS to origin. The CPU cost is real but it's the table-stakes zero-trust posture."

4. **"Consistent hashing solves your hot-shard problem."** → "It solves *placement* skew, not *popularity* skew. A celebrity key still pins one node. I need bounded-load consistent hashing or a separate replication/split path for hot keys." 

5. **"Add more retries for reliability."** → "More retries past a small budget *reduces* reliability — they amplify load during the outage that triggered them and cause metastable failure. I'd add a retry budget and circuit breaking instead, and retry at only one layer."

6. **"Your sidecar mesh is too slow, rip it out."** → *(partial concession)* "On the latency-critical path, yes — I'll move to ambient/eBPF mode or bypass the data-plane proxy there. But I'll keep the mesh for mTLS identity and telemetry mesh-wide; the answer is selective data-plane, not no mesh."

7. **"DNS-based failover gives us multi-region HA."** → "DNS failover is best-effort — resolvers cache past TTL, so 'failed-over' traffic lingers for minutes; it can't meet a tight RTO. I'll use it for coarse steering and put anycast + health-checked L7 inside the path for real failover."

8. **"WebSockets scale fine, just add servers."** → *(graceful change)* "Adding servers doesn't rebalance *existing* connections — new boxes start empty while old ones are pinned-full, because LBs balance connection count at accept time. You're right that capacity scales; let me correct the balancing claim — I need connection draining + a backplane, and possibly forced periodic reconnect to rebalance."

9. **"GraphQL everywhere, one endpoint is cleaner."** → "GraphQL helps client-shaped reads but it's a caching and rate-limiting nightmare — every query is a unique POST body, so CDN/HTTP caching is mostly off, and a single deep query can fan out into an N+1 backend storm. I'd use it at the BFF/edge with persisted queries + complexity limits, and keep gRPC for service-to-service."

## L5 vs L7 Answer Deltas

| Question | L5 answer | L7 answer |
|---|---|---|
| "How do you load balance?" | "Round-robin across healthy hosts." | "P2C-EWMA with outlier ejection; RR only for uniform workloads. I distinguish L4 connection spreading from L7 request routing and pick per traffic shape." |
| "How do you fail over regions?" | "Use DNS with low TTL." | "Anycast for the handshake + health-checked L7; DNS is coarse and TTL-leaky, so it's steering not failover. RTO is bounded by BGP/healthcheck, not TTL." |
| "Speed up TLS." | "Use TLS 1.3." | "1.3 + session resumption + 0-RTT for idempotent GETs (aware of replay), OCSP stapling, and terminate close to the user. The win is killing round-trips on high-RTT paths." |
| "Improve CDN hit ratio." | "Add more cache / longer TTL." | "Fix the cache key first — it's the dominant lever; then tiered shield caching + stale-while-revalidate + coalescing. Going 80→95% hit is a 4× origin-load cut, not 1.2×." |
| "Handle a slow backend." | "Add a timeout." | "Deadline propagation + circuit breaker + outlier ejection + retry budget; a bare timeout without budget causes retry storms." |
| "Real-time updates." | "Use WebSockets." | "SSE if it's server→client only (HTTP-cacheable, auto-reconnect, no backplane for fan-in). WS only when bidirectional, and then I'm planning the connection registry + backplane up front." |
| "Why is it slow?" | "The server is slow, scale it." | "p99 on a 100ms-RTT path is dominated by round-trips, not server time. I'd first cut handshake RTTs and enable connection reuse before scaling compute." |

## Numerical Drills (worked)

**Drill 1 — Cold HTTPS TTFB over high RTT.**
Mobile user, RTT = 80ms, cold connection, TLS 1.3, server processing 20ms.
- DNS (cold, 1 RTT): 80ms
- TCP handshake (SYN→SYN/ACK, 1 RTT): 80ms
- TLS 1.3 handshake (1 RTT): 80ms
- Request + server + first byte (1 RTT + 20ms): 100ms
- **TTFB ≈ 340ms**, of which **240ms (70%) is round-trips**, only 20ms is the server.
- With warm DNS + TLS resumption: save 2 RTT = 160ms → **~180ms**. With QUIC 0-RTT resumed: collapse to ~1 RTT + server ≈ **100ms**.
- *Lesson you state aloud:* on this path, connection reuse and resumption beat any server optimization.

**Drill 2 — CDN hit-ratio economics.**
10B requests/month, origin egress costs ~$0.08/GB, avg object 50KB, current hit ratio 80%.
- Misses today: 20% × 10B = 2B → 2B × 50KB = **100 TB → $8,000/mo origin egress** (plus origin compute).
- Push to 95% hit: misses = 5% × 10B = 0.5B → 25 TB → **$2,000/mo**.
- **75% reduction ($6K/mo)** from a *cache-key change*, zero hardware. And origin *compute* fleet shrinks ~4× too — often the bigger line item. This non-linearity (miss rate 20→5 = 4×, not the 15-point delta) is the headline.

**Drill 3 — Connection pool sizing (Little's Law).**
Service does 5,000 req/s to a downstream with 20ms avg latency.
- Concurrency = throughput × latency = 5,000 × 0.02 = **100 in-flight requests** → pool floor ≈ 100 connections.
- Add headroom for latency spikes (if p99 = 100ms, in-flight can spike to 500): size to **~150–200** with a hard cap + queue, not unbounded.
- HTTP/2 multiplexing changes this: one connection carries many streams, so you need far fewer *connections* (maybe 2–4) but must size the **flow-control window / max concurrent streams** to 100+. Stating which protocol you're on is the senior move.

**Drill 4 — Consistent-hash key movement on scale-out.**
Cluster of 10 nodes → add 2 (scale to 12).
- Ideal/consistent hashing: fraction of keys that move ≈ **new_nodes / total = 2/12 ≈ 16.7%** (only keys mapping to the new nodes' arcs relocate).
- Naive `hash(key) mod N`: changing N from 10→12 remaps **~all keys** (≈ (N−gcd)/N ≈ 83%+) — cache-wipe, thundering herd to origin. This is *the* reason for consistent hashing.
- With 150 vnodes/node the 16.7% is evenly drawn from all 10 old nodes (~1.67% each), so no single node sheds its whole load to one neighbor.

## Curveballs & "Extend the Design"

1. **"Now the response is a 4GB video, not a JSON blob."** → Switch return path off the LB: **DSR** or range-request streaming straight from CDN/origin; LB handles only the small control/request path. Bandwidth, not request rate, is now the constraint.

2. **"A single tenant sends 100× normal traffic and melts a shard."** → Hot-key/tenant isolation: bounded-load consistent hashing caps the shard, per-tenant rate limits at the L7 gateway, and split the celebrity tenant onto a dedicated replica set. Shuffle-sharding to limit blast radius.

3. **"Two of your three regions are down; can the survivor take 3× load?"** → Only if you provisioned for it. State the policy up front: **N+1 or 2N capacity**, regional load-shedding + priority tiers so critical traffic survives, and DNS/anycast steers away from dead regions within healthcheck interval — not TTL.

4. **"Your gRPC clients pin to one backend forever."** → HTTP/2 keeps one long-lived connection, so L4 LBs never rebalance gRPC. Fix: client-side LB (xDS/lookaside) or an L7 (gRPC-aware) proxy that balances per-RPC, plus periodic `GOAWAY`/`MAX_CONNECTION_AGE` to force re-resolution.

5. **"Add real-time presence for 10M concurrent users."** → Stateful gateway tier holding the sockets (sharded by user), a **pub/sub backplane** (Kafka/Redis) for fan-out, a presence/registry service mapping user→gateway. SSE for the read-only feed if bidirectionality isn't needed. Plan connection draining for deploys.

6. **"Regulator requires data never leaves the region unencrypted."** → mTLS end-to-end with SPIFFE identities; TLS pass-through (SNI routing) at any cross-region LB so it never sees plaintext; per-region KMS/cert roots; data-residency-aware routing at the edge.

7. **"Cut p99 latency 50% without touching the service."** → Attack the network budget: enable TLS resumption + 0-RTT, move termination to the edge, turn on HTTP/3 for lossy clients, raise cache hit ratio (cache-key fix), connection pooling/keep-alive to kill cold handshakes, and tiered caching to shorten the miss path. On high-RTT paths these dwarf server-side tuning.

## Instant Red Flags

- **"Round-robin is fine"** with no mention of request cost or backend state → no tail-latency awareness. *Fix:* P2C + outlier ejection.
- **"HTTP/2 is strictly better than 1.1/3"** → missing TCP HOL blocking on lossy links. *Fix:* version per link quality.
- **"Lower the DNS TTL for failover"** as the *primary* HA mechanism → ignores resolver caching past TTL. *Fix:* anycast + health-checked L7; DNS is steering.
- **"Terminate TLS at LB, plaintext inside"** → pre-zero-trust thinking. *Fix:* re-encrypt mTLS to origin.
- **"Add retries for reliability"** with no budget/backoff/jitter → retry storms, metastable collapse. *Fix:* retry budget + circuit breaker + one retry layer.
- **`hash(key) mod N`** for sharding → mass remap on scale events. *Fix:* consistent hashing (with vnodes + bounded load).
- **"WebSockets, just add servers"** → no connection rebalancing or backplane plan. *Fix:* registry + pub/sub + draining.
- **"GraphQL for everything"** → no caching/rate-limit/N+1 story. *Fix:* persisted queries + complexity limits + BFF.
- **Putting a service mesh on a 2ms hot path "for consistency"** → latency-blind. *Fix:* eBPF/ambient or bypass on hot paths.
- **Sizing pools "big enough"** with no Little's Law → unbounded resource exhaustion. *Fix:* throughput×latency + cap + queue.

## Memorize-Cold Cheat Sheet

**Latency anchors (state these without hesitating):**
- Same-DC RTT: ~0.5ms · Cross-AZ: ~0.5–1ms (cloud/region dependent) · Cross-region (e.g. us-east↔eu): ~70–90ms · US↔Asia: ~120–180ms · Mobile last-mile RTT: 50–150ms
- Memory ref ~100ns · SSD read ~100µs · Disk seek ~10ms · Datacenter packet round-trip ~0.5ms

**Handshake / round-trip costs:**
- DNS cold: 1 RTT (chain can be more) · TCP: 1 RTT · TLS 1.2: 2 RTT · TLS 1.3: 1 RTT · TLS 1.3 resumed: 0 RTT (early data, replay-risky)
- QUIC cold: 1 RTT (transport+crypto combined) · QUIC resumed: 0 RTT · Cold HTTPS total cold (DNS+TCP+TLS1.3): ~3 RTT before first byte

**Protocol decision table:**
| Need | Use |
|---|---|
| Public API, broad client/cache support | REST/HTTP + JSON |
| Service-to-service, low latency, typed, streaming | gRPC (HTTP/2) |
| Client-shaped reads, mobile over-fetch | GraphQL (BFF, persisted queries) |
| Server→client push only | SSE |
| Bidirectional real-time | WebSocket (+ backplane) |
| Lossy/mobile north-south | HTTP/3 (QUIC) |
| Clean intra-DC east-west | HTTP/2 over TCP |

**LB algorithm table:**
| Algorithm | When | Watch-out |
|---|---|---|
| Round-robin | uniform, stateless, equal-cost | ignores load/cost → tail skew |
| Least-connections | varied request duration | needs global state, can herd |
| P2C (+EWMA) | default for varied load, many LBs | needs 2 random samples; ~optimal with stale local info |
| Consistent hash (+vnodes,bounded) | sticky/cache affinity, sharding | hot-key skew without bounding |
| Maglev | high-scale L4, minimal disruption | connection-table memory |

**Status codes that actually matter in design:**
- `429` rate-limited (honor `Retry-After`) · `503` overloaded/draining (retryable) · `504` gateway timeout (upstream dead) · `502` bad gateway · `499` client closed (nginx; client gave up) · `308` permanent redirect (preserves method) · `425` too early (0-RTT replay rejected) · `100 Continue` (large-body negotiation) · `206` partial content (range/DSR streaming) · `421` misdirected request (connection coalescing / wrong SNI).

**Two numbers that win arguments:** *80→95% cache hit = 4× less origin load*, and *p99 on a 100ms-RTT path is ~70% round-trips, ~6% server* — optimize the network before the box.
