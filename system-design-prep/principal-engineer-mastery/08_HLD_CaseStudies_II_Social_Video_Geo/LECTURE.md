# Class 08 — HLD Case Studies II: Social, Video & Geo

**Track:** HLD · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: the highest-frequency "big" interview designs. Each has one signature problem: **feed fan-out**, **persistent-connection messaging**, **video encoding+CDN delivery**, and **geospatial matching**. Master the signature problem and the rest follows.

---

## 0. Session plan

| Block | Time | System | Signature problem |
|------|------|--------|-------------------|
| A | 55 min | News feed (Twitter/FB) | Fan-out on write vs read; celebrity problem |
| B | 50 min | Chat (WhatsApp/Messenger/Slack) | Persistent connections, presence, delivery, ordering |
| C | 45 min | Video (YouTube/Netflix) | Upload→transcode pipeline + adaptive streaming + CDN |
| D | 50 min | Uber / ride-hailing + Nearby | Geospatial indexing + real-time matching |
| — | 20 min | Exercises |

---

## A. News Feed (Twitter / Facebook timeline)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK.md`](GOLD_STANDARD_MOCK.md)

**Requirements.** Post a tweet; see a **home timeline** of people you follow, newest-first, fast; high availability; eventual consistency OK; **massive read:write skew** (~100:1) and **power-law fan-out** (celebrities with 100 M followers).

**Estimation (recap of Class 01).** 300 M DAU, ~6 K writes/s, ~600 K–1.5 M reads/s peak; feed must load <200 ms p99. → reads dominate → **precompute feeds + cache**.

**The core decision: fan-out on write vs fan-out on read.**

| | **Fan-out on write (push)** | **Fan-out on read (pull)** |
|--|------------------------------|----------------------------|
| When tweeting | Push tweet id into every follower's precomputed feed (timeline cache) | Just store the tweet |
| When reading | Read your precomputed feed (fast, O(1)) | Gather recent tweets from everyone you follow, merge, sort (slow) |
| Read latency | **Excellent** (precomputed) | Worse (scatter-gather + merge) |
| Write cost | **Huge for celebrities** (100 M writes per tweet) | Cheap |
| Storage | High (feed per user) | Low |
| Best for | Most users (few followers) | Celebrities / inactive users |

**The hybrid (the principal answer):**
- **Push** for normal users: on post, fan out the tweet id to followers' **timeline caches** (Redis lists, capped to ~800 entries) via an async worker (Kafka).
- **Pull** for **celebrities**: don't fan out their tweets. At read time, **merge** the user's precomputed feed with the latest tweets of the (few) celebrities they follow. This dodges the "100 M writes per celebrity tweet" hot-write storm.
- Also pull for **inactive users** (don't waste compute precomputing feeds nobody reads).

```
Post → [Write svc] → tweet DB (sharded by tweet_id)
                       │ async (Kafka)
                  [Fan-out svc] → if author not celebrity:
                       push tweet_id into followers' Redis timelines (capped)
Read → [Feed svc] → read user's Redis timeline
                  + merge live tweets from followed CELEBRITIES (pull)
                  + hydrate tweet_ids → tweet content (cache → DB)
                  → rank/sort → return page
```

**Data model.** `tweets` (sharded by tweet_id, time-sortable Snowflake id); `follows` graph (user→followees; reverse index followee→followers for fan-out); `timeline` cache per user (list of tweet ids). **Hydration:** feed stores ids; fetch content from a heavily-cached tweet store.

**Bottlenecks/failure.** Celebrity hot write (solved by pull). Hot tweet read (cache + CDN for media). Feed cache eviction → rebuild from source. Ranking (chronological vs ML-ranked) — at minimum chronological, mention an ML ranking service as an extension. Follow-graph fan-out worker lag → eventual feed freshness (acceptable).

> **Principal-level signal:** lead with read:write skew → precompute; then *immediately* raise the celebrity hot-write problem and resolve with the hybrid push/pull. Mention timeline cap, id-hydration, and async fan-out via Kafka. Bonus: ranking, ads insertion, and "why eventual consistency is fine for a feed."

---

## B. Chat System (WhatsApp / Messenger / Slack)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_CHAT.md`](GOLD_STANDARD_MOCK_CHAT.md)

**Requirements.** 1:1 and group messaging; **real-time delivery**; **online/last-seen presence**; delivery receipts (sent/delivered/read); ordering within a conversation; offline message storage + sync; media; end-to-end encryption (WhatsApp). Scale: ~500 M DAU, **~1.5 B msgs/day** (~17 K msgs/s avg, ~100 K–170 K peak), **~50 M peak concurrent connections** (see [`GOLD_STANDARD_MOCK_CHAT.md`](GOLD_STANDARD_MOCK_CHAT.md) estimation).

**The signature problem: persistent connections + routing.**
- Clients hold a **WebSocket** (or MQTT for mobile battery efficiency) to a **connection/gateway server**. Capacity depends on stack: tuned epoll/Go/Netty (~30–50 KB/conn) → **~300–500 K** idle sockets/box; conservative JVM/Netty → **~50–100 K**. Always state your assumption when sizing (50 M concurrent → ~100–1000 servers).
- A **session/presence service** maps `user → which connection server` (in Redis), so to deliver a message you look up the recipient's server and forward it. If offline, store in their **inbox** for later sync.

```
 UserA ──WS── [Conn server 1] ──▶ [Message svc] ──▶ [Message store + outbox]
                                       │ lookup recipient's conn server (Redis)
 UserB ──WS── [Conn server 2] ◀───────┘ push if online; else store for sync
        presence: heartbeat → [Presence svc / Redis] (online/last-seen)
```

**Message flow (1:1).**
1. A sends msg → conn server → **Message service** assigns a per-conversation sequence id (ordering), persists it, returns "sent" ack to A.
2. Look up B's connection (presence/session store). Online → push via B's conn server → B acks "delivered". Offline → store in B's inbox; deliver on reconnect (sync).
3. Read receipt: B's client sends "read" → propagated to A.

**Data model.** Messages stored per conversation, **partition by conversation_id**, clustered by sequence/time (Cassandra/HBase: huge write volume, ordered reads, "inbox" pattern). A **per-user inbox/sync** structure for offline delivery. Group chat = fan-out the message to each member's delivery path (small groups push; huge channels (Slack) lean more pull/poll).

**Ordering.** Per-conversation monotonic sequence numbers (assigned by the message service / a per-conversation counter) → consistent order for all participants despite network reordering. (Causal/Lamport ideas from Class 05.)

**Presence.** Heartbeats over the WebSocket update a TTL'd key in Redis; absence → offline after timeout. **Don't broadcast presence to everyone** (N² problem) — compute on demand / subscribe to only visible contacts.

**Scale/failure.** Connection servers are stateful (hold sockets) → on crash, clients reconnect (to any server via LB) and re-sync from the inbox. Group fan-out for large groups is the cost center → batch + backpressure. **E2E encryption** (Signal protocol): server only routes ciphertext, can't read content (affects search/features). Media via blob store + CDN; message carries a reference.

> **Principal-level signal:** the design centers on **stateful connection servers + a presence/routing store + an offline inbox for sync**, with **per-conversation sequencing** for ordering. Distinguish online-push vs offline-store, and call out the connection-count math (→ #conn servers) and large-group fan-out as the scaling pain.

---

## C. Video Platform (YouTube upload / Netflix streaming)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_VIDEO.md`](GOLD_STANDARD_MOCK_VIDEO.md)

**Requirements.** Upload videos; **transcode** to multiple resolutions/codecs; **stream** with adaptive quality globally at low latency; metadata, search, recommendations, view counts, comments. Read-dominated for streaming; write-heavy ingest pipeline.

**Estimation.** Storage is enormous: e.g., 500 h uploaded/min (YouTube) → store raw + multiple encodings → exabytes; streaming bandwidth dwarfs everything → **CDN is the whole game** for delivery.

**Two pipelines:**

**1) Upload + transcoding (write path).**
```
Uploader → [Upload svc] → raw video to blob store (S3) via resumable/chunked upload
                              │ event (Kafka)
                       [Transcoding pipeline] (DAG of workers):
                         split into chunks → encode each chunk in parallel
                         (multiple resolutions 240p..4K, codecs H.264/VP9/AV1,
                          + thumbnails) → package into HLS/DASH segments
                              │
                       store encoded segments to blob store → push/pull to CDN
                       update metadata DB (video ready)
```
- **Chunked parallel transcoding**: split the video, encode chunks across a worker fleet (massively parallel → fast turnaround), then stitch. This is the signature compute problem.
- **Adaptive Bitrate Streaming (ABR)** via **HLS/DASH**: video pre-segmented into short chunks at multiple bitrates; the **player** picks the bitrate per segment based on measured bandwidth/buffer → smooth playback as network varies. The server just serves static segments → **perfectly CDN-cacheable**.

**2) Streaming (read path).**
- Player fetches a **manifest** (list of segment URLs per bitrate) → requests segments from the **nearest CDN edge**. Origin only on cache miss. Popular content pre-pushed to edges; long-tail pulled on demand. This is why CDN + object store is the core.

**Other pieces.** Metadata in a DB; search via inverted index (Class 09); **view count** = high-write counter → approximate/aggregated via stream processing (Class 06) not a synchronous DB increment; recommendations via offline ML; comments via a separate service. **Netflix vs YouTube**: Netflix pre-encodes a fixed catalog and pre-positions on **Open Connect** appliances inside ISPs; YouTube must handle unbounded user uploads → heavier transcoding pipeline.

> **Principal-level signal:** two things win this: **parallel chunked transcoding** (split→encode→package) and **ABR over HLS/DASH served from CDN** (static segments = cache-friendly). Then note view-count aggregation (don't sync-increment a DB at watch scale) and pre-positioning popular content at the edge.

---

## D. Uber / Ride-Hailing + Nearby (geospatial)

**Requirements.** Riders request rides; match to **nearby available drivers** in real time; drivers stream GPS continuously; show ETA; handle surge; trip lifecycle (request→match→pickup→drop→pay). The signature problem is **"find nearby drivers" at scale with constantly moving points.**

**Estimation.** Millions of drivers each sending location every ~4 s → **hundreds of thousands of location writes/s**; matching queries must be fast and local.

**Geospatial indexing (the core).** "Find drivers within R km of a rider" needs a spatial index:
- **Geohash:** interleave lat/long bits → a base32 string; **nearby points share a prefix** → range/prefix query on a sorted store (Redis sorted set, or DB index). Handle edge cases by querying neighboring geohash cells (border problem).
- **Quadtree:** recursively subdivide space into 4 quadrants until each cell has ≤K points; query traverses to the rider's cell + neighbors. Adapts to density (cities subdivide more).
- **Google S2 / Uber H3:** map the sphere to hierarchical cells (H3 = hexagons → uniform neighbor distance, no border distortion). Uber actually uses **H3**.

**Architecture.**
```
 Driver app ──location every 4s──▶ [Location ingest] → [Geo index]
                                       (Redis GEO / sharded quadtree / H3 cells,
                                        in-memory, updated continuously)
 Rider request ─▶ [Matching svc] → query geo index for drivers in cell(rider)+neighbors
                                  → filter (available, rating, ETA) → rank → offer
                                  → dispatch; on accept, create trip
 Trip lifecycle ─▶ [Trip svc] (state machine) ─▶ [Payments] (Saga) ─▶ [Notifications]
```

**Key decisions.**
- **Location updates** are write-heavy and ephemeral → keep the live index **in memory** (Redis/in-memory grid), **sharded by region/cell**; the *current* location matters, history goes to a separate store (Kafka → warehouse) for analytics. Don't write every GPS ping to a durable OLTP DB.
- **Matching** is a **local** problem (only nearby drivers matter) → shard the geo index by geography so a query touches one/few shards. Surge pricing computed per cell from supply/demand.
- **Trip** = a **state machine** (requested→accepted→arrived→in_progress→completed/cancelled) with strong consistency (one driver, one rider); payments via **Saga** (Class 03).
- **ETA** via a routing/maps service (road graph + traffic).
- **Hot cells** (airport, concert) → that geo shard is hot → split cells / replicate.

> **Principal-level signal:** the wins are choosing a **geospatial index (geohash/quadtree/H3) sharded by geography**, treating **live locations as in-memory ephemeral state** (not durable OLTP writes), keeping **matching local**, and modeling the **trip as a strongly-consistent state machine** with payments as a Saga. Mention the **geohash border problem** and how H3 hexagons fix neighbor distortion.

---

## Common pitfalls

1. Pure fan-out-on-write without handling celebrities (write storm) — or pure pull (slow reads). Use the hybrid.
2. Synchronously incrementing a DB for view/like counts at scale — aggregate via stream processing.
3. Forgetting connection-count math in chat → underestimating the connection tier.
4. Broadcasting presence to all contacts (N²) instead of on-demand/subscription.
5. Storing every GPS ping in a durable OLTP DB.
6. Treating video delivery as "serve from origin" — it must be CDN + ABR static segments.
7. Geohash border problem (nearby points in adjacent cells) ignored.
8. No per-conversation sequencing → out-of-order messages.

---

## Interview drill-down Q&A

1. **"Fan-out on write vs read — which for Twitter?"** Hybrid: push for normal users (precompute timelines), pull for celebrities and inactive users to avoid write storms and wasted compute.
2. **"How do you cap timeline storage?"** Store only the latest ~N (e.g., 800) tweet ids per user in the cache; older pages fall back to pull/DB.
3. **"How is message ordering guaranteed in chat?"** Per-conversation monotonic sequence numbers assigned by the message service; clients order by sequence, not arrival.
4. **"How do you deliver to an offline user?"** Persist to their inbox; on reconnect they sync from last-acked sequence. Presence/session store tracks online state.
5. **"How many chat connection servers for 50 M concurrent?"** Depends on stack: tuned epoll/Go ~300–500 K/box → ~100–170 servers; conservative JVM ~50–100 K/box → ~500–1000 servers. Stateful; clients reconnect+resync on failure.
6. **"Why ABR/HLS for video?"** Pre-segmented multi-bitrate static chunks let the player adapt to bandwidth and let the CDN cache everything; origin is hit only on miss.
7. **"How do you transcode fast?"** Split video into chunks, encode chunks in parallel across a worker fleet for each resolution/codec, then package into HLS/DASH.
8. **"How do you find nearby drivers efficiently?"** Geospatial index (geohash/quadtree/H3) sharded by geography; query the rider's cell + neighbors; keep it in memory and updated continuously.
9. **"Where do live driver locations live?"** In-memory/Redis GEO sharded by region (ephemeral, current-only); raw pings streamed to a warehouse for analytics, not OLTP.
10. **"Handle a hot geo cell (airport)?"** Split cells / finer granularity, replicate the shard, rate-shape updates; surge pricing naturally throttles demand.
11. **"View count at YouTube scale?"** Don't sync-increment; aggregate via a stream processor (approximate/eventually-consistent counts), persist periodically.
12. **"Group message to a 100k-member channel?"** Lean pull/poll for huge channels (don't push to 100k sockets per message); push for small groups; batch + backpressure.

---

## Practice exercises

1. Design Instagram feed end-to-end with photos. Specify the push/pull hybrid threshold, media storage/CDN, id hydration, and how Stories (24h ephemeral) differ.
2. Design Slack: channels (some huge), threads, presence, search, and the connection tier. Where does push vs pull flip, and why?
3. Design YouTube's upload→watch path. Detail the transcoding DAG, ABR manifest, CDN strategy for head vs long-tail content, and view-count aggregation.
4. Design "find restaurants near me" (Yelp) for 50 M places with filters (cuisine, rating, open-now). Pick the spatial index and the read/cache strategy.
5. Design Uber's matching for a city during a surge (10× demand in a few cells). How do you keep matching fast and avoid hot-shard collapse?

---

## Further reading

- Alex Xu, *System Design Interview* Vol 1 & 2 — news feed, chat, YouTube, proximity/Uber chapters.
- Twitter's timeline architecture talks; Facebook TAO (social graph store) paper.
- Netflix Open Connect; HLS/DASH/ABR specs; Netflix tech blog (encoding pipeline).
- Uber engineering: H3 hexagonal grid; "Marketplace/dispatch" talks. Google S2 geometry.
- DDIA Ch. 1 (Twitter fan-out example) and Ch. 11 (streams).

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
