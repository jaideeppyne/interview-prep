# Flawed to Strong — Developer Platform & Observability

Use these drills after reading the mocks. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: `user_id` as metric label

**Weak answer:**

> Add `user_id` label so we can debug each user in Prometheus.

**Why it fails:**

Cardinality explodes — 100M users × N metrics × labels = unusable TSDB; ingestion cost and query latency collapse before QPS does.

**Interviewer pushback:**

> Support says "debug user 847291" — if not metrics, what?

**Strong repair:**

Metrics stay **low-cardinality** (service, route, status); per-user investigation via **sampled logs/traces** with `user_id` field, access controls, and retention policy; cardinality budgets per tenant.

**One-sentence lesson:**

Metrics aggregate; logs/traces investigate — never invert the cardinality model.

## Drill 2: Feature flag RPC per request

**Weak answer:**

> Every service calls the feature-flag API synchronously on each request.

**Why it fails:**

Adds latency tail and makes the control plane a global production dependency — one outage flips every service.

**Interviewer pushback:**

> Control plane is down for 30s — do payments stop?

**Strong repair:**

SDK evaluates locally from **cached rules**; control plane streams/polls updates; **last-known-good** on failure; define per-flag fail-open vs fail-closed (kill switch ≠ experiment flag).

**One-sentence lesson:**

Control planes configure; data planes decide locally — never put a sync RPC on the hot path.

## Drill 3: CI workers without sandboxing

**Weak answer:**

> Build workers run `npm test` / `gradle build` on shared VMs with repo access.

**Why it fails:**

Build scripts are **untrusted code** — PR from a fork can exfiltrate secrets, poison artifacts, or pivot to prod credentials.

**Interviewer pushback:**

> Malicious `postinstall` script in a PR — blast radius?

**Strong repair:**

Ephemeral container/VM per job, **scoped secrets** (OIDC, short-lived tokens), network egress deny-by-default, signed artifacts with **provenance** (SLSA), separate trusted deploy keys from build keys.

**One-sentence lesson:**

CI executes arbitrary code — treat workers like hostile multi-tenant, not trusted cron boxes.

## Drill 4: Index every log field

**Weak answer:**

> Full-text index all log lines for instant search on anything.

**Why it fails:**

Indexing cost scales with volume × field count; 5 TB/day of fully indexed logs is economically and operably brutal.

**Interviewer pushback:**

> Engineer searches `trace_id=abc` across yesterday — how without full index?

**Strong repair:**

Index **bounded fields** (timestamp, service, level, trace_id, status); store raw logs in cheap object storage; query indexed columns first, fetch raw on hit; hot tier 7d, cold archive 90d.

**One-sentence lesson:**

Log platforms index keys, store blobs — not the reverse.

## Drill 5: Head-based sampling only

**Weak answer:**

> Sample 1% of traces at ingress randomly.

**Why it fails:**

Misses rare slow requests and errors — the traces you need most for tail debugging are statistically unlikely in 1% head sampling.

**Interviewer pushback:**

> p99 latency doubled last week — your 1% sample shows nothing. Now what?

**Strong repair:**

**Tail-based sampling**: buffer spans, decide keep/drop after seeing outcome; always retain errors, high-latency, and critical flows; correlate trace_id into logs/metrics.

**One-sentence lesson:**

Sample on outcome for debugging tails, not on arrival for saving bytes.

## Drill 6: Average p99 across hosts

**Weak answer:**

> Datacenter p99 = average of per-host p99s.

**Why it fails:**

Percentiles are not additive — averaging p99s hides the worst host and misstates user-visible tail (cross-cutting error flagged in STRICT_REVIEW_V2).

**Interviewer pushback:**

> Host A p99=50ms, Host B p99=200ms — is datacenter p99 125ms?

**Strong repair:**

Compute percentiles on the **merged latency histogram** or use a t-digest/sketch at aggregator; for SLOs, alert on **burn rate** per service, not averaged percentile fiction.

**One-sentence lesson:**

You cannot average percentiles — merge distributions or use mergeable sketches.

## Drill 7: Kill switch fail-open by default

**Weak answer:**

> If flag service is unreachable, enable all features so prod keeps working.

**Why it fails:**

Wrong for kill switches — a bad deploy you were trying to disable stays live; conflates experiment flags with safety valves.

**Interviewer pushback:**

> New checkout code is melting DB — flag service is down. Your default helps or hurts?

**Strong repair:**

Per-flag policy: **kill switches fail closed** (disable risky path); experiments may fail open to last-known-good variant; document explicitly in flag metadata; test failover in game days.

**One-sentence lesson:**

Fail-open vs fail-closed is a product-safety decision per flag, not a global default.

## Drill 8: Metrics system without cardinality guardrails

**Weak answer:**

> Ingest everything agents emit; sort out bad labels later.

**Why it fails:**

One deploy adding `url` label can create millions of series and take down the TSDB before "later" arrives.

**Interviewer pushback:**

> Tenant ships `request_id` as label — what breaks first?

**Strong repair:**

Ingestion gateway enforces **cardinality budgets** per tenant/service; reject/quarantine high-cardinality labels; expose cardinality dashboards; alert on series growth rate before disk fills.

**One-sentence lesson:**

Observability platforms fail from cardinality long before they fail from sample QPS — gate at ingest.