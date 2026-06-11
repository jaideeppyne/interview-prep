# Rapid-Fire Q&A: Reliability, Observability, Scale & Security
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

FAANG Principal/Staff (L6/L7) flashcard bank. Each answer is 1-3 tight sentences. Above standard interview level.

---

## Redundancy, SPOF & Blast Radius

**Q [must]:** What is a single point of failure (SPOF) and how do you systematically find them?
**A:** A SPOF is any component whose failure takes down the whole system. Find them by drawing the request/dependency graph and asking "if this node dies, does the system survive?" — anything with no redundant peer and no graceful degradation is a SPOF.

**Q [must]:** Why is "add a second instance" insufficient to remove a SPOF?
**A:** Redundancy only helps if failover is automatic, the standby is actually warm/tested, and the two instances don't share a hidden common dependency (same rack, same power, same config push, same control plane).

**Q [must]:** Define blast radius and why it's the central reliability metric for large systems.
**A:** Blast radius is the fraction of users/requests/data affected by a single failure. At scale you can't prevent all failures, so the design goal shifts from "never fail" to "fail small" — bound the impact of any one fault.

**Q [must]:** What is correlated failure and why does redundancy often not protect against it?
**A:** Correlated failure is when redundant components fail together due to a shared cause (bad deploy, poison message, shared dependency, thundering herd). N replicas behind the same bug give you N copies of the same outage, not N-way redundancy.

**Q [must]:** Difference between fault tolerance and fault isolation?
**A:** Fault tolerance keeps serving despite a fault (redundancy, retries). Fault isolation contains a fault so it can't spread (cells, bulkheads, partitions). Large systems need isolation more than tolerance because the worst outages are propagation, not single failures.

**Q [must]:** What is the "control plane vs data plane" failure principle?
**A:** Keep the data plane (serving traffic) able to run on last-known-good state even if the control plane (config, orchestration, deploys) is fully down. Control-plane outages should degrade management, not customer serving — static stability.

**Q [must]:** What is static stability?
**A:** A system is statically stable if it continues operating correctly using pre-existing/cached state when its dependencies become unavailable, without needing to make new calls. Example: an AZ keeps routing with the last-known healthy host list even if the control plane is down.

**Q [must]:** Why are health checks themselves a SPOF risk?
**A:** Aggressive or buggy health checks can mark healthy hosts unhealthy and pull all capacity at once (false-positive cascade). Mitigate with minimum-healthy-host floors, deny-listing only a bounded fraction, and "fail-open" when too many hosts report unhealthy.

## Shuffle Sharding & Cells

**Q [must]:** What problem does shuffle sharding solve that plain sharding doesn't?
**A:** Plain sharding bounds blast radius but a noisy/poison tenant takes down everyone in its shard. Shuffle sharding assigns each tenant a random subset of workers so the probability that two tenants fully overlap (and one can knock out the other) is tiny.

**Q [must]:** Give the combinatorial intuition for shuffle sharding's isolation.
**A:** With N workers, shard size k, the number of distinct shards is C(N,k). Two customers fully overlap with probability 1/C(N,k); a single bad tenant only fully degrades the rare tenant sharing all k of its workers, so virtual shards >> physical shards.

**Q [must]:** What is a "cell" / cell-based architecture?
**A:** A cell is a complete, independent, self-contained stack (compute + storage + control) serving a slice of traffic. The whole service is many cells behind a thin routing layer, so a cell failure caps blast radius at 1/numCells and deploys can roll cell-by-cell.

**Q [must]:** What must the cell router avoid to not become a SPOF?
**A:** The router must be thin, stateless, and ideally statically stable — no heavy business logic, no per-request dependency on the control plane. A fat router that fails or mis-routes re-centralizes the blast radius you spent cells to remove.

**Q [must]:** How do cells and shuffle sharding compose?
**A:** Cells bound blast radius at the infrastructure level; shuffle sharding bounds it at the tenant level within/across cells. Map customers to a stable subset of cells so even a cell loss only affects a known, bounded set of tenants.

**Q [must]:** What's the operational benefit of cells for deployments?
**A:** Cells give you a natural deployment unit: deploy to one cell, bake, then progressively roll. A bad change is contained to one cell's traffic and is auto-detected before fleet-wide exposure.

**Q [must]:** Downside of cell-based architecture?
**A:** Higher cost and operational complexity (capacity stranded per cell, cross-cell data/consistency is harder, routing logic to maintain). You trade efficiency for isolation — justify with blast-radius math.

## Resilience Patterns: Timeouts & Retries

**Q [must]:** Why is a missing or too-long timeout one of the most dangerous bugs at scale?
**A:** Without a tight timeout, a slow dependency causes threads/connections to pile up, exhausting the caller's resource pool, which converts a downstream slowdown into a caller-wide outage (cascading failure).

**Q [must]:** How should you set a timeout value?
**A:** Base it on the dependency's p99/p99.9 latency plus headroom, not on the happy path — and make the timeout shorter than the caller's own deadline so there's budget left to retry or fall back.

**Q [must]:** What is a deadline (deadline propagation) and why is it better than per-hop timeouts?
**A:** A deadline is an absolute "respond-by" time propagated through the call chain; each hop subtracts elapsed time. It prevents work that's already doomed (client gave up) from consuming downstream resources and avoids timeout budgets that sum to more than the client's patience.

**Q [must]:** Why are naive retries dangerous?
**A:** During a partial outage, every caller retrying multiplies load exactly when the dependency is weakest, creating a retry storm that prevents recovery (metastable failure). Retries trade a small latency win for a large stability risk.

**Q [must]:** What is exponential backoff with jitter and why jitter specifically?
**A:** Backoff increases wait between retries (base * 2^attempt); jitter randomizes it so synchronized clients don't retry in lockstep waves. Without jitter, backoff just reschedules the thundering herd to a later synchronized spike.

**Q [must]:** Full jitter vs equal jitter — what's the recommendation?
**A:** Full jitter (sleep = random(0, cap)) generally minimizes contention and completion time best per AWS analysis; equal jitter (half fixed + half random) gives more predictable spacing. Default to full jitter unless you need bounded minimum spacing.

**Q [must]:** What is a retry budget / token bucket for retries?
**A:** Cap retries as a fraction of total requests (e.g., retries ≤ 10% of successes) using a token bucket. This bounds retry amplification system-wide so a broad outage can't trigger unbounded retry multiplication.

**Q [must]:** Why should you retry only at one layer of the stack?
**A:** Retries at multiple layers multiply (3 retries x 3 layers = up to 27 attempts). Pick one layer (usually the highest sensible one) to retry; lower layers should fail fast and propagate.

**Q [must]:** Which errors are safe to retry?
**A:** Only idempotent operations and transient/retryable errors (timeouts, 503, connection resets). Never blindly retry non-idempotent writes or 4xx client errors — use idempotency keys to make writes safely retryable.

**Q [must]:** What is an idempotency key and where does it live?
**A:** A client-supplied unique token attached to a request so the server deduplicates retries of the same logical operation. The server stores key→result so a replay returns the original outcome instead of double-applying.

## Circuit Breakers, Bulkheads, Load Shedding

**Q [must]:** What does a circuit breaker do and what are its three states?
**A:** It stops calling a failing dependency to let it recover and to fail fast. States: Closed (normal), Open (reject immediately after error threshold), Half-Open (allow trial requests to test recovery before fully closing).

**Q [must]:** What triggers Open and Half-Open transitions?
**A:** Open trips when the error rate/latency over a rolling window crosses a threshold. After a cooldown it goes Half-Open, admits a few probes; success closes it, failure re-opens with backoff.

**Q [must]:** Circuit breaker vs retry — how do they interact?
**A:** They're complementary but must be coordinated: the breaker caps total attempts so retries don't keep hammering a dead dependency. An open breaker should short-circuit retry logic entirely.

**Q [must]:** What is the bulkhead pattern?
**A:** Isolate resources (thread pools, connection pools, queues) per dependency or tenant so exhaustion in one can't starve the others — like watertight compartments in a ship. One slow dependency can only consume its own pool.

**Q [must]:** What is load shedding and why prefer it over crashing?
**A:** Load shedding rejects excess requests early (returning 429/503) to protect the system from overload collapse. Controlled rejection of some requests keeps the rest fast; uncontrolled overload makes everything slow and can crash the whole node.

**Q [must]:** How do you shed load intelligently rather than uniformly?
**A:** Prioritize by request criticality (drop background/retries/low-tier first), shed at the edge before work is done, and use admission control based on queue depth or latency (e.g., reject when p99 or queue time exceeds a threshold).

**Q [must]:** What is backpressure?
**A:** A mechanism where a saturated consumer signals upstream to slow down (bounded queues, blocking, flow-control credits) instead of accepting unbounded work. It pushes the overload decision to where it can be handled rather than buffering until OOM.

**Q [must]:** Why are unbounded queues an anti-pattern?
**A:** They hide overload by growing latency and memory until the system collapses or every queued item is already past its deadline (doing useless work). Bounded queues + shedding convert silent latency growth into explicit, fast rejection.

**Q [must]:** What is the difference between fail-fast and fail-open?
**A:** Fail-fast rejects quickly when it can't succeed (preserve resources). Fail-open serves degraded/permissive behavior when a non-critical dependency is down (e.g., skip the recommendation service). Choose per dependency criticality.

**Q [must]:** What is a fallback and when is a fallback itself dangerous?
**A:** A fallback is a degraded alternative when the primary fails (cached/default/stale value). It's dangerous when the fallback path is untested, shares the failing dependency, or is more expensive — fallbacks can cause their own cascading failure.

## Cascading & Metastable Failures

**Q [curveball]:** Define a cascading failure.
**A:** A failure that propagates: one overloaded/failed component shifts load or latency to others, which then fail, spreading until large parts of the system are down. Common trigger: load redistribution after losing capacity.

**Q [curveball]:** What is a metastable failure?
**A:** A system stuck in a degraded state that sustains itself even after the original trigger is gone, because a feedback loop (usually retries) keeps load high enough to prevent recovery. It needs external intervention (shed load, drain retries) to break out.

**Q [curveball]:** How do you recover from a metastable retry storm?
**A:** Break the feedback loop: shed/disable retries, drop queued work past deadline, temporarily reduce load (throttle clients, return cached), then slowly ramp traffic. Adding capacity alone often doesn't help because retries scale with it.

**Q [curveball]:** Why can adding capacity during a cascading failure make it worse?
**A:** New cold instances must warm caches/connections and may pull poison traffic or get hammered by the retry backlog, failing immediately and removing themselves — shrinking effective capacity and accelerating the cascade.

**Q [curveball]:** What is a "thundering herd" and a concrete mitigation?
**A:** Many clients hit the same resource simultaneously (cache expiry, restart, reconnect). Mitigate with request coalescing/single-flight (one fetch fills the cache for all waiters), jittered TTLs, and backoff-with-jitter on reconnect.

**Q [curveball]:** What is a poison pill / poison request?
**A:** A single malformed or pathological request/message that crashes or hangs whatever processes it; on retry it crashes the next worker too, taking down the fleet. Mitigate with input validation, crash isolation, and dead-letter queues after N attempts.

## Observability: Metrics, Logs, Traces

**Q [deep]:** Difference between monitoring and observability?
**A:** Monitoring answers known questions with predefined dashboards/alerts ("is CPU high?"). Observability is the property of being able to ask arbitrary new questions about system state from its outputs without shipping new code — crucial for novel/unknown failures.

**Q [deep]:** The three pillars of observability and their distinct roles?
**A:** Metrics (cheap, aggregated numeric time-series — "what/how much"), Logs (discrete events with context — "what exactly happened"), Traces (request flow across services — "where the time/error went"). They answer different questions and are strongest combined.

**Q [deep]:** Metrics vs logs — when do you reach for each?
**A:** Metrics for trends, alerting, and high-cardinality-unfriendly aggregates at low cost; logs for detailed per-event forensics and debugging specific cases. Metrics tell you something is wrong; logs/traces tell you why.

**Q [deep]:** What is cardinality and why does it break metrics systems?
**A:** Cardinality is the number of unique label combinations (e.g., per-user-ID label). Each combination is a separate time-series, so high-cardinality labels explode storage/cost and can OOM the metrics backend — keep user-IDs/request-IDs out of metric labels, use traces/logs for those.

**Q [deep]:** What is a distributed trace, span, and trace context?
**A:** A trace is the end-to-end record of one request across services; a span is one unit of work (with start/end, attributes, parent). Trace context (trace-id, span-id) propagates via headers (W3C traceparent) so spans can be stitched into the full tree.

**Q [deep]:** What is tail-based vs head-based sampling for traces?
**A:** Head-based decides to sample at request start (cheap, but may miss the rare error). Tail-based buffers spans and decides after seeing the whole trace (keep all errors/slow traces) — more useful but needs more memory/infra.

**Q [deep]:** Why is structured logging important at scale?
**A:** Structured (JSON/key-value) logs are machine-parseable, queryable, and joinable on fields like trace-id; free-text logs aren't aggregatable. Include trace-id, request-id, and tenant in every log to correlate across pillars.

**Q [deep]:** How do you correlate logs, metrics, and traces?
**A:** Propagate a common trace-id/request-id and embed it everywhere; exemplars link a metric spike to representative trace-ids. This lets you pivot from "latency p99 spiked" → exemplar trace → service span → its logs.

**Q [deep]:** What's the difference between RED and USE methods?
**A:** RED (Rate, Errors, Duration) is for request-driven services/microservices. USE (Utilization, Saturation, Errors) is for resources/hardware (CPU, disk, queues). Use RED to assess service health, USE to find resource bottlenecks.

## Golden Signals & SLIs

**Q [must]:** What are the four golden signals?
**A:** Latency, Traffic, Errors, Saturation. Latency (esp. of errors separately), traffic (demand), errors (rate/type), saturation (how full the most constrained resource is). They give a near-complete first-look health picture.

**Q [must]:** Why must you measure latency of failed requests separately from successful ones?
**A:** Failed requests often return fast (fast 500s), which deceptively lowers overall latency and hides an outage. Worse, slow-then-fail requests inflate latency. Separate success vs error latency to avoid masking.

**Q [must]:** Why never alert or SLO on average latency?
**A:** Averages hide the tail; a great average can coexist with 5% of users timing out. Use percentiles (p50/p90/p99/p99.9) because user pain and SLO breaches live in the tail.

**Q [must]:** What is an SLI, precisely?
**A:** A Service Level Indicator is a quantitative measure of service behavior, usually expressed as good events / valid events (e.g., fraction of requests under 300ms, fraction of non-5xx responses). Good SLIs are user-centric and have a clear good/bad threshold.

**Q [must]:** Why are request-based SLIs often better than time-based "uptime"?
**A:** Counting good/bad requests reflects actual user experience and weights by traffic; "minutes of uptime" treats a low-traffic minute and a peak minute equally and ignores partial degradation.

## SLOs & Error Budgets

**Q [must]:** SLA vs SLO vs SLI?
**A:** SLI is the measurement, SLO is the internal target on that measurement (e.g., 99.9% requests succeed), SLA is the external contract with consequences (credits/penalties). Set SLOs stricter than SLAs to have buffer.

**Q [must]:** What is an error budget?
**A:** The allowed amount of unreliability: 1 − SLO. A 99.9% SLO permits 0.1% errors (~43m/month). It's a budget teams spend on risk (deploys, experiments) and reconciles reliability vs feature velocity.

**Q [must]:** How does an error budget govern release velocity?
**A:** While budget remains, ship fast and take risks; when the budget is exhausted, freeze risky changes and prioritize reliability work until it recovers. It turns the reliability-vs-velocity argument into a data-driven policy.

**Q [must]:** Why is 100% the wrong reliability target?
**A:** 100% is infinitely expensive, masks the fact that users' own paths (ISP, device) already inject unreliability, and leaves no error budget to ship features or do maintenance. The right target is "reliable enough that users don't notice/care."

**Q [must]:** What is the "you can't be more reliable than your dependencies" principle?
**A:** Your achievable SLO is bounded by the product of critical dependencies' availabilities (serial dependencies multiply). To exceed a weak dependency's reliability you must add redundancy, caching, or graceful degradation around it.

**Q [must]:** How do hard vs soft dependencies affect your SLO math?
**A:** A hard dependency's downtime is your downtime (availability multiplies). A soft dependency can be degraded around (fallback), so its failure doesn't fully count against you. Classify each dependency and design fallbacks for the soft ones.

## Burn-Rate & Alerting

**Q [must]:** What is error-budget burn rate?
**A:** The rate at which you're consuming the error budget relative to "even" consumption. Burn rate = 1 means you'll exactly use the budget over the SLO window; burn rate 10 means you'll exhaust a 30-day budget in 3 days.

**Q [must]:** Why are burn-rate alerts superior to static threshold alerts?
**A:** They tie alert severity to budget impact, so they page only when error rate is high enough to matter over the window — reducing false pages on brief blips while still catching slow burns that a static threshold misses.

**Q [must]:** What is multi-window, multi-burn-rate alerting?
**A:** Combine a fast-burn alert (e.g., 14.4x over 1h AND 5m) for acute outages and a slow-burn alert (e.g., 3x over 6h, 1x over 3d) for chronic erosion. The short secondary window adds responsiveness and the AND condition suppresses flapping.

**Q [must]:** Give the canonical fast-burn threshold and what it means.
**A:** A 14.4x burn rate consumes 2% of a 30-day budget in 1 hour — a common page-now threshold. Pairing it with a 5-minute window ensures the alert clears quickly once the burn stops.

**Q [must]:** Why pair a long and short window with an AND in burn-rate alerts?
**A:** The long window confirms the burn is sustained (avoids paging on a 30-second spike); the short window ensures the alert fires fast and recovers fast. AND = "high burn now and over the recent past."

**Q [must]:** What's the difference between symptom-based and cause-based alerting, and which is preferred?
**A:** Symptom-based alerts on user-visible SLO violations ("requests failing"); cause-based alerts on internal signals ("CPU 90%"). Prefer symptom-based for paging (it catches unknown causes and reduces noise); keep cause-based for diagnosis dashboards.

**Q [must]:** What is alert fatigue and how do SLO-based alerts reduce it?
**A:** Too many non-actionable pages desensitize on-call and cause real alerts to be missed. SLO/burn-rate alerting pages only on meaningful user impact, drastically cutting noisy, cause-based, non-actionable alerts.

## Incident Management & SRE

**Q [must]:** What roles structure a major incident response (ICS-style)?
**A:** Incident Commander (decisions/coordination, not hands-on fixing), Ops/Tech lead (executes mitigations), Communications lead (stakeholder/status updates), and Scribe. Separating command from fixing prevents the responder from also having to coordinate.

**Q [must]:** What's the first priority during an incident — root cause or mitigation?
**A:** Mitigation/restoring service first (roll back, failover, shed load, flip feature flag); root-cause analysis comes after the bleeding stops. Stop customer impact, then investigate.

**Q [must]:** What is MTTR and how do you decompose it?
**A:** Mean Time To Recover = MTTD (detect) + MTTA (acknowledge) + MTTI (investigate) + MTTM (mitigate). Improving reliability often means reducing detection and mitigation time (faster alerts, one-click rollback) more than reducing failure frequency.

**Q [must]:** What makes a postmortem "blameless" and why does it matter?
**A:** It focuses on systemic/process causes rather than individual fault, assuming people acted reasonably with the information they had. Blamelessness gets honest reporting; blame drives hiding of problems and repeat incidents.

**Q [must]:** What are the most valuable outputs of a postmortem?
**A:** A clear timeline, contributing factors (not a single "root cause"), and concrete action items with owners and due dates tracked to completion. Action items that aren't tracked make postmortems theater.

**Q [must]:** What is toil and what's SRE's stance on it?
**A:** Toil is manual, repetitive, automatable, reactive operational work that scales with service size and has no enduring value. SRE caps toil (commonly ~50%) and invests the rest in engineering/automation so ops doesn't scale linearly with load.

**Q [must]:** What is the difference between an SLO breach and an incident?
**A:** Not every incident burns enough budget to breach the SLO, and slow burns can breach the SLO with no single dramatic incident. The SLO measures cumulative user impact; incidents are discrete events.

**Q [must]:** What is graceful degradation as an incident strategy?
**A:** Pre-design the system to shed non-essential features under stress (disable personalization, serve stale data, drop low-tier traffic) so core functionality survives. Better to lose features than lose the whole service.

**Q [must]:** What is a "feature flag kill switch" and why is it a top mitigation tool?
**A:** A runtime toggle to instantly disable a feature/path without a deploy. It's often the fastest mitigation (seconds vs a rollback's minutes) and bounds blast radius of risky launches.

## Capacity Planning & Autoscaling

**Q [must]:** What inputs drive capacity planning?
**A:** Demand forecast (organic growth, seasonality, launches), per-unit resource cost (load test → requests/instance), redundancy overhead (N+1/N+2, AZ/region spare), and headroom for spikes/failover. Plan for peak + failover, not average.

**Q [must]:** What is N+1, N+2, and 2N redundancy in capacity terms?
**A:** N is needed capacity; N+1 adds one spare unit (survive one failure), N+2 survives two concurrent failures, 2N is full duplication. Region/AZ failover usually requires enough spare to absorb a whole AZ/region's load.

**Q [must]:** Why must you provision so you can lose an AZ at peak?
**A:** If you run 3 AZs at 100% each, losing one forces 50% extra load onto the survivors and they collapse. Run each AZ at ≤66% (for 3 AZs) so the remaining two can absorb the failed one's traffic — "balanced to fail."

**Q [must]:** Difference between horizontal and vertical scaling, and the scaling trade-off?
**A:** Horizontal adds more instances (scales further, needs statelessness/sharding); vertical adds bigger instances (simpler, hard ceiling, bigger blast radius per node). Prefer horizontal for elasticity and fault isolation.

**Q [must]:** Why is reactive autoscaling insufficient for spiky traffic?
**A:** Scale-up has lag (provisioning + warmup + cache fill), so a sudden spike overwhelms the system before new capacity arrives. Combine predictive/scheduled scaling, pre-warming, and headroom with reactive autoscaling.

**Q [must]:** What metric should drive autoscaling and what's a common mistake?
**A:** Scale on a signal that tracks user demand and saturation (RPS per instance, queue depth, p99 latency, concurrency), not raw CPU which can mislead (I/O-bound services, or CPU pinned by GC). CPU-only autoscaling is a frequent footgun.

**Q [must]:** What is a scaling oscillation (flapping) and how do you prevent it?
**A:** Rapid scale up/down cycles from a too-sensitive metric. Prevent with cooldown periods, different scale-up vs scale-down thresholds (hysteresis), and smoothing/averaging the metric.

**Q [must]:** Why can autoscaling amplify a cascading failure?
**A:** If you scale on latency and a downstream dependency is the bottleneck, autoscaling adds callers that pile more load on the struggling dependency, worsening it. Autoscaling must respect downstream limits (concurrency caps, breakers).

**Q [must]:** What is the role of load testing in capacity work?
**A:** It establishes the per-instance saturation point (max safe RPS before latency degrades) and validates failover/headroom assumptions. Load test to the knee of the latency curve, set the operating point below it.

## Caching for Scale & Reliability

**Q [must]:** What is cache stampede and how do you prevent it?
**A:** Many requests miss simultaneously on a hot key (often after expiry) and all hit the origin. Prevent with single-flight/request coalescing, probabilistic early refresh, locks, and jittered TTLs.

**Q [must]:** Write-through vs write-back vs cache-aside — trade-offs?
**A:** Write-through writes cache+DB synchronously (consistent, slower writes); write-back writes cache then async DB (fast, risk loss on crash); cache-aside (lazy) loads on miss and is most common (simple, but stale window and miss latency). Choose by consistency vs latency needs.

**Q [must]:** Why is a cache that's "load-bearing" a reliability risk?
**A:** If the origin can't survive a cold cache (cache hides true load), a cache flush/restart causes an instant origin overload. Test that the origin can serve at 0% hit rate, or provision for it / use staged warming.

**Q [must]:** What is negative caching and why does it matter?
**A:** Caching "not found"/error results prevents repeated expensive lookups for missing keys (and blunts attacks that query nonexistent keys). Use short TTLs so genuinely-created-later keys aren't masked.

## Async, Queues & Decoupling

**Q [must]:** How do queues improve reliability and how can they hurt it?
**A:** They decouple producers from consumers, absorb spikes, and enable retries/buffering. They hurt when unbounded (memory blowup, ancient work), when they hide backpressure, or when a poison message blocks the partition — needs DLQs and bounded depth.

**Q [must]:** What is a dead-letter queue (DLQ)?
**A:** A side queue where messages go after exceeding max processing attempts, so a poison message stops blocking the main queue and can be inspected/replayed. Always alert on DLQ growth.

**Q [must]:** Exactly-once vs at-least-once delivery — what's realistic?
**A:** True exactly-once delivery is generally impossible across the network; you get at-least-once delivery + idempotent processing to achieve effectively-once semantics. Design consumers to dedupe.

**Q [must]:** What is the outbox pattern and what does it solve?
**A:** Write the business change and the "event to publish" in the same DB transaction (the outbox table), then a relay publishes from the outbox. It solves dual-write inconsistency between a DB and a message broker.

## Multi-Region, DR, RTO/RPO

**Q [deep]:** Define RTO and RPO crisply.
**A:** RTO (Recovery Time Objective) = max tolerable downtime to restore service. RPO (Recovery Point Objective) = max tolerable data loss measured in time (how far back recovery may go). RTO is about time-to-recover; RPO is about data-loss window.

**Q [deep]:** How do RTO/RPO drive your DR topology and cost?
**A:** Tighter RTO/RPO costs more: backup-restore (hours, high RPO), pilot light (minutes-hours), warm standby (minutes), active-active/hot (near-zero RTO, near-zero RPO). Pick the cheapest topology that meets the business objective per workload.

**Q [deep]:** Describe the four DR strategies in order of RTO/cost.
**A:** Backup & Restore (cheapest, hours-days), Pilot Light (core minimal stack running, scale up on failover), Warm Standby (scaled-down full stack always running), Active/Active multi-region (full capacity both sides, instant failover, costliest).

**Q [deep]:** What determines achievable RPO?
**A:** The replication mode and lag: synchronous replication → RPO≈0 (but adds write latency and a cross-region failure can stall writes); asynchronous → RPO = replication lag (data in flight is lost on failover). Choose per data-loss tolerance vs latency.

**Q [deep]:** Synchronous vs asynchronous cross-region replication trade-off?
**A:** Sync gives RPO≈0 but couples write latency/availability to the remote region (high latency, and remote outage can block writes). Async keeps writes fast and local but risks losing un-replicated data on failover. Most globals use async + conflict handling.

**Q [deep]:** Active-active vs active-passive — key trade-offs?
**A:** Active-active serves from all regions (best RTO, capacity utilization, but needs conflict resolution and careful data partitioning/consistency). Active-passive is simpler (one writer) but wastes standby capacity and has failover lag/risk. Active-active is harder but stronger.

**Q [deep]:** What is the biggest hidden risk in DR plans?
**A:** Untested failover. A standby that's never exercised has drifted config, stale data, insufficient capacity, or broken automation — so it fails exactly when needed. Regularly run failover drills/game days.

**Q [deep]:** Why can a region failover cause a cold-start capacity problem?
**A:** The surviving region must instantly absorb the failed region's full load; if it wasn't provisioned for 2x (or autoscaling is too slow / has no warm capacity), it overloads on failover. Pre-provision failover capacity.

**Q [deep]:** What is split-brain and how do multi-region designs avoid it?
**A:** Two regions both believe they're the primary and accept writes, causing divergence. Avoid with a single authoritative failover decision (quorum/consensus, an external arbiter, or fencing tokens) — never auto-promote on a simple connectivity loss.

**Q [deep]:** Why is global state/consistency the hardest part of multi-region?
**A:** The speed of light makes synchronous global consistency slow; CAP/PACELC force a choice between consistency and latency/availability under partition. You typically partition data by region of ownership and accept async/eventual consistency cross-region.

**Q [deep]:** What does PACELC add over CAP?
**A:** PACELC says: if Partitioned, choose Availability or Consistency (CAP); Else (normal operation), choose Latency or Consistency. It captures the everyday latency-vs-consistency trade-off that CAP ignores.

**Q [deep]:** How do you handle DNS/global traffic management in failover?
**A:** Use health-checked global routing (latency/geo/failover routing) but mind DNS TTL/caching lag; for fast failover prefer anycast or a global load balancer with active health checks over DNS-only failover. Account for client-side DNS caching ignoring TTLs.

**Q [deep]:** What is a data residency / sovereignty constraint and its architectural impact?
**A:** Regulations (GDPR, etc.) require certain user data stay in-region. This forces region-partitioned storage, careful replication boundaries, and per-region key management — it can forbid the simple "replicate everything everywhere" DR plan.

## Security: AuthN vs AuthZ

**Q [deep]:** AuthN vs AuthZ — one-line distinction?
**A:** Authentication (AuthN) = who are you (identity verification); Authorization (AuthZ) = what are you allowed to do (permissions). AuthN precedes AuthZ.

**Q [deep]:** RBAC vs ABAC vs ReBAC — when do you choose each?
**A:** RBAC (role-based) is simple, coarse, scales poorly with exceptions; ABAC (attribute-based) evaluates policies over attributes (flexible, context-aware, harder to audit); ReBAC (relationship-based, e.g., Google Zanzibar) models "user X relates to resource Y" — best for fine-grained, hierarchical sharing.

**Q [deep]:** What is the principle of least privilege?
**A:** Grant every identity the minimum permissions needed for its task, for the minimum time. It bounds blast radius of a compromised credential and is foundational to zero-trust.

**Q [deep]:** What is the confused deputy problem?
**A:** A privileged service is tricked into using its authority on behalf of a less-privileged caller (e.g., SSRF making an internal service fetch a forbidden resource). Mitigate with scoped tokens, passing the caller's identity (not the deputy's), and capability checks.

**Q [deep]:** What is privilege escalation and a common vector?
**A:** Gaining higher permissions than granted, e.g., via over-broad IAM roles, mutable role assumption chains, or an injection that runs as a privileged service. Defend with least privilege, scoped roles, and breaking transitive trust.

## Tokens, Sessions & JWT

**Q [must]:** Session tokens vs JWTs — core trade-off?
**A:** Opaque session tokens are validated against server state (easy revocation, stateful lookup per request); JWTs are self-contained/signed (stateless, scalable, but hard to revoke before expiry). Trade revocability for statelessness.

**Q [must]:** Why is JWT revocation hard, and how do you handle it?
**A:** A signed JWT is valid until it expires regardless of server state, so you can't simply "delete" it. Mitigate with short-lived access tokens + refresh tokens, a token denylist/blocklist keyed by jti, or token versioning that invalidates on key/version bump.

**Q [must]:** What is the access-token + refresh-token pattern and why?
**A:** Short-lived access tokens (minutes) minimize the damage window and revocation lag; long-lived refresh tokens (stored securely, revocable, rotated) mint new access tokens. This balances statelessness with bounded compromise.

**Q [must]:** What is refresh token rotation and reuse detection?
**A:** Each refresh issues a new refresh token and invalidates the old; if an already-used (stolen) refresh token is presented, you detect theft and revoke the whole token family. Defends against refresh-token replay.

**Q [must]:** What JWT validation mistakes are classic vulnerabilities?
**A:** Accepting alg:none, confusing HMAC vs RSA (alg confusion to verify with the public key as an HMAC secret), not checking aud/iss/exp, and trusting unsigned claims. Always pin the expected algorithm and validate all standard claims.

**Q [must]:** Where should you store tokens in a browser, and why?
**A:** Prefer httpOnly, Secure, SameSite cookies for session tokens (not readable by JS → mitigates XSS token theft); avoid localStorage for sensitive tokens. Pair cookies with CSRF defenses (SameSite + tokens).

**Q [must]:** What stops a stolen bearer token from being trivially replayed?
**A:** Short TTLs, audience/issuer binding, TLS, and ideally sender-constrained tokens (DPoP or mTLS-bound tokens) that bind the token to a client key so a stolen token is useless without the key.

## OAuth2 / OIDC

**Q [must]:** OAuth2 vs OIDC — what's the difference?
**A:** OAuth2 is an authorization framework (delegated access via access tokens — "let app act on my behalf"); OIDC is an authentication layer on top that adds an ID token (JWT) and userinfo — "prove who the user is." OAuth alone is not authentication.

**Q [must]:** Why is the Authorization Code + PKCE flow now the default?
**A:** The implicit flow exposed tokens in URLs/browser history; Authorization Code keeps tokens off the front channel, and PKCE (proof key) prevents code interception/injection by binding the code to the client that started the flow — essential for SPAs and mobile.

**Q [must]:** What does PKCE actually protect against?
**A:** A malicious app intercepting the authorization code can't exchange it without the original code_verifier (whose hash, code_challenge, was sent up front). It defends public clients that can't keep a secret against code interception.

**Q [must]:** What's the difference between scopes and claims?
**A:** Scopes are coarse permissions the token grants (what the app may access); claims are assertions about the subject (identity/attributes) inside the token. Scopes drive AuthZ; claims often inform it.

## Encryption & Secrets

**Q [must]:** Encryption in transit vs at rest — and why both aren't enough?
**A:** In transit (TLS) protects data on the wire; at rest (disk/DB encryption) protects stored data. Neither protects data in use (in memory/while processed) — that's where confidential computing / field-level encryption / tokenization come in.

**Q [must]:** What is envelope encryption?
**A:** Data is encrypted with a Data Encryption Key (DEK); the DEK is encrypted with a Key Encryption Key (KEK) held in a KMS/HSM. You store the encrypted DEK next to the data — enabling cheap key rotation (re-encrypt the small DEK, not the data) and central key control.

**Q [must]:** Why is key rotation easier with envelope encryption?
**A:** Rotating the KEK only requires re-wrapping DEKs, not re-encrypting all data. To rotate a DEK you re-encrypt only that data envelope. The KMS never exposes the KEK.

**Q [must]:** Symmetric vs asymmetric encryption — where is each used?
**A:** Symmetric (AES) is fast, used for bulk data; asymmetric (RSA/ECC) is slow, used for key exchange, signatures, and identity. TLS uses asymmetric to establish a symmetric session key (hybrid).

**Q [must]:** What is forward secrecy (PFS) and why does it matter?
**A:** Ephemeral key exchange (ECDHE) ensures each session has a unique key, so compromising the server's long-term private key later can't decrypt past recorded sessions. Without PFS, one stolen key exposes all historical traffic.

**Q [must]:** How should application secrets be managed (vs hardcoding/env)?
**A:** Store in a dedicated secrets manager/Vault with access control, audit logging, short-lived dynamic credentials, and automatic rotation; inject at runtime. Never commit secrets to code/config; rotate on exposure.

**Q [must]:** What are dynamic/short-lived secrets and why are they better?
**A:** Credentials generated on demand with a short TTL and auto-revoked (e.g., Vault DB creds, STS tokens). They shrink the exposure window and make leaked long-lived static secrets a non-issue.

**Q [must]:** How do you hash passwords correctly?
**A:** Use a slow, salted, memory-hard adaptive function (bcrypt, scrypt, or Argon2id) with per-user salt and tuned cost — never plain/fast hashes (MD5/SHA) which are brute-forceable. Increase cost over time.

**Q [must]:** Hashing vs encryption vs encoding — distinguish.
**A:** Hashing is one-way (verification, integrity), encryption is reversible with a key (confidentiality), encoding (base64) is reversible without a key (transport/format, NOT security). Encoding provides zero security.

## TLS & mTLS

**Q [must]:** What is mTLS and where is it used?
**A:** Mutual TLS — both client and server present and verify certificates, so both ends are authenticated (vs normal TLS authenticating only the server). Used for strong service-to-service auth inside zero-trust networks and service meshes.

**Q [must]:** What are the operational challenges of mTLS at scale?
**A:** Certificate issuance, distribution, rotation (short-lived certs), and revocation across thousands of services; clock skew and cert expiry cause outages. Service meshes (Envoy/Istio) and an internal CA (e.g., SPIFFE/SPIRE) automate this.

**Q [must]:** What is certificate pinning and its danger?
**A:** Hardcoding the expected cert/public key to resist rogue CAs. Danger: if you rotate certs without updating pins, clients break — pin to a long-lived key/intermediate and have a backup pin and rotation plan.

**Q [must]:** What is SPIFFE/SPIRE?
**A:** A standard (SPIFFE) and runtime (SPIRE) for issuing cryptographic workload identities (SVIDs, often short-lived X.509 or JWT) automatically, enabling mTLS and zero-trust service identity without manually managing certs.

## Zero Trust & Network Security

**Q [deep]:** What is zero-trust, in one principle?
**A:** "Never trust, always verify" — no implicit trust from network location; every request is authenticated, authorized, and encrypted regardless of whether it's "inside" the perimeter. The network is assumed hostile.

**Q [deep]:** How does zero-trust differ from the traditional perimeter model?
**A:** Perimeter ("castle-and-moat") trusts anything inside the firewall; one breach moves laterally freely. Zero-trust authenticates/authorizes every hop and applies least privilege everywhere, so a foothold doesn't grant lateral access.

**Q [deep]:** What is microsegmentation?
**A:** Fine-grained network policies that allow only explicitly permitted service-to-service flows (default-deny), shrinking lateral movement. Combined with workload identity (mTLS), it enforces zero-trust at the network layer.

**Q [deep]:** What is defense in depth?
**A:** Layering independent controls (network, identity, app, data) so no single failure is catastrophic — if one layer is bypassed, others still protect. Assume each layer can fail.

**Q [deep]:** What is a service mesh's security role?
**A:** It offloads mTLS, identity, AuthZ policy, and observability to sidecars/proxies, giving uniform encryption and policy enforcement between services without changing app code. It's a common zero-trust enforcement point.

## Application Security & Attacks

**Q [deep]:** What's the right defense against SQL injection?
**A:** Parameterized queries / prepared statements (never string concatenation), least-privilege DB accounts, and input validation as defense-in-depth. ORMs help but must still use bound parameters.

**Q [deep]:** XSS — types and primary defense?
**A:** Stored, reflected, and DOM-based XSS inject script into pages. Defend with context-aware output encoding, a strict Content-Security-Policy, and httpOnly cookies so stolen sessions are harder. Sanitize on output, not just input.

**Q [deep]:** What is CSRF and how do you prevent it?
**A:** Cross-Site Request Forgery tricks a logged-in user's browser into making an unintended state-changing request. Prevent with SameSite cookies, anti-CSRF tokens, and checking Origin/Referer. CSRF exploits ambient cookie auth.

**Q [deep]:** What is SSRF and why is it especially dangerous in cloud?
**A:** Server-Side Request Forgery makes the server fetch attacker-chosen URLs, often hitting internal services or the cloud metadata endpoint (169.254.169.254) to steal credentials. Defend with allowlists, blocking link-local/internal ranges, and IMDSv2.

**Q [deep]:** How do you defend against DDoS at scale?
**A:** Layered: edge/anycast absorption + CDN, WAF and rate limiting, SYN cookies/connection limits at L3/4, autoscaling with load shedding, and upstream scrubbing services. Absorb or filter as far from origin as possible.

**Q [deep]:** Rate limiting algorithms — token bucket vs leaky bucket vs sliding window?
**A:** Token bucket allows bursts up to bucket size then steady refill; leaky bucket smooths to a constant output rate (no bursts); sliding window log/counter gives accurate per-window limits. Token bucket is the common default for APIs.

**Q [deep]:** Where should rate limiting be enforced in a distributed system?
**A:** At the edge/gateway for global protection, plus per-service limits; distributed counters (Redis) or a centralized limiter handle cross-instance accuracy. Account for clock skew and the cost of the limiter itself becoming a bottleneck/SPOF.

**Q [deep]:** What is the supply-chain security risk and how do you reduce it?
**A:** Compromised dependencies, build tools, or CI pipelines inject malicious code (e.g., SolarWinds, xz). Reduce with dependency pinning/SBOMs, signed artifacts (Sigstore), reproducible builds, and minimal CI privileges.

**Q [deep]:** What is an SBOM and why does it matter?
**A:** Software Bill of Materials — a manifest of all components/dependencies in a build. It lets you instantly answer "are we affected by CVE-X?" and is increasingly required for supply-chain assurance.

## Data Integrity & Quotas

**Q [must]:** What is a fencing token and where is it needed?
**A:** A monotonically increasing token issued with a lock/lease; the resource rejects writes carrying an older token. It prevents a stale leaseholder (paused by GC/partition) from corrupting data after its lease expired — essential for distributed locks.

**Q [must]:** Why are quotas and limits a reliability (not just abuse) tool?
**A:** Per-tenant quotas (rate, storage, concurrency) bound the blast radius of a runaway or noisy client so one tenant can't exhaust shared capacity. They turn "everyone degrades" into "one tenant is throttled."

**Q [must]:** What is graceful degradation under quota exhaustion vs hard cutoff?
**A:** Prefer throttling/queuing low-priority work and clear 429s with Retry-After over abrupt hard failures; signal backpressure so clients back off. Hard cutoffs should protect the system but be communicated and predictable.

## Cross-Cutting Tradeoffs & Principles

**Q [curveball]:** What is the core tension between consistency and availability you must articulate at L6/L7?
**A:** Under network partition (CAP) you choose consistency (reject/wait to avoid divergence) or availability (serve possibly-stale/conflicting data); in normal operation (PACELC) you trade latency for consistency. Pick per data class, not globally.

**Q [curveball]:** Why is "design for failure" the central mindset at scale?
**A:** At sufficient scale, every component fails regularly (disks, hosts, networks, AZs); the question is not if but how often and how contained. You design assuming failure and optimize blast radius, detection, and recovery rather than chasing zero failures.

**Q [curveball]:** How do you justify reliability investment to product/business?
**A:** Tie it to SLOs/error budgets and the cost of downtime (revenue, trust, SLA penalties), and frame redundancy/DR cost against RTO/RPO business requirements. Reliability is an engineering investment with a quantifiable risk-reduction ROI.

**Q [curveball]:** What's the relationship between blast-radius reduction and cost?
**A:** Isolation (cells, regions, redundancy, per-tenant capacity) strands capacity and adds complexity, so finer isolation costs more. The principal-level skill is choosing the isolation granularity that meets the risk tolerance at acceptable cost.

**Q [curveball]:** Why is observability a prerequisite for reliability, not an add-on?
**A:** You can't meet SLOs you can't measure, can't alert on burn rates you don't compute, and can't shrink MTTR without fast detection and diagnosis. Observability is the feedback loop that makes every other reliability mechanism actionable.

**Q [curveball]:** What's the single most important habit that separates resilient orgs from fragile ones?
**A:** Continuously testing failure in production-like conditions (chaos engineering, game days, failover drills, load tests). Unexercised resilience mechanisms (failover, fallbacks, autoscaling, breakers) decay silently and fail when needed.

**Q [curveball]:** What is chaos engineering and what's the discipline around it?
**A:** Deliberately injecting failures (kill instances, add latency, partition networks) to validate resilience hypotheses. Do it with a defined steady-state metric, a hypothesis, the smallest blast radius first, and an abort button — controlled experiments, not random breakage.

**Q [curveball]:** How do timeouts, retries, circuit breakers, bulkheads, and load shedding fit together as one system?
**A:** Timeouts cap per-call cost; retries (with jitter+budget) recover transient errors; circuit breakers stop hammering dead dependencies; bulkheads isolate resource pools; load shedding + backpressure protect against overload. Together they bound and contain failure end-to-end — using any one without the others leaves a gap.
