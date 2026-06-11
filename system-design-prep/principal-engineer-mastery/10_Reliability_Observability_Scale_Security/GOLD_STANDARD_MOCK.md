# Gold-Standard Mock Interview — SLO/Burn-Rate Program + Incident Response (Feed API, 99.95%)

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** Error-budget governance, multi-window burn-rate alerting, and running a live incident on a home-feed API with 99.95% availability SLO.

---

## 0. Framing & Scope (first 3 minutes)

**Interviewer:** You're the tech lead for our home-feed API. We have a 99.95% monthly availability SLO. Design the reliability program — SLOs, alerting, error budget policy — and then walk me through how you'd run an incident when we breach it. Where do you start?

**Candidate:** Before I draw dashboards, I want to pin down what we're measuring and who owns the budget, because an SLO without a policy is just a poster. Let me ask five clarifiers, state assumptions, do the math on the error budget, then design the observability and alerting stack, and finally run a concrete incident scenario end-to-end.

Five questions:

1. **What is "availability" for this API?** I'll assume **successful responses within the latency SLO** — not just HTTP 200. A 200 that takes 8 seconds is a miss for the user even if the server didn't crash. So availability = `(good requests) / (valid requests)` where "good" means status OK *and* latency ≤ budget.
2. **What's the latency SLO paired with availability?** I'll assume **p99 < 300ms** for `GET /feed` and **p99 < 500ms** for `POST` interactions (like, follow). Availability and latency are separate SLIs but I'll treat slow-as-error for the availability numerator when p99 budget is blown.
3. **Who are the consumers?** Mobile apps polling + web. Read-heavy — I'll assume **~100:1 read:write**, peak **~200K feed reads/sec** globally.
4. **What's in the feed path?** I'll assume: API gateway → feed service → fan-out to post-store + social-graph + ranking + optional recs module. Recs are **droppable** under stress; core timeline is **essential**.
5. **Existing tooling?** I'll assume Prometheus + Grafana, distributed tracing (Jaeger/Tempo-class), PagerDuty, and an on-call rotation. I won't redesign the data plane — I'll design the **reliability layer on top**.

**Interviewer:** Good. 99.95% availability, p99 latency as you said, read-heavy feed, recs droppable. Assume standard observability stack. Design the program.

**Candidate:** My north star: **the SLO is a product contract encoded in math**, and the error budget is the currency that gates risk. I'll size the budget, define SLIs/SLOs, design burn-rate alerts, write the policy, then show how that policy drives an incident.

---

## 1. Estimation Math — Error Budget & Capacity

**Candidate:** Let me put numbers on the SLO so every alert threshold is defensible.

**Error budget.**
- SLO: **99.95%** availability over a **30-day rolling window**.
- Total minutes in 30 days: `30 × 24 × 60 = 43,200 min`.
- Allowed bad minutes: `43,200 × 0.0005 = 21.6 min/month` → call it **~22 minutes of error budget**.
- In request terms at 200K peak RPS × 86,400 sec/day × 30 days ≈ **518 billion requests/month** (I'll work in minutes — that's the standard burn-rate unit).

**Burn rate definition.**
- Burn rate = `(current error rate) / (1 − SLO)`.
- At SLO 99.95%, the budget error rate is **0.05%**. If we're actually at **0.5% errors**, burn rate = `0.5% / 0.05% = 10×` — we consume the month's budget in ~3 days.

**Traffic & headroom (for incident context).**
- Peak **200K read RPS**, average ~80K.
- Feed fan-out: ~50 backend calls per feed request (post metadata, author, media thumbs, engagement counts). At 200K RPS that's **10M internal calls/sec** — tail latency dominates, not mean.
- Steady-state fleet: ~400 stateless feed pods, target **~70% utilization** (queueing knee — at 90% util, p99 explodes per M/M/1).
- **Headroom for failover:** N+2 per AZ across 3 AZs. A full AZ loss (~33% capacity) leaves **2/3 of fleet** — steady-state **70% util becomes ~105%** on survivors (70% ÷ 2/3). That's overload, not a comfortable 85%; you need **pre-provisioned headroom** and **load shedding**, not hope the watermark saves you.

**Takeaways I'll carry forward:**
- 22 min/month is a *small* budget — one bad hour at 100% errors burns the entire month (burn rate = 2000×).
- I need **fast-burn** pages and **slow-burn** tickets, not static "error rate > 1%" alarms.
- Incidents aren't just "fix it" — they're **budget transactions** with policy consequences.

**Interviewer:** Show me the SLI/SLO definitions and the alerting rules.

---

## 2. SLIs, SLOs & Multi-Window Burn-Rate Alerts

**Candidate:** I'll define three SLIs, one governing SLO, and a layered alert policy.

**SLIs:**

| SLI | Measurement | Good event |
|-----|-------------|------------|
| **Availability** | `good_requests / valid_requests` over 30d rolling | HTTP 2xx/3xx AND latency ≤ SLO AND not a synthetic drop |
| **Latency** | p99 of `GET /feed` | ≤ 300ms |
| **Freshness** | % of feeds with posts < 5 min old at top | ≥ 95% (product SLI, not paged — ticketed) |

**SLO (the one that pages):**
- **Availability ≥ 99.95%** over 30-day rolling window.
- Latency SLO is **multi-burn** — if p99 > 300ms for 15 min sustained, I count those requests as "bad" in the availability numerator. Slow = down for the user.

**Multi-window multi-burn-rate alert policy** (Google SRE workbook):

```
# PAGE (wake someone) — fast burn
Alert: FastBurn
  condition: burn_rate > 14.4  over 1h  AND  burn_rate > 14.4  over 5m
  action:    PagerDuty P1
  meaning:   At 14.4× burn, we consume ~2% of monthly budget per hour
             (14.4 / (30 × 24) ≈ 2%). Sustained at that rate, the full
             budget exhausts in ~50 hours — not days. Justified page — this is not noise.

# TICKET (next business day) — slow burn
Alert: SlowBurn
  condition: burn_rate > 3  over 6h
  action:    Jira P2, no page
  meaning:   Chronic 0.15% error rate (3 × 0.05%) bleeds budget over days.
             Catches the leak that never trips a static 1% threshold.

# LATENCY BUDGET (companion)
Alert: LatencyBurn
  condition: p99 > 300ms for 10m AND traffic > 50% baseline
  action:    PagerDuty P2
  meaning:   Latency IS availability for feed — users churn before error rate spikes.
```

**Why two windows on fast burn?**
- The **5m window** catches sudden spikes.
- The **1h window** confirms it's not a 30-second blip that self-heals.
- Together they prevent alert flapping *and* slow-leak blindness.

**Dashboards (four golden signals per service):**
- **Latency:** p50/p95/p99/p999, split success vs error latency.
- **Traffic:** RPS by endpoint, client version, AZ.
- **Errors:** by status code, by downstream dependency.
- **Saturation:** CPU, memory, connection pool utilization, queue depth.

Plus **RED** on every endpoint (Rate, Errors, Duration) and **exemplar-linked traces** so a p99 spike on `/feed` is one click to a slow trace.

**Interviewer:** What's the error-budget policy when we burn it? And what's excluded from the budget?

---

## 3. Error-Budget Policy & Governance

**Candidate:** The policy is what makes the SLO real — without it, the number is decoration.

**Budget ownership:**
- **Product + Eng co-own** the budget. Product decides what "good" means (freshness SLI); Eng owns the measurement and the fix.

**Policy triggers:**

| Budget remaining (30d window) | Action |
|-------------------------------|--------|
| **> 50%** | Normal velocity. Feature launches proceed. |
| **25–50%** | **Caution:** reliability review required for risky launches. Extra canary bake time. |
| **10–25%** | **Freeze:** no new feature launches without VP sign-off. Team redirects 50% capacity to reliability debt. |
| **< 10%** | **Hard freeze:** only reliability fixes and rollback. Postmortem for every budget-consuming incident. |
| **0% (exhausted)** | **SLO miss** — executive review, customer comms if contractual, mandatory reliability sprint next quarter. |

**What's IN the budget:**
- All customer-impacting failures: 5xx, timeouts, latency SLO misses, bad deploys.

**What's OUT (explicit exclusions — must be pre-negotiated):**
- **Planned maintenance** with advance notice (max 4h/quarter, tracked separately).
- **Client bugs** causing retry storms from a single broken app version (tracked, but excluded if < 1% traffic and fix is client-side).
- **Upstream ISP outages** outside our control — but only if we have evidence (external status page + our multi-region unaffected). I'd rather include it and argue exclusion in the postmortem than silently erode trust in the metric.

**Weekly ritual:**
- **Error-budget review** (30 min): burn trend, top incidents, policy state, launch calendar vs budget.
- Published internally: "Budget: 68% remaining, 14 days left in window, on track."

**Interviewer:** Good. Now it's 2 AM. PagerDuty fires — FastBurn alert on the feed API. Walk me through the first 30 minutes.

---

## 4. Incident Response — Live Scenario

**Candidate:** I'll narrate this as I'd actually run it, with timestamps and decision points.

### T+0 — Alert fires

**FastBurn: burn_rate = 18× over 5m and 1h on `feed-service` availability.**

I'm incident commander (IC). First 60 seconds:

1. **Ack the page** — silence the repeat.
2. **Open the SLO dashboard** — confirm it's real, not a metric pipeline bug (check: is `valid_requests` non-zero? is the drop sudden or gradual?).
3. **Check deploy calendar** — any feed-service deploy in the last 30 min? *Yes — v2.14.3 rolled to 30% of fleet 18 minutes ago.*
4. **Open #incident-feed** Slack channel, post: "IC: [me]. Severity: P1. Suspect: deploy v2.14.3. Investigating."
5. **Assign roles:** IC (me), Ops Lead (rolls back), Comms (status page), Scribe (timeline).

### T+2 — Triage

**Ops Lead pulls up the four golden signals:**

- **Errors:** 5xx rate jumped from 0.02% → **0.9%** at T-18min. Confirmed: deploy-correlated.
- **Latency:** p99 went from 280ms → **1.2s** — users are getting errors *and* slowness.
- **Traffic:** Normal — not a DDoS, not a traffic spike. This is a **code regression**, not capacity.
- **Saturation:** CPU normal, but **connection pool to `social-graph-service` at 98%** — something in v2.14.3 is holding connections.

**Ops Lead pulls an exemplar trace:** `GET /feed` → feed-service → social-graph batch call → **timeout at 5s**. The new code path in v2.14.3 added an *unbounded retry loop* on social-graph timeouts.

**IC decision:** This is a **rollback candidate**, not a "fix forward" candidate. Error budget is burning at 18× — each wall-clock minute consumes 18/43,200 ≈ **0.04% of the monthly budget**.

### T+5 — Mitigate (rollback)

**Ops Lead:**
- **Rollback v2.14.3 → v2.14.2** across the fleet. Progressive: 30% already bad → roll that 30% first, confirm error rate drops, then roll the rest.
- **Circuit breaker on social-graph** — manually trip it to fail-fast while rollback propagates (prevents retry storm from amplifying load on a healthy-but-slow social-graph).

**IC:**
- **Do NOT scale up** — this isn't capacity, it's a bug. Scaling up adds cost, doesn't fix the retry loop.
- **Enable degradation flag:** `feed.drop_recommendations=true` — shed the droppable recs module to reduce fan-out width and give headroom during rollback.

### T+8 — Rollback complete on 30% canary

**Error rate on rolled-back pods: 0.03%** — back to baseline. Roll the remaining 70%.

### T+12 — Full rollback, error rate normalizing

- 5xx: **0.04%** (baseline).
- p99: **310ms** (slightly elevated — cache warming, acceptable).
- Burn rate: dropped from 18× → **1.2×** (residual tail).

**IC:** Downgrade to monitoring. Keep circuit breaker on social-graph for 30 min until we're confident. Post in channel: "Mitigated via rollback. Error rate normalized. Root cause: unbounded retry in v2.14.3. Postmortem tomorrow."

### T+15 — Comms

**Comms Lead:**
- Internal status: "Feed latency elevated 18 min, resolved via rollback. No data loss."
- External status page: only if customer-facing SLO was breached for > 10 min *and* contract requires it. At 18 min of 0.9% errors on 200K RPS, we consumed roughly `18 × 0.009 × 200K × 60 ≈ 1.94M bad requests` — about **0.75% of the monthly error budget** (18× burn × 18 min / 43,200 min window). *Budget still healthy — no customer comms required.*

### T+30 — Stabilize & handoff

- Confirm no metastable failure: retry rate back to normal, social-graph pool recovered to 40%.
- Freeze v2.14.3 — no re-deploy until root-cause fix + load test.
- Schedule postmortem within 48h.
- Update error-budget dashboard: **budget now at ~69%** (was 70% pre-incident; ~1% consumed).

**Interviewer:** Why rollback instead of fix-forward? And why trip the circuit breaker if social-graph is healthy?

---

## 5. Architecture — Resilience Layers (brief, for context)

**Candidate:** The feed path, and where each resilience layer sits:

```
[Client] → [CDN/Edge] → [API Gateway] → [Feed Service] → fan-out:
                                              ├── Post Store (essential)
                                              ├── Social Graph (essential)
                                              ├── Ranking (essential)
                                              └── Recommendations (droppable)
```

**Per-hop defenses (budgeted from p99, not defaults):**
- **Timeout:** social-graph p99 = 45ms → budget **150ms** (3× headroom), not 5s default.
- **Bulkhead:** social-graph gets its own connection pool (max 200 connections), so it can't starve post-store pool.
- **Circuit breaker:** trips at >50% errors over 10s window, min 20 requests. Opens → fail-fast → feed serves without graph enrichment (degraded, not down).
- **Retry:** max **2 retries**, exponential backoff with full jitter, **retry budget ≤ 10% of base traffic**. Only on idempotent reads. The v2.14.3 bug violated all of this — unbounded retries, no jitter, no budget.
- **Load shedding:** at 80% concurrency watermark, shed droppable modules first, then return 429 on prefetch requests.

**Degradation ladder for feed (pre-negotiated with PM):**
1. Drop recommendations → serve ranked core timeline.
2. Drop engagement counts → serve posts without like/comment counts.
3. Serve cached/stale feed (up to 5 min) with "feed may be stale" header.
4. Return 503 only if post-store itself is down — that's the essential path.

**Interviewer:** Pushback time. Three challenges.

---

## 6. Pushback Moments

### Pushback 1 — "99.95% is overkill for a feed. 99.9% is fine. You're wasting money."

**Candidate:** I'd push back by making the cost explicit, not by defending nines for their own sake.

- 99.9% = **43 min/month** budget. 99.95% = **22 min/month**. The difference is 21 min — about **2× the operational discipline**, not 10× the cost.
- The question is: **what does a minute of feed downtime cost?** If feed downtime blocks ad impressions and the revenue math says 1 min = $X, and X × 21 > the engineering cost of the tighter SLO, then 99.95% is justified. If not, I'd agree to 99.9% and *widen the budget* — but I'd want Product to sign the revenue impact, not just Eng to pick a round number.
- Where I'd hold firm: if there's a **contractual SLA** with enterprise API consumers at 99.95%, the internal SLO must be **stricter** than the external SLA (margin for measurement error + propagation delay). Internal 99.95% with a 99.9% external contract is actually *tight*.

### Pushback 2 — "Burn-rate alerting is too complex. Just page on error rate > 0.5%."

**Candidate:** A static 0.5% threshold has two failure modes:

1. **False positive:** a 30-second blip to 0.6% during a deploy self-heals — you've paged 5 engineers at 2 AM for nothing. At 200K RPS, 30 seconds of 0.6% is only ~36K bad requests — **0.003% of monthly traffic**. Not worth a page.
2. **False negative:** a chronic **0.08%** error rate never trips 0.5%, but at 0.08% vs 0.05% budget, burn rate = 1.6× — you'll miss the SLO by month-end without ever paging.

Burn-rate alerting catches both: the fast burn catches the spike *confirmed over two windows*, the slow burn catches the leak. The complexity is front-loaded in the alert config; the on-call experience is *better*, not worse, because pages mean "you're actually burning budget fast."

Where I'd simplify: if the team is small and the SLO is 99.9% (more forgiving), I'd start with fast-burn only and add slow-burn when we miss an SLO without a single page-worthy incident.

### Pushback 3 — "You rolled back in 12 minutes but users were suffering for 18. Why not faster?"

**Candidate:** Fair challenge. The 18-minute detection-to-mitigate window breaks down as:

- **~5 min** — canary deploy to 30% (intentional progressive rollout).
- **~3 min** — burn-rate alert fires and confirms (two-window policy).
- **~2 min** — IC triage, confirm deploy correlation.
- **~5 min** — rollback execution on 30% + confirm + roll rest.

**What I'd improve:**
1. **Automated rollback on SLO burn** — if burn_rate > 20× within 5 min of a deploy, auto-rollback without human in the loop. Saves the 2-min IC triage for obvious cases.
2. **Tighter canary** — 5% for 5 min, then 30%. The bug would have hit 5% first with less blast radius.
3. **Pre-deploy load test** with chaos injection on social-graph — the unbounded retry would have been caught in CI.

I'd defend the 12-min rollback *given* that we needed human confirmation — but I'd commit to auto-rollback for deploy-correlated fast-burn as the next investment. The goal isn't zero downtime; it's **minimize budget consumption per incident**.

**Interviewer:** How do you run the postmortem, and what changes come out of it?

---

## 7. Postmortem & Follow-Up Actions

**Candidate:** Blameless, timeline-driven, action-oriented.

**Postmortem structure:**

1. **Timeline** (minute-by-minute from scribe's log).
2. **Impact:** ~1% of monthly error budget consumed, ~1.94M bad requests, p99 elevated 18 min, no data loss.
3. **Root cause:** v2.14.3 added unbounded retries on social-graph timeout — violated retry-budget policy.
4. **Contributing factors:** no load test with downstream chaos; canary at 30% (too wide for a retry-behavior change); code review missed the unbounded loop.
5. **What went well:** burn-rate alert fired correctly; rollback was clean; degradation flag worked; circuit breaker limited blast radius on social-graph.
6. **What went poorly:** 18 min customer impact; no automated rollback; retry policy not enforced in CI/linting.

**Action items (with owners and dates):**

| Action | Owner | Due |
|--------|-------|-----|
| Add retry-budget linter (fail CI on unbounded retry) | Eng | 1 week |
| Automated rollback on deploy-correlated fast-burn | SRE | 2 weeks |
| Canary: 5% × 5min → 30% × 15min → full | Eng | 1 week |
| Chaos test in CI: social-graph timeout injection | Eng | 2 weeks |
| Update error-budget dashboard: 69% remaining — still in normal velocity zone (>50%) | IC | Done |

**Interviewer:** Wrap it up. 60 seconds.

---

## 8. Closing 60-Second Recap

**Candidate:** For a **home-feed API at 99.95% availability**:

1. **SLO = contract.** 22 min/month error budget. Slow = down. Latency folded into availability.
2. **Multi-window burn-rate alerts** — page on 14.4× fast burn (5m + 1h), ticket on 3× slow burn (6h). Static thresholds miss both spikes and leaks.
3. **Error-budget policy gates launches** — freeze at 25%, hard freeze at 10%. Budget is a release-gating number, not a dashboard decoration.
4. **Incident = budget transaction.** IC triages in 60s, rollback over fix-forward when burn is 18×, shed droppable features, don't scale up a code bug.
5. **Defense in depth:** budgeted timeouts, bulkheads, circuit breakers, retry budgets ≤ 10%, degradation ladder pre-negotiated with PM.
6. **Postmortem drives systemic fixes** — linter, auto-rollback, tighter canary, chaos CI.

The through-line: **reliability is a product function measured in minutes of budget, not a vibes-based "we try not to go down."** Every alert threshold, every policy trigger, and every incident decision is anchored to that 22-minute number.

**Interviewer:** Strong hire. Thanks.

---

### Why this transcript reads as STRONG HIRE
- **Quantified the SLO** into minutes, burn rates, and request-level impact — not hand-wavy "high availability."
- **Designed alerting with math** (14.4×, 3×, two-window) and defended against static thresholds.
- **Ran a realistic incident** with IC roles, timeline, rollback decision, and budget accounting.
- **Took pushback without ego** — agreed 99.9% might be fine *if Product signs the revenue impact*.
- **Connected to organizational policy** — budget freeze, postmortem actions, automated rollback as next investment.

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
