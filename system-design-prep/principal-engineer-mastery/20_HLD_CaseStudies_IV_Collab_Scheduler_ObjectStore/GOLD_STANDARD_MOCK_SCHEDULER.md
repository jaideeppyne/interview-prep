# Gold-Standard Mock Interview — Design a Distributed Job Scheduler (L6/L7)

> **Outcome:** STRONG HIRE — exactly-once *effect*, leader handoff, idempotency tokens.

---

**Interviewer:** Design a distributed job scheduler — cron-like and ad-hoc jobs, at-least-once delivery, but **exactly-once side effects**. Leader failover without duplicate runs. Go.

**Candidate:** I'll scope to **schedule → dispatch → execute → acknowledge**, with workers idempotent. The three load-bearing mechanisms: **single leader for dispatch**, **idempotency tokens per job run**, and **lease-based execution** so crash mid-run doesn't double-apply.

**Requirements:**
1. **Cron schedules** — `0 2 * * *` style, timezone-aware.
2. **One-off and delayed jobs** — run at `T`.
3. **At-least-once dispatch** — network fails; job may be delivered twice.
4. **Exactly-once effect** — payment, email, DB mutation must not duplicate.
5. **Leader handoff** — scheduler leader dies; new leader without missed or double firings.

**Assumptions:**
- **10M registered jobs**, **~50K dispatches/sec peak** (batch windows).
- **Workers horizontally scaled**, job duration seconds to hours.
- **Clock skew** across nodes — don't trust wall clock for correctness.

**Interviewer:** Architecture and the leader model.

**Candidate:**

```
                    ┌─────────────────────────────┐
                    │   Scheduler Leader (1 active)│
                    │   - scans due jobs           │
                    │   - assigns idempotency_token│
                    │   - publishes to queue       │
                    └──────────────┬──────────────┘
                                   │ lease via ZK/etcd
                    ┌──────────────┴──────────────┐
                    ▼                              ▼
            ┌──────────────┐              ┌──────────────┐
            │  Job Metadata │              │ Followers     │
            │  Store (SQL)  │              │ (standby,     │
            │  jobs, runs   │              │  hot standby) │
            └──────────────┘              └──────────────┘
                    │
         dispatch with (job_id, run_id, idempotency_token)
                    ▼
            ┌──────────────┐
            │  Task Queue   │  Kafka/SQS, partition by job_id
            └──────┬───────┘
                   ▼
            ┌──────────────┐
            │   Workers     │  pull, execute, ACK with token
            └──────────────┘
```

**Tables:**
```sql
jobs (job_id, cron_expr, next_run_at, payload, enabled)
job_runs (run_id PK, job_id, idempotency_token UNIQUE,
          scheduled_at, status: SCHEDULED|DISPATCHED|RUNNING|SUCCEEDED|FAILED,
          lease_owner, lease_expires_at, attempt)
```

**Leader election:** etcd lease `scheduler/leader` — holder runs scan loop. Followers idle. On death, lease expires (~5s), follower promotes.

**Scan loop (leader only):**
```sql
SELECT * FROM jobs
 WHERE enabled AND next_run_at <= NOW()
 FOR UPDATE SKIP LOCKED
 LIMIT 500;
```
For each: create `job_run` with new `run_id`, `idempotency_token = UUID()`, status `SCHEDULED`, compute `next_run_at` from cron **before** dispatch (prevents re-fire on retry). Publish to queue. Mark `DISPATCHED`.

**Interviewer:** Exactly-once effect — worker gets the message twice. How?

**Candidate:** **Idempotency token is the contract.** Message payload:

```json
{ "job_id", "run_id", "idempotency_token", "payload", "lease_duration_sec" }
```

**Worker protocol:**
1. **Claim run:** `UPDATE job_runs SET status='RUNNING', lease_owner=worker_id, lease_expires_at=NOW()+lease WHERE run_id=? AND status IN ('DISPATCHED','RUNNING') AND (lease_expires_at IS NULL OR lease_expires_at < NOW())` — one row updated or abort (another worker owns it).

2. **Execute with idempotent side effect:** worker calls downstream with `Idempotency-Key: {idempotency_token}`. Payment API, email service, or local **idempotency store** (Redis `SET token NX` or SQL unique on `effects(token)`).

3. **Complete:** `UPDATE job_runs SET status='SUCCEEDED' WHERE run_id=? AND lease_owner=?`. ACK queue message.

**Duplicate delivery:** second worker's claim fails (status SUCCEEDED) OR idempotency store rejects duplicate token → **no double effect**.

**At-least-once dispatch + idempotent execute = exactly-once effect.** We explicitly do NOT claim exactly-once delivery — we claim **deduplicated outcomes**.

**Interviewer:** Leader handoff — old leader dispatched 100 jobs, then died. New leader starts. Walk through.

**Candidate:** Case analysis:

**A) Dispatched to queue, not yet consumed:** Messages durable in Kafka — workers process normally. New leader doesn't re-fire because `job_runs` already exists with status `DISPATCHED` and `next_run_at` was advanced.

**B) Leader died before advancing `next_run_at`:** Transaction boundary matters. Leader does:
```
BEGIN;
  INSERT job_run (...);
  UPDATE jobs SET next_run_at = cron_next(...);
  COMMIT;
  publish_to_queue(...);  // after commit
```
If crash after commit but before publish → **orphan SCHEDULED run**. New leader's **reconciler** (runs every 30s):
```sql
SELECT * FROM job_runs
 WHERE status='SCHEDULED' AND scheduled_at < NOW() - 60s;
```
Re-publish or mark FAILED. No duplicate `next_run_at` fire because job row already advanced.

**C) Leader died mid-scan before commit:** no `job_run` row → job still due → new leader picks it up. **Single run** — correct.

**D) Split-brain prevention:** only lease holder scans. etcd lease TTL + fencing — old leader can't commit after lease loss if we add **fencing token** to DB writes (monotonic epoch from etcd). Optional at 50K/sec; mandatory if double-scan observed.

**Handoff timeline:** lease TTL 5s + follower campaign 1s → **~6s max gap** in new dispatches. Missed cron by 6s usually acceptable; SLO alarm on leader gap.

**Interviewer:** Long-running job — worker dies at 50%. Another worker?

**Candidate:** **Lease renewal + heartbeat.** Worker extends `lease_expires_at` every 30s while running. On death, lease expires; reconciler or another worker claims `RUNNING` with expired lease.

**Execution must be resumable OR safely retryable:**
- **Retryable:** re-run whole job if effect is idempotent (nightly aggregation).
- **Resumable:** checkpoint cursor in `job_runs.checkpoint`; new worker resumes.

**Poison pill:** after `attempt > 5`, status `FAILED`, alert, manual replay with **new** `idempotency_token` (new run_id) so ops can safely re-trigger.

**Interviewer:** Cron timezone — `0 9 * * *` in `America/Chicago`.

**Candidate:** Store `timezone` on `jobs` row. Compute `next_run_at` in that zone using `java.time` / `croniter` — persist as **UTC instant**. Leader scans UTC. DST gaps: skip or run immediately after gap per product rule; document in scheduler.

**Interviewer:** API surface — how do clients create and observe jobs?

**Candidate:**

```
POST   /v1/jobs
       { cron, timezone, payload, enabled }
       → { job_id }

POST   /v1/jobs/{id}/trigger-now   → { run_id, idempotency_token }

GET    /v1/jobs/{id}/runs?limit=20 → history

GET    /v1/runs/{run_id}           → { status, attempt, started_at, ... }
```

**Webhook callback** on terminal state optional — worker POSTs to customer URL with `idempotency_token` so customer dedupes too.

**Interviewer:** Kafka partition key — why `job_id`?

**Candidate:** **Ordering per job** — if two firings of same cron job must not overlap (singleton execution), partition by `job_id` + consumer concurrency 1 per partition guarantees serial consumption *per job*. Different jobs parallelize across partitions.

For **parallel fan-out jobs** (process 1M users), scheduler dispatches **child tasks** each with own `run_id` and token — parent job is map-reduce orchestrator, not one giant message.

**Interviewer:** Missed fire — leader down 6 minutes, cron was every 5 minutes. Catch up or skip?

**Candidate:** Product policy, documented per job:

| Mode | Behavior |
|---|---|
| `CATCH_UP_ONE` | run once on recovery (default billing) |
| `CATCH_UP_ALL` | enqueue all missed windows (audit exports) |
| `SKIP` | advance to next future slot (metrics sampling) |

Implementation: on leader start, for each job where `next_run_at < NOW()` by more than one period, apply policy **once** before entering normal scan loop. **`next_run_at` advancement is idempotent** — no duplicate if policy already applied.

**Interviewer:** Exactly-once effect walk-through — payment job, full timeline with duplicate message.

**Candidate:**

1. Leader creates `run_id=42`, `token=abc-123`, publishes to Kafka.
2. Worker W1 consumes, claims RUNNING, calls `POST /charge` with `Idempotency-Key: abc-123`.
3. Payment succeeds; W1 crashes before marking SUCCEEDED.
4. Kafka redelivers; Worker W2 consumes.
5. W2 claim: status still RUNNING, lease expired → W2 claims.
6. W2 calls `POST /charge` with same key → payment API returns **200 duplicate** (stored result).
7. W2 marks SUCCEEDED. **One charge.**

**Without idempotency key at step 6: double charge.** Token is load-bearing at **both** worker claim and downstream API.

**Interviewer:** Horizontal scale — 50K dispatches/sec, one leader can't scan 10M jobs.

**Candidate:** **Partitioned leadership:**

```
hash(job_id) % 32 → scheduler shard 0..31
Each shard: own etcd lease, own scan loop, disjoint job subset
```

Jobs table: `shard_id` column on insert. Each shard scans `WHERE shard_id = ? AND next_run_at <= NOW() LIMIT 500`. **32 leaders** × 500 per tick × 10 ticks/sec = **160K dispatches/sec** headroom.

**Interviewer:** Observability?

**Candidate:**
- **dispatch_lag** = `NOW() - next_run_at` for overdue jobs — SLO p99 < 30s.
- **orphan_scheduled_count** — reconciler backlog.
- **idempotency_collision_rate** — should be near zero except retries.
- **leader_epoch** metric — detect flapping election.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **Single leader dispatch** — simple correctness for `next_run_at`. *Trade-off:* 6s failover gap; vertical scan limit (~50K/sec with batching).

2. **job_run row + idempotency_token** — exactly-once effect without exactly-once queue. *Trade-off:* metadata DB write per dispatch.

3. **Transactional advance of next_run_at before publish** — prevents double cron fire. *Trade-off:* orphan SCHEDULED needs reconciler.

4. **Lease-based worker claim** — crash recovery without duplicate RUNNING. *Trade-off:* lease renewal traffic on long jobs.

5. **FOR UPDATE SKIP LOCKED** — leader scale-out via multiple partition leaders sharded by `hash(job_id) % N` if single leader insufficient — each shard has own etcd lease.

**One-liner:** One leader assigns each firing a unique idempotency token and advances the schedule in the same transaction; workers prove exactly-once *effects* by claiming leases and passing that token to every side effect.

**Interviewer:** Thanks — strong.

**Candidate:** Thank you — schedulers are logs + leases + idempotency keys; the queue is allowed to lie if the token doesn't.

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
