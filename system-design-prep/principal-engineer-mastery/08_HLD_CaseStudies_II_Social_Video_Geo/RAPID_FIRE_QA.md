# Rapid-Fire Q&A: Big HLD Case Studies (L6/L7)

> **Canonical numbers (chat):** ~1.5B msgs/day (~17K avg, ~100K–170K peak); ~50M peak concurrent connections; ~50K–80K sockets/gateway (Go/epoll) or ~50–100K (conservative JVM) — see `GOLD_STANDARD_MOCK_CHAT.md` / `LECTURE.md` §B.

## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> Flashcard bank for Principal/Staff system design loops. Cover the slide, read the question, answer aloud in 2-3 sentences before revealing. Numbers are interview-grade defaults — state your assumptions, then defend them.

---

## News Feed (Twitter / Facebook / Instagram)

**Q [must]:** What are the canonical scale numbers you anchor a Twitter-class feed design on?
**A:** ~300M DAU, ~500M tweets/day (~6K writes/s avg, ~15-20K/s peak), and reads dominate at ~300K timeline reads/s — a ~50:1 read:write ratio. The whole design exists to make the read path cheap.

**Q [must]:** Push (fan-out-on-write) vs pull (fan-out-on-read) — one-line definition of each?
**A:** Push pre-computes each user's timeline by writing every new tweet into all follower inboxes at post time; pull builds the timeline at read time by querying the people you follow and merging. Push optimizes reads, pull optimizes writes.

**Q [must]:** Which one do you pick, and why is the honest answer "both"?
**A:** A hybrid: push for normal users (cheap fan-out, instant reads), pull for celebrities with millions of followers (avoid fan-out storms). At read time you merge the precomputed inbox with a live pull of the handful of celebrities you follow.

**Q [must]:** Do the connection math for fan-out cost.
**A:** Average user has ~200 followers, so one tweet = ~200 inbox writes. 6K tweets/s x 200 = ~1.2M inbox writes/s steady-state — large but shardable. The killer is the tail: one celebrity tweet can be 100M+ writes.

**Q [must]:** Why exactly is fan-out-on-write fatal for a celebrity with 100M followers?
**A:** A single tweet generates 100M inbox writes; at scale you'd fan that out for thousands of celebrities continuously, saturating write capacity and adding minutes of propagation lag. You'd also waste writes on inactive followers who never read.

**Q [must]:** So what's the celebrity (hot-key) mitigation in one breath?
**A:** Don't fan out celebrity tweets. Keep their recent tweets in a hot per-author cache, and at read time pull-and-merge them into each requesting user's timeline. Fan-out cost moves from O(followers) at write to O(celebrities-followed) at read.

**Q [must]:** Where do you draw the push/pull threshold?
**A:** A follower-count cutoff (e.g., >100K or >1M followers = pull). It's a tunable knob, not a constant — you can also factor in author posting frequency and follower activity to decide per-author.

**Q [must]:** What lives in a user's "inbox" / precomputed timeline, and where is it stored?
**A:** A capped list (e.g., last 800 tweet IDs, not full tweets) in Redis, keyed by user_id. Store IDs + minimal metadata, then hydrate full tweet content from a separate cache/store at read time so you don't duplicate payloads N times.

**Q [must]:** Why store tweet IDs in the inbox instead of full tweet objects?
**A:** Hydration-on-read: one canonical copy of each tweet, edits/deletes apply once, and inbox memory stays tiny (~8 bytes/ID vs KBs/tweet). You trade one extra multi-get fan-out for massive storage and consistency savings.

**Q [must]:** How do you handle an inactive user's timeline — do you keep fanning out to them?
**A:** No — skip or lazily rebuild. Mark dormant users (no login in 30 days) and pull their timeline on next login instead of paying continuous fan-out. This alone cuts a large fraction of wasted writes.

**Q [must]:** How is feed ordering done, and why not strict chronological?
**A:** Two regimes: reverse-chron (simple, store by tweet_id which is time-sortable) or ML-ranked (engagement-predicted score). Ranked feeds need a candidate-generation step (pull recent N), then a scoring/ranking service, so the "timeline" becomes candidates + ranker.

**Q [must]:** How do you guarantee globally-consistent ordering across shards in a chronological feed?
**A:** Use time-sortable IDs (Snowflake: 41-bit ms timestamp + machine ID + sequence). Merge per-author lists with a k-way merge on the ID; you never need a global counter, just roughly-synced clocks and monotonic per-node sequences.

**Q [must]:** Walk the read path for "user opens app."
**A:** Fetch precomputed inbox IDs from Redis, live-pull recent IDs from followed celebrities, k-way merge by Snowflake ID, take top N, then batch-hydrate tweet bodies + author + counts from caches. Target p99 < 200ms.

**Q [must]:** Walk the write path for "user posts a tweet."
**A:** Persist tweet (durable store) -> assign Snowflake ID -> enqueue a fan-out job. The async fan-out worker looks up followers, and for non-celebrity authors pushes the ID into each active follower's Redis inbox; celebrity authors skip fan-out.

**Q [must]:** Why is fan-out asynchronous, and what queue semantics do you need?
**A:** The poster shouldn't wait for 200-1M writes; ack the post immediately and fan out in the background via Kafka. You need at-least-once delivery with idempotent inbox inserts (insert by tweet_id is naturally idempotent).

**Q [must]:** How do you keep the follower graph queryable at fan-out time?
**A:** A sharded "followers-of(user)" adjacency list (often denormalized in a KV store or graph DB), sharded by the followee so one read gets the full follower set for fan-out. You read this list, not a join, on the hot path.

**Q [must]:** A user with 5M followers posts, then deletes the tweet 10 seconds later. How?
**A:** Soft-delete the canonical tweet (tombstone); inboxes still hold the ID but hydration returns "deleted/empty" and the client drops it. You don't chase down 5M inbox entries synchronously — lazy cleanup or TTL handles it.

**Q [must]:** How do you paginate an infinite feed correctly?
**A:** Cursor-based pagination on the Snowflake ID (or a ranked score+id tuple), never offset/limit. Offset breaks when new tweets arrive mid-scroll; a cursor "give me items older than ID X" is stable.

**Q [must]:** How do you de-duplicate when push and pull overlap (you both fanned-out and live-pull a borderline author)?
**A:** De-dupe by tweet_id in the merge step using a set; the merge is the single authority for what the user sees. Keep the threshold logic deterministic so an author is consistently in one bucket within a window.

**Q [must]:** What's the storage footprint of all the inboxes, and is it acceptable?
**A:** 300M users x 800 IDs x 8 bytes ~= 2TB in Redis — sizeable but fits in a cluster of a few hundred GB-class nodes with replication. It's the cost you pay to make reads O(1).

**Q [must]:** How do trends/hashtags get computed without scanning everything?
**A:** Stream tweets through Kafka into a windowed count-min-sketch / approximate top-K aggregator (e.g., per 5-min sliding window), per geo. You approximate rather than exact-count billions of tokens.

**Q [must]:** How do you avoid the "thundering herd" when a huge breaking-news tweet drives everyone to read at once?
**A:** Hot-tweet caching + request coalescing: the celebrity's tweet body is in a hot cache (CDN/edge for media), and identical hydration requests collapse into one upstream fetch. Reads are served from cache, not origin.

**Q [must]:** How do you make likes/retweet counts on a viral tweet not melt your DB?
**A:** Don't do synchronous +1 on a single row (write hotspot). Sharded counters (N sub-counters summed) or a streaming aggregator with approximate, eventually-consistent counts displayed; exact counts are not worth the contention.

**Q [must]:** What consistency model does a feed need?
**A:** Eventual consistency is fine — it's acceptable if your tweet shows up in followers' feeds a few seconds late, or counts lag. You optimize for availability and latency; nobody needs linearizable feeds.

**Q [must]:** How do you support "edit tweet"?
**A:** Because inboxes store IDs and hydrate on read, an edit mutates the one canonical tweet and every reader sees it next refresh — no inbox rewrites. Optionally version it for an edit-history UI.

**Q [must]:** What's your caching layering for the read path?
**A:** Inbox cache (Redis, timeline IDs), tweet-object cache (hot tweet bodies), social-graph cache (followers/following), and CDN for media. Each layer absorbs a different fan-out so origin stores stay quiet.

**Q [must]:** How do you cold-start a brand-new user's feed?
**A:** No inbox yet, so pull-based: query who they follow (often few/zero), backfill with ranked/popular content and onboarding recommendations. Build the precomputed inbox lazily as they follow people.

**Q [must]:** A single Redis inbox shard is hot because a celebrity-heavy cohort maps there — what do you do?
**A:** Inboxes are sharded by the reader's user_id (not author), so reads spread evenly; hotness usually comes from a hot author, which you've already removed from fan-out. If a reader-shard is hot, you add replicas for that shard and read from replicas.

---

## Chat (WhatsApp / Slack / Messenger)

**Q [must]:** What are the anchor scale numbers for a WhatsApp-class system?
**A:** ~2B registered users, ~500M DAU, **~1.5B messages/day** (~17K msgs/s avg, ~100K–170K peak), and **~50M peak concurrent** persistent connections. The connection count, not message volume, is the dominant constraint.

**Q [must]:** Why are persistent connections the hard part of chat, and what protocol?
**A:** Each online user holds a long-lived WebSocket (or MQTT/XMPP) so the server can push messages instantly. Capacity depends on stack: tuned epoll/Go/Netty → **~300–500K** idle sockets/box; conservative JVM/Netty → **~50–100K** (GOLD mock uses **~50K–80K**/gateway). 50M concurrent → **~830–1,000 gateway nodes** plus a presence registry mapping user → connection server.

**Q [must]:** How does message routing work when sender and recipient are on different gateway boxes?
**A:** A presence/session registry (Redis or similar) maps user_id -> connection-server ID. The sender's box looks up the recipient's box and forwards over an internal RPC/bus; that box pushes down the recipient's open socket.

**Q [must]:** What guarantees does a chat system need: delivery, ordering, exactly-once?
**A:** At-least-once delivery with client-side de-dup via message IDs (UUID/Snowflake per message), per-conversation ordering, and the double-checkmark protocol (sent/delivered/read ACKs). True exactly-once is unnecessary — idempotent IDs make duplicates harmless.

**Q [must]:** How do you guarantee per-conversation ordering?
**A:** Assign a monotonic per-conversation sequence number (or use a single ordering authority/partition per chat) so all participants apply messages in the same order. Wall-clock timestamps alone are insufficient due to clock skew.

**Q [must]:** Recipient is offline — how does the message get delivered later?
**A:** Persist to a per-user message store / offline queue; on reconnect the client syncs "give me everything after seq X." WhatsApp historically deletes from the server once delivered to all devices; Slack/Messenger keep full history.

**Q [must]:** How do read receipts and "delivered" ticks flow?
**A:** They're just lightweight control messages with the message ID, routed the same way: recipient's client sends a "delivered" ACK on receipt and a "read" ACK when viewed, fanned back to the sender. They're best-effort and eventually consistent.

**Q [must]:** How do you model presence (online/last-seen) at billions of users without melting?
**A:** Heartbeats over the existing socket update a TTL'd presence key; absence of heartbeat = offline. Don't broadcast presence to everyone — only push it to users actively viewing that contact's chat (subscribe-on-view).

**Q [must]:** Why is naive presence fan-out a scaling trap?
**A:** If every status flip notifies all your contacts, a user with 1000 contacts flipping online/offline repeatedly creates a fan-out storm across the fleet. Gate it: compute presence on-demand or push only to subscribers of the open conversation.

**Q [must]:** Group chat with 500 members — how does one message become 500 deliveries?
**A:** Server-side fan-out: persist once, then look up the member list and push to each member's connection (or queue if offline). For huge groups/broadcast channels you treat it like feed fan-out with the same celebrity concerns.

**Q [must]:** WhatsApp groups cap ~1024 and Slack channels can be huge — different strategies?
**A:** Small bounded groups: push fan-out to each member, fine. Large channels (Slack): pull-on-read — members fetch the channel's message log on open rather than fanning a message to 100K inboxes. Same push/pull tradeoff as feeds.

**Q [must]:** How does end-to-end encryption (Signal protocol) change the server's role?
**A:** The server becomes a dumb router of ciphertext — it stores/forwards encrypted blobs and per-device prekeys but can't read content. Fan-out happens per *device* (each device has its own keys), so a multi-device user multiplies deliveries.

**Q [must]:** Multi-device sync — user has phone + laptop + tablet, all must stay consistent?
**A:** Model the user as a set of devices; each message fans out to all of a recipient's devices, and each device tracks its own delivered/seq cursor. With E2EE, the message is separately encrypted to each device's key.

**Q [must]:** How does message sync work after a client has been offline for a week?
**A:** Incremental sync by cursor: client sends last-seen seq/timestamp per conversation, server streams the delta. Cap the catch-up window and paginate; for very stale clients, do a bulk snapshot + delta.

**Q [must]:** What database backs message history, and how is it partitioned?
**A:** A wide-column store (Cassandra/HBase) partitioned by conversation_id (or user_id), clustered by message seq/time so a conversation's history is a contiguous, range-scannable row. High write throughput, time-ordered reads.

**Q [must]:** Why partition by conversation_id rather than message timestamp?
**A:** Reads are always "give me this conversation's recent messages," so co-locating a conversation on one partition makes it a single efficient range scan. Partitioning by time would scatter one chat across partitions and create write hotspots on the current bucket.

**Q [must]:** How do you handle media (images/video/voice notes) in chat?
**A:** Upload media to blob storage/CDN, send only a reference + thumbnail + decryption key in the message. The message channel stays small and text-fast; media downloads lazily and is cached at the edge.

**Q [must]:** A WebSocket gateway box dies holding 1M connections — what happens?
**A:** Those clients detect the dropped socket and reconnect (with backoff/jitter to avoid a thundering herd) to another box via the load balancer; the session registry is updated on reconnect. Messages buffered during the gap are delivered on resync.

**Q [must]:** How do clients reconnect without hammering you after a mass disconnect?
**A:** Exponential backoff with jitter, plus connection-server capacity shedding/sticky routing. The reconnect storm is the real outage risk, so you spread reconnects over time rather than letting 1M clients retry in the same second.

**Q [must]:** How do you do typing indicators efficiently?
**A:** Ephemeral, fire-and-forget control messages with a short TTL, never persisted, sent only to currently-active conversation participants. If lost, no harm — they're pure UX hints.

**Q [must]:** Slack threads vs WhatsApp linear chat — modeling difference?
**A:** Slack messages carry a parent_thread_id; the channel timeline shows roots, threads are sub-lists fetched on expand. It's a one-level tree on top of the same log, with separate unread cursors for thread vs channel.

**Q [must]:** How do unread counts/badges stay correct across devices?
**A:** Track a per-user-per-conversation "last read" cursor server-side; unread = messages with seq > cursor. Any device updating the cursor syncs it, so the badge is consistent everywhere.

**Q [must]:** What's the latency budget for message delivery and how do you hit it?
**A:** Target sub-100-200ms end-to-end for online users. You hit it by keeping the path in-memory: open socket -> in-memory session lookup -> direct push, with persistence happening async off the hot path.

**Q [must]:** Where does the message-id / Snowflake get generated and why does it matter?
**A:** Generated server-side (or client-proposed, server-confirmed) so it's globally unique and time-sortable; it powers idempotent de-dup, ordering, and ACK correlation. The client uses a temp local ID until the server confirms the canonical one.

---

## Video (YouTube / Netflix)

**Q [must]:** Anchor numbers for a YouTube-class system?
**A:** ~2B+ users, ~500 hours of video uploaded/minute, billions of watch-hours/day, and egress measured in tens-of-Tbps — bandwidth and storage dominate cost, served almost entirely from CDN. Reads (watches) vastly outnumber uploads.

**Q [must]:** Walk the upload-to-watchable pipeline.
**A:** Client uploads raw file (resumable, chunked) to blob storage -> message enqueued -> transcoding pipeline splits into segments, encodes multiple bitrates/codecs, packages for streaming, writes to origin -> CDN pulls/pushes -> metadata DB marks ready. Then it's watchable.

**Q [must]:** What is transcoding and why is it mandatory?
**A:** Converting the uploaded master into many renditions: resolutions (240p-4K), bitrates, and codecs (H.264, VP9, AV1). You need a ladder because clients and networks vary; you can't ship one giant file to a phone on 3G.

**Q [must]:** Why segment the video, and what segment length?
**A:** Split into ~2-10s chunks so the player can switch quality at chunk boundaries (adaptive bitrate) and CDNs can cache chunks independently. Short segments = faster quality adaptation + finer caching; longer = better compression efficiency.

**Q [must]:** Explain Adaptive Bitrate Streaming (ABR) — DASH/HLS.
**A:** The server publishes a manifest listing each rendition and its chunk URLs; the player measures throughput/buffer and requests the next chunk at the bitrate it can sustain. Quality adapts mid-stream without re-buffering ideally.

**Q [must]:** Who makes the ABR bitrate decision and on what signals?
**A:** The *client* player decides per-chunk, using measured download throughput, current buffer occupancy, and screen/device constraints. Server just hosts manifest + chunks; intelligence is at the edge to react to the user's real network.

**Q [must]:** Why parallelize transcoding, and how?
**A:** A 1-hour video would take forever serially, so you split it into chunks and transcode chunks in parallel across a worker fleet (MapReduce-style), then stitch. This turns hours into minutes and scales horizontally with upload volume.

**Q [must]:** How does the CDN make global video delivery feasible?
**A:** Edge caches (often ISP-embedded, e.g., Netflix Open Connect / Google edge nodes) serve chunks from near the user, so 90%+ of bytes never touch origin. This cuts latency, origin load, and transit cost simultaneously.

**Q [must]:** Netflix vs YouTube CDN strategy difference?
**A:** Netflix's catalog is finite and predictable, so it *pre-positions* (pushes) popular titles to edge appliances during off-peak. YouTube's long tail is unpredictable, so it leans more on *pull-through* caching with popularity-driven retention.

**Q [must]:** How do you decide what to pre-position / keep hot at the edge?
**A:** Popularity prediction: cache the head of the distribution (the small fraction of videos that get most views) and regionalize (local content per geo). The long tail is fetched on-demand from origin and evicted by LRU.

**Q [must]:** How do you count views at YouTube scale without a write hotspot?
**A:** Don't increment a single row per view. Stream view events through Kafka, aggregate in a stream processor (windowed counts), and periodically materialize approximate counts; display can lag and de-dup bots asynchronously.

**Q [must]:** Why is exact, real-time view count a bad requirement?
**A:** A viral video gets 100K+ views/s — synchronous increments create a single hot key and lock contention, and you'd also be counting before bot/fraud filtering. Approximate + eventually-consistent + async-deduped is correct and cheaper.

**Q [must]:** How do you de-dup/abuse-filter view counts?
**A:** Define a "qualified view" (e.g., >30s watched, unique session/device window), filter bots via heuristics/ML offline, and reconcile the public count in batches. The fast counter is approximate; the trusted count is recomputed downstream.

**Q [must]:** How is video metadata (title, channel, likes, recommendations) stored vs the bytes?
**A:** Bytes live in blob storage + CDN; metadata lives in a separate scalable DB (often sharded SQL/NoSQL). Watch page = metadata read (fast, cached) + manifest fetch + chunk streaming from CDN. They scale independently.

**Q [must]:** How do resumable uploads work for a flaky 2GB upload?
**A:** Chunked upload with an upload session ID; client uploads byte ranges, server tracks received offsets, and on failure the client queries "how much do you have?" and resumes from there. No restart from zero.

**Q [must]:** Live streaming vs VOD — what changes?
**A:** Live adds tight latency constraints: ingest -> real-time transcode -> low-latency segments (LL-HLS/DASH, sub-second-ish), with the manifest growing live. You trade some compression/quality for latency, and you can't pre-transcode.

**Q [must]:** How do thumbnails / preview scrubbing get generated?
**A:** Part of the transcode pipeline: extract frames at intervals into a sprite sheet (storyboard) plus candidate thumbnails; the player loads the sprite for scrub previews. It's just another async output of ingestion.

**Q [must]:** What codec tradeoffs matter (H.264 vs VP9 vs AV1)?
**A:** AV1/VP9 give ~30-50% better compression (less bandwidth/storage) but cost far more CPU to encode and need client decode support. You encode popular videos in the efficient codec, and fall back to H.264 for compatibility — a cost-vs-reach tradeoff.

**Q [must]:** How do you keep storage cost sane given multiple renditions per video?
**A:** Tiered storage: hot popular content on fast/replicated storage + CDN; cold long-tail on cheap object storage (and possibly only the master + cheapest ladder, re-transcoding on rare demand). Don't keep all renditions hot for the tail.

**Q [must]:** What latency does the user actually perceive, and what's the budget?
**A:** Time-to-first-frame is the metric: manifest + first chunk should arrive in a few hundred ms to low seconds. You hit it with edge-served first chunks, fast manifest, and starting at a low bitrate then ramping (fast-start).

**Q [must]:** How do recommendations fit the architecture without blocking playback?
**A:** Recommendations are a separate offline/near-line ML system (candidate gen + ranking) feeding a cache the watch page reads. Playback never waits on recs; they're a side panel hydrated independently.

**Q [must]:** How do you handle a video going viral suddenly (cold cache, sudden surge)?
**A:** Cache-fill stampede control: request coalescing at the edge so the first miss fetches from origin and subsequent concurrent requests wait on it, plus rapid replication to more edges. Origin sees one fill, not a million.

**Q [must]:** Why is video read-heavy design fundamentally a CDN/encoding problem, not a DB problem?
**A:** The hard scale is bytes (Tbps egress, PB storage) and CPU (transcoding), both solved by CDN + parallel encode fleets. The metadata DB is comparatively tiny; interviewers want depth on ingestion, ABR, and edge delivery.

---

## Uber / Ride-Hailing + Geo / Nearby

**Q [must]:** Anchor numbers for an Uber-class system?
**A:** Millions of active drivers sending location every ~4 seconds (so ~hundreds-of-thousands to millions of location writes/s), millions of riders, and core latency-sensitive op: "find nearby drivers" in sub-second. The geo-write firehose + nearby-query are the crux.

**Q [must]:** What's the fundamental hard problem in ride-hailing?
**A:** Efficient geospatial indexing: continuously ingesting a flood of driver location updates while answering "which drivers are within X km of this rider, right now?" in real time. It's a moving-points proximity-search problem at scale.

**Q [must]:** Why can't you just do a SQL "WHERE distance(lat,lng) < r" query?
**A:** That's a full table scan computing distance for every driver per request — O(N) per query, impossible at millions of drivers and thousands of QPS. You need a spatial index that prunes to a small candidate set first.

**Q [must]:** What is a geohash and how does it enable nearby search?
**A:** Geohash encodes lat/lng into a base-32 string where shared prefixes mean spatial proximity; you index drivers by geohash cell and query the rider's cell + 8 neighbors. It turns proximity search into a prefix/key lookup.

**Q [must]:** What is H3 (Uber's actual choice) and why hexagons over squares?
**A:** H3 is a hierarchical hexagonal grid. Hexagons have uniform distance to all 6 neighbors (unlike squares' edge-vs-corner asymmetry) and avoid geohash's distortion/edge artifacts, giving cleaner "neighboring cell" semantics for dispatch.

**Q [must]:** What about QuadTree / S2 — when would you mention them?
**A:** QuadTree adaptively subdivides dense regions (good for skewed density), and Google S2 maps the sphere to a Hilbert curve of cells (good range queries, less polar distortion). All three — geohash, quadtree, S2/H3 — are valid; pick one and justify.

**Q [must]:** How do you pick the cell resolution/size?
**A:** Trade-off: cells should hold a manageable number of drivers (tens to low hundreds) so a query reads few cells with small candidate sets. Too coarse = huge candidate scans; too fine = you must read many neighbor cells. Often multi-resolution.

**Q [must]:** Where do live driver locations actually live for fast querying?
**A:** In an in-memory store (Redis with geo commands, or a sharded in-memory geo-index service) keyed by cell, not in a disk DB. Locations are ephemeral and updated every few seconds, so durability matters less than read/write speed.

**Q [must]:** How does a driver location update flow through the system?
**A:** Driver app emits lat/lng every ~4s -> ingested (often via a streaming/gateway layer) -> the driver's cell membership in the in-memory geo-index is updated (remove from old cell, add to new). Updates are high-volume but tiny.

**Q [must]:** Walk the "rider requests a ride / find nearby drivers" path.
**A:** Compute rider's cell, gather that cell + neighboring cells, fetch candidate drivers from the in-memory index, filter by availability/exact-distance/ETA, rank, and return the top matches. Sub-second end to end.

**Q [must]:** What is a hot cell and why is it dangerous?
**A:** A cell over a dense area (airport, stadium, downtown at surge) accumulates a huge number of drivers/requests, making that shard's queries and updates a bottleneck and a hotspot. Uniform gridding fails under skewed demand.

**Q [must]:** How do you mitigate a hot cell?
**A:** Use finer resolution adaptively in dense areas (smaller cells = fewer drivers each), shard/replicate hot cells, cap candidate scans, and load-balance across replicas. Adaptive subdivision (quadtree-like) directly targets density skew.

**Q [must]:** How do you handle the dispatch/matching once you have candidates?
**A:** Matching service scores candidates by ETA (via routing/ETA service using road-network travel time, not straight-line), driver acceptance likelihood, and fairness, then offers the ride. It must avoid double-assigning a driver to two riders.

**Q [must]:** How do you prevent two riders from being matched to the same driver?
**A:** Treat the driver as a lockable resource: atomic claim (distributed lock / conditional update / compare-and-set on driver state) so only one match succeeds; the other rider gets the next candidate. Matching needs strong consistency here even though location is eventually consistent.

**Q [must]:** Straight-line distance vs road-network ETA — which do you rank by?
**A:** Use ETA from a routing engine over the road graph (accounting for traffic), not haversine distance — the geographically closest driver may be across a river or in traffic. Geo-index gives *candidates*; the ETA service gives *ranking*.

**Q [must]:** How is ETA computed at scale?
**A:** A routing/map-matching service over a precomputed road graph with live traffic speeds, often using contraction hierarchies for fast shortest-path, plus ML corrections. ETAs are cached/precomputed for common segments to hit latency.

**Q [must]:** Why is the location-write path designed for eventual consistency but matching for strong consistency?
**A:** A driver's position being 4 seconds stale is fine (eventually consistent, AP-leaning), but assigning a ride must not double-book (strong consistency on the claim). You split the system: AP for the geo firehose, CP for the transactional match.

**Q [must]:** How do you geo-shard the system across regions?
**A:** Partition by geography (city/region), since rides are inherently local — a rider in NYC never matches a driver in LA. Each region runs its own geo-index + matching, which localizes hot cells and bounds the data each node holds.

**Q [must]:** What happens at shard/region boundaries (rider near a city edge)?
**A:** Query neighboring cells even across the partition boundary, or overlap regions slightly, so a driver just across the line isn't invisible. Boundary handling is a classic follow-up — you read neighbor cells regardless of which shard owns them.

**Q [must]:** How do you keep the in-memory geo-index durable / recoverable?
**A:** You mostly don't need durability — drivers re-report location within seconds, so a lost replica rebuilds itself almost immediately from incoming updates. Persist trip/match state durably (that matters); treat live locations as reconstructable cache.

**Q [must]:** How do surge-pricing inputs get computed from this data?
**A:** Aggregate supply (drivers) vs demand (open requests) per cell/region over a short window via the same streaming pipeline; a high demand:supply ratio raises the multiplier. It's a near-real-time geo-windowed aggregation, decoupled from the matching hot path.

**Q [must]:** How do you store the trip itself, separate from live location?
**A:** Trip lifecycle (requested -> matched -> ongoing -> completed) is a durable transactional record in a strongly-consistent store, with the route/locations sampled and persisted for history/billing. This is the system-of-record; the geo-index is throwaway.

**Q [must]:** What's the read:write profile of the geo subsystem, and how does it shape design?
**A:** Write-heavy from location pings (every driver, every 4s) but reads (nearby queries) are bursty and latency-critical. So you optimize for cheap in-place cell-membership updates and pre-pruned candidate reads — both served from memory.

**Q [must]:** How do you do "nearby restaurants/places" (static geo) differently from drivers (moving geo)?
**A:** Static POIs can sit in a persistent spatial index (PostGIS R-tree, or geohash/S2 in a DB) since they don't move — you build it once and read often. Moving drivers need the in-memory, constantly-updated cell index. Same indexing math, different storage tier.

**Q [must]:** Why does H3's hierarchy specifically help Uber?
**A:** You can roll up or drill down resolution by changing the H3 level — coarse cells for city-level supply/demand analytics, fine cells for dispatch — using one consistent indexing scheme. Hierarchy gives multi-resolution analytics + dispatch from the same coordinates.

---

## Cross-Cutting (any of the four will probe these)

**Q [curveball]:** When do you reach for fan-out-on-write vs fan-out-on-read in *any* system?
**A:** Write-fan-out when reads dominate and the fan-out degree is bounded (normal feeds, small group chats); read-fan-out when fan-out degree is huge or readers are sparse (celebrities, mega-channels). The hybrid handles the bimodal reality.

**Q [curveball]:** What's the universal trick when one key is "hot" (celebrity, hot cell, viral video)?
**A:** Detect it, then either don't precompute for it (pull at read), or replicate/split it (shard the hot key, add replicas, request-coalesce). Hotspots are the recurring boss fight across feeds, chat, video, and geo.

**Q [curveball]:** Why does Snowflake-style ID generation show up in feed, chat, and video?
**A:** You need globally-unique, time-sortable IDs without a central counter for ordering, pagination cursors, and idempotent de-dup. 41-bit timestamp + node ID + per-node sequence gives ~4M IDs/node/s, roughly time-ordered, no coordination.

**Q [curveball]:** Where do you put Kafka in each of these systems?
**A:** As the async backbone: feed fan-out jobs, chat persistence/offline queues, video view-event aggregation and transcode triggers, and Uber location/surge streams. It decouples the latency-critical request from heavy downstream work.

**Q [curveball]:** What's your default answer for "how do you scale the counter" in any of these?
**A:** Never hot-write a single row: shard the counter into N sub-counters and sum, or stream events and aggregate approximately in windows. Display eventually-consistent counts; reconcile exact totals offline.

**Q [curveball]:** How do you summarize the CAP posture across these four systems?
**A:** All four lean AP for their high-volume paths (feeds, presence, locations, view counts can be stale) but keep a small CP island where correctness is non-negotiable (ride matching/double-booking, payment, message ordering within a conversation).
