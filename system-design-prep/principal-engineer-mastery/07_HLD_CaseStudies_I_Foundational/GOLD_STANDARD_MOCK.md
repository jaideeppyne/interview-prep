# Gold-Standard Mock Interview — Design a Distributed Rate Limiter

> **Level:** FAANG Principal / Staff (L6/L7) System Design
> **Verdict modeled:** STRONG HIRE
> **Format:** Realistic transcript. **Interviewer** drives prompts and probes; **Candidate** responds in the first person as the ideal performer — structured, opinionated, trade-off-driven.

---

**Interviewer:** Let's do a system design. I'd like you to design a distributed rate limiter. Take it wherever you want.

**Candidate:** Great problem — it's deceptively deep. Before I draw anything, let me scope it with you, because "rate limiter" means very different systems depending on where it sits and what it protects. I'll ask a handful of clarifying questions, state assumptions, size it, then commit to an algorithm and architecture. I'll call out trade-offs as I go and come back to harden the failure modes — that's where these designs usually live or die.

Let me start with the requirements.

**Interviewer:** Go ahead.

**Candidate:** Functional questions first:

1. **What are we protecting?** Is this an edge/API-gateway limiter guarding a public API, or a service-to-service limiter inside the mesh? That changes the deployment topology.
2. **What's the limiting dimension?** Per user ID, per IP, per API key, per (API-key, route) tuple? Often it's several of these simultaneously, with different limits.
3. **What's the rule model?** Fixed global limits, or per-tier limits (free vs. enterprise), and can they change at runtime without a redeploy?
4. **What's the desired behavior on limit breach?** Reject with HTTP 429, or throttle/queue? I'll assume reject — queuing a rejected request is usually an anti-pattern at the edge.

Non-functional:

5. **Accuracy vs. latency.** Do we need exact counting, or is "approximately correct, occasionally allows a few extra" acceptable? This is the single biggest lever in the whole design.
6. **Latency budget.** What can the limiter add per request? I'll target sub-millisecond p99 added latency.
7. **Scale.** Total QPS and the cardinality of distinct keys — that drives the memory and the data store choice.

**Interviewer:** Good list. Let's say: it's an **edge/API-gateway** limiter for a large public API. Limit dimension is primarily **per API key**, but assume we may also limit **per IP** for unauthenticated traffic. Rules are **per-tier and runtime-configurable**. On breach, **reject with 429**. Latency budget is tight — single-digit milliseconds end to end, and the limiter should be a tiny fraction of that. Accuracy: we want it **tight but not perfectly exact** — a small overshoot is tolerable, a large one is not.

**Candidate:** Perfect, that's a clean scope. Let me lock in assumptions and write them down:

- **Placement:** Logic lives in the API gateway / edge proxy layer (think Envoy/NGINX fleet), backed by a shared datastore. The gateway is horizontally scaled across many nodes and multiple regions.
- **Key:** Primary key is the API key; secondary is client IP for anonymous traffic. The "rate limit key" is a composite: `{dimension}:{identifier}:{window}` — e.g. `apikey:AK123:rl`.
- **Rules:** A small rules service supplies `(limit, window)` per tier. Free = 100 req/min, Pro = 1,000 req/min, Enterprise = 10,000 req/min, plus a per-second burst ceiling. Rules are cached at the edge and refreshed every few seconds.
- **Behavior:** Over limit → `429 Too Many Requests` with `Retry-After` and rate-limit headers. Under limit → forward upstream.
- **Accuracy:** Tolerate small, bounded overshoot in exchange for low latency and availability. No hard financial correctness requirement (this isn't billing).

Anyone over the limit gets a `429`; the contract is "approximately the configured rate, never wildly more."

**Interviewer:** Agreed. Before architecture, give me the back-of-the-envelope.

**Candidate:** Let me size three things: **QPS**, **key cardinality**, and **memory**, because they decide whether a single Redis shard suffices or we need a fleet.

**Throughput (QPS):**
- Assume the API serves **1M monthly active API keys**, and peak traffic of **1,000,000 requests/second** globally at the edge.
- Every request hits the limiter exactly once → **1M limiter operations/sec**. That's the number that matters.

**Key cardinality:**
- Active keys in any given minute: say **2M** (API keys + distinct IPs). Each maps to a small number of counter entries (one per window we track — per-second and per-minute, so ~2 counters/key).
- → roughly **4M live counter keys** at peak.

**Memory:**
- A token-bucket entry is tiny: a key string (~40 bytes) + value (tokens as a float + last-refill timestamp, ~16 bytes) + Redis overhead (~50–60 bytes per key). Call it **~120 bytes/entry**.
- 4M entries × 120 bytes ≈ **~480 MB**. Comfortably fits in RAM on a single modern Redis node, with room to spare.

**Throughput per node:**
- A single Redis instance does ~100k–200k ops/sec for simple atomic ops. **1M ops/sec ÷ ~150k = ~7 shards** to handle peak, plus headroom and replicas → call it **~10–16 shards** for safety and regional locality.

So the honest conclusion: memory is a non-issue; **throughput is the constraint**, which means I need to shard Redis (or push work to the edge) — and I'll exploit both. Let me design the algorithm first, because it determines what each op actually does.

**Interviewer:** Yes — walk me through the algorithm choice. Why one over the others?

**Candidate:** There are four canonical algorithms. Let me eliminate the weak ones quickly and justify the winner.

**1. Fixed window counter.** Increment a counter keyed by `{key}:{minute}`; reset each window. Dead simple, cheap, one INCR. **Fatal flaw: boundary burst.** A client can send the full limit at the end of one window and the full limit at the start of the next — so with a 100/min limit they push **200 requests in a ~1-second span** straddling the boundary. For an abuse-prevention limiter, that's exactly the case you care about. I reject it as the primary mechanism.

**2. Sliding window log.** Store a timestamp per request in a sorted set; count entries in the trailing window. Perfectly accurate, but memory is **O(limit) per key** and every request does a range-trim — expensive at 1M QPS. Too costly. Reject.

**3. Sliding window counter.** Approximate the sliding window by weighting the current and previous fixed-window counts by overlap: `count ≈ curr + prev × (overlap fraction)`. Two counters per key, O(1), and it **kills the boundary-burst problem** to within a small approximation error. Excellent for pure request-counting.

**4. Token bucket.** A bucket of capacity `C` refills at rate `r` tokens/sec; each request consumes one token; empty bucket → reject. State is just **two numbers per key** — token count and last-refill timestamp — refilled lazily on read. O(1), tiny memory, and it natively models **both** a sustained rate (`r`) **and** a burst allowance (`C`).

**My choice: token bucket as the primary mechanism**, because the scope explicitly wants a sustained per-minute rate plus a controlled per-second burst — token bucket expresses both with one elegant structure, and lazy refill means no background timers. Where a customer contractually needs "no boundary burst on the per-minute number," I'd layer a sliding-window-counter check on top. I'll lead with token bucket and mention the hybrid.

**Interviewer:** Good. Draw me the architecture.

**Candidate:** Here's the topology.

```
                         Clients (API key / IP)
                                  |
                                  v
        +----------------------------------------------------+
        |                  Edge / API Gateway                |
        |         (Envoy/NGINX fleet, N nodes, multi-region) |
        |                                                    |
        |   +--------------------------------------------+   |
        |   | Per-node:                                  |   |
        |   |  - Rules cache (tier -> limit, window)     |   |
        |   |  - LOCAL token bucket (L1, lock-free)      |   |
        |   |  - Async reconciler -> Redis               |   |
        |   +--------------------------------------------+   |
        +----------------------------------------------------+
            |            |                       ^   |
   allow -> upstream     | (on local miss /      |   | async reconcile
   deny  -> 429          |  shared decision)     |   | (batched deltas)
                         v                       |   v
              +-------------------------------------------------+
              |         Redis Cluster (sharded by key)          |
              |   shard0  shard1  ...  shardK   (+ replicas)    |
              |   Atomic refill-check-consume via Lua script    |
              +-------------------------------------------------+
                         ^
                         |
              +---------------------+      +----------------------+
              |   Rules Service     |----->|  Config store (DDB)  |
              | (tiers, overrides)  |      |  + pub/sub for push  |
              +---------------------+      +----------------------+
```

The request path: gateway extracts the key, looks up the rule from its local rules cache, evaluates the bucket, and either forwards upstream or returns `429`. The interesting questions are (a) how the bucket evaluation stays correct across the fleet, and (b) what happens when Redis is unavailable. Let me do the core decrement logic first, then the distributed-correctness story.

**Interviewer:** Do the core logic. How do you avoid race conditions across all those gateway nodes hitting the same counter?

**Candidate:** This is the crux. If 50 gateway nodes do read-modify-write on the same key independently, you get a classic lost-update race — every node reads "5 tokens left," all allow, you've massively overshot. The decision **must be atomic at a single point of serialization**, which is Redis. I make the entire **refill → check → consume** sequence one atomic Lua script, executed server-side on the shard that owns the key.

Lua matters because Redis runs the script atomically — no other command interleaves — so the read of current tokens, the time-based refill, the comparison, and the decrement are indivisible. That eliminates the race without round-trip locking (no GET-then-SET, no WATCH/MULTI retry loops).

Here's the script, conceptually:

```lua
-- KEYS[1] = bucket key
-- ARGV[1] = capacity (max tokens / burst)
-- ARGV[2] = refill_rate (tokens per second)
-- ARGV[3] = now (ms, from a single clock source)
-- ARGV[4] = requested tokens (usually 1)
-- ARGV[5] = ttl_ms (idle expiry)

local data       = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens     = tonumber(data[1])
local last_ts    = tonumber(data[2])
local capacity   = tonumber(ARGV[1])
local rate       = tonumber(ARGV[2])
local now        = tonumber(ARGV[3])
local requested  = tonumber(ARGV[4])
local ttl        = tonumber(ARGV[5])

if tokens == nil then          -- first time we see this key
  tokens  = capacity
  last_ts = now
end

-- lazy refill: add tokens accrued since last touch, cap at capacity
local elapsed = math.max(0, now - last_ts) / 1000.0
tokens = math.min(capacity, tokens + elapsed * rate)

local allowed = 0
if tokens >= requested then
  tokens  = tokens - requested
  allowed = 1
end

redis.call('HMSET', KEYS[1], 'tokens', tokens, 'ts', now)
redis.call('PEXPIRE', KEYS[1], ttl)   -- evict idle keys, bound memory

-- return decision + tokens left + ms until one token is available
local retry_after_ms = 0
if allowed == 0 then
  retry_after_ms = math.ceil((requested - tokens) / rate * 1000)
end
return { allowed, tokens, retry_after_ms }
```

Three design points I'd highlight:

- **Lazy refill, no timers.** I never run a background process to add tokens. I compute accrued tokens from elapsed time on each access. That's O(1), stateless between calls, and scales to billions of keys.
- **Time source.** I pass `now` from the caller using a single, consistent clock notion, or use Redis's `TIME` inside the script to avoid trusting skewed gateway clocks. For a single key, all decisions serialize on one shard, so as long as that shard's clock is monotonic, refill math is consistent.
- **TTL for memory hygiene.** `PEXPIRE` on every touch means idle keys evict themselves. That's what keeps my 480 MB estimate real instead of unbounded growth — I never store keys for inactive clients.

The gateway turns the script result into the response: `allowed=1` → forward and emit `X-RateLimit-*` headers; `allowed=0` → `429` with `Retry-After`.

**Interviewer:** Let's go deep. **Probe 1:** With a sharded Redis and 100 gateway servers, how is the count actually accurate? Convince me there's no double-counting and no drift.

**Candidate:** Two separate concerns: **correctness of a single key**, and **scaling without losing that correctness**.

**Single-key correctness:** Every counter key lives on exactly **one shard**, chosen by consistent hashing of the key. All requests for `apikey:AK123` — from any of the 100 gateways — route to that same shard and execute the same Lua script, which Redis runs atomically and serially. So for one API key there is a single serialization point and no interleaving. There is no double-count, because increment and check are one indivisible operation. Sharding doesn't break this: I shard *across* keys, never split one key's state across shards. Different keys are independent, so spreading them over 16 shards gives me 16× throughput with zero correctness cost.

**The scaling tension:** If I send *every* request to Redis, I've made Redis a synchronous dependency on the hot path — 1M round trips/sec and a Redis blip stalls the edge. That's the real accuracy-vs-latency-vs-availability trade-off. My answer is a **two-tier (local + global) design with reconciliation**, which I'll detail in a moment, and the honest admission is: **the moment you add a local tier, "perfectly accurate across 100 servers" is no longer the goal — "tightly bounded overshoot" is.** Given the scope said small overshoot is fine, that's the right trade. If the requirement were exact, I'd keep every decrement synchronous on Redis and accept the latency and the availability coupling. Engineering is choosing; here I choose bounded-approximate.

**Interviewer:** Then make good on that. **Probe 2:** Describe the local-bucket + reconciliation scheme, and tell me precisely how much overshoot it can produce.

**Candidate:** The idea: don't ask Redis for permission on every single request — **lease capacity in bulk** and spend it locally.

**Local token reservation (a.k.a. distributed bucket / "take a slice"):**

1. Each gateway node keeps a **local sub-bucket** for hot keys. Instead of decrementing Redis one token at a time, a node **atomically reserves a batch** — say 10 tokens — from the global bucket in Redis via the same Lua script (`requested = 10`).
2. The node serves the next 10 requests for that key **purely locally**, lock-free, **zero Redis round trips** — sub-microsecond.
3. When its local lease runs low, it reserves another batch. If the global bucket is empty, the reservation returns fewer tokens (or zero) and the node starts rejecting.
4. Unused local tokens are **returned/reconciled** asynchronously on a short timer so they aren't stranded, and idle leases expire.

**Why this is the sweet spot:** common case is a local arithmetic op — that's how I hit sub-millisecond p99 added latency and survive Redis hiccups for the duration of held leases. Redis traffic drops by the batch factor: with batch=10, **1M req/sec → ~100k Redis ops/sec**, which collapses my shard count and cost.

**The overshoot, quantified — this is the part to be precise about:** The worst case is when many nodes hold partially-unused leases right as the window resets, or when leases let nodes momentarily exceed the global rate. Bounded overshoot ≈ **(batch_size − 1) × number_of_active_nodes_for_that_key**, in the limit. So it's a direct, tunable knob:
- **Larger batch** → fewer Redis ops, lower latency, **looser** accuracy.
- **Smaller batch** (down to 1) → exact behavior, more Redis load.
- I'd set batch **proportional to the limit**: for a 10,000/min enterprise key the overshoot of a handful of tokens is noise; for a 5/min key I'd use batch=1 and go straight to Redis, since precision matters more than the saved round trip there.

So I tune per-rule: high-volume keys get big local leases (cheap, slightly approximate); low-volume keys get synchronous Redis (precise). That adaptivity is what makes the system both fast and defensible.

**Interviewer:** **Probe 3 / Pushback:** That's a lot of machinery. A reviewer could say you're over-engineering — why not just do one Redis INCR per request and call it a day?

**Candidate:** Fair challenge, and I want to be disciplined about not gold-plating. Let me defend the line I actually drew.

If we were at **10k QPS**, I'd agree completely — one atomic Redis call per request, fixed or sliding-window counter, done. No local tier, no reconciliation. The simplest thing that works is the right thing, and I'd push back on *myself* adding leasing there.

The local tier earns its complexity at **1M QPS** specifically because of two forces the simple design can't satisfy simultaneously:
1. **Latency budget.** A synchronous Redis hop is ~0.2–1 ms of network + queueing on the hot path of *every* request, plus tail-latency exposure when a shard is busy. The local path removes that for the common case.
2. **Availability coupling.** "One INCR per request" makes Redis a hard synchronous dependency for 100% of edge traffic. A Redis incident becomes a total-edge incident. The lease model degrades gracefully instead.

So my position is: **start simple, and only introduce the local tier when scale forces it — which the stated 1M QPS does.** I'd ship the simple Redis-counter version first, measure, and add leasing for the hot keys that actually need it. I wouldn't build the leasing tier speculatively. That staged answer is the principal-level move: justify complexity with a number, not a reflex.

**Interviewer:** Good defense. Now the one everyone asks — **Redis is down. Now what?**

**Candidate:** I treat this as a first-class design decision, not an afterthought, and the key question is **fail-open vs. fail-closed**, decided by what the limiter protects.

**The trade-off:**
- **Fail-open** (allow traffic when the limiter can't decide): protects **availability** of the API, risks letting abuse/overload through. Correct default for a *public API gateway*, because the limiter exists to shed *excess*, and turning a Redis outage into a full API outage is a far worse customer outcome than briefly under-enforcing limits.
- **Fail-closed** (deny when undecided): protects the **backend** at the cost of availability. Correct when the limiter guards something that will fall over or cost money under unbounded load — e.g., an expensive downstream or a hard quota with financial/legal meaning.

**My layered answer, so I'm not making a binary bet:**

1. **Local lease survives short outages.** With the two-tier design, held leases keep enforcing *something* for seconds even while Redis is unreachable. So a brief blip isn't even a decision point — the edge keeps approximately enforcing from local state.
2. **Redis HA reduces the frequency.** Redis Cluster with replicas + automatic failover, per shard. A single-node failure is a sub-second failover, not an outage. I'd also keep cross-region locality so one region's Redis trouble doesn't span the fleet.
3. **Explicit degraded mode on sustained failure.** If a shard is truly unreachable past the lease horizon, the gateway flips that key class to a **conservative local-only limiter** — each node enforces a fraction of the global limit from purely local state (e.g., `global_limit / expected_node_count`). This is approximate and may under- or over-count, but it never opens the floodgates and never hard-fails the API. I prefer this over naive fail-open.
4. **Default = fail-open with a static local cap, and it's configurable per rule.** Security-sensitive or expensive routes can be tagged fail-closed. So the platform encodes the decision per-rule rather than globally — that's the principal-level nuance: *the right failure mode depends on the resource, so make it policy, not a hardcode.*
5. **Observability + circuit breaker.** A circuit breaker around Redis stops hammering a dead shard (avoiding a thundering-herd reconnect storm) and drives the degraded-mode switch, with alerts firing immediately.

So: short outage → leases + HA failover, invisible. Long outage → degraded local-only limiting, fail-open by default, fail-closed where policy demands. Never "Redis down = edge down."

**Interviewer:** **Probe 4 — boundary burst.** You mentioned it earlier. Spell out the failure concretely and confirm your design doesn't have it.

**Candidate:** Concretely: with a **fixed-window** counter and a 100/min limit, the counter resets at each minute boundary. A client sends 100 requests at `12:00:59.9` (allowed — fresh window almost spent) and another 100 at `12:01:00.1` (allowed — counter just reset). Net: **200 requests in ~200 ms**, double the intended rate, in a tiny burst — precisely the abuse pattern the limiter should stop. The fixed window can't see across its own reset.

**My token-bucket design does not have this**, because it has no window boundary at all. Refill is **continuous and lazy** — tokens accrue at `rate` per second of real elapsed time. After the bucket is emptied by the first 100 requests, it refills at, say, ~1.67 tokens/sec; 200 ms later only ~0.3 tokens have accrued. There's no instant where capacity snaps back to full. The only burst the bucket *ever* permits is its capacity `C`, which is the burst allowance I deliberately configured — it's a feature, not a leak, and it's hard-capped at `C`, never `2×`.

And where a customer needs the *per-minute* number itself to be boundary-safe, the **sliding-window-counter** layer handles it: weighting the previous window's count by the overlap fraction smears the boundary so the effective count over any trailing 60 s never exceeds the limit by more than the small linear-approximation error. Either way, no `2×` cliff.

**Interviewer:** **Pushback 2:** You keep two counters / token state per key and PEXPIRE on every call. At 1M QPS isn't that write amplification going to wreck your Redis? Sounds like you're trading a read problem for a write problem.

**Candidate:** Legitimate concern — let me address it head-on rather than wave it away, and adjust where you're right.

First, the local-lease tier is exactly what defuses this: it's *why* Redis sees ~100k ops/sec, not 1M. So the write rate Redis actually faces is already an order of magnitude lower than the naive design. The PEXPIRE is one extra command inside the same atomic script — it's cheap relative to the HMSET it accompanies and doesn't add a round trip.

Where you're right and I'll adjust: I shouldn't reset the TTL on *every* single touch for hot keys — that's needless churn. Refinement: **only re-arm the TTL when it's within some threshold of expiry**, or set a comfortably long TTL and let activity keep the key warm. For genuinely hot keys, the local lease means Redis isn't touched per request anyway, so their TTL refresh frequency is naturally throttled to the lease cadence (~every batch), not per request.

Second, durability: rate-limit state is **soft state**. I don't need AOF fsync-per-write or strong persistence — losing a few counters on a crash just means a few clients briefly get a fresh bucket, which is harmless. So I run Redis with relaxed persistence, which removes most of the write-path cost you're worried about. I'd disable or loosen AOF for the rate-limit cluster specifically. That's the kind of requirement-driven relaxation that turns a scary write rate into a non-issue.

So: lease batching cuts volume 10×, TTL re-arm is conditional, persistence is relaxed because the data is disposable. The write path is fine, and I have the dials to prove it under load test.

**Interviewer:** Tell me about the client contract — what does a caller actually see?

**Candidate:** I expose a clear, standards-aligned contract so well-behaved clients can self-throttle and we reduce wasted traffic:

**On every response (allowed or not):**
- `X-RateLimit-Limit: 1000` — the ceiling for this window/tier.
- `X-RateLimit-Remaining: 873` — tokens left (from the Lua return value).
- `X-RateLimit-Reset: 1718000000` — when capacity is fully replenished (epoch seconds).

**On rejection:**
- Status **`429 Too Many Requests`**.
- `Retry-After: 2` — seconds until at least one token is available, computed directly from `(deficit / rate)` in the script. This is the single most valuable header — it converts client retries from blind hammering into a back-off, which protects us.
- A small JSON body with a stable error code and a docs link.

Good clients honoring `Retry-After` directly reduce the load that the limiter would otherwise have to reject — the contract is part of the load-shedding strategy, not just cosmetics. I'd also make sure these headers are emitted even in degraded/fail-open mode so behavior is observable.

**Interviewer:** Anything on multi-region or runtime rule changes that you want to land?

**Candidate:** Briefly, two points, because they're real at this scale:

**Runtime rules:** Limits live in a config store (e.g., DynamoDB) behind a **Rules Service**. Edges cache rules locally and refresh every few seconds, or get a pub/sub push on change. So flipping a customer from Free to Enterprise, or dropping an emergency block on an abusive key, propagates in seconds **without a deploy**. The bucket parameters (`capacity`, `rate`) are just inputs to the same Lua script — no code change to adjust a limit.

**Multi-region:** The honest trade-off is global-exact vs. fast-local. **Cross-region synchronous counting would add tens of milliseconds and couple regions** — unacceptable for the latency budget. So I run **per-region Redis** and enforce limits **regionally**, accepting that a globally-limited key could in theory get up to `N_regions ×` its limit if traffic spreads across all regions. For most APIs that's fine because traffic is geographically sticky. If a customer needs a true global cap, I'd either pin their key to a home region or run an **async cross-region reconciliation** that nudges regional sub-limits toward the global budget — eventually consistent, not synchronous. I'd make that an explicit, opt-in mode rather than the default, because it costs latency and complexity that most keys don't need.

**Interviewer:** Let's close. Give me the recap and the trade-offs you most want me to remember.

**Candidate:** Here's the through-line and the three decisions I'd defend hardest.

**The design in one breath:** Edge/gateway limiter, **token bucket** per key for native rate+burst with lazy refill, evaluated by an **atomic Redis Lua script** so the refill-check-consume is race-free, **sharded by key** for throughput, with a **local-lease + async-reconcile** tier that turns 1M req/sec into ~100k Redis ops/sec at sub-millisecond local latency, **429 + Retry-After + RateLimit headers** as the client contract, and **fail-open-by-default-but-policy-configurable** behavior when Redis degrades.

**The three trade-offs I made consciously:**

1. **Token bucket over fixed/sliding-window:** native sustained-rate + burst in O(1) state, and **no boundary-burst cliff** because refill is continuous. I'd layer sliding-window-counter only where a strict per-minute number is contractually required.

2. **Local lease vs. per-request Redis = accuracy traded for latency + availability:** the lease batch is a **single tunable knob** — batch=1 is exact and Redis-heavy; large batch is fast, cheap, and approximate with overshoot bounded by `(batch−1) × nodes`. I tune it per rule: big leases for high-volume keys, synchronous Redis for low-limit keys where precision matters. And I'd ship the simple synchronous version first and add leasing only when scale demands it — not speculatively.

3. **Fail-open vs. fail-closed is a per-rule policy, not a global constant:** public API → fail-open with a static local cap (don't turn a Redis incident into an edge outage); expensive/quota'd resources → fail-closed. Leases + Redis HA make the common failure invisible; sustained failure drops to conservative local-only enforcement.

The meta-point I'd want to leave you with: at this scale the limiter is fundamentally an exercise in **choosing where on the accuracy / latency / availability triangle each rule should sit**, and building the knobs — lease size, sync-vs-local, fail mode, region scope — so different customers and routes can sit in different places without forking the system. That adaptivity, plus the staged "simple-first, complexity-on-evidence" rollout, is what I'd build.

**Interviewer:** That's a strong, complete answer. Thanks.

**Candidate:** Thank you — I enjoyed it. If we had more time, the two threads I'd extend are the **async cross-region reconciliation** algorithm and a **load-test plan** to empirically pin the batch-size vs. overshoot curve per tier before committing the defaults.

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
