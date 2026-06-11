# Class 10 — Reliability, Observability, Scale & Security

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: the "production reality" class. At principal level you're judged on whether your design survives failure, can be *operated*, scales *and degrades* gracefully, and is secure. These topics turn a whiteboard diagram into a system you'd actually be on-call for.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 30 min | Reliability patterns: redundancy, failure isolation, graceful degradation |
| B | 35 min | Resilience: timeouts, retries, circuit breakers, bulkheads, backpressure |
| C | 35 min | Observability: metrics, logs, traces, the four golden signals |
| D | 30 min | SRE: SLO/error budgets, on-call, incident response, chaos |
| E | 30 min | Capacity planning & autoscaling |
| F | 30 min | Multi-region, DR, failover (RTO/RPO) |
| G | 35 min | Security at scale |
| — | 15 min | Exercises |

---

## A. Reliability patterns

**Redundancy & no single point of failure (SPOF).** Walk a design and ask "what breaks if *this* dies?" Every tier needs N+1 (or N+2) redundancy across **independent failure domains** (different hosts → racks → AZs → regions). Recall Class 01: series deps multiply (lower availability), parallel redundancy multiplies unavailability (raises it) — **only if failures are independent**. Correlated failure (shared dependency, bad config pushed everywhere, a poison record) defeats redundancy → call it out.

**Failure isolation / blast radius.**
- **Availability Zones / Regions:** spread replicas so one AZ loss is survivable.
- **Cell-based / shuffle-sharding architecture:** partition users into isolated "cells"; a bad deploy or poison input damages one cell, not everyone. **Shuffle sharding** assigns each customer a random *subset* of nodes so two customers rarely fully overlap → one customer's abuse/failure rarely takes down another. (AWS's core resilience technique.)
- **Bulkheads:** isolate resources (thread pools, connection pools) per dependency so one slow downstream can't exhaust everything (ship-compartment analogy).

**Graceful degradation.** When a dependency fails, **degrade, don't collapse**: serve stale cache, hide a non-essential widget, fall back to a default recommendation, queue writes for later. Define **what's essential vs droppable** up front. Example: feed ranking service down → serve chronological feed; ads service down → show feed without ads.

**Load shedding.** Under overload, **reject early and cheaply** (at the edge) to protect the core — return 429/503 for low-priority traffic, keep critical paths alive. Better to serve 90% well than 100% badly (queueing collapse, Class 01).

> **Principal-level signal:** narrate **blast radius** and **graceful degradation** unprompted. "If the recommendation service is down, the page still renders with a cached default — I never let a non-critical dependency fail the whole request." Mention cell-based architecture / shuffle sharding for big multi-tenant systems.

---

## B. Resilience patterns (the client-side toolkit)

Every remote call **will** fail, hang, or slow down. Defend each one:

- **Timeouts:** never call without one. A missing timeout turns one slow downstream into a thread-pool exhaustion cascade. Set timeouts from the dependency's p99, not guesses.
- **Retries with exponential backoff + jitter:** retry transient failures, but **back off** (1s, 2s, 4s…) and add **jitter** (randomize) to avoid synchronized **retry storms** that DDoS your own backend. **Cap retries**; only retry **idempotent** operations.
- **Circuit breaker:** track failure rate to a dependency; when it crosses a threshold, **open** the circuit (fail fast without calling) for a cooldown, then **half-open** to test recovery. Prevents hammering a down service and gives it room to recover (Hystrix/resilience4j pattern).
- **Bulkhead:** separate resource pools per dependency (above).
- **Backpressure:** propagate "slow down" upstream (bounded queues, rejecting when full) instead of unbounded buffering → OOM. (Class 06 consumer lag.)
- **Idempotency + dedup:** since retries cause duplicates, make operations idempotent (Class 05).
- **Fallbacks:** a default value / cached response when the call fails (graceful degradation).
- **Hedged requests:** for tail latency, send a duplicate request after p95 and take the first response (Class 01 tail tolerance).

```
 call → [timeout] → [circuit breaker] → [bulkhead pool] → dependency
            │ fail/slow ↓
        [retry w/ backoff+jitter, idempotent only] → still fail → [fallback]
```

> **Principal-level signal:** for any "what if service X is slow/down?" answer with the **specific** combination: timeout + circuit breaker + bounded retry-with-jitter + bulkhead + fallback — and warn about **retry storms** and **missing timeouts** as the classic cascade triggers.

---

## C. Observability

You can't operate what you can't see. **Three pillars:**

- **Metrics** (numeric time series): cheap, aggregatable, great for dashboards/alerts. Cardinality is the cost (too many label combinations explode storage). Tools: Prometheus, Graphite, Datadog.
- **Logs** (discrete events): rich detail for debugging; structured (JSON) + centralized (ELK/Loki). Expensive at volume → sample, index selectively.
- **Traces** (distributed tracing): follow **one request across services** via a propagated **trace id / span ids** (OpenTelemetry, Jaeger, Zipkin). Essential in microservices to find *which hop* is slow. 

**The Four Golden Signals (Google SRE)** — monitor these for every service:
1. **Latency** (esp. p99/p999; separate success vs error latency).
2. **Traffic** (req/s, throughput).
3. **Errors** (rate of failed requests).
4. **Saturation** (how full the resource is — CPU, memory, queue depth, connections).

(RED method = Rate, Errors, Duration; USE method = Utilization, Saturation, Errors — variants.)

**Alerting.** Alert on **symptoms users feel** (SLO burn, error rate, latency), not every cause (avoid alert fatigue). **Alert on SLO error-budget burn rate** (fast-burn → page; slow-burn → ticket). Every alert should be **actionable** and have a runbook.

> **Principal-level signal:** include observability in the design itself ("each service emits the four golden signals + a trace id; we alert on SLO burn, not raw CPU"). Mention **cardinality** as the metrics cost and **distributed tracing** as non-negotiable for microservices.

---

## D. SRE practices

- **SLI/SLO/SLA + error budgets** (Class 01): the budget (`1 − SLO`) governs how much risk/velocity you can take. Budget exhausted → freeze risky changes; budget healthy → ship faster. Aligns reliability with product velocity instead of "100% uptime" fantasy.
- **Toil reduction & automation:** automate repetitive ops (deploys, failover, capacity) — principal engineers design systems that **operate themselves** (self-healing: auto-restart, auto-failover, autoscale).
- **Incident response:** clear severity levels, an **incident commander**, comms, mitigation-before-root-cause, and **blameless postmortems** that produce action items (fix the system, not the person). 
- **Progressive delivery:** **canary** (1% → 10% → 100%), **blue-green**, **feature flags**, automated rollback on SLO regression. Never big-bang a risky change.
- **Chaos engineering:** deliberately inject failures (kill nodes, add latency, partition networks — Chaos Monkey/Gremlin) in production-like environments to *prove* resilience before reality tests it. "Hope is not a strategy."
- **Runbooks & game days:** documented response steps + rehearsed failure drills.

---

## E. Capacity planning & scaling

- **Forecast** load (organic growth + events/launches + seasonality) and **provision ahead** with headroom (target ~60–70% utilization, Class 01 queueing). 
- **Autoscaling:** horizontal (add/remove instances) on a signal (CPU, RPS, queue depth, custom metric). Beware **scale-up lag** (instances take minutes to warm) → pre-scale for predictable spikes (sales, game launch), keep a warm buffer, and protect with load shedding for sudden spikes. **Predictive/scheduled scaling** for known patterns.
- **Vertical** scaling as a quick lever with a ceiling; **stateless** services scale out trivially, **stateful** tiers need sharding/replication (Class 03).
- **Cost as a first-class constraint:** right-size instances, spot/preemptible for batch, tiered storage (hot→warm→cold/Glacier), cache to cut DB cost, and measure $/request. A principal weighs reliability vs cost explicitly.

---

## F. Multi-region & disaster recovery

**Why multi-region:** survive a whole-region outage, serve users with low latency globally, meet data-residency/compliance.

**Topologies:**
| Topology | Writes | Failover | Trade-off |
|----------|--------|----------|-----------|
| **Active-passive** (warm/cold standby) | One region | Promote standby on failure | Simpler; data lag (RPO>0), failover time (RTO) |
| **Active-active** | Multiple regions accept writes | Route around a dead region | Best availability/latency; **conflict resolution** + cross-region consistency hard |

**RTO vs RPO** (define these crisply):
- **RTO (Recovery Time Objective):** how long to restore service after a disaster (downtime tolerated).
- **RPO (Recovery Point Objective):** how much **data loss** is tolerated (how far back the last good copy is). Sync replication → RPO≈0 (costs latency); async → RPO>0 (cheaper/faster, risk losing the lag window).

**Data across regions** (Class 03/05): sync replication = strong but high latency; async = fast but data loss on failover; multi-leader/CRDT for active-active conflict handling; or keep a single global strongly-consistent store (Spanner) and pay the latency. **Stateless app tier** is easy to run everywhere; the **data tier** is the hard multi-region problem. **GSLB/GeoDNS** (Class 02) routes users and fails traffic away from a dead region.

**DR strategy spectrum (cost vs RTO/RPO):** backup-and-restore (cheap, slow) → pilot light → warm standby → active-active (expensive, near-zero). Choose per business criticality. **Test failover regularly** (an untested DR plan is a hope, not a plan).

> **Principal-level signal:** quantify **RTO/RPO** and tie the topology + replication mode to them and to cost. "Payments need RPO≈0 → synchronous cross-region quorum, accept latency; the analytics store can be async with RPO of minutes. We run active-active for the stateless tier and a Spanner-class store for the strongly-consistent data, and we *test* regional failover quarterly."

---

## G. Security at scale

Design security in, don't bolt it on. Key areas:

- **AuthN vs AuthZ:** authentication (who you are — OAuth2/OIDC, JWT/sessions, MFA) vs authorization (what you can do — RBAC/ABAC, least privilege). **JWT** (stateless, can't easily revoke → short TTL + refresh) vs **opaque session tokens** (revocable, needs a store) — know the trade-off.
- **Encryption:** **in transit** (TLS/mTLS everywhere, Class 02) and **at rest** (disk/DB/field-level encryption, KMS-managed keys, key rotation). Tokenize/encrypt PII and secrets (vault, never in code/config).
- **Zero-trust / defense in depth:** authenticate every hop (mTLS, service identity), don't trust the network perimeter; multiple layers so one breach isn't game over.
- **Input validation & common attacks:** SQLi (parameterized queries), XSS (output encoding/CSP), CSRF (tokens), SSRF, deserialization — validate/escape all input; WAF at the edge (Class 02).
- **Rate limiting & abuse prevention** (Class 07): throttle, bot detection, account-takeover protection, captcha for suspicious flows.
- **DDoS protection:** anycast + scrubbing + edge rate limits (Class 02).
- **Secrets management:** Vault/KMS, short-lived credentials, rotation, no secrets in repos.
- **Auditing & compliance:** immutable audit logs, GDPR (right-to-be-forgotten, data residency), PCI-DSS (payments), SOC2, HIPAA — designs must support deletion, residency, and access trails.
- **Supply chain & least privilege:** scoped IAM roles, signed artifacts, dependency scanning.

> **Principal-level signal:** weave security through the design (mTLS between services, KMS-encrypted PII, short-TTL tokens, edge WAF + rate limiting, audit logs for compliance) and reason about the **revocation trade-off** of JWTs and **blast radius** of a credential leak (least privilege).

### Worked threat model — user profile API (STRIDE)

| Threat | Example | Mitigation |
|--------|---------|------------|
| **Spoofing** | Stolen JWT used to impersonate user | Short TTL + refresh rotation; optional DPoP/mTLS binding; session introspection for revocation |
| **Tampering** | Modified `userId` in request body | Server derives identity from token claims, never trusts client-supplied user ID for authz |
| **Repudiation** | User denies deleting account | Immutable audit log (who/when/what IP) |
| **Info disclosure** | IDOR on `/users/{id}/profile` | AuthZ check: caller can only read self or public fields; field-level encryption for PII |
| **DoS** | Scraping all user IDs | Rate limits per IP + per token; pagination caps |
| **Elevation** | Compromised service account reads all PII | Scoped workload identity (IAM); least privilege per service; blast-radius containment |

---

## Common pitfalls

1. A diagram with hidden SPOFs (single LB, single DB primary, single coordinator).
2. Remote calls without timeouts → cascading thread exhaustion.
3. Retries without backoff/jitter/caps → self-inflicted retry-storm DDoS.
4. No graceful degradation → a non-critical dependency fails the whole request.
5. Alerting on causes (CPU) instead of symptoms (SLO burn) → alert fatigue.
6. "Multi-region" claimed without addressing the data tier / conflicts / RPO.
7. Untested DR/failover (works only in the runbook).
8. Security as an afterthought (plaintext PII, long-lived tokens, no least privilege).
9. Autoscaling that can't react fast enough to spikes (no pre-scale/warm buffer/load shedding).

---

## Interview drill-down Q&A

1. **"A downstream service starts timing out — how do you stop a cascade?"** Timeouts on every call, circuit breaker to fail fast, bulkheads to isolate its pool, bounded retries with jitter, and a fallback/degraded response.
2. **"Retry storm — what is it and how to prevent?"** Synchronized retries amplify load on a recovering service. Prevent with exponential backoff + jitter, retry caps, circuit breakers, and idempotency.
3. **"Difference between RTO and RPO?"** RTO = time to recover (downtime); RPO = acceptable data loss window. Sync replication → RPO≈0 (latency cost); async → RPO>0.
4. **"Active-active vs active-passive multi-region?"** Active-active: best availability/latency but hard write-conflict/consistency. Active-passive: simpler, but failover time (RTO) and data lag (RPO).
5. **"What are the four golden signals?"** Latency, traffic, errors, saturation — monitor these per service; alert on symptoms.
6. **"How do error budgets change behavior?"** Budget = 1−SLO; healthy budget → ship faster; exhausted → freeze risky changes. Reliability becomes a managed resource, not "100% uptime."
7. **"How do you find the slow hop in a 12-service request?"** Distributed tracing (propagated trace/span ids; Jaeger/OTel) showing per-span latency.
8. **"How do you degrade gracefully when recommendations are down?"** Serve a cached/default list, render the rest of the page; recommendations are non-essential — never fail the whole request on them.
9. **"What's shuffle sharding?"** Assign each tenant a random subset of nodes so failures/abuse rarely overlap across tenants → small blast radius in multi-tenant systems.
10. **"JWT vs server session?"** JWT: stateless, scalable, but hard to revoke (use short TTL + refresh). Session token: revocable but needs a lookup store. Choose by revocation needs.
11. **"How do you handle a sudden 10× spike autoscaling can't catch?"** Pre-scale for known events, keep a warm buffer, and **load-shed** low-priority traffic at the edge to protect the core while scaling.
12. **"How do you secure service-to-service calls?"** mTLS with service identities (zero-trust), least-privilege authz, encrypted PII via KMS, audit logs — don't trust the network.

---

## Practice exercises

1. Take any design from Classes 07–09 and do a **SPOF + blast-radius audit**: list every component, what its failure does, and the redundancy/degradation you'd add.
2. Design the resilience wrapper for a checkout flow calling payment, inventory, and fraud services (each can be slow/down). Specify timeouts, breakers, retries, bulkheads, and fallbacks per call.
3. Define SLIs/SLOs and an alerting strategy (with burn-rate thresholds) for a feed API targeting 99.95% availability and p99 < 200 ms.
4. Design multi-region for a payments system: pick the topology, replication mode, and quantify RTO/RPO; explain the failover procedure and how you'd test it.
5. Do a security review of a user-data API: list the top 6 threats and the specific control for each (authn/z, encryption, validation, rate limit, audit, compliance).

---

## Further reading

- Google *SRE Book* + *SRE Workbook* — golden signals, SLOs/error budgets, incident response, postmortems (the core of this class).
- *Release It!*, Michael Nygard — circuit breakers, bulkheads, stability/anti-patterns (timeouts, cascading failure).
- AWS Builders' Library — shuffle sharding, cell-based architecture, timeouts/retries/jitter ("Exponential Backoff and Jitter").
- *Designing Data-Intensive Applications*, Ch. 1 & 8 (reliability, faults).
- OpenTelemetry / Jaeger docs (tracing); Prometheus docs (metrics, cardinality).
- OWASP Top 10; *Security Engineering*, Ross Anderson; NIST zero-trust (SP 800-207).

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
