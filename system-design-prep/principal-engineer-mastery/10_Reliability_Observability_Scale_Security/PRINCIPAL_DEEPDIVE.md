# Reliability, Observability, Scale & Security — Principal/Staff Deep Dive (L6/L7)

> One level above standard. Assumes you already know what a circuit breaker, SLO, and read replica are. This is about *numbers, failure topology, and the decisions interviewers actually probe at the Principal bar.*

---

## The 60-Second Whiteboard Script

Weave this in *unprompted* the moment your happy-path boxes are drawn. Do not wait to be asked "what about failures?" — owning it is the L6/L7 signal.

> "Before I optimize the happy path, let me draw the **failure domains**. Every box I just drew is a dependency that *will* fail — the question is blast radius and recovery, not if.
>
> **Redundancy/blast-radius:** I'm running N+2 per AZ, 3 AZs, so I survive a full-AZ loss with no capacity loss after rebalancing. I'll shuffle-shard the stateful tier so one poisoned tenant takes down ~1/C of customers, not all of them.
>
> **Resilience:** Every cross-service hop gets a *budgeted* timeout (p99-derived, not a default 30s), a circuit breaker, a bulkhead (bounded connection pool per dependency), and retries that are bounded + jittered + budgeted (retry budget ≤ 10% of base traffic). Anything non-essential degrades gracefully behind a feature flag.
>
> **Operability:** Four golden signals on every service, RED on every endpoint, exemplar-linked traces so a latency spike is one click to the slow hop. SLOs drive **multi-window burn-rate alerts**, not static thresholds — page on fast burn, ticket on slow burn.
>
> **Scale:** Autoscale on the *leading* signal (queue depth / concurrency), not lagging CPU, because scale-up has a 2–5 min cold-start tail; I keep a warm pool and shed load at the edge before I fall over.
>
> **DR:** This tier is active-active multi-region with an RTO of minutes and an RPO I'll defend explicitly — async replication means RPO > 0, and I'll tell you exactly which data I'm willing to lose.
>
> **Security:** mTLS everywhere (zero-trust, no soft interior), short-lived identities, secrets in KMS with per-service least-privilege so a single compromised pod can't read the whole vault."

The meta-move: you state the **invariant you're protecting** (capacity-after-AZ-loss, blast-radius fraction, RPO budget) as a number, then show the mechanism. L5s list patterns; L7s defend invariants with math.

---

## Killer Follow-Up Questions & Model Answers

**1. "Service B is slow. Walk me through stopping it from taking down A — and the whole fleet."**
Layered, in order of activation: (1) **Budgeted timeout** on A→B set from B's healthy p99 (e.g. 200ms), *not* a 30s default — a default timeout is how one slow dependency exhausts every thread in A. (2) **Bulkhead**: B gets its own bounded connection/thread pool, so B saturating can't starve A's calls to C. (3) **Circuit breaker**: trips on error+timeout rate, fails fast, stops piling work onto a dying B. (4) **Bounded retries with jitter + a retry budget** (retries capped at ~10% of base req rate). (5) **Fallback**: cached/stale value, default, or degraded response. The ordering matters: timeout bounds the wait, bulkhead bounds the contagion, breaker bounds the load you add, fallback preserves UX.

**2. "Do the retry-storm math. Why are naive retries catastrophic?"**
Total load multiplier with `r` retries on a backend at success probability `p`: each client sends up to `1+r` attempts. If the backend is at 80% capacity and starts erroring, clients retry → offered load ≈ `base × (1+r)`. With `r=3`, a partial brownout becomes `4×` offered load → guaranteed full collapse, and the system **can't recover even after the root cause clears** (metastable failure) because the retry load is now self-sustaining. Fixes: (a) **retry budget** — drop retries when retry:original ratio exceeds 10%; (b) **exponential backoff with full jitter**: `sleep = random(0, base·2^attempt)` — without jitter, all clients retry in synchronized waves; (c) **circuit breakers** so clients stop retrying a dead backend; (d) retry only idempotent ops, only on *retriable* errors (never on 4xx).

**3. "Circuit breaker states — and what exactly does half-open do?"**
**Closed**: requests flow, failures counted over a rolling window. **Open**: threshold exceeded (e.g. >50% errors over 10s with ≥20 requests min-volume to avoid tripping on noise) → reject immediately for a cool-down (e.g. 5–30s), no load on the backend. **Half-open**: after cool-down, allow a *small probe set* (e.g. 1–5 requests). All succeed → close. Any fail → re-open and reset the timer. Half-open is the controlled recovery valve — it prevents the thundering-herd re-open where the full fleet slams a just-recovered backend simultaneously. Per-host breakers + outlier ejection handle the "one bad replica" case the aggregate breaker misses.

**4. "Define graceful degradation concretely for a product surface."**
Classify every dependency as **essential** (no it, return error) vs **droppable** (degrade silently). E.g. for a product page: catalog/price = essential; personalized recommendations, "customers also bought," review summaries, inventory-precise count = droppable. Under stress: serve recs from cache → serve generic recs → drop the rec module entirely, page still renders and converts. Implement as feature flags + per-feature circuit breakers so you can shed *features* not *users*. The L7 framing: degradation is a **product decision encoded in the architecture**, pre-negotiated with PM, not an incident-time scramble.

**5. "Load shedding at the edge under overload — how?"**
Shed at the *cheapest* point (edge/LB/gateway) *before* expensive work. Mechanism: when a server's concurrency or queue depth exceeds a watermark, reject new low-priority work fast with 429 + `Retry-After`. **Prioritize**: tag requests by criticality (checkout > browse > prefetch; paying tier > free). Shed bottom-up. Use **adaptive concurrency limits** (Netflix's gradient / TCP-Vegas-style) that auto-discover the server's safe concurrency from latency gradients rather than a hand-tuned constant. Critically, shedding must be cheaper than serving — reject before auth/DB, and **never let the shed path itself allocate** unboundedly. The goal: at 2× capacity you serve 100% of the top 50% of traffic, not 50% of everything (which is 100% failure for everyone).

**6. "Shuffle sharding — and give me the blast-radius math."**
Standard sharding of N nodes into shards of size `k`: a customer is on one shard; a poison-pill request kills `1/(N/k)` of customers. **Shuffle sharding** assigns each customer a *random combination* of `k` nodes from `N`. Number of distinct virtual shards = C(N,k). With N=8, k=2 → C(8,2)=28 combinations. Two customers fully overlap with probability `1/28`. If you take down a customer's 2 nodes, the fraction of *other* customers who share *both* nodes (and thus also fully fail) is tiny; most share at most one node and degrade rather than fail (assuming the request can be served by either). With N=100, k=5 → C(100,5) ≈ 75M virtual shards → near-perfect isolation. This is how AWS limits one abusive tenant from taking down a region. Pair with request-level retries across the assigned nodes.

**7. "Cell-based architecture — what is it and when?"**
Partition the *entire stack* (compute + data + LB) into independent **cells**, each serving a subset of customers/partitions, with a thin routing layer above. A cell is a complete, isolated copy with a bounded max size (you decide e.g. 10% of traffic). Blast radius of any bug, bad deploy, or poison pill = one cell = bounded fraction. Deploy cell-by-cell (cell as the canary unit). The router is the only shared component — keep it dumb and bulletproof (ideally static/cached mapping, no per-request DB lookup). Use when: a single shared control plane is your correlated-failure risk and you've outgrown blast-radius tolerance. Trade-off: operational multiplication (N cells to observe/patch) and cross-cell operations become hard.

**8. "Four golden signals, and how do they drive alerting?"**
Latency (distinguish success vs error latency), Traffic, Errors, Saturation. The L7 part is **what you alert on**: not static thresholds, but **SLO burn rate**. If your SLO is 99.9% (43.2 min error budget / 30d), a **multi-window multi-burn-rate** policy: page on **fast burn** = 14.4× burn over 1h (consumes 2% of budget/hr → budget gone in ~2 days) confirmed by a 5-min window; ticket on **slow burn** = 3× over 6h. Two windows (long + short) prevent both alert flapping and slow-leak blindness. This catches "we're trending to miss SLO" hours before the customer-facing cliff, and stops paging on a 30-second blip that self-heals.

**9. "There's a latency spike. How do tracing/observability find the slow hop in seconds?"**
Dashboards show the spike (RED). I pivot to traces via **exemplars** — the p99 latency histogram bucket links directly to a sampled trace in that bucket, so one click goes from "p99 is up on /checkout" to a concrete slow request. The trace's span waterfall shows the offending hop (e.g. inventory-service span is 800ms of a 950ms request). I confirm it's systemic not one bad host via span attributes (host, AZ, version, downstream). **Tail-based sampling** ensures we actually *kept* the slow/error traces (head sampling would've dropped the 1% that matter). High-cardinality structured logs/events (Honeycomb-style) let me group-by `customer_id`/`shard`/`build_id` to find the dimension that correlates — the real skill is "slice by the dimension nobody pre-aggregated."

**10. "RTO vs RPO — and pick a DR topology."**
**RTO** = max tolerable *downtime* (time to recover). **RPO** = max tolerable *data loss* (time-window of acceptable lost writes). They're orthogonal and drive different spend. Spectrum: **Backup/restore** (RTO hours, RPO hours, cheapest) → **Pilot light** (core minimal infra warm, RTO ~10s of min) → **Warm standby** (scaled-down full stack running, RTO minutes) → **Active-active** (RTO ~0, RPO bounded by replication lag, most expensive + hardest data story). Pick from the *business* number: a payments ledger demands RPO≈0 (→ synchronous replication, accept the latency/availability cost), while a recommendation cache tolerates RPO of minutes (→ async, cheap). State the dollar/latency cost of each nine and let the business choose — that's the L7 move.

**11. "Multi-region *data* tier — the actually-hard part. How?"**
Stateless compute multi-region is trivial; data is where principals earn it. Options by consistency need: (a) **Single-writer + async read replicas** per region: simple, RPO = replication lag (seconds), but cross-region writes pay RTT and a region failover may lose in-flight writes. (b) **Synchronous quorum across regions** (Spanner-style w/ Paxos, or quorum DBs): strong consistency, RPO=0, but every write pays inter-region RTT (~tens of ms) — only viable if you co-locate quorum or accept the latency. (c) **Active-active with conflict resolution**: regions accept local writes → must handle conflicts via **LWW** (lossy), **CRDTs** (merge without coordination, great for counters/sets/carts), or **app-level merge**. Partition data so each key has a **home region** (writes routed there) to sidestep most conflicts. The honest answer: "I pick per-data-class. Money/ledger → synchronous, accept latency. Carts → CRDT. Sessions → sticky+async. There is no single global answer, and pretending CAP lets you have all three is the junior tell."

**12. "Autoscaling can't keep up with a spike. Why, and what do you do?"**
Scale-up lag = metric scrape interval + alarm eval + provisioning + boot + warmup (JIT, cache fill, connection pools) — often **2–5 min**, sometimes more for JVM/large images. A 30-second traffic spike is over before new capacity is warm. Fixes: (1) Scale on a **leading indicator** (request queue depth, in-flight concurrency, p99 latency) not lagging CPU. (2) **Warm pools / pre-provisioned spare** capacity (pay for headroom you'll need in the tail). (3) **Predictive/scheduled scaling** for known patterns (flash sale, market open, cron-driven). (4) **Pre-scale** ahead of events. (5) Most important: **load shedding** is the backstop — autoscaling protects cost, shedding protects availability. You cannot autoscale your way out of an instantaneous spike; you shed and degrade while capacity catches up.

**13. "JWT vs server-side sessions — defend the revocation trade-off."**
Stateless JWTs scale beautifully (no session store lookup per request) but the fatal flaw is **revocation**: a JWT is valid until expiry, so logout/compromise/permission-change isn't instantly enforceable. Options: short TTL (5–15 min) access tokens + long-lived refresh tokens (refresh hits a revocable store) — this bounds the exposure window to the access-token TTL while keeping the hot path stateless. Or maintain a **revocation list / token-version** check (reintroduces state, but only for revocation, cached aggressively). The L7 framing: "JWT trades *instant revocability* for *statelessness*; I choose TTL = my acceptable compromise window. For a banking session I'd use opaque server sessions (instant revoke); for a CDN-fronted API, short-TTL JWT + refresh. Name the threat model first."

**14. "mTLS / zero-trust — why, and what does it cost?"**
Zero-trust = no trusted network interior; every call authenticates + authorizes regardless of origin. **mTLS** gives both sides cryptographic identity (SPIFFE/SVID) so a service proves *who it is*, not just *where it's from* — kills lateral movement after a perimeter breach. Implemented via a service mesh (Envoy sidecars) handling cert rotation (short-lived, auto-rotated certs, e.g. hourly) so a stolen cert is useless fast. Cost: cert/CA infra, mesh operational complexity, sidecar latency/CPU overhead, and rotation must never fail-closed-globally. The principal nuance: pair mTLS (authN) with **fine-grained authZ** (per-call policy, not just "is in mesh") — mTLS alone gives you a flat trusted mesh, which is just a bigger perimeter.

**15. "Secrets/KMS/least-privilege — quantify the blast radius."**
Bad design: one secret store, one broad IAM role shared by the fleet → compromise of *any* pod = compromise of *all* secrets (DB master creds, payment keys). Blast radius = everything. Good design: **per-service identity** (workload identity, not shared keys) + **least-privilege scoping** (service X's role can decrypt only X's secrets) + **envelope encryption via KMS** (data keys encrypted by a KMS master key; KMS access is audited + revocable + rate-limited). Now a compromised pod gets only its own narrow secret set; blast radius = one service's data. Add **short-lived dynamic credentials** (Vault-issued DB creds with 1h TTL) so even a leaked credential self-expires. Audit via KMS decrypt logs — anomalous decrypt volume is a breach signal. The number to state: "compromise of one workload exposes 1 service's secrets, auto-rotating, fully audited — not the kingdom."

---

## Interviewer Pushback → Your Defense

**1. "Circuit breakers add complexity — just retry."**
Retry *without* a breaker is the metastable-failure machine: you keep slamming a dying backend, amplifying load `(1+r)×` and preventing recovery. The breaker is what makes retries *safe* by stopping them when the backend is down. They're complementary, not alternatives. I'd accept "no breaker" only on a dependency I've proven can't brown out (rare).

**2. "Active-active is overkill — just fail over."**
Failover has a *cold* RTO (DNS TTL + warmup + the failover never being tested = it fails when you need it). Active-active means the second region is *continuously serving and proven healthy* — your RTO is ~0 and you've been testing it every second. The real cost is the *data* tier conflict story, and I'll scope active-active to the stateless + CRDT-able data, keeping the strongly-consistent ledger single-writer. So it's not all-or-nothing.

**3. "99.99% is fine, you don't need five nines."**
Agreed — and that's exactly the point: each nine is ~10× cost. I'd push back the *other* way: does the business actually need four? 99.9% is 43 min/month, 99.99% is 4.3 min/month. The honest move is to map the SLO to *revenue/contractual* impact and not over-buy nines. I set the SLO from the SLA minus margin, not from vanity.

**4. "Your timeouts will cause false failures on a slow-but-fine backend."**
That's why timeouts are *budgeted from observed p99*, not arbitrary, and paired with a breaker that uses min-volume + rolling windows to avoid tripping on noise. And I'd rather fast-fail + retry-with-jitter on a healthy alt than let one slow call hold a thread for 30s and cascade. The cost of a too-long timeout (thread exhaustion) is systemic; a too-short one (spurious retry) is local.

**5. "Just add more replicas for reliability."**
Replicas help *uncorrelated* failure. They do nothing against **correlated** failure: bad deploy, poison-pill input, config push, expired cert, dependency outage — those hit all replicas at once. That's why I invest in blast-radius isolation (cells, shuffle sharding, staged deploys) *and* redundancy. Adding replicas to a correlated-failure problem just gives you more things to fail simultaneously.

**6. "Tracing is too expensive at our volume — sample 1%."**
Head-based 1% sampling drops 99% *including the errors and tail-latency traces you actually need*. I'd use **tail-based sampling**: keep 100% of errors and slow traces, sample the boring fast-success ones at 1%. Cost is controlled, signal is preserved. Pair with always-on RED metrics (cheap, aggregate) and exemplars to bridge metrics→the kept traces.

**7. "Why graceful degradation? Just show an error page; it's simpler."**
An error page is 100% conversion loss on that surface; degradation preserves the essential path. The complexity is bounded (feature flags + per-feature breakers, which I need for safe rollout anyway). And it's a *product* decision I pre-negotiate with PM — at incident time it's a flag flip, not new code under pressure.

**8. "Graceful *changes/migrations* — how do you avoid downtime deploying this?"**
Expand/contract (parallel-change): add the new path additive + backward-compatible, dual-write/dual-read behind a flag, migrate readers, then contract. Schema changes are always two-phase (add nullable column → backfill → enforce, never rename-in-place). Deploys are staged: canary → one cell/AZ → progressive rollout with **automated rollback on SLO burn**. Every change is reversible until the contract phase. No big-bang cutover ever touches all traffic at once.

**9. "Zero-trust/mTLS everywhere will tank our latency and ops budget."**
The overhead is single-digit ms (session resumption + sidecar) and the CA/rotation is automated by the mesh. Weigh it against the cost of *one* lateral-movement breach across a flat trusted network — that's the asymmetric bet. I'd scope strict mTLS to the sensitive data planes first and roll out progressively, measuring the actual p99 delta rather than assuming.

---

## L5 vs L7 Answer Deltas

**1. Resilience.** L5: "Add retries and a circuit breaker." L7: "Bound the retry budget to 10% of base, full-jitter backoff, per-dependency bulkheads, and prove it doesn't go metastable — here's the load-multiplier math."

**2. Alerting.** L5: "Alert when error rate > 1% or CPU > 80%." L7: "Multi-window multi-burn-rate alerts off the SLO error budget; page on 14.4× fast burn, ticket on 3× slow burn; static thresholds page on noise and miss slow leaks."

**3. Blast radius.** L5: "Run multiple replicas across AZs." L7: "Replicas only help uncorrelated failure; for correlated failure I add cells + shuffle sharding + staged deploys, and I'll size each cell at ≤10% of traffic."

**4. Multi-region.** L5: "Replicate to a second region for DR." L7: "I pick topology per data-class from the RPO/RTO business number; ledger synchronous (RPO 0, pay RTT), carts CRDT, sessions sticky+async; the data tier is the hard part, not the compute."

**5. Scaling.** L5: "Autoscale on CPU." L7: "Autoscale on leading indicators (queue depth/concurrency) because scale-up has a 2–5 min warm tail; load shedding is the real availability backstop, autoscaling only protects cost."

**6. Observability.** L5: "Add logs, metrics, dashboards." L7: "Exemplar-linked metrics→traces, tail-based sampling to keep the 1% that matter, high-cardinality events so I can slice by the dimension nobody pre-aggregated at 2am."

**7. Security.** L5: "Use HTTPS and store secrets in a vault." L7: "Zero-trust mTLS with short-lived SPIFFE identities, per-workload least-privilege so one compromised pod exposes one service's secrets, envelope encryption + audited KMS decrypt as a breach signal."

**8. Failure ownership.** L5: Waits to be asked "what about failures?" L7: Draws failure domains *first*, states the invariant (capacity-after-AZ-loss, blast-radius fraction, RPO budget) as a number before drawing the happy path.

---

## Numerical Drills (worked)

**1. Availability composition — hit 99.99% from 99.9% parts.**
Series (hard dependency chain) *multiplies*: a request needing 4 services each at 99.9% → 0.999^4 = 0.996 = **99.6%** (≈ 2.9 hrs/month down). Dependencies make you *less* available — every hard dependency is a tax. Parallel (redundant, either suffices): unavailability multiplies. Two independent 99.9% replicas → unavail = 0.001 × 0.001 = 1e-6 → **99.9999%**. To hit a 99.99% target on a 4-deep series chain, you either (a) raise each link to 99.9975% (0.9999^(1/4)) — expensive, or (b) make the flaky links *soft* dependencies (degrade instead of fail) so they leave the series product entirely, or (c) add parallel redundancy on the weak link. The lesson: **reduce hard dependencies** beats **gold-plating each one**.

**2. Retry-storm load multiplier.**
Base load = 10k rps. Backend capacity = 12k rps (healthy). A latency blip pushes success rate to 70%. With naive `r=3` retries on failure: failed fraction = 30% → those retry up to 3×. Expected attempts/request ≈ 1 + 0.3 + 0.3·0.3 + ... but under saturation success keeps dropping → in the limit clients send ~`1+r = 4` attempts. Offered load → up to 40k rps against 12k capacity = **3.3× overload** → success rate collapses toward 0, retries max out, **metastable lock**. With a retry budget capping retries at 10% of base: max offered = 10k + 1k = 11k rps < 12k → system stays under capacity and recovers when the blip clears. The budget is the difference between a 5-second blip and a 2-hour outage.

**3. Error-budget minutes & burn rate.**
SLO 99.9% over 30 days. Total minutes = 30·24·60 = 43,200. Error budget = 0.1% = **43.2 min/month**. Burn rate = (actual error rate) / (1 − SLO). At 99.9% SLO, budget burns at 1× when error rate = 0.1%. A 1-hour outage at 100% errors burns 60 min > 43.2 → **entire month's budget gone in one incident** (burn rate = 100%/0.1% = 1000×). Fast-burn page threshold 14.4× = burning 2% of budget (0.864 min)/hr → at that rate budget lasts ~2 days, so paging is justified. Slow-burn 3× over 6h catches the 0.3% chronic error rate that never trips a static 1% alarm but will blow the SLO by month-end.

**4. Capacity headroom from queueing (M/M/1 intuition).**
Mean response time `R = S / (1 − ρ)` where S = service time, ρ = utilization. At ρ=0.5, R = 2S. At ρ=0.8, R = 5S. At ρ=0.9, R = 10S. At ρ=0.95, **R = 20S**. So latency doesn't degrade linearly — it explodes as you approach saturation. Practical takeaway: target **~70% steady-state utilization** (R ≈ 3.3S) to leave headroom for the spike + the scale-up warm tail. Running at 90% to "save cost" means a 10% traffic bump → ρ→0.99 → R = 100S → effective outage. Headroom isn't waste; it's the buffer that absorbs variance while autoscaling catches up. This is *why* you shed at ~80% watermark rather than 99%.

---

## Curveballs & "Extend the Design"

**1. "A full region just went dark. Walk the next 5 minutes."**
Health checks fail → traffic auto-shifts to surviving region(s) via global LB / latency-based routing with low DNS TTL (or Anycast, which avoids DNS-TTL lag entirely). Surviving region must have *pre-provisioned* headroom to absorb the failover (if it was at 70%, taking 2× traffic = overload → shed low-priority first). Data: reads continue from local replica; writes that were async-replicated have an RPO gap I pre-declared. Promote a replica to writer if the failed region held the writer (leader election / managed failover). Then: confirm no split-brain, freeze deploys, communicate RPO impact. The test of maturity: **was this failover exercised** (game day) or is it theoretical?

**2. "Thundering-herd cache spike — a hot key expires under load."**
Cache stampede: key expires, 10k concurrent requests all miss → all hit the DB → DB falls over. Fixes: (a) **request coalescing / single-flight** — first miss fetches, others wait on the same in-flight result. (b) **Probabilistic early expiration** — refresh slightly before TTL with a random jitter so not all keys expire together. (c) **Stale-while-revalidate** — serve stale, refresh async. (d) Add jitter to all TTLs so expirations don't synchronize. (e) Lock + serve-stale on the lock holder. Same pattern for cold-start cache warming: pre-warm before cutover.

**3. "Noisy neighbor — one tenant is consuming everything."**
Per-tenant **quotas + rate limits** (token bucket per tenant at the gateway). **Bulkhead** resources per tenant tier. **Shuffle sharding** so the noisy tenant's blast radius is bounded to a tiny fraction of others. **Fair queuing / weighted scheduling** instead of FIFO so one tenant can't monopolize the queue. Detect via per-tenant high-cardinality metrics (which is why you tag by tenant_id). For repeat offenders: isolate to a dedicated cell. The L7 point: multi-tenant fairness is an *architecture* property (isolation primitives), not a runtime patch.

**4. "We detected a breach — a service is compromised. Contain it."**
Containment over investigation first: (1) **Revoke the workload's identity/credentials** (short-lived creds make this fast; this is why we issue 1h Vault creds). (2) **Rotate the KMS data keys** it could touch; the envelope-encryption design means rotating the master re-locks everything. (3) **Network-segment** the pod (mesh policy deny). (4) Assess blast radius from **least-privilege scope** — "what could this identity reach?" should be a small, audited answer, not "everything." (5) Review **KMS decrypt audit logs** for anomalous access volume/patterns to scope exfiltration. (6) Preserve forensics, then rebuild from known-good image. The whole point of zero-trust + least-privilege + short-lived creds was to make this containment *small and fast*. If the answer to "what's exposed?" is "the kingdom," the design failed before the breach.

**5. "Your dependency's dependency is down (transitive)."**
You can't fix it, so degrade around it: circuit-break the path, serve from cache/fallback, and ensure the failure is *contained* (bulkhead) so it doesn't consume your threads. Pre-classify: is this transitive dep on an essential or droppable path? If essential, you need your *own* redundant alternative or graceful read-only mode. The discipline: map your dependency graph and know your **critical-path single points of failure** before the incident — surprise transitive deps are an observability/architecture gap.

**6. "Black Friday: 50× traffic, known date."**
This is the *easy* spike because it's predictable. Scheduled/predictive pre-scaling to provisioned headroom *before* the event, warm pools, pre-warmed caches, raised rate-limit budgets, load tests at 1.5× expected, feature-flag kill-switches for droppable features ready, freeze deploys, war room with burn-rate dashboards. Reserve capacity in advance (it's not always available on-demand at 50×). The unpredictable spike is what shedding is for; the predictable one is what capacity planning is for — don't conflate them.

**7. "Extend it for a 10× data growth in 18 months."**
Re-examine the data tier first: is the sharding key still balanced at 10×? Will hot shards emerge? Plan **resharding** strategy now (consistent hashing / virtual nodes to make rebalancing cheap; avoid range keys that create hotspots). Storage tiering (hot/warm/cold), TTL/archival to cold storage, and re-validate that the strongly-consistent path's RTT still meets latency SLO at 10× write volume. Capacity model the *leading* bottleneck (often write IOPS or the index, not raw storage). The L7 move: identify which dimension breaks *first* and at what multiple, not "we'll add nodes."

---

## Instant Red Flags (and the fix)

- **Default 30s timeouts** (or no timeout). → Budget timeouts from observed p99; an unbounded wait is how one slow dep exhausts every thread.
- **Retries with no budget/jitter/breaker.** → The metastable-failure recipe. Cap retries ≤10%, full jitter, gate behind a breaker, idempotent-only.
- **Alerting on static CPU/error thresholds.** → Pages on noise, misses slow leaks. Use SLO multi-window burn-rate.
- **"Add replicas" as the answer to every reliability question.** → Ignores correlated failure (bad deploy, poison pill, config push). Need blast-radius isolation too.
- **Treating multi-region as a compute problem.** → The data tier consistency/conflict story is the hard part; if they hand-wave it, they're L5.
- **Claiming RPO=0 with async replication.** → Contradiction. Async ⇒ RPO>0. Name the gap honestly.
- **Autoscaling on lagging CPU as the availability strategy.** → Scale-up has a 2–5 min tail; you need leading indicators + shedding.
- **Flat trusted network interior / shared broad IAM role.** → One breach = total compromise. Zero-trust + per-workload least-privilege.
- **JWT with long TTL and no revocation story.** → Compromised token valid for hours. Short TTL + refresh, or opaque sessions for sensitive flows.
- **Head-sampling traces at 1%.** → Drops the errors/tail you need. Tail-based sampling keeps the signal.
- **Running steady-state at 90%+ utilization.** → Queueing latency explodes (R=10S at ρ=0.9); no headroom for spike+warm-tail.
- **DR plan that's never been game-day-tested.** → Untested failover fails when you need it. Exercise it.

---

## Memorize-Cold Cheat Sheet

**Resilience toolkit (order of activation):** Budgeted timeout (from p99) → Bulkhead (bounded pool per dep) → Circuit breaker (Closed→Open→Half-open) → Bounded retry + full jitter + retry budget (≤10%) → Fallback/graceful degradation → Load shed (edge, priority-aware, adaptive concurrency).

**Circuit breaker:** Open trips at e.g. >50% errors over rolling window w/ ≥20 req min-volume; cool-down 5–30s; half-open probes 1–5 req; per-host breaker + outlier ejection for the one-bad-replica case.

**Retry jitter:** `sleep = random(0, base · 2^attempt)` (full jitter). No jitter ⇒ synchronized retry waves.

**Four golden signals:** Latency (split success/error) · Traffic · Errors · Saturation. (RED = Rate/Errors/Duration for request-driven; USE = Utilization/Saturation/Errors for resources.)

**Burn-rate alerts (SLO 99.9% = 43.2 min/30d):** Page fast-burn 14.4× over 1h (+5m short window). Ticket slow-burn 3× over 6h (+30m). Multi-window kills both flapping and slow leaks.

**RTO vs RPO:** RTO = downtime tolerance. RPO = data-loss tolerance. Orthogonal. Async replication ⇒ RPO>0 always.

**DR spectrum (cheap→costly, slow RTO→fast):** Backup/restore → Pilot light → Warm standby → Active-active (RTO≈0, RPO = replication lag, hardest data story).

**Multi-region data by class:** Ledger/money → synchronous quorum (RPO 0, pay RTT). Carts/counters → CRDT. Sessions → sticky + async. Pick per data-class; home-region writes to avoid conflicts.

**Nines composition:** Series (hard deps) multiply availability *down* (0.999^4=99.6%). Parallel (redundant) multiplies *unavailability* down (0.001²=99.9999%). Reduce hard deps > gold-plate each.

**Availability ↔ downtime:** 99.9% = 43 min/mo · 99.99% = 4.3 min/mo · 99.999% = 26 s/mo. Each nine ≈ 10× cost.

**Queueing:** R = S/(1−ρ). ρ=0.7→3.3S, 0.9→10S, 0.95→20S. Target ~70% steady-state; shed at ~80% watermark.

**Blast-radius isolation:** Shuffle sharding (C(N,k) virtual shards; N=100,k=5 ≈ 75M) · Cell-based (≤10% traffic/cell, cell = deploy/canary unit) · Per-tenant quotas + bulkheads.

**Security controls:** Zero-trust mTLS (SPIFFE, short-lived auto-rotated certs) + per-call authZ · Per-workload least-privilege (1 pod compromise = 1 service's secrets) · Envelope encryption + KMS (audited decrypt = breach signal) · Short-lived dynamic creds (Vault 1h TTL) · JWT: short TTL + revocable refresh, or opaque sessions for sensitive flows.

**The L7 mantra:** Draw failure domains first. State the invariant as a *number* (capacity-after-AZ-loss, blast-radius fraction, RPO budget). Reduce hard dependencies. Shed before you fall over. Make breach containment small by design.
