# Networking — Mechanism Internals (L6/L7 Deep Layer)

> The "go one level deeper when the interviewer probes the internals" reference.
> Assumes you already know the basics. This is the machinery, the edge cases, and the numbers.

## Why This Matters In The Room

At L4/L5 you say "we use a load balancer with consistent hashing and the CDN caches static assets." At L6/L7 the interviewer leans in and asks *how*. The differentiator is not knowing the words — it's being able to derive the BDP that sizes your socket buffers, explain why TIME_WAIT exhausts ephemeral ports on the *client* side of a connection-pool, reason about whether 0-RTT is safe for a given endpoint, and quantify the tail-latency win of power-of-two-choices versus random. The interviewer is checking whether your designs are grounded in mechanism or in cargo-culted phrases. Every claim below should be something you can defend with a number and a failure mode.

A useful framing to repeat in the room: **latency floors come from physics (RTT, speed of light), throughput ceilings come from windows (BDP, cwnd), and tail latency comes from queuing and head-of-line blocking.** Almost every networking decision is moving cost between those three buckets.

---

## TCP State Machine, Handshakes, and TIME_WAIT

- **3-way handshake (connection setup):** SYN → SYN/ACK → ACK. Costs **1 RTT** before the first byte of application data can flow (the client can piggyback data on the third ACK, but most stacks don't). States traversed by the initiator: CLOSED → SYN_SENT → ESTABLISHED. By the listener: LISTEN → SYN_RCVD → ESTABLISHED.
- **SYN cookies:** Defense against SYN floods. Instead of allocating a TCB on SYN_RCVD, the server encodes connection state into the ISN of the SYN/ACK (a hash of the 4-tuple + a slowly-rotating secret + MSS index). It allocates nothing until the final ACK validates the cookie. Trade-off: loses the ability to store TCP options not encodable in the cookie (limited MSS table, no SACK/wscale until the option-less fallback) — acceptable only under attack.
- **4-way teardown:** FIN → ACK → FIN → ACK. Each side closes independently (half-close). The active closer goes ESTABLISHED → FIN_WAIT_1 → FIN_WAIT_2 → TIME_WAIT → CLOSED. The passive closer goes → CLOSE_WAIT → LAST_ACK → CLOSED.
- **TIME_WAIT (the L7 trap):** The *active closer* holds TIME_WAIT for **2×MSL** (Maximum Segment Lifetime). Linux hardcodes MSL such that TIME_WAIT ≈ **60s** (`TCP_TIMEWAIT_LEN`, not tunable without recompile). Two reasons it exists: (1) ensure the final ACK is delivered so the peer's FIN can be retransmitted and absorbed; (2) prevent old duplicate segments from a previous incarnation of the 4-tuple being accepted by a new connection.
  - **Why this bites you:** A client (or a service acting as a client to a downstream) that opens and closes many short connections accumulates TIME_WAIT sockets, each pinning one **ephemeral port** in the 4-tuple. With ~28k usable ephemeral ports (default `32768–60999`) and a 60s window, you cap at roughly **~470 new connections/sec to a single dest IP:port** before port exhaustion. To one destination, the only freedom in the 4-tuple is the source port.
  - **Fixes, ranked:** (1) **connection pooling / keep-alive** — eliminate the churn entirely (the real answer). (2) `net.ipv4.tcp_tw_reuse=1` — lets the *initiator* reuse a TIME_WAIT socket for a new outbound connection when timestamps (RFC 7323) guarantee monotonicity. Safe. (3) `SO_REUSEADDR`. (4) Widen the ephemeral range / add source IPs. **Never** recommend `tcp_tw_recycle` — it was removed in Linux 4.12 because it broke clients behind NAT (per-host timestamp tracking).
  - **Who holds TIME_WAIT matters:** put it on the side that has the fewer connections / more ports. For a server fronting clients, prefer the *client* initiate the close so the server doesn't drown in TIME_WAIT — but for a proxy talking to a small pool of backends, you want the *backend* to close, or you'll exhaust the proxy's ports toward each backend.
- **Listen backlog:** Two queues. The **SYN queue** (incomplete, SYN_RCVD) sized by `tcp_max_syn_backlog`; the **accept queue** (completed, waiting for `accept()`) sized by `min(backlog, somaxconn)`. If the accept queue overflows, Linux by default *silently drops* the ACK (controlled by `tcp_abort_on_overflow`), and the client retransmits — manifesting as mysterious connection latency spikes under load.

---

## Congestion Control Internals

- **Slow start:** cwnd starts at **IW = 10 MSS** (RFC 6928; ~14.6 KB at 1460 MSS). cwnd doubles every RTT (exponential) until it hits `ssthresh` or a loss. "Slow" is a misnomer — it's the fastest ramp TCP does.
  - Time to fill a pipe of N segments from slow start ≈ **log₂(N) RTTs**. To reach a 10 Mbit·100ms BDP (~85 segments) from IW=10 takes ~3 RTTs — this is why short flows never reach line rate and why **small files are RTT-bound, not bandwidth-bound.**
- **Congestion avoidance (AIMD):** Additive Increase (cwnd += 1 MSS/RTT), Multiplicative Decrease (cwnd ×= 0.5 on loss for Reno). The classic sawtooth. AIMD is provably fair (flows converge to equal share) but **leaves bandwidth on the table** on high-BDP links because additive recovery is glacial: recovering 1 Gbps·100ms after one loss takes thousands of RTTs.
- **CUBIC (Linux default):** cwnd grows as a **cubic function of time since the last congestion event**, independent of RTT — `W(t) = C(t − K)³ + W_max`, where `K = ∛(W_max·β/C)`. This makes it (a) RTT-fair (RTT-independent growth, unlike Reno where short-RTT flows dominate) and (b) aggressive far from `W_max` and cautious near it (the "plateau"). It's **loss-based**: it only backs off when it sees drops, so it deliberately fills buffers → **bufferbloat**. On a deep dumb buffer, CUBIC inflates RTT until something drops.
- **BBR (Bottleneck Bandwidth and RTT):** Model-based, not loss-based. It estimates two quantities:
  - **BtlBw** = max delivery rate observed over a sliding window (~10 RTTs) — the bottleneck bandwidth.
  - **RTprop** = min RTT observed over a longer window (~10s) — the propagation delay with empty queues.
  - Optimal operating point is Kleinrock's: send at exactly **BDP = BtlBw × RTprop**, which maximizes throughput while minimizing queuing. BBR paces packets at the estimated BtlBw rather than relying on cwnd bursts.
  - **State machine:** STARTUP (exponential, like slow start, exits when BtlBw plateaus for 3 rounds) → DRAIN (empties the queue it just built) → PROBE_BW (cycles pacing gain through `[1.25, 0.75, 1, 1, 1, 1, 1, 1]` — the 1.25 phase probes for more bandwidth, the 0.75 drains it) → PROBE_RTT (every 10s, drops cwnd to 4 packets for 200ms to re-measure RTprop).
  - **Why it matters:** BBR achieves high throughput on lossy links (it ignores random loss that would crater CUBIC) and **drains buffers**, slashing tail latency. Google reported ~2–25× throughput gains on lossy international paths and meaningful latency reductions on YouTube. **The catch:** BBRv1 can be **unfair to CUBIC** (it can starve loss-based flows by refusing to yield) and can build standing queues with multiple BBR flows; BBRv2/v3 add loss and ECN signals to fix this.

---

## Flow Control & Bandwidth-Delay Product

- **Flow control ≠ congestion control.** Flow control protects the *receiver* (don't overflow its socket buffer); congestion control protects the *network*. The sender's effective window is `min(cwnd, rwnd)`.
- **Sliding window / rwnd:** The receiver advertises a window. Without window scaling the field is 16-bit → **max 65,535 bytes**. On a 1 Gbps × 100 ms path the BDP is **12.5 MB** — so unscaled TCP caps throughput at `65535 / 0.1s ≈ 5.2 Mbps`, **0.5% of the link.** This is the single most important "why is my transfer slow over a long fat pipe" answer.
- **Window scaling (RFC 7323):** A handshake-time option shifts the window left by up to 14 bits → max window **~1 GB**. Negotiated only in the SYN; if either SYN is lost-and-retransmitted without it, you're stuck unscaled for the connection's life.
- **Sizing socket buffers:** `buffer = BtlBw × RTT`. For 10 Gbps × 30 ms = **37.5 MB** per flow. Linux autotunes between `tcp_rmem`/`tcp_wmem` min/default/max; for high-BDP you must raise the max or autotuning never opens the window enough. Under-sizing throttles throughput; over-sizing wastes kernel memory × connection count and worsens bufferbloat.
- **Silly Window Syndrome:** Receiver advertising tiny windows / sender dribbling tiny segments. Mitigated by receiver-side (don't advertise increments < MSS or ½ buffer) and sender-side (Nagle).

---

## Nagle + Delayed ACK (the 40ms latency mystery)

- **Nagle's algorithm:** Don't send a new small (< MSS) segment while a previously sent segment remains unacknowledged. Coalesces tinygrams to reduce header overhead (40 bytes of header for 1 byte of data = 4000% overhead).
- **Delayed ACK:** Receiver waits up to **~40 ms** (Linux; 200 ms on some BSDs) before ACKing, hoping to piggyback the ACK on a response or batch two segments' ACKs.
- **The pathological interaction:** Sender writes a small request and Nagle holds the *next* small write waiting for an ACK. Receiver has the data but **delays the ACK** waiting for more data or a response. Result: a **~40 ms stall per round** on request/response workloads with small writes (classic in chatty RPC, databases, redis-over-loopback bugs). Looks like phantom latency that disappears under load.
- **The fix:** `TCP_NODELAY` (disable Nagle) on latency-sensitive request/response sockets — virtually every RPC framework and DB client sets this. Better still: do **one `write()` per logical message** (or `writev`/`TCP_CORK` to batch a header+body) so Nagle never has a partial segment to hold. The interview-grade nuance: Nagle is fine for bulk streaming; it's only harmful when you interleave small writes with a request/response wait.

---

## TLS 1.3 Handshake — Bytes, RTT, and 0-RTT Replay

- **Full handshake = 1 RTT** before application data (vs TLS 1.2's 2 RTT). ClientHello already carries the key share (X25519 ephemeral) and cipher list; ServerHello returns its key share, and both derive keys immediately. Server sends `{EncryptedExtensions, Certificate, CertificateVerify, Finished}` in the same flight. Application data flows on the client's second flight.
- **Combined with TCP:** cold connect = 1 RTT (TCP) + 1 RTT (TLS) = **2 RTT** to first byte. With TCP Fast Open or QUIC this collapses further.
- **Cipher suites:** TLS 1.3 removed RSA key exchange, static DH, CBC, RC4, MD5, and renegotiation — only AEAD (AES-GCM, ChaCha20-Poly1305) + (EC)DHE forward secrecy remain. Removing the negotiation cruft is *why* it's 1-RTT.
- **0-RTT (early data):** On resumption, the client sends application data **in the first flight**, encrypted under a PSK derived from the previous session. **Saves a full RTT** (0-RTT to first byte). Huge for repeat visits.
  - **Replay risk (the L7 answer):** 0-RTT data has **no anti-replay guarantee** at the TLS layer — an attacker who captures the early-data flight can resend it, and the server may process it again before the handshake completes. Defenses: server-side single-use ticket tracking / a bounded replay window, or simply **only permit 0-RTT for idempotent, non-state-changing requests** (GET, not POST/transfer). Also: 0-RTT data is **not forward-secret** (encrypted under the resumption secret, not a fresh ephemeral). The correct interview stance: "I'd allow 0-RTT only for idempotent reads and rely on the application's idempotency keys, never for mutations."

---

## HTTP/2 — HPACK, Prioritization, and the TCP HoL Wall

- **HPACK header compression:** Two parts — (1) a **static table** of 61 common header name/value pairs (`:method GET`, `:status 200`, etc.), and (2) a **dynamic table** that both ends maintain in sync, adding headers seen on the connection so repeats cost ~1 byte (an index) instead of the full string. Plus Huffman coding of literals. A repeated 800-byte cookie header drops to a single index reference on subsequent requests.
  - **Security:** HPACK's per-connection shared state is *deliberately* not adaptive Huffman across the stream because that enabled CRIME/BREACH-style compression-oracle attacks; HPACK never compresses across the security boundary in a way that leaks secret-vs-attacker-controlled length.
- **Multiplexing & streams:** Many logical streams over one TCP connection, each with its own flow-control window (connection-level AND stream-level WINDOW_UPDATE). Solves HTTP/1.1 head-of-line blocking *at the application layer* — no more 6-connection-per-origin hacks, no request queuing behind a slow response.
- **Stream prioritization:** A dependency tree with weights (1–256). RFC 7540's tree-based scheme proved so complex and inconsistently implemented that RFC 9113 **deprecated** it in favor of the simpler Extensible Priorities (`urgency` + `incremental`) scheme. Know this — it's a current-events signal.
- **The fatal flaw — TCP head-of-line blocking:** All streams share ONE TCP byte-stream. If a single packet is lost, TCP **must** deliver bytes in order, so it stalls *every* multiplexed stream until the retransmission arrives — even streams whose data already arrived. HTTP/2 moved HoL blocking from L7 to L4 but didn't eliminate it. On a 2% loss link, HTTP/2 can be *worse* than HTTP/1.1's parallel connections. **This is the entire reason QUIC exists.**

---

## QUIC Internals

- **Runs over UDP**, implements reliability/congestion/ordering in user space, so it can evolve without kernel/middlebox changes. Integrates the transport and TLS 1.3 handshakes.
- **Handshake = 1 RTT** cold, **0-RTT** on resumption — TLS 1.3 keys are negotiated *as part of* the QUIC handshake, not layered on top, so there's no separate TCP-then-TLS cost.
- **Stream independence (kills HoL blocking):** Each QUIC stream has independent sequencing. A lost packet stalls only the stream(s) whose bytes it carried; other streams keep delivering. This is the payoff TCP couldn't give HTTP/2.
- **Connection IDs (CIDs):** A connection is identified by a **CID, not the 4-tuple**. This decouples connection identity from the IP/port.
  - **Connection migration:** When a client's network changes (Wi-Fi → cellular, NAT rebinding), the 4-tuple changes but the CID persists, so the connection **survives without a new handshake** — a phone walking out of the house keeps its download. The endpoint validates the new path (PATH_CHALLENGE/RESPONSE) to prevent address-spoofing amplification.
  - CIDs are rotated and the server can issue multiple to prevent **linkability** (a passive observer correlating your sessions across IP changes).
- **Loss recovery improvements:** Monotonically increasing packet numbers (no retransmission ambiguity — TCP reuses sequence numbers, so it can't tell an original ACK from a retransmit ACK; QUIC always knows). Richer ACK ranges than TCP SACK.
- **Costs to name in the room:** higher per-packet CPU (user-space crypto + per-packet encryption, historically ~2× CPU of TCP, narrowing with offload); UDP is throttled or blocked on some networks (need TCP fallback / Happy Eyeballs); amplification limits (a server may send at most **3×** the bytes it received from an unvalidated client address).

---

## Consistent Hashing — Virtual Nodes & Bounded Loads

- **Plain consistent hashing:** Nodes and keys mapped onto a hash ring; a key goes to the next node clockwise. Adding/removing a node remaps only **K/N keys** on average instead of nearly all of them (vs naive `hash % N`). This is the whole point: minimal reshuffle on membership change.
- **Variance problem & virtual nodes:** With N physical nodes placed once each, load variance is high — the std-dev of load is **~O(1/√V)** where V is virtual nodes per physical node. With 1 token/node, expect ~±30–40% imbalance; with **~100–200 vnodes/node** you get the imbalance down to roughly **±5–10%**. Each physical node owns many small arcs spread around the ring, so removing it spreads its keys across many survivors rather than dumping them all on one neighbor.
- **Consistent Hashing with Bounded Loads (Google, 2017):** Guarantees no node exceeds **`(1+ε)·(average load)`**. Walk the ring clockwise from the key's hash; **skip any node already at its capacity cap** `⌈(1+ε)·avg⌉` and place on the next under-capacity node. Result: smooth hashing's minimal-movement property **plus** a hard load ceiling.
  - **The ε trade-off:** smaller ε → tighter balance but more keys displaced from their "natural" node (more cache misses / more movement on churn); larger ε → looser balance, fewer displacements. ε ≈ 0.25 (max 25% over average) is a common sweet spot. Used in Vimeo's HAProxy and Google's load balancers.
- **Rendezvous (HRW) hashing — the alternative:** For each key, compute `hash(key, node)` for every node and pick the max. O(N) per lookup but **no ring, no vnodes, perfectly minimal disruption** (removing a node moves only its keys, each to its own next-best node). Better when N is small; worse when N is huge (the O(N) scan). Know both and when each wins.

---

## Power-of-Two-Choices

- **The result:** Instead of placing each item on a random server (or routing each request to a random backend), sample **2** servers at random and pick the **less loaded** one. Maximum load drops from **`Θ(log n / log log n)`** (random) to **`Θ(log log n / log 2)`** — an *exponential* improvement in the tail.
  - Concretely with n=n balls into n bins: random → busiest bin ~`ln n / ln ln n` (≈ a handful even at scale, but grows); two-choices → busiest bin **~`log₂ log₂ n`** — for n = 1 billion that's roughly **5** vs the much higher random tail. The win is in the **max** (tail), not the mean.
- **Why d=2 and not d=10:** Going from 1→2 choices gives the exponential collapse; each additional choice (2→3→…) only shaves a constant factor `1/d`. So d=2 captures ~most of the benefit at minimal probe cost — the classic "first sample is free, diminishing returns after."
- **Practical form ("best of 2", JSQ(2)):** Used in Nginx, HAProxy, and many service meshes for least-connections-ish behavior **without** a global counter. Avoids the **herd/thundering-herd** failure of pure least-loaded (where every dispatcher converges on the single momentarily-least-loaded node and overwhelms it). Sampling 2 randomly de-correlates the dispatchers.
- **Subtlety with stale load info:** With delayed/stale load signals, deterministic "pick the global min" oscillates badly; randomized two-choices is robust because no two dispatchers share the same sample.

---

## Anycast & BGP Convergence

- **Anycast:** The *same* IP prefix advertised from many locations; BGP routes each client to the **topologically nearest** (lowest AS-path / IGP cost) instance. DNS resolvers, root nameservers, and CDN edges use it so the network — not DNS geo-tricks — does the steering.
- **Failover:** Withdraw the route at a failed site and BGP re-converges to the next-nearest site. Healthy in theory; the catch is **convergence time**.
- **BGP convergence internals:** Convergence is **not instant** — on the order of **seconds to a few minutes** for global propagation, dominated by the **MRAI timer** (Minimum Route Advertisement Interval, default ~30s for eBGP) and **path exploration** (a router may try several invalid backup paths before settling — "BGP path hunting"). During convergence you get transient loops and blackholes.
  - Damping: route flap damping suppresses unstable prefixes (penalty accumulates, route suppressed until it decays) — protects the global table but can *delay* legitimate recovery.
- **Anycast caveat for TCP/stateful:** A mid-connection routing change can land your packets at a *different* anycast instance that has no TCB → connection reset. Fine for DNS (single-packet UDP), risky for long-lived TCP — which is one more reason CDNs terminate TCP/TLS at the edge quickly and keep anycast for the *initial steering* layer, or use stateless designs. QUIC's connection-ID migration helps here too.

---

## CDN Internals — Cache-Key Normalization & Tiered/Shield Caching

- **Cache key construction:** The key is *not* the raw URL. The CDN **normalizes** to maximize hit ratio without serving wrong content:
  - **Sort/strip query params:** `?b=2&a=1` and `?a=1&b=2` should hit the same object; tracking params (`utm_*`, `fbclid`, `gclid`) are stripped from the key so they don't shard the cache and tank hit rate. Misconfiguring this is a top real-world cause of low hit ratio.
  - **Header inclusion via `Vary`:** `Vary: Accept-Encoding` forks the key by gzip/br so you don't serve brotli to a client that can't decode it. **Never `Vary: User-Agent`** verbatim (thousands of UA strings → near-zero hit rate); normalize to a device class instead.
  - **Cookies:** Default-strip cookies from the key for static assets (a per-user session cookie would make every object uncacheable). Whitelist only cookies that genuinely change content.
- **Tiered / shield caching (origin-offload):** A miss at the edge does **not** go straight to origin. It goes to a **mid-tier / shield PoP** first. The shield aggregates misses from many edges, so the origin sees roughly **one** request per object instead of one-per-edge.
  - **Why it matters quantitatively:** With E edges and a popular-but-just-expired object, flat caching → up to **E** simultaneous origin requests (a **thundering herd / cache stampede**); two-tier → ~**1**. For a global CDN with hundreds of PoPs this is a 100–1000× reduction in origin load. Shielding also raises overall hit ratio because the mid-tier has a bigger combined working set than any single edge.
  - **Request coalescing (single-flight):** Within a node, concurrent misses for the same key are **collapsed into one upstream fetch**; the rest wait and share the response. This is the in-node defense against stampede; shielding is the cross-node defense. Always mention both.
- **Cache freshness mechanics:** `Cache-Control: max-age` / `s-maxage` (shared-cache override), `stale-while-revalidate` (serve stale instantly, refresh in background — kills latency on revalidation), `stale-if-error` (serve stale if origin is down — availability), and conditional revalidation with `ETag`/`If-None-Match` → **304 Not Modified** (saves bandwidth, not the RTT).
- **Push vs pull / purge:** Most CDNs are **pull** (lazy fill on first miss). Invalidation is the hard part — global **purge** propagation across all PoPs is eventually consistent and takes seconds; high-churn content uses **versioned URLs** (`/app.v3f9a.js`) so you never purge, you just stop referencing the old key (which ages out). The L7 answer to "how do you invalidate" is almost always "I don't — I use content-addressed/versioned URLs."

---

## Quantified Trade-offs

| Mechanism | Number to know | Why it matters |
|---|---|---|
| TCP handshake | 1 RTT to first byte (2 RTT with TLS 1.2, ~2 RTT TCP+TLS1.3) | Short flows are RTT-bound |
| Initial cwnd | 10 MSS ≈ 14.6 KB | First response fits in one flight if < ~14 KB |
| Slow start to fill pipe | ~log₂(N) RTTs | Why a 100 KB file never hits line rate |
| TIME_WAIT | 60s (Linux 2×MSL) | ~470 conn/s/dest port ceiling on a client |
| Ephemeral ports | ~28,232 (32768–60999) | Port exhaustion math toward one dest |
| Unscaled rwnd | 65,535 B → 5.2 Mbps @100ms RTT | 0.5% of a 1 Gbps LFN without window scaling |
| BDP (1 Gbps × 100 ms) | 12.5 MB | Required in-flight bytes / buffer size |
| BDP (10 Gbps × 30 ms) | 37.5 MB | Socket buffer sizing for datacenter WAN |
| Window scaling max | ~1 GB (14-bit shift) | Ceiling for LFN throughput |
| Nagle + delayed ACK | ~40 ms stall/round | The phantom RPC latency |
| TLS 1.3 | 1 RTT full, 0 RTT resume | Repeat visits to first byte instantly |
| TCP IW vs HTTP/2 push | n/a | — |
| QUIC CPU overhead | historically ~2× TCP/byte | Trade vs HoL-blocking win |
| QUIC amplification cap | 3× received bytes pre-validation | DDoS reflection defense |
| Virtual nodes for ±5–10% | ~100–200 vnodes/node | Balance vs metadata cost |
| Bounded-load cap | (1+ε)·avg, ε≈0.25 | Hard ceiling vs displacement |
| Power-of-2-choices | log log n vs log n / log log n max load | Exponential tail improvement |
| BGP convergence | ~30s MRAI, seconds–minutes global | Anycast failover is not instant |
| Tiered caching | E origin reqs → ~1 | Stampede / origin-offload factor |
| HTTP/2 on 2% loss | can be slower than HTTP/1.1 | TCP HoL blocking, the case for QUIC |

---

## The Internals Questions That Separate L7

**Q1. A service opens a fresh connection per downstream call and you see `EADDRNOTAVAIL` under load. Diagnose.**
Ephemeral-port exhaustion from TIME_WAIT. The service is the *active closer*, so each closed connection pins a source port for 60s in the 4-tuple toward that one backend IP:port. ~28k ports / 60s ≈ 470 conn/s ceiling. Fix order: connection pooling/keep-alive (eliminate churn), then `tcp_tw_reuse=1` (safe with timestamps), then widen ephemeral range / add source IPs. Never `tcp_tw_recycle` (removed in 4.12, breaks NAT). Mention: this is a *client-side* problem — servers don't run out of ports because their local port is fixed; the 4-tuple varies by remote.

**Q2. Why does a 200 KB asset over a 1 Gbps link with 80 ms RTT take ~400 ms instead of ~2 ms?**
It's RTT-bound, not bandwidth-bound. From IW=10 (~14 KB), cwnd doubles each RTT; reaching 200 KB takes ~4 RTTs of slow start = ~320 ms, plus handshake. The link bandwidth is irrelevant because the window, not the pipe, is the constraint for short flows. Fixes: raise IW, keep connections warm (pooling avoids re-entering slow start), HTTP/2 multiplexing, or co-locate via CDN to cut RTT (the dominant lever).

**Q3. CUBIC vs BBR — when does BBR hurt you?**
BBR ignores loss and models BtlBw/RTprop, so it shines on lossy long-haul links and drains buffers (low latency). But BBRv1 is **unfair to CUBIC** — sharing a bottleneck, BBR can starve loss-based flows because it won't back off on the drops CUBIC induces, and multiple BBR flows can build a standing queue (~1.5× BDP). If your fleet is mixed CUBIC/BBR or you share links with third parties, prefer BBRv2/v3 (adds loss + ECN response). The honest answer is "measure on your actual paths" — BBR's win is path-dependent.

**Q4. Is 0-RTT safe to enable globally?**
No. 0-RTT early data has no TLS-layer replay protection and isn't forward-secret. An attacker can capture and replay the early-data flight. Enable it only for **idempotent, non-state-changing** requests (GETs guarded by app-level idempotency), with server-side single-use-ticket tracking or a bounded replay window for defense in depth. Never allow 0-RTT to carry a mutation. This is a judgment question — they want to hear you refuse the easy "yes."

**Q5. You moved HTTP/1.1 → HTTP/2 and tail latency on flaky mobile got worse. Why?**
TCP head-of-line blocking. HTTP/2 multiplexes all streams over one TCP byte-stream; a single lost packet stalls in-order delivery for *every* stream until retransmission (~1 RTT). HTTP/1.1's 6 parallel connections isolate loss to one connection. On a 2%+ loss link, the single-connection design loses. The fix is QUIC (HTTP/3): per-stream sequencing means a loss stalls only the affected stream.

**Q6. How does QUIC keep a download alive when a phone switches Wi-Fi → cellular?**
Connections are keyed by **Connection ID**, not the 4-tuple. The new network gives a new IP/port, but the CID is unchanged, so the endpoint resumes without a new handshake (after a PATH_CHALLENGE/RESPONSE path validation to prevent spoofed-address amplification). TCP can't do this — its connection *is* the 4-tuple, so the change is a reset. Bonus: CIDs are rotated to prevent passive linkability across the migration.

**Q7. Derive why ~150 virtual nodes per server, and what bounded-load adds.**
Load std-dev scales ~1/√V. One token/node gives ~±35% imbalance; ~150 vnodes brings it under ~±10% by spreading each node's ownership into many small arcs (so a node's removal disperses its keys across many survivors, not one neighbor). But vnodes alone give no *hard* cap. Consistent hashing with bounded loads (Google) walks the ring and skips any node already at `⌈(1+ε)·avg⌉`, guaranteeing no node exceeds (1+ε)·average. ε≈0.25 trades a hard 25% ceiling against extra key displacement (cache misses). Name the alternative: rendezvous/HRW hashing for small N (no ring, perfectly minimal movement, O(N) lookup).

**Q8. Why sample exactly 2 backends for load balancing, not the global least-loaded?**
Global least-loaded with stale/delayed load info causes **herding** — every dispatcher targets the same momentary minimum and overwhelms it (oscillation). Power-of-two-choices samples 2 at random and picks the lighter; max load drops from `Θ(log n / log log n)` to `Θ(log log n)` — exponential tail improvement — and the randomized sampling de-correlates dispatchers so no herd forms. Going to d=3+ only buys a constant `1/d` factor, so d=2 is the sweet spot. It also needs no global counter.

**Q9. A popular cached object expires and origin load spikes 500×. Architecture fix?**
Cache stampede / thundering herd: E edges all miss simultaneously → ~E origin requests. Two defenses, name both: (1) **request coalescing / single-flight** within each node — concurrent misses for a key collapse into one upstream fetch. (2) **Tiered/shield caching** — edges miss to a mid-tier shield that aggregates to ~1 origin request. Plus `stale-while-revalidate` so clients get stale content instantly while one background fetch refreshes. Together: origin sees ~1 request instead of E.

**Q10. Why is anycast great for DNS but risky for long-lived TCP, and how slow is failover?**
Anycast advertises one prefix from many sites; BGP picks the nearest. For single-packet UDP DNS, perfect. For long-lived TCP, a mid-connection route change can deliver packets to a *different* instance with no TCB → RST. Failover isn't instant either: BGP convergence is bounded by the ~30s MRAI timer plus path-exploration, so global re-convergence is seconds to minutes with transient blackholes. CDNs therefore use anycast to *steer the initial connection* to an edge, then terminate TCP/TLS there and use stateful intra-PoP load balancing; QUIC's connection migration also mitigates the instance-change problem.

---

## Memorize-Cold Internals Cheat Sheet

- **Handshakes:** TCP 3-way = 1 RTT; teardown 4-way; TLS 1.3 = 1 RTT full / 0 RTT resume; cold HTTPS ≈ 2 RTT.
- **TIME_WAIT:** 60s on Linux (2×MSL), held by the **active closer**, pins an ephemeral port → ~470 conn/s/dest ceiling. Fix with pooling, then `tcp_tw_reuse`. Never `tcp_tw_recycle`.
- **cwnd:** IW=10 MSS (~14.6 KB). Slow start doubles/RTT. Fill pipe in ~log₂(N) RTTs. CUBIC = loss-based cubic-in-time, RTT-fair, bufferbloat. BBR = model-based (BtlBw × RTprop = BDP), paces, drains buffers, can be unfair to CUBIC (fixed in v2/v3).
- **Windows:** unscaled rwnd = 64 KB → 5.2 Mbps @ 100 ms. Window scaling (RFC 7323) → ~1 GB. **BDP = bandwidth × RTT** sizes buffers (1 Gbps×100 ms = 12.5 MB).
- **Nagle + delayed ACK** → ~40 ms stalls on small request/response writes. Set `TCP_NODELAY`; one write per message.
- **HTTP/2:** HPACK (static 61-entry table + synced dynamic table + Huffman); multiplexing fixes L7 HoL but **TCP HoL** remains; RFC 7540 priority tree deprecated → Extensible Priorities.
- **QUIC:** over UDP, 1-RTT/0-RTT, **per-stream** sequencing kills HoL, **Connection IDs** enable migration, 3× anti-amplification cap, ~2× CPU.
- **0-RTT risk:** replayable + not forward-secret → idempotent reads only.
- **Consistent hashing:** K/N keys move on change; ~150 vnodes → ±10% (std-dev ~1/√V); **bounded loads** cap at (1+ε)·avg (ε≈0.25); rendezvous/HRW for small N.
- **Power-of-2-choices:** sample 2, pick lighter → max load `log log n` vs `log n / log log n`; d=2 is the sweet spot; de-correlates dispatchers (no herd).
- **Anycast/BGP:** nearest-by-BGP; convergence bounded by ~30s MRAI + path hunting; great for UDP, risky for stateful TCP.
- **CDN:** normalize cache key (sort/strip query params, strip cookies/tracking, `Vary` on encoding not UA); **shield/tiered** + **request coalescing** turn E origin requests into ~1; `stale-while-revalidate` / `stale-if-error`; versioned URLs instead of purges.
