# Gold-Standard Mock Interview — Casual Game Leaderboard (10M DAU) (L6/L7)

> **Focus:** Redis ZSET sharding, approximate tail rank.

---

**Interviewer:** Design a global leaderboard for a casual mobile game — 10M DAU, top-100 display, "my rank" query. Sub-100ms. Go.

**Candidate:** Read-heavy, write-heavy score updates, **skewed score distribution** — I'll use **Redis Sorted Sets (ZSET)** sharded by score range or user_id, with **exact top-K** and **approximate tail rank** so we don't O(N) the long tail.

**Assumptions:**
- **10M DAU**, **~50M registered players**.
- **~20 score updates/player/session** → **~200M updates/day** ≈ **~2.3K writes/sec avg**, peak **~20K/sec** (event windows).
- **Queries:** top-100 global (hot), "rank around me" (common), full exact rank (rare).
- **Score:** non-negative integer, monotonic increase only (classic arcade).

**Interviewer:** Why ZSET and how do you shard it?

**Candidate:**

**Redis ZSET** gives:
- `ZADD` — O(log N)
- `ZREVRANGE 0 99` — O(log N + 100) top 100
- `ZREVRANK user` — O(log N) exact rank

**Problem:** single ZSET at 50M members — ~5–8 GB RAM, single-threaded Redis ~100K ops/sec ceiling, **hotspot**.

**Sharding strategy — hybrid:**

```
Tier 0: Global Top-K Cache (exact)
  Redis key: leaderboard:top100
  Refreshed every 1–5s from Tier 1

Tier 1: Score-band shards (exact within band)
  leaderboard:shard:{band_id}
  band_id = floor(log2(score + 1)) or fixed ranges
  [0-999], [1000-9999], [10000-99999], ...

Tier 2: Per-user rank approximation (tail)
  user:{id} → { score, approx_rank, band_id }
```

**Write path:**
1. `ZADD leaderboard:shard:{band(user_score)} user_id score` — always update user's band.
2. If score crosses band boundary, `ZREM` old band.
3. Async: if score enters **global top ~10K**, also `ZADD leaderboard:global_top10k`.

**Read — top 100:** serve from `leaderboard:top100` cache — **O(1)**, refreshed by background worker scanning `global_top10k` or merge of top bands.

**Read — my rank (tail player, rank 2M):**

**Exact `ZREVRANK` on 50M member ZSET = too slow + wrong shard.**

**Approximate tail rank:**
1. Know user's `score` and `band_id`.
2. **Prefix sums across bands:** precomputed `band_counts` and `band_higher_score_mass` in Redis:
   - `rank_approx = 1 + sum(users in higher bands) + ZREVRANK within band`
3. Bands above are **exact aggregates** (small number of bands ~20); within-band rank is O(log N_band) where N_band << 50M.

**Accuracy:** exact if bands are fine-grained enough; error bounded by band width. For `[10000-10999]` band with 500K users, intra-band ZREVRANK is exact; cross-band count is exact; **only ambiguity at band boundaries** — acceptable for "you're ~#2,147,382".

**Interviewer:** Make approximate rank concrete — player score 5,432, true rank 8,901.

**Candidate:**
- Bands: `[0-999]`, `[1000-4999]`, `[5000-9999]`, `[10000-19999]`, ...
- Precomputed:
  - `higher_than_5432 = count(10000+) + count(5000-9999 with score>5432)` via band metadata + ZSET count queries cached every 30s.
  - `within_band = ZREVRANK leaderboard:shard:5000 user` → say rank 210 within band.
- `approx_global_rank = higher_than_5432 + 210 + 1`.

**Refresh band aggregates:** cron every 30s `ZCARD` per band — cheap. **Not on write path.**

For **top 10K players:** maintain exact global ZSET `leaderboard:exact_top10k` — trim on insert. "My rank" for top players is **exact** via `ZREVRANK` on 10K set + offset 0.

**Interviewer:** 20K writes/sec peak — one Redis?

**Candidate:** **Redis Cluster** — hash slot per `shard:{band_id}` across **~20 primaries** (~1K writes/sec each). `user_id` not used for shard — **score band** keeps top-band shard hotter; **mitigation:** replicate top bands to read replicas, accept slightly stale top-100 cache.

**Write coalescing:** client batches score += 50 over 2 seconds → one `ZADD` final score (game over screen), cuts effective write rate 10×.

**Interviewer:** Cheaters — impossibly high score.

**Candidate:** **Server-authoritative score** — client sends events, game server validates, server issues signed `ZADD`. Rate limit per `user_id`. Anomaly detection on band jumps.

**Interviewer:** Season reset.

**Candidate:** **New key namespace** `leaderboard:2026_w12:*` — atomic flip in config; old keys TTL 90 days for archive.

**Interviewer:** "Rank around me" — show ranks 45–55 when I'm rank 50. How?

**Candidate:** Two paths by tier:

**If user in top 10K (exact tier):**
```redis
ZREVRANK leaderboard:exact_top10k {user_id}  → 49
ZREVRANGE leaderboard:exact_top10k 44 54 WITHSCORES
```
Three O(log N) ops on 10K set — **<5ms**.

**If tail user (approximate tier):**
1. Compute `approx_rank` via band prefix math.
2. **Within-band window:** `ZREVRANGE leaderboard:shard:{band} (rank_in_band - 5) (rank_in_band + 5)`.
3. **Cross-band neighbors:** if near band top, merge peek of band above (top 5 of higher band). UI shows "~#2,147,375 – ~#2,147,390" with tilde prefix — honest UX.

**Interviewer:** Tie-breaking — two players score 9,999.

**Candidate:** Redis ZSET sorts by `(score, member)` lexicographically on tie. **Problem:** arbitrary user_id order isn't fair. **Fix:** pack score + tiebreak into one 64-bit integer Redis score — higher raw score wins; ties broken by **earlier achievement**:

```
// 32-bit game score in high bits; 32-bit inverted epoch-seconds in low bits.
// (MAX_TS - achieved_at_ms) ≈ 1.7e12 — far larger than a 1e9 multiplier and would
// corrupt score ordering; seconds fit in 32 bits (~136 years).
tiebreak = 0xFFFFFFFFL - (achieved_at_ms / 1000)
composite  = ((long) score << 32) | (tiebreak & 0xFFFFFFFFL)
```

Scores up to ~2³¹ (~2B) stay order-preserving within Redis's 53-bit integer-safe doubles. Decode on read: `display_score = composite >>> 32`.

**Interviewer:** Friend leaderboard — top 20 among my 200 friends.

**Candidate:** **Don't** maintain per-user ZSET globally (200 friends × 10M users = explosion). **On read:**
1. Fetch my 200 friend IDs from social graph (cached).
2. **Pipeline** `ZSCORE leaderboard:shard:{band(f)} {friend_id}` for each — or batch `HMGET` from `user:score` hash mirror updated on every ZADD.
3. Sort 200 scores in app memory — **O(200 log 200)** — sub-ms.
4. Optional: maintain `leaderboard:friends:{user_id}` ZSET lazily refreshed when friend scores change (event-driven) — only for power users who open friend board daily.

**Interviewer:** Architecture diagram end-to-end.

**Candidate:**

```
Mobile Client
     │ score events (batched)
     ▼
Game Server (authoritative) ──► Score Ingest API
                                    │
                    ┌───────────────┼───────────────┐
                    ▼               ▼               ▼
            Redis Cluster    user:score hash   Kafka (analytics)
            (ZSET bands)     (friend lookup)
                    │
         background workers (1–5s)
                    ▼
            leaderboard:top100 cache
                    │
     GET /leaderboard/top100  ◄── CDN/API (99% reads)
     GET /leaderboard/me      ◄── rank + neighbors
```

**Read:write ratio ~100:1** — cache top-100 aggressively; writes hit band shards only.

**Interviewer:** Pushback — why not PostgreSQL `RANK() OVER (ORDER BY score DESC)`?

**Candidate:** Fine at **<1M rows** and low write rate. At 50M rows + 20K writes/sec:
- Index maintenance on every score update = write amplification.
- `RANK()` is O(N) window scan or index scan per query — **50M sort** for global rank unacceptable.
- Postgres shines for **seasonal archive** and admin queries; **hot path is Redis**. Hybrid: Redis hot, nightly snapshot to Postgres for BI.

**Interviewer:** Monitoring — what breaks in prod?

**Candidate:**
- **Top-band shard CPU** — alert on ZADD p99 > 5ms on `shard:high`.
- **Band aggregate staleness** — if cron fails, tail ranks drift; heartbeat on aggregator.
- **Cache age** — `top100` refreshed_at > 10s → page (podium stale during viral event).
- **Cheat spikes** — score > 3σ band jump rate.

**Interviewer:** Regional leaderboards — US vs EU separate boards.

**Candidate:** **Key namespace per region:** `leaderboard:us:shard:{band}` — completely independent ZSET fleets. **No cross-region Redis** — latency and compliance. **Global board** optional merge: nightly job unions top-10K per region into `leaderboard:global_top100` — async, not real-time. Most casual games use **country board** (smaller N, exact rank feasible) + optional global approximate.

**Interviewer:** Daily leaderboard reset — high score today only.

**Candidate:** **Time-bucketed keys:** `leaderboard:daily:2026-06-09:shard:{band}`. At UTC midnight, flip read pointer in config to new date; old keys TTL 48h. **Writes always include date** from server clock (never client). **Same band machinery** — just different key prefix. Weekly/all-time are parallel namespaces.

**Interviewer:** Pushback — approximate rank feels bad for players. Alternative?

**Candidate:** **Honest product tiers:**
- Show exact rank if `< 100K` (maintain denser bands or per-score ZSET for active cohort).
- Show bucket: "Top 5%", "Top 1%" for tail — **percentile from band histogram** without claiming integer rank.
- **Pay feature** exact rank query (async, 2s job) — brute-force acceptable off hot path.

I'd A/B test: casual players rarely care about rank 2M; competitive players in top 10K get exact path already.

**Interviewer:** Write path code sketch — score update API.

**Candidate:**

```python
def update_score(user_id: str, new_score: int, achieved_at_ms: int):
    old = redis.hget(f"user:{user_id}", "score")
    band_old = band(old)
    band_new = band(new_score)
    tiebreak = (0xFFFFFFFF - (achieved_at_ms // 1000)) & 0xFFFFFFFF
    composite = (new_score << 32) | tiebreak

    pipe = redis.pipeline()
    if band_old != band_new:
        pipe.zrem(f"lb:shard:{band_old}", user_id)
    pipe.zadd(f"lb:shard:{band_new}", {user_id: composite})
    pipe.hset(f"user:{user_id}", mapping={"score": new_score, "band": band_new})

    if new_score >= TOP10K_THRESHOLD:
        pipe.zadd("lb:exact_top10k", {user_id: composite}, gt=True)  # Redis 7+
        pipe.zremrangebyrank("lb:exact_top10k", 0, -10001)  # trim
    pipe.execute()
```

**Interviewer:** Trade-off recap.

**Candidate:**

1. **ZSET score-band sharding** — horizontal write scale. *Trade-off:* cross-band moves need ZREM+ZADD.

2. **Exact top-100 via cached snapshot** — O(1) reads for hottest query. *Trade-off:* 1–5s staleness on leaderboard podium (fine for casual).

3. **Approximate tail rank via band prefix sums** — avoid 50M ZREVRANK. *Trade-off:* ~0.01% error at band edges; document in API.

4. **Exact rank for top 10K** — competitive players get precision. *Trade-off:* maintain second structure.

5. **Write coalescing at game server** — 10× write reduction.

**One-liner:** Shard ZSETs by score band, serve the podium from a cache, and answer "where am I?" for the long tail with band-level prefix math instead of a global O(N) rank.

**Interviewer:** Thanks.

**Candidate:** Thank you — leaderboards are a skew problem: exact where humans look (top), approximate where they don't (rank 2M).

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
