# Gold-Standard Mock Interview — Design YouTube-Scale Video Ingest & Playback (L6/L7)

> **Level:** FAANG Principal / Staff Engineer — **STRONG HIRE**
> **Focus:** Upload ingest, transcode ladder, CDN segment delivery, cold-tail lazy encoding.

---

**Interviewer:** Design the video pipeline for a YouTube-class platform — upload, processing, and playback worldwide. Go deep on transcoding and CDN.

**Candidate:** I'll scope to **ingest → transcode → store → CDN playback**, defer recommendation and live streaming. The signature decisions: **transcode ladder strategy**, **segmented delivery (HLS/DASH)**, and **cold-tail lazy encoding** so we don't transcode every resolution for every video upfront.

**Assumptions:**
- **500M DAU**, **~1M hours of video uploaded/day** (~12 uploads/sec average, peak ~100/sec).
- **Average source:** 10 min, 1080p, ~1.5 GB raw; long tail of 4K and Shorts.
- **Playback:** 5B views/day, **95% via CDN** edge cache.
- **Qualities served:** 144p–1080p (+ 4K for eligible); **ABR ladder** ~6 rungs.
- **Latency target:** playback starts < 2s; upload ACK after durable blob store (minutes to first playable).

**Interviewer:** Estimation and the transcode cost.

**Candidate:**

**Upload ingress:**
- 1M hours/day × 1.5 GB/hour (1080p equivalent) ≈ **~1.5 PB/day** raw ingress — **~17 GB/sec average**, **~150 GB/sec peak**.
- Handled by **resumable multipart upload** direct to object store (bypass app servers); upload coordinator only mints signed URLs.

**Transcode compute (naive — full ladder upfront):**
- 6 renditions × 1M hours = **6M encode-hours/day**.
- At ~0.5× realtime per 1080p→720p on modern ASIC/GPU → **~3M machine-hours/day** — **~125K cores at 24h** — **$millions/day** if done naively for every rung.

That's why **cold-tail lazy encoding** is not optional — it's the cost thesis.

**CDN egress:**
- 5B views/day, avg 5 min view, avg bitrate 2 Mbps → 5B × 5 × 60 × 2 Mb ≈ **~3 exabits/day** ≈ **~35 Tbps average** — overwhelmingly edge-cached; origin egress is **<5%**.

**Storage (encoded):**
- Hot ladder (360p+720p+1080p) for all videos: ~40% of source size × 3 rungs ≈ **~200 PB** growing — tiered to cold object storage.

**Interviewer:** Architecture diagram and upload path.

**Candidate:**

```
Client ──resumable PUT──► Upload Gateway (signed URL broker only)
                              │
                              ▼
                    Raw Blob Store (S3-class, multipart)
                              │
                    event: upload.complete
                              ▼
                    ┌─────────────────────┐
                    │  Ingest Orchestrator │
                    │  (state machine)     │
                    └─────────┬───────────┘
                              │
              ┌───────────────┼───────────────┐
              ▼               ▼               ▼
        Probe / FFprobe   Fast Path       Metadata DB
        (duration, res)   Transcoder      (video_id, status,
                              │            ladder_bitmap)
              │               │
              │         priority queue
              ▼               ▼
        Transcode Fleet   Segmenter + Packager
        (K8s + GPU/ASIC)  (HLS/DASH fMP4)
                              │
                              ▼
                    Encoded Object Store
                    /cdn-origin/{video_id}/{rendition}/
                              │
                              ▼
                    CDN (multi-tier, signed URLs)
                              │
                              ▼
                           Player (ABR)
```

**Upload:** Client requests `POST /uploads` → receives `upload_id`, multipart URLs. Parts land in `s3://raw/{upload_id}/part-N`. On complete, coordinator commits manifest, emits `UploadComplete`, returns `video_id`. **No bytes through API servers.**

**Fast path to first playable:** Orchestrator runs **360p + audio-only** first (~30–60s encode for 10 min video). Player can start while 720p/1080p queue.

**Interviewer:** Transcode ladder — what rungs, what codec, and how does ABR work?

**Candidate:**

**Ladder (16:9 example):**

| Rung | Resolution | Video bitrate | Audio |
|---|---|---|---|
| 0 | 256×144 | 200 Kbps | 64 Kbps AAC |
| 1 | 426×240 | 400 Kbps | 64 Kbps |
| 2 | 640×360 | 800 Kbps | 96 Kbps |
| 3 | 854×480 | 1.2 Mbps | 96 Kbps |
| 4 | 1280×720 | 2.5 Mbps | 128 Kbps |
| 5 | 1920×1080 | 5 Mbps | 128 Kbps |
| 6 | 3840×2160 | 15 Mbps | 192 Kbps | (optional, source ≥4K)

**Codec:** AV1 for new uploads where encoder fleet supports it; **H.264 fallback** for device coverage. Two codec families = two segment trees (`/av1/`, `/h264/`) — player negotiates via manifest.

**Segmenting:** **6-second fMP4 segments** (industry sweet spot — low startup latency, reasonable overhead). Each rendition is:

```
/cdn-origin/{video_id}/1080p/h264/seg_00001.m4s
/cdn-origin/{video_id}/1080p/h264/init.mp4
```

**Master playlist (HLS):**
```
#EXT-X-STREAM-INF:BANDWIDTH=5500000,RESOLUTION=1920x1080
1080p/h264/playlist.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
720p/h264/playlist.m3u8
...
```

**ABR (client):** player monitors buffer + throughput, switches rungs via master playlist. **CDN serves identical segments regardless of client** — all intelligence is player-side (or edge manifest rewrite for device caps).

**Interviewer:** CDN segment delivery — cache keys, origin shield, long tail.

**Candidate:**

**Cache key:** `(video_id, rendition, codec, segment_index)` — immutable once written. **Cache TTL: 1 year+** (segments never change; new upload = new `video_id`).

**Three-tier:**
1. **Edge PoP** — 95%+ hit rate for popular content; hot videos fully warm within hours.
2. **Origin shield / regional mid-tier** — collapses origin fetches per region; protects object store from thundering herd on viral video.
3. **Origin** — encoded object store; **range GET** for segments.

**Popular vs long tail:**
- **Hot:** every segment cached at edge globally within first ~10K views.
- **Cold tail (90% of videos, <100 views):** only **360p + 720p** encoded upfront; 1080p/4K on-demand (next section). CDN still caches on first fetch — long tail just has sparse hits, which is fine (storage cheap, egress near zero).

**Signed URLs:** short-lived HMAC on manifest + segments to prevent hotlinking; CDN validates at edge.

**Interviewer:** Cold-tail lazy encoding — this is the cost saver. Explain precisely.

**Candidate:** **Principle:** encode the minimum ladder needed for expected viewership; **promote** renditions on demand when analytics show demand or client requests missing rung.

**Tiers:**

| Video tier | Upfront encode | On-demand |
|---|---|---|
| **Head (top 1%, viral)** | Full ladder + 4K if applicable | nothing |
| **Torso** | 360p, 480p, 720p, 1080p | 4K if requested |
| **Cold tail (<100 views in 7d)** | **360p + 720p only** | 1080p, 4K, extra codecs |

**On-demand trigger:**
1. Player requests `1080p` in manifest but playlist 404 → **encode request** enqueued with priority = f(view_count, subscriber_count, wait time).
2. Orchestrator runs transcode job, writes segments, **updates master playlist** (atomic manifest swap).
3. Player retries — gets 1080p. Typical wait 1–5 min for 10 min video; show "HD processing" UX.

**Why this works economically:**
- 90% of videos never need 1080p encode — **saves ~50–70% transcode CPU** fleet-wide.
- First viewer on 1080p pays one-time cost; subsequent viewers hit CDN cache.

**Guardrails:**
- **Cap on-demand queue** — if abuse (scraper requests all rungs), rate-limit per `video_id`.
- **Pre-warm heuristic:** creator with 1M subs → start full ladder immediately (predicted head).

**State tracking:**
```
video_encoding_state:
  video_id, ladder_ready_bitmap (bit per rung), view_count_7d, tier (HEAD|TORSO|COLD)
```

**Interviewer:** What about the first second of playback — startup latency?

**Candidate:** **Startup bundle:**
1. **360p fast path** completes first → publish partial manifest with only 360p.
2. **First 2 segments inlined** in API response for tiny videos (Shorts) — optional edge optimization.
3. **CDN TCP/TLS 0-RTT** resumption; HTTP/2 push deprecated but **103 Early Hints** for manifest.
4. Player starts at **lowest available rung** immediately; ABR ramps.

Target: **<1s to first frame** on good network with 360p ready; HD upgrades within 10–20s without rebuffer if bandwidth allows.

**Interviewer:** Failure — transcode worker dies mid-job.

**Candidate:** **Idempotent segment writes** — `seg_{n}.m4s` is immutable; worker writes to temp prefix, commits via manifest pointer update. Job checkpointed in orchestrator DB (`last_completed_segment`). Retry resumes from checkpoint.

**Upload failure:** multipart resume from last acked part.

**At-least-once job delivery** from queue; workers check `ladder_ready_bitmap` before re-encoding rung.

**Interviewer:** Live vs VOD — you deferred live, but ingest overlap?

**Candidate:** **Live** uses **LL-HLS / CMAF chunks** (~1s) with rolling manifest — segments deleted after minutes. **VOD** uses immutable 6s segments forever. **Shared:** packager, CDN, player ABR logic. **Different:** live ingests RTMP/WebRTC → origin buffer ring; no full-file transcode — **per-chunk ladder** only. Cold-tail lazy encoding applies less to live (real-time constraint).

**Interviewer:** Copyright / content ID — fingerprinting hook?

**Candidate:** **Async sidecar** on `upload.complete` — audio/video fingerprint (Chromaprint/VideoID) queued separately from user playback path. Match → policy action. **Doesn't block** 360p fast path; can block monetization later.

**Interviewer:** Storage tiering — when does 1080p move to Glacier?

**Candidate:** **Lifecycle policy** on encoded prefix:
- 0–90 days: standard (hot CDN origin).
- 90 days + views < 10/month: **infrequent access**.
- 1 year + zero views: **archive** — first HD fetch triggers **restore + lazy re-encode** if codecs deprecated.

**View count** from analytics stream drives tier — same signal as cold-tail encoding.

**Interviewer:** CDN cache miss storm — viral video 10M views in 1 hour.

**Candidate:**
1. **Origin shield** absorbs first regional miss burst.
2. **Segment immutability** — edge fetches once, serves 10M locally.
3. **Manifest negative-cache** short TTL during encode — player polls until 360p ready.
4. **Rate limit** manifest polling per client (1/sec) — prevents DDOS-on-self during encode wait.

**Bottleneck is origin egress on first segment per PoP**, not sustained — math: 200 PoPs × 6 MB first segments = **~1.2 TB** one-time seed — manageable.

**Interviewer:** Transcode ladder per content type — portrait Shorts vs 16:9.

**Candidate:** **Separate ladder templates:**
- `SHORTS_PORTRAIT`: 360×640, 720×1280, 1080×1920.
- `STANDARD_16_9`: table I showed.

Orchestrator picks template from probe aspect ratio. **Same pipeline**, different FFmpeg profile JSON — Template Method over encode job.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **Direct-to-blob upload** — API never touches bytes. *Trade-off:* client complexity for resumable multipart.

2. **Segmented HLS/DASH + immutable CDN cache keys** — global scale playback. *Trade-off:* segment boundary latency vs byte-range MP4 (worse for ABR).

3. **Fast-path 360p** before full ladder — time-to-first-playable. *Trade-off:* two publish events per video.

4. **Cold-tail lazy encoding** — 50–70% transcode savings. *Trade-off:* first HD viewer waits; product UX needed.

5. **GPU/ASIC fleet on K8s** with priority queues (head > torso > on-demand). *Trade-off:* operational complexity vs always-on transcode CAPEX.

**One-liner:** Ingest durably to object storage, fast-path a low rung for instant playback, segment everything for CDN immutability, and **only spend GPU on high renditions when viewership or the client proves it's worth it.**

**Interviewer:** Strong. Thanks.

**Candidate:** Thank you — video at scale is a storage + CDN problem with transcode cost as the knob you must not leave at "encode everything upfront."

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
