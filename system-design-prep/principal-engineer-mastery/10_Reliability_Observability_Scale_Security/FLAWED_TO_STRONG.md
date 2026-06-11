# Flawed to Strong — Reliability, Observability, Scale & Security

Use these drills after reading the mock. Each weak answer is a quote interviewers actually hear; the pushback is what they say next.

---

## Drill 1: Trillion vs billion in error-budget math

**Weak answer:**

> At 200K RPS peak, we serve about 518 trillion requests per month.

**Why it fails:**

200K × 86,400 × 30 ≈ **5.18×10¹¹ ≈ 518 billion**, not trillion — off by **1000×**. Error-budget math is done in **minutes of bad requests per month**; wrong volume breaks budget sizing and burn-rate denominators.

**Interviewer pushback:**

> 99.95% SLO over 30 days — how many minutes of error budget? Show the request volume you used.

**Strong repair:**

518B requests/month at 99.95% → budget = 0.05% × (200K × 86,400 × 30) bad requests, or work in minutes: 99.95% ≈ **21.6 min/month** downtime equivalent. State units; sanity-check against 10⁵ seconds/day.

**One-sentence lesson:**

Billion vs trillion is a three-zero interview killer — carry exponents when sizing error budgets.

---

## Drill 2: Burn-rate math hand-wave

**Weak answer:**

> We'll alert when we're burning error budget too fast.

**Why it fails:**

Without numeric burn-rate thresholds, "too fast" is unactionable. Google SRE workbook: **burn rate = current error rate / tolerated error rate**. Multi-window AND prevents flapping and slow leaks.

**Interviewer pushback:**

> SLO is 99.9% — 43.2 minutes budget per 30 days. Error rate jumps to 1% for an hour. How fast are we burning budget, and do you page?

**Strong repair:**

Tolerated = 0.1%. At 1% error, burn = 1/0.1 = **10×**. Page on **14.4× over 1h** (budget gone in ~2 days) AND **5m short window**; ticket on **3× over 6h**. Tie alerts to budget consumption, not gut feel.

**One-sentence lesson:**

Burn rate turns SLO into a speedometer — page on fast budget consumption, ticket on slow leaks.

---

## Drill 3: Static error-rate threshold alerting

**Weak answer:**

> Page when error rate > 0.5% or p99 > 500ms.

**Why it fails:**

Static thresholds **page on noise** (brief blips that self-heal) and **miss slow leaks** (0.2% errors for 6 hours quietly exhausts budget). They ignore traffic volume — 0.5% at 10 RPS vs 200K RPS is different budget impact.

**Interviewer pushback:**

> Error rate is 0.3% for 8 hours — steady, not spiky. Your 0.5% threshold never fires. Do we miss SLO?

**Strong repair:**

Replace with **multi-window multi-burn-rate** on SLI: page 14.4× (5m ∧ 1h), ticket 3× (30m ∧ 6h). Dashboards show **budget remaining** and burn trend. Runbooks tied to user-visible symptoms (feed empty, not "CPU high").

**One-sentence lesson:**

Static thresholds confuse symptom with SLO — burn-rate alerts page on customer impact rate, not arbitrary percentages.

---

## Drill 4: AZ failover without overload math

**Weak answer:**

> We're N+1 across 3 AZs — losing one AZ is fine, we fail over automatically.

**Why it fails:**

At **70% steady-state util** across 3 AZs, losing 1 AZ leaves 2/3 capacity → survivors at **70% ÷ 2/3 ≈ 105%** — immediate overload, cascading timeouts, not graceful failover.

**Interviewer pushback:**

> One AZ goes dark during peak. You have no load shedding configured. Walk me through minute 1.

**Strong repair:**

Pre-provision **N+2**, target **60–70% util** at peak including failover headroom. **Load shedding** tiers (drop recommendations before core feed). Warm caches in surviving AZs. Game-day drill with AZ loss. Define RTO/RPO per tier.

**One-sentence lesson:**

Failover math: surviving_capacity = steady_util ÷ (1 − lost_fraction) — above 100% means outage, not resilience.

---

## Drill 5: "Add monitoring and alerts"

**Weak answer:**

> We'll add Datadog monitoring and PagerDuty alerts on the service.

**Why it fails:**

Monitoring without **SLIs, SLOs, and symptom-based pages** produces alert fatigue. Dashboards of CPU don't tell on-call what users experience.

**Interviewer pushback:**

> On-call gets 40 alerts/night. Feed is broken. Which alert do they trust?

**Strong repair:**

Define SLIs (availability = successful feed loads / total; latency = proportion < 200ms). SLO 99.95%. **RED** per endpoint + **four golden signals**. Exemplar-linked traces. Page only on burn-rate; ticket on saturation trends. Runbook: "feed empty" → check timeline-service circuit breaker.

**One-sentence lesson:**

Observability starts with user-visible SLIs — infrastructure metrics support diagnosis, not paging.

---

## Drill 6: Active-active multi-region hand-wave

**Weak answer:**

> Deploy active-active in 3 regions for HA.

**Why it fails:**

Active-active without **data ownership, conflict semantics, and failover triggers** creates split-brain writes and reconciliation nightmares. Cross-region sync adds 70–150ms RTT on strong writes.

**Interviewer pushback:**

> User updates cart in US, partition, updates cart in EU. Merge how — last-write-wins, sum, max?

**Strong repair:**

Per-entity: **single-region write ownership** for ledger; **async replication** with conflict rules for soft state (cart: sum-with-cap). Routing via GeoDNS + health checks. State RTO/RPO, cost, and **PACELC** trade explicitly.

**One-sentence lesson:**

Multi-region is a data-ownership design — active-active without merge semantics is two systems writing conflicting truth.

---

## Drill 7: Error budget as vanity metric

**Weak answer:**

> We have 99.95% SLO — that's our error budget.

**Why it fails:**

SLO without **governance** is a poster. Error budget must **gate releases**: budget exhausted → freeze risky deploys, focus on reliability. Budget is shared currency between product and infra.

**Interviewer pushback:**

> Error budget is 80% consumed on day 12 of the month. Marketing wants a big-bang feature launch. Your call?

**Strong repair:**

Policy: >50% consumed → canary only; >75% → freeze except fixes; exhausted → incident mode. Track budget burn in sprint reviews. Product trades feature velocity against reliability explicitly.

**One-sentence lesson:**

Error budget is a spending account — if it doesn't block deploys, it doesn't exist.

---

## Drill 8: Security afterthought

**Weak answer:**

> We'll add auth and TLS at the end.

**Why it fails:**

Security needs **threat modeling**, data classification, secrets rotation, audit, abuse limits, and dependency risk — bolted-on auth misses IDOR, SSRF, rate-limit bypass, and PII retention.

**Interviewer pushback:**

> Attacker guesses sequential short codes and scrapes private campaign links. TLS stopped that?

**Strong repair:**

Authn/authz per resource, non-guessable codes or access controls on vanity URLs, rate limits per IP/key, audit log for admin actions, secrets in KMS, dependency scanning, GDPR deletion path. Shift-left in design review.

**One-sentence lesson:**

Security is a property of the data model and API contract — TLS encrypts the hole, it doesn't close it.