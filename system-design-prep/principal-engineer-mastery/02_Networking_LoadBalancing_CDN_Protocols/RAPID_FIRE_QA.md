# Rapid-Fire Q&A: Networking, Load Balancing, CDN & Protocols

> **Canonical numbers (WebSocket gateways):** tuned epoll/Go → **~300–500K** sockets/box; conservative JVM → **~50–100K** — always state stack when sizing (Class 01 Example 3).

## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff (L6/L7) flashcard bank. Each answer is exactly what to say out loud — crisp, specific, above standard interview level.

---

## TCP Fundamentals

**Q [must]:** How many round trips to establish a TCP connection, and what's the cost?
**A:** One RTT for the 3-way handshake (SYN, SYN-ACK, ACK) before any data flows. On a 50–100ms cross-region link that's 50–100ms of pure latency tax before byte one; this is why connection pooling and keep-alive matter so much.

**Q [must]:** What is TCP slow start and why does it hurt short connections?
**A:** TCP begins with a small congestion window (typically IW=10 segments ≈ ~14KB) and doubles each RTT until loss. Short request/response flows finish before the window opens, so they never reach full bandwidth — a 200KB asset can take 3–4 RTTs just to ramp.

**Q [must]:** What does Nagle's algorithm do and when do you disable it?
**A:** It buffers small writes to coalesce them into full segments, reducing tiny-packet overhead. You disable it via TCP_NODELAY for latency-sensitive interactive traffic (gRPC, gaming, SSH) where you'd otherwise add up to ~40ms waiting on the delayed-ACK interaction.

**Q [must]:** What's the delayed-ACK + Nagle deadlock?
**A:** Nagle won't send the next small segment until the prior is ACKed; the receiver's delayed-ACK (default ~40–200ms) won't ACK immediately. They wait on each other, injecting ~40ms stalls — fixed by TCP_NODELAY.

**Q [must]:** What is head-of-line blocking at the TCP layer?
**A:** TCP guarantees in-order delivery, so one lost packet blocks delivery of all subsequent received packets until it's retransmitted. This penalizes multiplexed protocols (HTTP/2) on lossy links — the motivation for QUIC.

**Q [must]:** What's the difference between TCP flow control and congestion control?
**A:** Flow control (receive window) prevents a fast sender from overrunning a slow receiver. Congestion control (congestion window) prevents overrunning the network; effective window is min of the two.

**Q [must]:** What is BBR and why does it differ from CUBIC?
**A:** CUBIC is loss-based — it backs off on packet loss, conflating loss with congestion. BBR models bottleneck bandwidth and RTT directly, achieving higher throughput on lossy/long-fat networks (e.g., transcontinental, cellular) without needing loss as a signal.

**Q [must]:** What is TIME_WAIT and why can it exhaust a server?
**A:** After active close, the closer holds the socket in TIME_WAIT for 2×MSL (~60s) to absorb stray packets. Under high churn this exhausts ephemeral ports/file descriptors; mitigate with connection reuse, SO_REUSEADDR, or making the client (not server) the active closer.

**Q [must]:** Why is the ephemeral port range a scaling limit?
**A:** A single source IP has ~28K–64K ephemeral ports, capping concurrent connections to one destination IP:port tuple. Outbound-heavy services (proxies, SNAT gateways) hit this; fix with multiple source IPs or destination diversity.

**Q [must]:** What is TCP Fast Open (TFO)?
**A:** It sends data in the SYN using a cached cookie, saving one RTT on repeat connections. Adoption is limited by middlebox interference and security/replay concerns.

---

## TLS

**Q [must]:** How many round trips for a TLS 1.2 vs TLS 1.3 handshake?
**A:** TLS 1.2 needs 2 RTTs after the TCP handshake; TLS 1.3 needs 1 RTT, and 0-RTT for resumed sessions. So a fresh HTTPS connection is 1 (TCP) + 1 (TLS 1.3) = 2 RTTs before the first request.

**Q [must]:** What is 0-RTT in TLS 1.3 and its main risk?
**A:** The client sends application data in the first flight using a pre-shared key from a prior session, eliminating handshake latency on resumption. The risk is replay attacks — 0-RTT data must be idempotent (safe for GETs, dangerous for non-idempotent POSTs).

**Q [must]:** What is TLS session resumption and the two mechanisms?
**A:** Session IDs (server-side cache) and session tickets (stateless, encrypted state handed to the client). Tickets scale better across a fleet but require shared ticket-encryption keys, which become a rotation/security concern.

**Q [must]:** What is SNI and why does it matter for shared hosting/CDNs?
**A:** Server Name Indication sends the target hostname in the ClientHello so one IP can serve many certs (virtual hosting). It's sent in plaintext in TLS 1.2/1.3 — ECH (Encrypted Client Hello) closes that privacy leak.

**Q [must]:** Where should you terminate TLS — edge or origin?
**A:** Typically terminate at the load balancer/edge for cheaper cert management and offload, then re-encrypt to origin (mTLS) for zero-trust internal traffic. Full end-to-end passthrough (TLS to origin) is needed only when the LB must not see plaintext.

**Q [must]:** What is mTLS and where is it used?
**A:** Mutual TLS — both client and server present certs, authenticating both ends. It's the backbone of service-mesh identity (SPIFFE/SPIRE) and zero-trust east-west traffic.

**Q [must]:** What is OCSP stapling?
**A:** The server fetches its own cert's revocation status from the CA and "staples" it to the handshake, so clients don't make a separate, slow, privacy-leaking OCSP call to the CA.

**Q [must]:** What does ALPN do?
**A:** Application-Layer Protocol Negotiation lets client and server agree on the protocol (e.g., h2 vs http/1.1) inside the TLS handshake, avoiding an extra round trip.

**Q [must]:** What's the typical CPU cost of TLS termination at scale?
**A:** The asymmetric handshake (RSA/ECDHE) dominates; modern hardware with AES-NI makes bulk symmetric encryption nearly free (single-digit % overhead). The bottleneck is handshakes/sec, which is why session resumption and keep-alive are critical.

---

## QUIC & HTTP/3

**Q [must]:** What problem does QUIC solve over TCP?
**A:** QUIC runs over UDP and implements its own streams, so a lost packet only blocks its own stream — eliminating TCP-level head-of-line blocking that plagues HTTP/2 multiplexing on lossy networks.

**Q [must]:** How many RTTs to establish a QUIC connection?
**A:** QUIC merges transport and TLS 1.3 crypto handshakes into one: 1-RTT for a new connection, 0-RTT on resumption. That's a full RTT cheaper than TCP+TLS 1.3 (which is 2).

**Q [must]:** What is QUIC connection migration?
**A:** Connections are identified by a Connection ID, not the 4-tuple, so a client switching networks (Wi-Fi→cellular) keeps the same connection without a new handshake — huge for mobile.

**Q [must]:** Why is QUIC sometimes blocked or slower in practice?
**A:** UDP is throttled/blocked by some firewalls and middleboxes, and UDP processing in userspace historically lacks the kernel offloads TCP enjoys, raising CPU cost per byte. Clients fall back to TCP when QUIC fails (happy eyeballs).

**Q [must]:** What is HTTP/3?
**A:** HTTP/3 is HTTP semantics mapped onto QUIC streams instead of TCP. It keeps HTTP/2's multiplexing/header compression benefits but removes transport-layer HOL blocking.

---

## HTTP/1.1 vs HTTP/2

**Q [must]:** What's the core limitation of HTTP/1.1 at scale?
**A:** One in-flight request per connection (no true multiplexing); pipelining is broken in practice due to HOL blocking. Browsers work around it with ~6 parallel connections per host, wasting handshakes and triggering domain sharding hacks.

**Q [must]:** What does HTTP/2 add over 1.1?
**A:** Binary framing, full request multiplexing over one connection, header compression (HPACK), stream prioritization, and server push (now largely deprecated). One connection replaces the 6-connection workaround.

**Q [must]:** What is HPACK and why does it matter?
**A:** HPACK compresses HTTP/2 headers using a shared dynamic table plus Huffman coding, eliminating repetitive header bytes (cookies, user-agent) that dominate small requests. HTTP/3 uses QPACK, redesigned to avoid HOL blocking on the table.

**Q [must]:** Does HTTP/2 fully eliminate head-of-line blocking?
**A:** No — it removes application-layer HOL blocking but still rides on TCP, so a single lost TCP segment stalls all multiplexed streams. Only HTTP/3/QUIC fixes transport-level HOL.

**Q [must]:** Why was HTTP/2 server push deprecated?
**A:** It frequently pushed resources the client already had cached, wasting bandwidth, and was hard to tune. Resource hints (103 Early Hints, preload) replaced it.

**Q [must]:** What is 103 Early Hints?
**A:** An informational status that lets the server tell the browser to preconnect/preload critical assets while the real response is still being computed, recovering server-push benefits without its downsides.

---

## API Styles: REST / gRPC / GraphQL

**Q [must]:** When do you pick gRPC over REST?
**A:** gRPC for internal service-to-service: HTTP/2 multiplexing, Protobuf binary efficiency (smaller/faster than JSON), strict schemas/codegen, and native streaming. REST/JSON for public APIs, browser clients, and broad ecosystem compatibility.

**Q [must]:** What are the four gRPC streaming modes?
**A:** Unary, server-streaming, client-streaming, and bidirectional streaming. Bidi over a single HTTP/2 connection is ideal for real-time sync, telemetry, and chat-like flows.

**Q [must]:** Why can't browsers speak native gRPC?
**A:** Browsers can't control HTTP/2 framing at the level gRPC needs (trailers, raw streams). gRPC-Web bridges via a proxy (Envoy) that translates between gRPC-Web and gRPC.

**Q [must]:** What problem does GraphQL solve, and what does it introduce?
**A:** It lets clients fetch exactly the fields they need in one request, eliminating over/under-fetching across many REST round trips. It introduces the N+1 query problem (solved with DataLoader batching), hard caching (POST-based), and query-cost/depth-limiting concerns.

**Q [must]:** How do you protect a GraphQL endpoint from abuse?
**A:** Query depth limiting, cost/complexity analysis with budgets, persisted queries (allowlist of known query hashes), and disabling introspection in production.

**Q [must]:** Why is caching harder with GraphQL than REST?
**A:** GraphQL typically POSTs to a single endpoint, so URL-based HTTP/CDN caching doesn't apply. You rely on persisted queries (cacheable GETs by hash) or application-level field caching.

**Q [must]:** What makes Protobuf more efficient than JSON?
**A:** Binary encoding with field tags instead of repeated field names, varint integer compression, and no whitespace/parsing of text. Typically 30–60% smaller payloads and much faster serialization than JSON.

---

## Real-Time: WebSocket / SSE / Polling

**Q [must]:** WebSocket vs SSE — when do you pick each?
**A:** SSE for one-way server→client streams (feeds, notifications, live scores) — it's plain HTTP, auto-reconnects, and works through proxies easily. WebSocket for bidirectional, low-latency duplex (chat, collaborative editing, gaming).

**Q [must]:** How does a WebSocket connection start?
**A:** It begins as an HTTP/1.1 GET with `Upgrade: websocket` and a `Sec-WebSocket-Key`; the server replies 101 Switching Protocols, then the TCP connection becomes a full-duplex framed channel.

**Q [must]:** What's the operational cost of WebSockets at scale?
**A:** Each connection is long-lived and stateful, consuming a file descriptor and memory per client; sticky routing and graceful drain on deploys are hard. Millions of connections require careful LB choice (L4) and connection-sharding across nodes.

**Q [must]:** Long polling vs short polling?
**A:** Short polling re-requests on a fixed interval, wasting requests when there's no data. Long polling holds the request open until data arrives or times out, cutting empty responses but tying up a connection/thread per client.

**Q [must]:** Why does SSE have a 6-connection-per-domain trap on HTTP/1.1?
**A:** Browsers cap ~6 connections per host on HTTP/1.1, so multiple SSE streams exhaust the budget and block other requests. Over HTTP/2 multiplexing this disappears.

**Q [must]:** How do you scale WebSocket fan-out across servers?
**A:** Use a pub/sub backplane (Redis, Kafka, NATS) so a message published on one node reaches clients connected to other nodes. Connection state stays local; the backplane handles cross-node delivery.

---

## DNS

**Q [must]:** Walk through a cold DNS resolution.
**A:** Stub resolver → recursive resolver → root → TLD (.com) → authoritative nameserver, returning the record. Cold lookups can add 20–120ms; caching at each layer (governed by TTL) makes repeat lookups near-instant.

**Q [must]:** What's the tradeoff in DNS TTL values?
**A:** Low TTL (e.g., 30–60s) enables fast failover/traffic shifting but increases query load and resolver dependence. High TTL reduces lookups and latency but slows propagation of changes — you can't yank a bad endpoint quickly.

**Q [must]:** How does DNS-based global load balancing work, and what's its weakness?
**A:** GeoDNS / latency-based routing (Route 53, etc.) returns different IPs by client geography/health. Weakness: it routes based on the resolver's location (often the ISP/8.8.8.8), not the client, and TTL caching delays failover.

**Q [must]:** What is GSLB?
**A:** Global Server Load Balancing distributes traffic across data centers/regions, typically via DNS with health checks and geo/latency policies, for disaster recovery and locality.

**Q [must]:** CNAME vs A vs AAAA vs ALIAS records?
**A:** A→IPv4, AAAA→IPv6, CNAME→alias to another hostname (can't coexist at zone apex). ALIAS/ANAME is a provider-specific record that flattens a CNAME-like alias at the apex, returning IPs directly.

**Q [must]:** What is Anycast and why is it used for DNS/CDN?
**A:** The same IP is advertised from many locations; BGP routes the client to the nearest/healthiest one. It gives automatic geo-proximity and DDoS absorption — the backbone of CDN edge and public DNS resolvers.

**Q [must]:** What is DNS-over-HTTPS (DoH) and a downside?
**A:** DoH encrypts DNS queries inside HTTPS for privacy and to bypass tampering. Downside: it centralizes resolution to a few providers and complicates enterprise network policy/filtering.

---

## Load Balancing: L4 vs L7

**Q [must]:** L4 vs L7 load balancing — core difference?
**A:** L4 routes on IP/port (TCP/UDP) without inspecting payload — fast, protocol-agnostic, lower latency. L7 parses HTTP, enabling content-based routing, header/path rules, TLS termination, retries, and observability at higher CPU cost.

**Q [must]:** When must you use L4 over L7?
**A:** For non-HTTP protocols, extreme throughput/low-latency needs, when you need TLS passthrough (end-to-end encryption the LB shouldn't decrypt), or for long-lived connections like WebSockets/gRPC where you don't need content routing.

**Q [must]:** What is Direct Server Return (DSR) and why use it?
**A:** The LB forwards inbound requests to the backend, but the backend replies directly to the client, bypassing the LB on egress. This massively reduces LB bandwidth load for response-heavy traffic (video, downloads).

**Q [must]:** What is Maglev and what problem does it solve?
**A:** Google's L4 software LB using consistent hashing to map connections to backends so that, even as the LB fleet or backend set changes, existing flows stay pinned to the same backend (connection consistency) without per-flow state sync.

**Q [must]:** Why is connection consistency hard for stateless L4 LBs?
**A:** A fleet of LBs each independently hashing must agree on backend selection; if the backend set changes mid-connection, a packet could land on a different backend and break the TCP flow. Consistent/Maglev hashing minimizes remaps.

**Q [must]:** Health checks: active vs passive?
**A:** Active probes endpoints on a schedule (e.g., /healthz every few seconds) and ejects on failures. Passive (outlier detection) watches real traffic and ejects backends returning errors/timeouts. Use both: active for liveness, passive for fast real-signal ejection.

**Q [must]:** What's the difference between liveness and readiness checks?
**A:** Liveness = "is the process alive?" (failing restarts it). Readiness = "can it take traffic right now?" (failing removes it from the LB pool without restart). Conflating them causes restart storms during warmup or transient dependency outages.

---

## Load Balancing Algorithms

**Q [must]:** Round robin vs weighted round robin — when does plain RR fail?
**A:** Plain RR assumes uniform backend capacity and request cost; it fails with heterogeneous instances or skewed request costs (one slow query starves a node). Weighted RR assigns capacity-proportional weights.

**Q [must]:** Why is least-connections often better than round robin?
**A:** It routes to the backend with the fewest active connections, naturally accounting for varying request durations and slow backends. Better for long-lived/variable-latency workloads where RR would pile onto a stuck node.

**Q [must]:** What is "power of two choices" (P2C) and why use it?
**A:** Pick two backends at random and send to the less-loaded one. It gets near-optimal load distribution at O(1) cost, avoiding both RR's blindness and the herd effect of everyone choosing the single global least-loaded node.

**Q [must]:** What is least-response-time / EWMA load balancing?
**A:** Route based on an exponentially-weighted moving average of latency (and outstanding requests), favoring backends that are actually responding fastest. Used by Envoy/Finagle to route around degraded nodes faster than connection counts reveal.

**Q [must]:** What is the "thundering herd" risk in least-loaded routing?
**A:** If all LBs independently pick the single globally least-loaded backend, they overwhelm it simultaneously. P2C and randomized choice break this herd behavior.

**Q [must]:** When do you need session affinity (sticky sessions)?
**A:** When backends hold per-session state (in-memory sessions, WebSocket connections, local caches). Prefer externalizing state (Redis) so you can use stateless balancing; stickiness hurts even load distribution and complicates drain.

**Q [must]:** How is stickiness implemented?
**A:** Cookie-based (LB injects a routing cookie) or source-IP hashing. Source-IP breaks behind NAT/carrier-grade NAT (many users one IP); cookie-based is more reliable but requires L7.

---

## Consistent Hashing

**Q [must]:** What problem does consistent hashing solve?
**A:** With plain `hash(key) % N`, adding/removing one node remaps nearly all keys, causing mass cache misses or data reshuffling. Consistent hashing remaps only ~K/N keys when a node joins/leaves.

**Q [must]:** Why do you need virtual nodes (vnodes)?
**A:** With few physical nodes, hash positions cluster unevenly, causing load skew. Each physical node owns many vnodes (e.g., 100–200) spread around the ring, smoothing distribution and easing weighted capacity.

**Q [must]:** What is bounded-load consistent hashing?
**A:** A variant (Google's) that caps any node at a factor of the average load; if the target node is full, the key spills to the next node on the ring. It prevents hot keys from overloading a single node while keeping remap minimal.

**Q [must]:** What is rendezvous (HRW) hashing and how does it compare?
**A:** Highest Random Weight: for each key, compute hash(key, node) for all nodes and pick the max. It gives consistent-hashing-like minimal remapping without a ring, with simpler weighting, at O(N) per lookup.

**Q [must]:** Where is consistent hashing used in real systems?
**A:** Distributed caches (Memcached/Redis client sharding), DynamoDB/Cassandra partitioning, CDN cache-key-to-edge mapping, and sharded databases — anywhere you shard by key and need stable placement.

**Q [must]:** What is jump consistent hash?
**A:** A fast, memory-free algorithm mapping a key to one of N buckets with minimal remapping on resize, in O(ln N). Downside: buckets must be numbered 0..N-1 (no arbitrary add/remove of a specific node), so it suits resizable shard counts, not named-node membership.

---

## Reverse Proxy, API Gateway & Service Mesh

**Q [must]:** Reverse proxy vs forward proxy?
**A:** A forward proxy sits in front of clients (egress control, anonymity, corporate filtering). A reverse proxy sits in front of servers (TLS termination, LB, caching, WAF) and is what clients hit instead of origin.

**Q [must]:** What does an API gateway add beyond a reverse proxy?
**A:** AuthN/AuthZ, rate limiting/quotas, request/response transformation, API key management, aggregation, versioning, and per-route policy. It's the centralized control plane for north-south API traffic.

**Q [must]:** What is a service mesh and what does it move where?
**A:** A mesh (Istio/Linkerd) handles east-west service-to-service concerns — mTLS, retries, timeouts, circuit breaking, observability — via sidecar proxies (Envoy), moving that logic out of app code into infra.

**Q [must]:** Sidecar vs sidecar-less (ambient) mesh — the tradeoff?
**A:** Sidecar gives per-pod isolation/policy but adds a proxy's CPU/memory/latency to every pod (the "sidecar tax"). Ambient/eBPF approaches share node-level proxies to cut overhead at some isolation cost.

**Q [must]:** What's the latency cost of a sidecar hop?
**A:** Typically sub-millisecond to a few ms added per hop for proxy processing, but it doubles in a mesh (egress sidecar + ingress sidecar), so a deep call chain can accumulate meaningful tail latency.

**Q [must]:** Where do you enforce rate limiting in a layered architecture?
**A:** At the edge/gateway for coarse protection (per-IP/per-API-key) and at the service mesh/service for fine-grained per-tenant/per-route limits. Distributed limits need a shared store (Redis) or token-bucket sync.

**Q [must]:** What is circuit breaking and when does it trip?
**A:** It stops sending requests to a failing dependency once error/latency thresholds are crossed, failing fast instead of piling on. After a cooldown it half-opens to test recovery, preventing cascading failures and resource exhaustion.

**Q [must]:** Why are retries dangerous and how do you make them safe?
**A:** Naive retries amplify load during partial outages (retry storms) and can cause non-idempotent duplication. Make them safe with idempotency keys, exponential backoff + jitter, retry budgets (cap % of traffic), and only on idempotent/safe operations.

**Q [must]:** What is a retry budget?
**A:** A cap on retries as a fraction of total requests (e.g., 10%), so retries can't multiply load without bound during a dependency outage. It's the key defense against retry-amplification cascades.

---

## CDN

**Q [must]:** What are the two primary jobs of a CDN?
**A:** Serve cached static/edge content from a PoP near the user (cutting RTT from ~100ms to ~5–20ms), and offload origin while terminating TLS and absorbing DDoS at the edge.

**Q [must]:** Cache-Control: what do max-age, s-maxage, and stale-while-revalidate mean?
**A:** max-age sets browser TTL; s-maxage overrides it for shared/CDN caches; stale-while-revalidate serves slightly-stale content instantly while asynchronously refreshing in the background, hiding origin latency on cache expiry.

**Q [must]:** How do you cache content that changes? Purge vs versioning?
**A:** Prefer cache-busting via versioned/fingerprinted URLs (app.a1b2c3.js) with long TTLs — immutable and instantly "updated" by changing the URL. Explicit purge/invalidation is slower (propagation delay) and best reserved for emergencies.

**Q [must]:** What is the cache key and why does it matter?
**A:** It's what uniquely identifies a cached object — typically URL + selected headers (via Vary) + query params. Misconfigured keys cause cache fragmentation (low hit rate) or cache poisoning/wrong-content delivery.

**Q [must]:** What is cache poisoning via unkeyed input?
**A:** If a header influences the response but isn't in the cache key, an attacker can poison the cached entry served to everyone. Defense: include all response-affecting inputs in the key and normalize/whitelist headers.

**Q [must]:** What is the "thundering herd" / cache stampede at the CDN, and how do you fix it?
**A:** When a popular object expires, many concurrent misses hammer origin simultaneously. Fix with request coalescing (single-flight to origin), stale-while-revalidate, and tiered/shielded caching.

**Q [must]:** What is origin shielding / tiered caching?
**A:** A designated mid-tier cache sits between edge PoPs and origin, so only it talks to origin on a miss. This collapses N edge misses into one origin request, dramatically cutting origin load and improving hit ratio.

**Q [must]:** Push vs pull CDN?
**A:** Pull (lazy): CDN fetches from origin on first miss — simple, self-managing, good for large/changing catalogs. Push: you upload assets to the CDN proactively — better for large files you want pre-positioned and to avoid first-hit origin latency.

**Q [must]:** How do CDNs handle dynamic/personalized content?
**A:** Cache the cacheable shell and fragments (ESI), use edge compute (Lambda@Edge, Cloudflare Workers) to assemble personalized responses near the user, and use TCP/TLS termination + persistent origin connections to cut latency even when not caching.

**Q [must]:** What's a good CDN cache hit ratio and why does it matter?
**A:** Aim for 90%+ on static assets; each 1% drop pushes more traffic and cost to origin and raises p99 latency. Hit ratio is the single most important CDN health metric.

**Q [must]:** What is edge compute and a key constraint?
**A:** Running code (Workers/Lambda@Edge) at PoPs for personalization, auth, A/B routing, and rewrites near users. Constraints: tight CPU/memory/time limits, limited runtime APIs, and no heavy stateful workloads.

---

## Edge Security & DDoS

**Q [curveball]:** L3/L4 vs L7 DDoS — how do defenses differ?
**A:** L3/L4 volumetric attacks (SYN floods, UDP/amplification) are absorbed by Anycast capacity, scrubbing centers, and SYN cookies. L7 attacks (HTTP floods) mimic real users and need rate limiting, behavioral analysis, WAF rules, and challenge (CAPTCHA/JS) responses.

**Q [curveball]:** What are SYN cookies?
**A:** A defense against SYN floods: the server encodes connection state into the SYN-ACK sequence number instead of allocating memory per half-open connection, so it doesn't exhaust the backlog queue under spoofed SYNs.

**Q [curveball]:** What is a DNS/NTP amplification attack?
**A:** The attacker spoofs the victim's source IP and sends small queries to open resolvers that return large responses, amplifying traffic toward the victim (50–500x). Mitigated by closing open resolvers, response-rate limiting, and BCP38 source-address filtering.

**Q [curveball]:** What does a WAF do and what's its core weakness?
**A:** A Web Application Firewall inspects L7 traffic to block injection/XSS/known exploit patterns and bot traffic. Weakness: signature-based rules cause false positives/negatives and can be bypassed; it's defense-in-depth, not a substitute for secure code.

**Q [curveball]:** What is rate limiting by token bucket vs sliding window?
**A:** Token bucket allows bursts up to bucket size then refills at a steady rate — smooth and burst-tolerant. Sliding window log/counter gives precise per-window limits but more memory/compute; fixed-window is cheap but has edge-bursting at boundaries.

**Q [curveball]:** How do you do distributed rate limiting accurately?
**A:** Centralize counters in a fast store (Redis with atomic INCR/Lua), or use approximate local limits with periodic sync. Tradeoff: strict accuracy (central, adds latency) vs scalability (local, allows slight overage).

**Q [curveball]:** What is BGP hijacking and how is it mitigated?
**A:** An AS falsely advertises IP prefixes it doesn't own, redirecting/blackholing traffic. Mitigations: RPKI (cryptographic route origin validation), prefix filtering, and monitoring for unexpected origin changes.

**Q [curveball]:** What is mTLS's role in zero-trust edge security?
**A:** It cryptographically authenticates both ends of every connection so no service is implicitly trusted by network location. Combined with short-lived certs (SPIFFE), it limits blast radius if a node is compromised.

---

## Networking Internals & Edge Cases

**Q [curveball]:** What is MTU and why does Path MTU Discovery break?
**A:** MTU is the max packet size on a link (typically 1500 bytes Ethernet). PMTUD relies on ICMP "fragmentation needed" messages to discover the smallest hop MTU; firewalls that block ICMP cause black-hole connections that hang on large packets — fix with MSS clamping.

**Q [curveball]:** What is MSS clamping?
**A:** The router rewrites the TCP MSS option during handshake to force segments small enough to traverse a tunnel (e.g., VPN/PPPoE with reduced MTU), avoiding fragmentation and PMTUD black holes.

**Q [curveball]:** Why does bufferbloat hurt latency?
**A:** Oversized network buffers absorb bursts but queue packets for hundreds of ms under load, spiking latency even at decent throughput. AQM schemes (CoDel, FQ-CoDel) and BBR keep queues short.

**Q [curveball]:** What is the bandwidth-delay product and why care?
**A:** BDP = bandwidth × RTT = the bytes "in flight" to keep a pipe full. On long-fat networks (high BW × high RTT) you need large TCP windows; an undersized window caps throughput regardless of available bandwidth.

**Q [curveball]:** What is "happy eyeballs"?
**A:** A client algorithm that races IPv6 and IPv4 (or QUIC and TCP) connection attempts in parallel and uses whichever succeeds first, avoiding long timeouts when one path is broken.

**Q [curveball]:** Why do persistent/keep-alive connections matter so much?
**A:** They amortize the TCP+TLS handshake cost (2 RTTs) across many requests, avoid slow-start restart, and reduce connection churn/TIME_WAIT pressure. The biggest single latency win for chatty clients.

**Q [curveball]:** What's the difference between throughput and goodput?
**A:** Throughput is total bytes on the wire; goodput is useful application bytes delivered, excluding retransmits, headers, and overhead. Loss and retransmission widen the gap.

**Q [curveball]:** How does TCP behave on a lossy mobile link vs a clean datacenter link?
**A:** On lossy links, loss-based congestion control (CUBIC) misreads packet loss as congestion and backs off, tanking throughput; BBR or QUIC handle it far better. In-datacenter (sub-ms RTT, near-zero loss) you optimize differently — DCTCP, low buffering.

---

## Multi-Region & Traffic Management

**Q [deep]:** GeoDNS vs Anycast for global routing — tradeoffs?
**A:** GeoDNS is flexible (policy, weighting, health) but suffers TTL caching and resolver-location inaccuracy for failover. Anycast gives instant, BGP-driven proximity and failover but offers coarse control and can split TCP flows on route changes (mostly fine for stateless/UDP).

**Q [deep]:** How do you do a safe traffic shift / canary at the edge?
**A:** Weighted routing at the LB/gateway (e.g., 1%→5%→50%→100%) with automated rollback on SLO breach, plus session pinning so a user doesn't flap between versions. DNS-based shifts are too slow/coarse due to TTL.

**Q [deep]:** What is a blue-green vs canary deployment at the network layer?
**A:** Blue-green flips 100% of traffic between two full environments (fast rollback, double cost). Canary gradually ramps a small percentage to the new version, catching issues with limited blast radius before full rollout.

**Q [deep]:** How do you drain connections gracefully during deploy?
**A:** Mark the node unready (fails readiness, removed from LB pool), stop accepting new connections, let in-flight requests finish within a timeout, then terminate. Long-lived connections (WebSocket) need explicit server-initiated close + client reconnect.

**Q [deep]:** What is cell-based architecture and why use it for blast radius?
**A:** Partition the fleet into independent cells (each a full stack serving a subset of users) so a failure or bad deploy is contained to one cell instead of taking down everyone. Routing layer maps users to cells.

**Q [deep]:** How do you handle a region-wide outage?
**A:** Health-checked failover (DNS/Anycast/global LB) reroutes to healthy regions, but you must pre-provision capacity for the surge and ensure data replication is current. Test with regular game-day failovers; failover that's never exercised silently rots.

---

## Caching & Connection Strategy

**Q [must]:** What's the latency hierarchy you should quote in an interview?
**A:** L1 ~1ns, main memory ~100ns, SSD ~100µs, intra-DC round trip ~0.5ms, cross-region RTT ~50–150ms, internet RTT to far geography ~100–300ms. Each tier is roughly an order of magnitude — design to keep hot paths in the cheap tiers.

**Q [must]:** Why prefer one HTTP/2 connection over many HTTP/1.1 connections to a backend?
**A:** Multiplexing reuses a single warmed connection (no per-request handshake/slow-start), reduces server FD/memory, and improves congestion control efficiency. But beware: a single connection can become a hotspot through one LB node — sometimes you want a small pool.

**Q [must]:** What's the downside of connection pooling to a single L4-balanced backend?
**A:** L4 LBs balance per-connection, not per-request, so a long-lived multiplexed HTTP/2 connection pins all its requests to one backend — defeating load balancing. Fix with L7 LBs that balance per-request, or periodic connection recycling.

**Q [must]:** Why do gRPC clients need connection recycling behind an L4 LB?
**A:** A persistent gRPC connection sticks to one backend; as you scale out, new backends get no traffic. Periodically tearing down and re-establishing connections (max-connection-age) rebalances; or use an L7/lookaside-aware balancer.

**Q [must]:** What is client-side vs server-side vs lookaside load balancing?
**A:** Client-side: the client knows all backends and balances itself (low latency, no proxy hop, but fat clients). Server-side: a proxy/LB balances (simple clients, extra hop). Lookaside: a separate service tells clients where to send, combining thin proxy with client-side routing (gRPC-LB/xDS).

---

## Observability & Failure Modes

**Q [curveball]:** Why measure p99/p999 latency instead of average?
**A:** Averages hide tail latency that real users feel; at scale, a request touching many services means even a 1% slow tail compounds (fan-out: 100 calls → p99 of one almost certainly hit). Tail latency is the SLO that matters.

**Q [curveball]:** What is tail-latency amplification in fan-out systems?
**A:** If one request fans out to N backends and waits for all, the overall latency is governed by the slowest — so the effective latency approaches the p99/p999 of a single backend. Mitigate with hedged requests, tied requests, and backup requests.

**Q [curveball]:** What are hedged/backup requests?
**A:** Send a duplicate request to a second replica after a short delay (e.g., at p95 latency) and take whichever returns first, cutting tail latency at modest extra load. Tied requests cancel the loser to limit waste.

**Q [curveball]:** What's a common cascading-failure pattern and its fix?
**A:** A slow dependency causes threads/connections to pile up, exhausting the caller's pool, which then fails its callers upstream. Fix with timeouts, bounded queues/concurrency limits, circuit breakers, load shedding, and backpressure.

**Q [curveball]:** What is load shedding and how do you choose what to drop?
**A:** Proactively rejecting excess requests (429/503) to protect the system from collapse under overload. Prioritize by request criticality (shed low-priority/retryable traffic first) and shed early at the edge before work is wasted.

**Q [curveball]:** What is backpressure and where do you apply it?
**A:** Signaling upstream to slow down when downstream is saturated (bounded queues, flow control, rejecting/pausing). Applied end-to-end — TCP flow control, HTTP/2 stream windows, and application-level queue limits — to prevent unbounded buildup.

**Q [curveball]:** Why are timeouts the most important resilience setting?
**A:** Without a timeout, one stuck dependency holds resources indefinitely and propagates the stall everywhere. Set them tight, based on downstream p99 + budget, and ensure the sum of nested timeouts stays under the client's overall deadline (deadline propagation).

**Q [curveball]:** What is deadline propagation?
**A:** Each service passes its remaining time budget downstream (e.g., gRPC deadlines) so callees don't keep working on a request the caller already abandoned. Prevents wasted work and aligns timeouts across the call chain.

---

## Curveballs & Senior Signals

**Q [curveball]:** A service is slow only at p99 but CPU/memory look fine — where do you look?
**A:** Tail-sensitive causes: GC pauses, lock contention, connection-pool exhaustion, a single slow backend in fan-out, DNS lookups in the hot path, TLS handshakes (cold connections), and head-of-line blocking. Profile the tail, not the mean.

**Q [curveball]:** Adding a CDN didn't improve latency for some users — why?
**A:** Low cache hit ratio (poor cache keys / too much dynamic content), users far from any PoP, cache misses going to a distant origin without shielding, or the bottleneck being TTFB/origin compute rather than transfer. Check hit ratio and origin RTT first.

**Q [curveball]:** Your LB is healthy but users see intermittent errors — what's a sneaky cause?
**A:** Idle-timeout mismatch: if the LB's idle timeout is shorter than the backend's, the backend reuses a connection the LB already closed, causing 502s. Align timeouts (client < LB < backend) and enable keep-alive correctly.

**Q [curveball]:** Why might HTTP/2 make things worse than HTTP/1.1 in a specific case?
**A:** On lossy networks, HTTP/2's single TCP connection suffers TCP-level HOL blocking across all streams, whereas HTTP/1.1's parallel connections isolate loss. That's the exact case HTTP/3/QUIC was built to fix.

**Q [curveball]:** When would you deliberately NOT use a CDN?
**A:** Highly personalized/uncacheable dynamic content with no edge-compute benefit, strict data-residency/compliance constraints, internal-only traffic, or when origin is already co-located with users. CDN adds a hop and cost with no caching upside there.

**Q [curveball]:** How do you choose between gRPC and REST for a brand-new public API?
**A:** Public API → REST/JSON (or GraphQL) for ubiquitous client support, browser-friendliness, caching, and debuggability. Reserve gRPC for internal/microservice traffic or partners who can adopt it; offer gRPC-Web only if browsers must call it directly.

**Q [curveball]:** What single change most often cuts tail latency for a global web app?
**A:** Move TLS termination and a persistent-connection edge (CDN/edge PoP) close to users so the expensive 2-RTT handshake happens over a short hop, then reuse a warm long-haul connection to origin. It attacks the dominant cost: round trips.

**Q [curveball]:** Interviewer asks "design for 10M concurrent WebSocket connections" — opening move?
**A:** L4 load balancing (no per-request routing needed), connection sharding across gateway nodes (~50–100K/box conservative JVM, ~300–500K tuned epoll), a pub/sub backplane for cross-node fan-out, externalized session/presence registry, and OS tuning (FD limits, ephemeral ports, epoll). 10M ÷ 60K ≈ **~170 gateway nodes** at mid-range capacity.
