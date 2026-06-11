# Principal Deep-Dive: Social, Video & Geo Case Studies (L6/L7)

> One level above the standard "design Twitter" answer. The standard answer earns L4/L5.
> This doc is the L6/L7 layer: the thresholds, the failure modes, the numbers you defend
> live, and the deltas that separate "knows the pattern" from "has run the system."

---

## The 60-Second Whiteboard Script (per system)

**News Feed (Twitter/FB) — signature problem: FAN-OUT.**
"A post is one write; a feed read must assemble N authors. We can pay at write time
(fan-out-on-write: push the post id into every follower's timeline cache) or read time
(fan-out-on-read: query each followee on the fly). Push gives O(1) reads but explodes for
celebrities — a 100M-follower write storm. Pull is cheap to write but reads scan thousands
of authors. The whole design is a hybrid: push for the long tail, pull for celebrities,
merge at read. Everything else — ranking, ads, cache cap — hangs off that spine."

**Chat (WhatsApp/Slack) — signature problem: PERSISTENT CONNECTIONS + ORDERING.**
"This isn't request/response; it's millions of long-lived TCP/WebSocket connections held
open for push. The core asset is the connection-server tier: how many sockets per box,
how I route a message to the box holding the recipient's socket, and how I survive a
reconnect without losing or reordering messages. Delivery is at-least-once with dedup;
ordering is per-conversation via a monotonic seq, not global."

**Video (YouTube/Netflix) — signature problem: TRANSCODE + ABR + CDN.**
"One uploaded master becomes a matrix of renditions (resolution × codec × bitrate),
produced by a parallel chunked transcoding DAG. Playback is adaptive bitrate over
HLS/DASH: the client fetches small segments and switches quality per-segment. Those
segments are immutable and CDN-cacheable — that's why one origin serves a billion viewers.
Netflix pre-positions a finite catalog on ISP boxes (Open Connect); YouTube must ingest
500h/min of unbounded UGC, so its hard problem is the transcode pipeline, not distribution."

**Uber/Geo — signature problem: GEO-MATCHING ON MOVING POINTS.**
"Drivers emit location every ~4s; riders ask 'who's near me' continuously. I need a spatial
index over a million moving points with sub-second 'nearby' queries. I shard the world into
cells (H3/geohash/QuadTree), keep live location in memory (not OLTP), match within a cell +
neighbors, and run pricing/supply per cell. The design lives or dies on the index choice and
on keeping the write-heavy location stream off the durable store."

---

## Killer Follow-Up Questions & Model Answers

**1. Where exactly do you set the push/pull threshold, and why that number?**
Tune on follower count and on the cost of a write storm vs. read merge. Practical line:
authors with > ~10k–100k followers go pull (celebrity list), everyone else push. The number
is set so the write-storm tail (p99 fan-out latency) stays bounded: pushing to 100M timelines
at ~50k writes/s/shard is minutes of lag and a thundering herd. Don't hard-code one constant —
make it adaptive on follower count AND post rate (a low-follower account that tweets 1000×/min
is also a write amplifier). Store the celebrity set in a hot lookup; readers union pushed
timeline + pulled celebrity posts.

**2. Celebrity write-storm: 100M followers, what actually happens and how do you tame it?**
Naive push = 100M cache inserts per post. Fixes, layered: (a) don't push celebrities at all —
pull them at read; (b) for borderline accounts, async fan-out via a queue with backpressure,
so the storm spreads over seconds not synchronously; (c) deduplicate fan-out for users who
follow many celebrities (they'd get the pull merge anyway); (d) prioritize active users — push
to the ~10% online now, lazily backfill the rest on next read. The merge at read cost is
bounded because a user follows few celebrities (tens), so pull is a handful of queries.

**3. Timeline cache: what's the cap and how do you store entries?**
Cap each user's materialized timeline at ~800–1000 entries (only the recent window matters;
nobody scrolls 5000 deep). Store **post IDs only**, not hydrated objects — the timeline is a
list of (post_id, author_id, score). At read, hydrate by batch-fetching post bodies from a
separate post store / cache. This keeps the timeline cache small (8 bytes × 1000 = 8KB/user)
and means an edited/deleted post is corrected at hydration, not stale in a million caches.
Inactive users: don't keep a timeline at all — regenerate on login (pure pull).

**4. Chronological vs ML-ranked feed — and where do ads go?**
Chronological is trivial (sort by time) but engagement-poor. ML ranking scores each candidate
(predicted P(like/comment/dwell)) at read time over a candidate set assembled from push+pull.
Keep ranking **read-time** so the model can change without rewriting timelines. Two-stage:
cheap candidate generation (the merged timeline, few hundred) → expensive ranker (GBDT/DNN) on
top. Ads are inserted **post-ranking** by a separate ad-auction service at fixed slots (e.g.
positions 4, 12, 20) so organic ranking and ad pacing/budget stay decoupled. Never let ads
flow through the organic fan-out path.

**5. Chat connection-server math — how many boxes for 50M concurrent?**
State the stack first. Tuned epoll/Go/Netty (~30–50 KB/conn) → **~300–500 K** idle sockets/box;
conservative JVM/Netty → **~50–100 K**. Bound by memory and FD limits, not CPU. So 50 M concurrent
÷ 300 K ≈ **~170 servers** (tuned) or ÷ 75 K ≈ **~670 servers** (conservative), plus N+2 failover. Connection servers are dumb pipes; a routing layer
(consistent-hash on user_id → which box) plus a presence/session registry (user → box) lets a
message-routing service find the recipient's socket. Keep business logic off the socket tier so
you can bounce boxes freely.

**6. Stateful reconnect + resync without losing/reordering messages.**
Connection state is ephemeral; the source of truth is a per-conversation durable log with a
monotonic seq. On reconnect the client sends "last seq I have"; server streams everything after.
Delivery is at-least-once → client dedups on message_id. Ordering is guaranteed **per
conversation** by the server-assigned seq, NOT by arrival time across connections. Use ACKs:
sent → delivered → read, each a state transition persisted so reconnect can replay the gap.
Never rely on the TCP connection as the ordering or durability boundary.

**7. Per-conversation sequencing — why per-conversation, not global?**
Global ordering needs a single sequencer → bottleneck and cross-shard coordination. Ordering
only matters *within* a conversation (you never need to know if my message to Alice came before
your unrelated message to Bob). So shard by conversation_id; a single owner per conversation
assigns a dense monotonic seq. This makes ordering a local, lock-free-ish operation and lets
conversations scale horizontally. Group chats: the group is one conversation_id with one
sequencer.

**8. Presence without N² broadcast.**
Naive presence = every status change notified to every contact = O(N²) on a celebrity or a
big company. Fixes: (a) **subscribe on demand** — only push presence for contacts whose chat is
currently open / visible, not the whole roster; (b) heartbeat into a presence store (Redis with
TTL); readers **poll/pull** presence when they render a contact, with short caching; (c) coalesce
flapping (debounce online/offline). For "last seen," it's a single timestamp read, not a push.
Treat presence as best-effort, eventually-consistent, expirable — never durable.

**9. Slack 100k-member channel — when do you flip push→pull?**
Same fan-out logic as feed. Small channels (< few hundred) push the new message to each member's
connection/inbox. Above a threshold, flip to **pull/fan-out-on-read**: store the message once in
the channel log; members' clients fetch on view (they're rarely all online). A 100k channel with
push would be 100k routes per message; instead notify only the small active/online subset and let
the rest pull on open. Unread badges become a cheap "max_seq vs my_read_seq" comparison, not a
per-user counter write.

**10. How does E2E encryption break your features — and what survives?**
With E2E (Signal protocol), the server sees ciphertext only. **Lost:** server-side search, ML
ranking of messages, cloud-side spam/abuse scanning on content, multi-device sync via server
re-read, rich link previews server-side. **Survives:** routing (metadata only), per-conversation
seq/ordering, delivery ACKs, presence. **Workarounds:** search/preview move client-side;
multi-device uses per-device keys (sender encrypts to each device, or sender-keys for groups);
abuse detection shifts to metadata/graph signals + client-side reporting. Group E2E uses
sender-key trees to avoid N² re-encryption per message.

**11. Video: how does parallel chunked transcoding work (the DAG)?**
Split the master into independent GOP-aligned chunks (e.g. 2–10s segments). Each chunk × each
rendition is an independent task → massive fan-out across a worker fleet, so a 2h film transcodes
in minutes not hours. DAG: ingest → validate/probe → split → [transcode chunk_i × rendition_j]
(parallel) → per-rendition stitch/package (HLS/DASH manifests) → QC → publish to CDN origin.
Chunk-level retries make it fault-tolerant; a failed worker re-runs one chunk, not the film.
Netflix/YouTube both do per-title/per-shot encoding to optimize bitrate ladder per content.

**12. ABR / HLS-DASH — why is it CDN-cacheable and why does that matter?**
ABR exposes each rendition as a manifest + a sequence of small immutable segment files
(segment_00001.ts ...). The client picks the bitrate it can sustain and steps up/down
per-segment based on measured throughput/buffer. Because segments are immutable, byte-identical
for every viewer, and addressed by static URL, the CDN caches them at the edge: the origin is hit
once per segment per edge, then a billion viewers are served from cache. This is what makes video
economically possible — without immutable segments you'd need origin bandwidth = viewer bandwidth.

**13. View counts — why never sync-increment, and what instead?**
A viral video gets millions of views/min; a synchronous `UPDATE ... SET views=views+1` on one row
is a hot-row write contention disaster (lock convoy). Instead: emit a view **event** to a stream
(Kafka), aggregate asynchronously (windowed counting / approximate counters like HyperLogLog for
uniques), and write the rolled-up count periodically. The displayed count is eventually consistent
and that's fine — nobody needs the exact instantaneous number. Use sharded counters / local
buffers + periodic flush if you need near-real-time.

**14. Netflix Open Connect vs YouTube uploads — contrast the core problem.**
Netflix: **finite, curated catalog**, known in advance. The hard problem is *distribution* — they
ship Open Connect Appliances into ISP networks and **pre-position** popular titles during off-peak
(predictive caching), so peak streaming is served from inside the ISP, near-zero transit. YouTube:
**unbounded UGC**, 500h/min uploaded. Distribution uses Google's CDN, but the dominant hard problem
is the *ingest+transcode pipeline* and the long-tail storage (most videos get ~0 views, can't
pre-encode every rendition eagerly — encode lazily/on-demand for the cold tail).

**15. Geo index: geohash border problem vs H3 hexagons — which and why?**
Geohash: encode lat/lng into a string; shared prefix ≈ proximity. **Border problem:** two points
meters apart can sit in different cells with totally different prefixes (and neighbor cells aren't
adjacent in sort order), so "nearby" must query the cell + 8 neighbors and dedup. Also rectangular
cells distort by latitude. **H3 (Uber's choice):** hexagonal hierarchical grid — uniform-ish cell
size, every cell has exactly 6 equidistant neighbors (no diagonal asymmetry), clean k-ring queries.
QuadTree adapts to density (deep where dense) but rebalances on movement. For dense moving-point
matching, H3 wins on neighbor uniformity; geohash is fine if you always query the 3×3 neighborhood.

**16. Live location as ephemeral in-memory, not OLTP — and surge per cell.**
A million drivers × update/4s = ~250k writes/s of location. Putting that in Postgres/MySQL is
absurd — it's high-churn, low-durability data (you never need yesterday's GPS point). Keep current
location in an **in-memory** geo store (Redis GEO / in-mem H3 buckets) keyed by cell; expire stale
entries by TTL. Matching reads the rider's cell + neighbors from memory. Durable trip records
(start/end, route summary) go to OLTP — that's a tiny fraction of the write rate. **Surge** is
computed *per cell*: supply (idle drivers in cell) vs demand (open requests in cell); when
demand/supply crosses thresholds, raise the multiplier for that cell. Per-cell keeps it local and
parallel; smooth across neighbors to avoid sharp price cliffs at cell borders.

---

## Interviewer Pushback → Your Defense

**"Just push everything, storage is cheap."**
→ It's not storage, it's write amplification and tail latency. One celebrity post = 100M cache
writes + a thundering herd. The cost is fan-out throughput and p99 lag, not bytes. Hybrid bounds
the storm.

**"Why not one global message ordering for chat — simpler to reason about?"**
→ Global order needs a single sequencer = throughput ceiling + cross-shard coordination on every
message. Ordering is only *observable* within a conversation, so per-conversation seq gives the
same correctness with horizontal scale. Global order buys you nothing users can perceive.

**"Cache the user's fully-hydrated feed."**
→ Then an edit/delete must rewrite a million caches, and your cache is 100× bigger. Store IDs,
hydrate at read. The marginal read cost (a batch get) is cheap; the consistency win is large.

**"Use the SQL DB for driver locations, you already have it."**
→ 250k writes/s of disposable GPS data will melt the OLTP and its replication. Location is
high-churn, TTL-expirable, non-durable — it belongs in memory. OLTP holds the rare durable facts
(trips), not the firehose.

**"Sync-increment the view counter, it's just a number."**
→ On a viral row that's a hot-row lock convoy serializing millions of writers. Stream + async
aggregate; the count being eventually consistent is acceptable product-wise.

**"ML ranking should run at write time so reads are fast."**
→ Then you can't change the model without rematerializing every timeline, and you can't
personalize at request time (time-of-day, session context). Two-stage read-time ranking keeps the
model swappable and the timeline a stable ID list.

**"Broadcast presence to all contacts — it's real-time UX."**
→ That's O(N²) and a celebrity/large-org killer. Pull presence on render with TTL caching; push
only for open conversations. Best-effort, expirable.

**"One transcode job per video is fine."**
→ A 2h master would take hours serially and a single worker failure restarts the whole thing.
Chunked parallel DAG cuts wall-clock to minutes and makes retries chunk-local.

**"Graceful change: we now need disappearing/ephemeral content."**
→ Ephemeral isn't a new pipeline — it's a TTL + read-once semantics on existing stores. The hard
part is *enforcing* deletion (client copies, screenshots) and the metadata/view-state, not the
storage. I'd add a TTL sweep and per-viewer view-state, and accept best-effort on client deletion.

---

## L5 vs L7 Answer Deltas

| Topic | L5 answer | L7 answer |
|---|---|---|
| Fan-out | "Use push for feeds" | Push/pull **hybrid with an adaptive threshold** on followers AND post-rate; defend the celebrity write-storm tail with numbers and a backfill-active-users strategy |
| Timeline | "Cache the feed in Redis" | Cap ~1000 **IDs**, hydrate at read; inactive users regenerate; edits fixed at hydration not in a million caches |
| Chat ordering | "Add a timestamp" | Per-**conversation** monotonic seq + at-least-once + client dedup + reconnect-replay; reject global ordering as a needless bottleneck |
| Presence | "WebSocket pushes status" | Pull-on-render + TTL + debounce; name the **O(N²)** failure and avoid it |
| Video | "Transcode and put on CDN" | Chunked parallel **DAG**, per-title bitrate ladder, immutable CDN-cacheable segments as the economic enabler |
| View counts | "Increment a counter" | Stream + async aggregate; name the **hot-row lock convoy**; HLL for uniques |
| Geo index | "Use geohash" | Geohash **border problem** vs H3 uniform neighbors; query cell+neighbors; pick per density |
| Locations | "Store in DB" | In-memory TTL store for the firehose, OLTP only for durable trips; quote the **250k w/s** |

---

## Numerical Drills (worked)

**1. Celebrity feed write amplification.**
Author with 100M followers posts 5×/day. Push = 100M × 5 = **500M timeline writes/day** for ONE
account. At a fan-out fleet of, say, 50k writes/s/shard × 20 shards = 1M w/s capacity, one post's
100M writes = ~100s of dedicated fan-out — clearly must be pull. Contrast: a 500-follower user
posting 5× = 2,500 writes/day, trivially push. The ratio (200,000×) is exactly why the threshold
exists.

**2. Chat concurrent connections → server count.**
Canonical from `GOLD_STANDARD_MOCK_CHAT.md`: **~50M peak concurrent** connections (fraction of DAU with an open session). Per gateway **~50K–80K** sockets (Go/epoll) → 50M / 60K ≈ **~830–1,000 gateway nodes**, + N+2 failover + regional distribution. Memory check: 60K × ~2KB/socket ≈ ~120MB buffers + session map → **~4–8 GB** working set per node. Message rate: **~1.5B msgs/day** ≈ **~17K msgs/s avg**, **~100K–170K peak** — shard routing by conversation across hundreds of nodes.

**3. Video storage / bandwidth.**
YouTube ingest 500h/min. Per hour of source video, ~6 renditions total ~1.5 GB encoded ladder
(1080p ~3 GB/h master alone; ladder aggregate ~1.5 GB/h when averaged across rungs). 500 h/min
× 1.5 GB ≈ **750 GB/min ingested-encoded ≈ ~1.1 PB/day** of new encoded video (order-of-magnitude). Delivery: 1B concurrent-ish viewers × 5 Mbps avg = **5 Pbps** aggregate egress —
impossible from origin, which is the whole reason segments are immutable and CDN-cached (origin
serves each segment ~once per edge).

**4. Location write QPS.**
1M active drivers, GPS every 4s → 1M/4 = **250k writes/s** of location updates, sustained, growing
linearly with fleet. Riders querying nearby: 100k concurrent riders refreshing every 5s = 20k
read-QPS of geo "nearby." Both numbers say: in-memory geo buckets, not OLTP; and shard by cell so
each cell's read/write is local. A single durable trip write happens ~once per ride (minutes), so
OLTP sees a few k w/s — 50× less than the location firehose.

---

## Curveballs & "Extend the Design"

**Stories / ephemeral content.** TTL'd media (24h) + per-viewer view-state (who saw it).
Don't fan-out the media — store once, fan-out a lightweight "new story" pointer; viewers pull on
open. Auto-expire via TTL sweep. Hard part is the view-state matrix (author sees viewer list) and
ordering stories by recency/affinity, not storage.

**Read receipts at scale.** A receipt is a per-(message, recipient) state transition. In a 100k
group, "read by all" = 100k state writes per message → don't. Show aggregate ("read by 12k") via
async counter, or disable per-message receipts in large groups (Slack/WhatsApp both do). 1:1 and
small groups: cheap per-recipient seq comparison.

**Live streaming (vs VOD).** Same ABR/segments but the encode is real-time and the buffer is
seconds, so latency matters. Use low-latency HLS/DASH (chunked-transfer, partial segments) or
WebRTC for sub-second. No pre-positioning — segments are created live, pushed to edge, short TTL.
Trade latency vs CDN-cacheability; large broadcasts still need edge fan-out.

**ETA / routing.** Precompute road-graph; ETA = shortest path with live traffic edge weights.
Don't recompute from scratch per request — use contraction hierarchies / precomputed partitions +
real-time speed overlays. ETA also feeds matching (dispatch the lowest-ETA driver, not nearest
straight-line). Cache popular OD pairs.

**Multi-region feed.** Geo-partition users to a home region; cross-region follows are the hard
case — replicate the celebrity/cross-region post set, or pull cross-region at read with caching.
Writes are local; the timeline merge spans regions only for the minority of cross-region followees.
Accept eventual consistency on feed; pin user to home region for write affinity.

**Hot geo cell (airport/stadium).** A single cell holds thousands of drivers/requests → that
shard is hot. Mitigate: dynamically **subdivide** the hot cell to a finer H3 resolution; cap
per-cell candidate scan and sample; precompute supply/demand stats; consider a dedicated dispatch
queue per venue. Smooth surge across the hot cell and neighbors to avoid border price cliffs.

**Trending / viral detection.** Don't scan all content. Sketch-based counting (Count-Min, HLL)
over the event stream with sliding windows; flag velocity (rate-of-change), not just volume.
Promote flagged items into ranking candidate sets. Decay scores over time.

**Group video call (extend chat).** Mesh (each-to-each) is O(N²) streams — dies past ~4. Use an
**SFU** (selective forwarding unit): each client sends one upstream, server forwards selected
streams; simulcast layers let the SFU forward a low rendition to constrained clients. Now it's a
media-routing problem like the connection tier, not chat.

---

## Instant Red Flags

- **Pushing celebrity posts synchronously** → write storm. Fix: pull celebrities, async fan-out the rest.
- **Hydrated feed objects in cache** → edit/delete rewrites a million caches. Fix: store IDs, hydrate at read.
- **Global message ordering / single sequencer** → throughput ceiling. Fix: per-conversation seq.
- **Presence broadcast to all contacts** → O(N²). Fix: pull-on-render + TTL.
- **Driver GPS in OLTP** → 250k w/s melts the DB. Fix: in-memory TTL geo store.
- **Sync-incrementing view counts** → hot-row lock convoy. Fix: stream + async aggregate.
- **ML ranking at write time** → can't swap model, no request-time personalization. Fix: read-time two-stage.
- **One serial transcode job** → hours of wall-clock, whole-film restart on failure. Fix: chunked parallel DAG.
- **"Nearby" query on a single cell only** → misses points across the border. Fix: cell + neighbors (k-ring), dedup.
- **Treating the WebSocket as the durability/ordering boundary** → lost/reordered messages on reconnect. Fix: durable per-conversation log + seq + replay.
- **CDN-bypassing video origin** → origin bandwidth = viewer bandwidth = impossible. Fix: immutable cacheable segments.

---

## Memorize-Cold Cheat Sheet

**Fan-out decision table**
| Author type | Followers | Strategy | Reason |
|---|---|---|---|
| Long-tail user | < ~10k | Push (fan-out-on-write) | Cheap write, O(1) read |
| Mid influencer | ~10k–100k | Adaptive / async push | Borderline storm; queue + backpressure |
| Celebrity | > ~100k | Pull (fan-out-on-read) | Avoid write storm; merge at read |
| Inactive reader | — | Pure pull on login | Don't maintain a timeline |
Read = union(pushed timeline, pulled celebrity posts) → rank → insert ads at fixed slots.

**Connection math**
Tuned epoll/Go (~300–500K sockets/box) or conservative JVM (~50–100K) — state the stack. Concurrent ÷ capacity = box count. +N+2 failover.
Routing: consistent-hash user→box; session registry user→box; logic OFF the socket tier.
Ordering: per-conversation monotonic seq. Delivery: at-least-once + client dedup. Reconnect: send
last_seq, server replays gap.

**ABR / CDN**
Master → chunked parallel transcode DAG → renditions (res×codec×bitrate ladder) → immutable HLS/DASH
segments + manifest → CDN edge cache (origin hit ~once/segment/edge). Client switches bitrate
per-segment on throughput/buffer. Immutability = cacheability = why 1 origin serves 1B viewers.
Netflix = pre-position finite catalog (Open Connect, in-ISP). YouTube = ingest+transcode unbounded UGC.

**Geo index comparison**
| Index | Cells | Neighbors | Density | Note |
|---|---|---|---|---|
| Geohash | rect, prefix-coded | asymmetric; border problem | fixed res | query 3×3 + dedup; lat distortion |
| H3 | hexagons, hierarchical | 6 uniform | fixed res, subdividable | Uber's choice; clean k-ring |
| QuadTree | adaptive rect | variable | adapts to density | rebalances on movement |
Live location: in-memory, TTL, keyed by cell. Match = rider cell + k-ring neighbors. 1M drivers/4s
= 250k w/s → never OLTP. Surge per cell: demand/supply ratio, smooth across neighbors.

**View-count pattern**
Never `UPDATE views=views+1` on a hot row. Emit event → stream (Kafka) → async windowed aggregate →
periodic rollup write. HLL for unique viewers. Display is eventually consistent (acceptable).
Same pattern for likes, trending velocity, unread badges (max_seq − read_seq).
