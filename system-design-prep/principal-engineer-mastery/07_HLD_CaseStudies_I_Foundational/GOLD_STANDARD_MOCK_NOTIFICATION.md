# Gold-Standard Mock Interview — Design a Notification System

> **Level:** FAANG Principal / Staff (L6/L7) System Design
> **Verdict modeled:** STRONG HIRE
> **Format:** Realistic transcript. **Interviewer** drives prompts and probes; **Candidate** responds in the first person as the ideal performer — structured, opinionated, trade-off-driven.
> **Focus:** OTP reliability vs. 50M marketing blast, Kafka isolation, idempotency, QoS tiers.

---

**Interviewer:** Let's design a notification system. Internal services need to send messages to users across email, SMS, and push. Take it wherever you want.

**Candidate:** Good problem — it looks like a queue-and-send pipeline until you hit the failure modes. Before I draw anything, I want to scope what "notification" means here, because the architecture is really a **multi-SLA fan-out system** disguised as one product. I'll ask clarifiers, size it, then commit to the pipeline, the idempotency story, and the isolation between reliability tiers — that's where these designs live or die.

**Interviewer:** Go ahead.

**Candidate:** Functional questions:

1. **Channels?** I'll assume **email, SMS, and push** (APNs/FCM). In-app inbox is a nice-to-have I'll mention but not deep-dive.
2. **Who triggers?** Many internal services — auth (OTP), billing, product, marketing. One platform API, not each team wiring providers directly.
3. **User preferences?** Opt-outs, quiet hours, per-channel preferences — I'll assume yes for compliance, especially on marketing.
4. **Templating?** Yes — parameterized templates with per-user substitution.

Non-functional:

5. **Reliability tiers.** This is the signature question. I'll assume we have **transactional/OTP** (must arrive in seconds, paging on miss) and **marketing** (best-effort, droppable under load). Same infrastructure, different SLAs.
6. **Scale.** I'll size for a large consumer platform — millions of DAU, periodic blast campaigns.
7. **Provider constraints.** Third-party quotas (Twilio, SendGrid) are hard ceilings we must respect.

**Interviewer:** Good. Assume OTP must land in **<5 seconds p99**, marketing can be delayed hours. We need to blast **50 million users** for a campaign without breaking OTP. Multi-channel, preferences, templates. Providers have per-second rate limits. Where do you start?

**Candidate:** Perfect — that OTP-vs-marketing tension is the design. Let me lock assumptions:

- **Single Notification API** for all internal callers; they pass channel, template, recipient, payload, and a **priority tier**.
- **At-least-once ingestion** from callers; **effectively-once delivery** via idempotency at the worker layer.
- **Three QoS tiers:** Tier-0 (OTP/security), Tier-1 (transactional — receipts, password reset), Tier-2 (marketing/promotional).
- **Kafka** as the durable buffer between ingest and egress, with **physically separate topics per tier** so a 50M blast can never starve OTP.
- **Provider rate-shaping** at egress — token buckets sized to contracted quotas.
- **Circuit breakers + failover** across primary/secondary providers per channel.

The headline: one pipeline, **encoded SLAs in queue topology + consumer weights + retry policy**, not in hope.

---

## Estimation

**Interviewer:** Size it.

**Candidate:** Let me size steady-state and the blast, because they stress different parts.

**Steady-state OTP/transactional:**
- 50M DAU, assume 0.5 OTP-like events/user/day (login, 2FA, password reset) → **25M transactional/day**.
- 25M / 86,400 ≈ **~290/sec average**, peak ~**3K/sec** (morning login spike).

**Marketing blast:**
- **50M recipients**, produced in ~60 seconds at campaign launch → **~833K messages/sec ingest** if we naively enqueue everything at once. We won't — we'll rate-shape at ingest too — but the queue must absorb the burst.
- Provider ceiling: say SendGrid **5,000 email/sec** contracted. Raw drain time = 50M / 5,000 = **10,000 sec ≈ 2.8 hours** on one provider lane. Acceptable for marketing; unacceptable if OTP shares that lane.

**Storage:**
- Queue message = pointer to payload (~50 bytes metadata + reference to template render). 50M × 50B ≈ **2.5 GB** queue metadata if we store payload by reference, not inline. Critical: **don't put 50M full bodies in Kafka** — store rendered body in object store or a compact KV, queue carries `notification_id` only.

**Idempotency store:**
- Keys live for dedupe window (OTP: 5 min; marketing: 24h). Peak 3K OTP/sec × 300s window × ~100B/key ≈ **~90 MB** hot — trivial in Redis.

Takeaway: steady-state is easy; the blast is a **backpressure + isolation** problem, not a raw throughput problem.

---

## Architecture

**Interviewer:** Draw it.

**Candidate:**

```
  Internal Services (auth, billing, marketing, ...)
            |
            v
  +---------------------+
  |  Notification API   |  validate, enrich, assign tier,
  |  (sync accept)      |  mint idempotency_key, return 202
  +----------+----------+
             |
             | route by tier
     +-------+--------+-------------+
     v        v        v             v
 [Kafka:    [Kafka:   [Kafka:     [Preference/
  tier-0]   tier-1]   tier-2]      Suppression svc]
  OTP       txn       marketing    (opt-out, quiet hours)
     |        |        |
     v        v        v
  +------------------------------------------+
  |  Processor Workers (per-tier pools)      |
  |  1. claim idempotency key (SET NX)       |
  |  2. render template                      |
  |  3. check preferences / suppression      |
  |  4. hand to egress scheduler             |
  +--------------------+---------------------+
                       |
                       v
  +------------------------------------------+
  |  Egress Rate Limiter (per-provider       |
  |  token buckets) + Circuit Breakers       |
  +--------------------+---------------------+
                       |
          +------------+------------+
          v            v            v
     [SendGrid]   [Twilio]    [FCM/APNs]
     primary      primary      primary
          |            |            |
          v            v            v
     [Mailgun]    [Plivo]      (secondary)
     fallback     fallback
```

**Request path for OTP (Tier-0):**
1. Auth service calls `POST /v1/notifications` with `tier=0`, channel=sms, template=otp, `idempotency_key=hash(user+event+window)`.
2. API validates, writes to **`notifications.tier-0` Kafka topic**, returns **`202 Accepted`** with `notification_id` in <10ms. Caller is decoupled from provider latency.
3. Dedicated **Tier-0 worker pool** (weighted 10× over Tier-2) picks up immediately.
4. Worker **claims** idempotency key in Redis (`SET key NX EX 300`). If claim fails → duplicate, drop silently.
5. Worker renders template, checks suppression (OTP bypasses marketing opt-out but respects "invalid number" blocks).
6. Egress scheduler pulls a token from **Twilio Tier-0 bucket** (reserved capacity, never shared with marketing), sends SMS.
7. On success, persist `sent` record. On failure after retries → **page on-call** (OTP miss is a Sev-1).

**Marketing blast (Tier-2):**
- Marketing service submits 50M logical notifications. API batches into Kafka **`tier-2`** topic with partition keys by `user_id % N` for parallelism.
- **Separate worker pool** drains at provider-limited rate. Surge sits in Kafka for hours — by design.
- No paging on individual failures; aggregate failure rate >1% triggers alert. DLQ for poison messages.

**Interviewer:** Why 202, not synchronous send?

**Candidate:** Because synchronous send couples caller latency to a flaky third party. Auth's `verify-otp` endpoint shouldn't block 800ms on Twilio. The queue is what gives us buffering, retries, failover, and rate-shaping. For Tier-0 I still care about *delivery* latency, not *API* latency — and the queue adds only milliseconds if the Tier-0 topic is lightly loaded, which isolation guarantees.

---

## Idempotency — the correctness story

**Interviewer:** Walk me through idempotency. A retry storm must not send five OTPs.

**Candidate:** At-least-once is guaranteed at every hop — Kafka redelivers, workers crash mid-send, callers retry on timeout. So duplicates are *expected*, not exceptional.

**Idempotency key construction:**
- Caller supplies or we derive: `key = hash(user_id + template_id + logical_event_id + dedupe_window_bucket)`.
- For OTP specifically: also enforce **"active OTP exists for user"** — if an unexpired OTP was sent in the last 60s, reject the new send (return 409 or no-op). This catches double-tap UX, not just transport retries.

**Claim-before-send pattern:**
```
1. Worker receives message with idempotency_key K
2. Redis: SET K "claimed" NX EX 300
   - NX fails → already processed or in-flight → DROP (ack Kafka, done)
   - NX succeeds → we're the winner
3. Send to provider (with provider-side idempotency header if supported)
4. On confirmed delivery → SET K "sent" (or write to sent_log table)
5. On ambiguous failure → do NOT delete K; let retry re-attempt send
   but claim prevents parallel duplicate sends
```

**Proof:** Only one worker can win `SET NX` per key. Retries either see `sent` and skip, or re-drive a single in-flight send. At-least-once transport becomes effectively-once *delivery*.

**Interviewer:** What if the worker crashes after send but before marking sent?

**Candidate:** The provider may have delivered; Kafka will redeliver. Second attempt: claim fails if TTL hasn't expired (still "claimed"), so we don't double-send immediately. If TTL expired, we check the **sent_log** (durable, keyed by idempotency_key) before re-sending. For OTP, I'd also query provider delivery status by message SID if available. The sent_log is the durable backstop; Redis claim is the hot-path concurrency gate.

---

## Kafka isolation — OTP vs 50M blast

**Interviewer:** This is the crux. Shared infrastructure, 50M marketing blast, OTP must not slip. Convince me.

**Candidate:** Isolation is **physical**, not logical priority flags on one queue. Five mechanisms:

**1. Separate Kafka topics per tier** (`tier-0`, `tier-1`, `tier-2`). A 50M message surge goes to `tier-2` only. Tier-0 topic stays at ~3K/sec — a different planet.

**2. Separate consumer groups with weighted allocation.** Tier-0 pool: 200 workers. Tier-2 pool: 50 workers. Even if Tier-2 Kafka is backed up 50M deep, Tier-0 consumers never read from that topic. Zero contention.

**3. Reserved provider quota.** Twilio contract: 500 SMS/sec total. I allocate **100/sec reserved for Tier-0** (never borrowable), **400/sec for Tier-1+2**. Marketing can't consume OTP's tokens because they're different token buckets with hard floors.

**4. Ingress rate cap on Tier-2.** Marketing API can't dump 833K/sec into Kafka. Ingest controller admits Tier-2 at **provider drain rate** (e.g., 5K/sec), returns `202` with batch job ID. The 50M lands over ~2.8 hours — acceptable for marketing, protects Kafka disk and downstream.

**5. Backpressure cascade.** If Tier-0 queue depth exceeds threshold (say, >1000 messages), **pause Tier-2 ingress entirely** until depth recovers. OTP survival trumps marketing throughput.

**Interviewer:** **Pushback:** That's three separate pipelines in disguise. Why not one topic with priority headers?

**Candidate:** Fair challenge. Priority headers on a single Kafka topic *don't work* the way people imagine — Kafka consumers read in offset order per partition; a priority byte in the header doesn't let you skip ahead of 50M older messages in the same partition. You'd need a priority queue, which Kafka isn't. Separate topics *are* the standard production pattern (Uber, LinkedIn, etc. use priority lanes). I'd rather own three topics than pretend one topic has priority semantics it lacks.

---

## Provider egress — rate-shaping, failover, DLQ

**Interviewer:** Provider goes down mid-blast. What happens?

**Candidate:** Each provider client is wrapped in a **circuit breaker**. After error-rate threshold (e.g., 50% failures in 30s), breaker opens → traffic routes to **secondary provider** instantly. Half-open probes every 60s to recover.

**Retry policy by tier:**
- **Tier-0:** 3 fast retries with jitter (100ms, 500ms, 2s), then failover provider, then page. Total budget: <5s p99.
- **Tier-2:** exponential backoff (1m, 5m, 30m), max 5 attempts, then **DLQ**. No paging per message.

**DLQ:** Non-retryable errors (invalid email, unsubscribed) go straight to DLQ with reason code. Retryable exhaustion lands in DLQ for manual replay. Zero silent loss.

**Interviewer:** **Pushback 2:** You're over-engineering. Just use SendGrid's batch API and call it a day.

**Candidate:** SendGrid's batch API solves *their* ingress, not *our* fan-out orchestration. We still need: (a) idempotency when auth retries the OTP call, (b) preference/suppression gating before send, (c) failover when SendGrid 429s, (d) isolation so billing receipts don't queue behind 50M marketing emails. The batch API is one egress optimization I'd use inside the Tier-2 email worker — it doesn't replace the platform. I'd ship v1 with one provider per channel and add failover when we see real outage data, but idempotency and tier isolation are day-one — without them, the first retry storm or marketing blast breaks OTP, and that's a trust incident, not a perf incident.

---

## Preferences, compliance, observability

**Interviewer:** Quick pass on preferences and how you know it's working.

**Candidate:** **Preference service** consulted in the worker *after* claim, *before* send: channel opt-outs, per-category subscriptions (marketing vs transactional), quiet hours (defer, don't drop — re-queue for next window unless Tier-0). **Global suppression list** (hard bounces, complaints, legal DNC) checked on every send.

**Observability:**
- Per-tier: queue depth, consumer lag, delivery latency p50/p99, provider error rate.
- **OTP-specific SLO dashboard:** p99 delivery <5s, miss rate <0.01%. Breach → page.
- Idempotency dedup rate (high = caller retry storm, not necessarily bad).
- Circuit breaker state per provider.

**Audit:** Immutable `sent_log` — notification_id, user, channel, template, provider_ref, timestamp. Regulatory and support queries.

---

## Template rendering and the 50M blast

**Interviewer:** 50M marketing emails each with personalized `{first_name}`. Where does rendering happen?

**Candidate:** Three options, one winner at blast scale:

1. **Render at API ingest** — 50M renders upfront. CPU-bound, blocks ingest, stores 50M rendered bodies. Bad.
2. **Render in worker at send time** — 50M renders spread over 2.8 hours. ~5K/sec render rate. Manageable with a **template render pool** (stateless, horizontally scaled).
3. **Pre-render + cache for bulk** — marketing uploads recipient list; batch job pre-renders into object store keyed by `notification_id`; workers fetch pre-rendered body at send time. Best for known blasts.

I'd use **(2) for ad-hoc**, **(3) for planned 50M campaigns**. Template engine is stateless (Jinja/Mustache); render farm scales independently of Kafka consumers. Payload in queue stays a pointer: `{notification_id, template_id, user_id, params_hash}`.

**Memory math:** 50M × 2KB rendered body = 100 GB if stored inline. By reference: 50M × 50B pointer = **2.5 GB** in Kafka. Always store by reference.

---

## Multi-channel routing

**Interviewer:** Same notification to email + push + SMS?

**Candidate:** API accepts `channels: [email, push, sms]`. Router fans out to **one Kafka message per channel** (not one message with three sends). Why: channels have different provider quotas, retry policies, and failure modes. Email failure shouldn't block SMS OTP.

Each channel message carries the same `idempotency_key` suffix: `key:email`, `key:sms`. Claim is per-channel — a retry dedupes email without suppressing SMS.

**Channel selection logic:** Respect user preferences per channel. If user opted out of marketing email but not push, fan-out hits push only. OTP bypasses marketing opt-out (legal/functional necessity) but never bypasses invalid-destination suppression.

---

## Closing recap

**Interviewer:** Wrap it up.

**Candidate:** **One breath:** A tiered notification platform — single API, **separate Kafka topics and worker pools per QoS tier** so a 50M marketing blast can't starve OTP, **claim-before-send idempotency** (Redis NX + durable sent_log) turning at-least-once into effectively-once delivery, **per-provider token-bucket rate-shaping** with reserved OTP capacity, **circuit breakers + secondary providers + DLQ** for failure, and **202-async** decoupling callers from provider latency.

**Three trade-offs I'd defend:**
1. **Separate topics vs. one queue:** real isolation costs ops overhead; one queue with "priority" is a lie at Kafka's consumer model. I pay the topic tax for OTP safety.
2. **Sync OTP send vs. async:** async adds ~10ms but buys retries, failover, and shaping. The 5s SLO is on *delivery*, not API RTT — async wins.
3. **Marketing delay vs. infrastructure protection:** admitting 50M over 2.8 hours instead of 60 seconds feels slow to marketing, but protects Kafka, providers, and OTP. Product gets a progress bar; engineering gets stability.

**Interviewer:** Strong answer. Thanks.

**Candidate:** Thank you. If we had more time, I'd go deeper on the **template rendering farm** (pre-render vs. render-at-send for 50M), **cross-region failover** for Tier-0, and the **exact backpressure algorithm** for pausing Tier-2 ingress.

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
