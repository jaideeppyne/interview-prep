# Rapid-Fire Q&A — Foundational HLD Case Studies (L6/L7)
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

Flashcard bank for FAANG Principal/Staff interviews. Each card is a signature decision or a hard follow-up. Answers are tight; numbers are real. Read aloud, answer cold, then check.

---

## Unique ID Generation

**Q [must]:** Why not just use a database auto-increment primary key for distributed IDs?
**A:** A single auto-increment column is a write bottleneck and SPOF; sharding it breaks monotonicity. It also leaks volume/ordering info and can't scale write throughput past one node without coordination.

**Q [must]:** What are the hard requirements for a distributed ID generator?
**A:** Globally unique, roughly time-sortable (k-sorted), 64-bit to fit a BIGINT, high throughput (10k+/s/node), low latency (<1ms), and no central coordination on the hot path.

**Q [must]:** Describe the Twitter Snowflake bit layout.
**A:** 64 bits: 1 sign bit (always 0, keeps it positive), 41 bits timestamp (ms since custom epoch), 10 bits machine/worker ID, 12 bits sequence per ms.

**Q [must]:** How many IDs/ms/machine does Snowflake's 12-bit sequence allow?
**A:** 2^12 = 4096 IDs per millisecond per machine, i.e. ~4.096M IDs/sec/node before you must wait for the next ms.

**Q [must]:** How many machines does the 10-bit worker field support?
**A:** 2^10 = 1024 unique worker IDs, typically split 5 bits datacenter + 5 bits machine (32 DCs × 32 machines).

**Q [must]:** How long does the 41-bit millisecond timestamp last?
**A:** 2^41 ms ≈ 69.7 years from the custom epoch. Pick a recent epoch (e.g. 2020) to maximize remaining lifespan.

**Q [must]:** Why use a custom epoch instead of Unix epoch?
**A:** Subtracting a recent epoch gives smaller timestamp deltas, extending the usable lifespan of the 41-bit field by however many years you skip past 1970.

**Q [must]:** What is the single biggest failure mode of Snowflake?
**A:** Clock skew / backward clock jumps (NTP correction, leap second). If the wall clock moves backward, you can regenerate already-issued timestamps and produce duplicate IDs.

**Q [must]:** How do you handle a backward clock jump in a Snowflake generator?
**A:** Track lastTimestamp; if now < lastTimestamp, either reject/spin-wait until the clock catches up (small jumps) or alarm and refuse to issue IDs (large jumps). Never silently proceed.

**Q [must]:** How do you handle sequence exhaustion within a single millisecond?
**A:** Busy-wait (tilNextMillis) until the clock advances to the next ms, then reset sequence to 0. This caps throughput at 4096/ms per node.

**Q [must]:** Why disable NTP slew/step on Snowflake nodes, or use a monotonic clock?
**A:** A monotonic clock never goes backward, eliminating the duplicate-ID risk from NTP step corrections; you derive wall-time from a stable monotonic base.

**Q [must]:** How are worker IDs assigned safely?
**A:** Via ZooKeeper/etcd sequential ephemeral nodes or a config service that leases a unique ID per process — never hardcoded, to avoid two nodes sharing a worker ID and colliding.

**Q [must]:** What happens if two nodes accidentally get the same worker ID?
**A:** They'll generate identical (timestamp, worker, sequence) tuples and emit duplicate IDs. This is why worker-ID assignment must be coordinated and verified at startup.

**Q [must]:** Snowflake vs UUIDv4 — tradeoff?
**A:** UUIDv4 is 128-bit, zero coordination, but random (terrible for B-tree index locality, causes page splits). Snowflake is 64-bit and time-sortable, far better for indexed PKs.

**Q [must]:** What is UUIDv7 and why does it matter?
**A:** UUIDv7 (2024 RFC 9562) is a 128-bit ID with a 48-bit Unix-ms timestamp prefix making it time-sortable like Snowflake but with no worker coordination. Good middle ground when 128 bits is acceptable.

**Q [must]:** What is the "DB segment / ticket server" approach?
**A:** A central DB hands out ranges (e.g. 1000 IDs at a time) to each server. Servers allocate locally from their range, refetching when depleted — amortizes DB round-trips and survives brief DB outages.

**Q [must]:** Flickr's two-ticket-server trick?
**A:** Two MySQL ticket servers, one issuing odd IDs (auto_increment_offset=1, increment=2), one even. Provides HA without coordination; gaps and out-of-order are acceptable.

**Q [must]:** Why are IDs only "k-sorted" not strictly sorted in Snowflake?
**A:** Within the same millisecond, ordering across machines depends on worker-ID bits, not true event time, and clock skew between nodes blurs ordering. Sorted only to ms granularity globally.

**Q [must]:** Can you make Snowflake IDs non-guessable for security?
**A:** Not inherently — sequential timestamps leak volume and ordering. If unguessability matters, layer a separate opaque token or encrypt; don't expose raw IDs externally.

**Q [must]:** Trade machine-bits for sequence-bits — when?
**A:** Fewer machines but higher per-node throughput: shift bits from the 10-bit worker field to the 12-bit sequence field. The 64-bit budget is fixed; you tune the split to your fleet size vs QPS.

---

## Rate Limiter

**Q [must]:** Where should a rate limiter live — client, gateway, or service?
**A:** At the API gateway / edge for centralized enforcement; client-side is advisory and untrusted. A middleware/sidecar pattern keeps it out of business logic and reusable.

**Q [must]:** Name the five classic rate-limiting algorithms.
**A:** Token bucket, leaky bucket, fixed window counter, sliding window log, and sliding window counter (the last being the common hybrid).

**Q [must]:** How does token bucket work?
**A:** A bucket holds up to N tokens, refilled at R tokens/sec. Each request consumes a token; empty bucket = reject. Allows bursts up to bucket size, then throttles to refill rate.

**Q [must]:** Token bucket's two tuning parameters and what they control?
**A:** Bucket capacity (max burst size) and refill rate (sustained throughput). E.g. capacity 100, refill 10/s allows a 100-request burst then 10/s steady.

**Q [must]:** How does leaky bucket differ from token bucket?
**A:** Leaky bucket processes requests at a fixed outflow rate via a FIFO queue, smoothing bursts into a constant stream. Token bucket allows bursts; leaky bucket enforces a steady rate.

**Q [must]:** Downside of leaky bucket?
**A:** A queue-based fixed outflow can starve recent requests under sustained load and adds latency; bursts get queued (delayed) rather than allowed, hurting bursty-but-legitimate traffic.

**Q [must]:** What's the flaw in fixed-window counters?
**A:** Boundary bursts: a client can send N requests at 0:59 and N more at 1:01, getting 2N within a 2-second span while never violating any single 1-minute window.

**Q [must]:** How does sliding window log fix the boundary problem?
**A:** Store a timestamp per request in a sorted set; on each request, drop entries older than the window and count what remains. Accurate but memory-heavy (one entry per request).

**Q [must]:** How does sliding window counter approximate the log cheaply?
**A:** Weighted sum: current-window count + previous-window count × (overlap fraction). E.g. at 30% into the current minute, count = curr + prev×0.7. O(1) memory, ~good enough.

**Q [must]:** Where do you store counters for a distributed rate limiter?
**A:** Centralized Redis (or Memcached) so all gateway nodes share state. Local in-memory counters per node would let total traffic exceed the limit by Nnodes×limit.

**Q [must]:** How do you make Redis rate-limit checks atomic?
**A:** A Lua script (or MULTI/EXEC) that reads, decrements, and sets TTL in one round-trip — prevents the race where two requests both read "1 token left" and both pass.

**Q [must]:** Fail-open vs fail-closed when the rate limiter (Redis) is down?
**A:** Fail-open (allow traffic) preserves availability but risks overload/abuse; fail-closed (reject) protects the backend but causes an outage. Most user-facing APIs fail open; abuse-sensitive paths fail closed.

**Q [must]:** What HTTP status and headers does a rate limiter return on throttle?
**A:** 429 Too Many Requests, with Retry-After (seconds) and optionally X-RateLimit-Limit / X-RateLimit-Remaining / X-RateLimit-Reset so clients can self-throttle.

**Q [must]:** How do you rate-limit by multiple dimensions (user, IP, endpoint)?
**A:** Composite keys like `{userId}:{endpoint}` with independent buckets, plus a coarser `{ip}` bucket. Evaluate the most specific matching rule or all applicable rules.

**Q [must]:** How do you avoid a Redis round-trip on every request at high QPS?
**A:** Local token buckets synced periodically (sloppy counters) or sticky routing so a key always hits the same node. Trade a little accuracy for latency; tolerate small overshoot.

**Q [must]:** What's the synchronization issue with per-node local counters?
**A:** Race conditions and staleness: each node sees only its slice, so the global limit can be exceeded. You either accept overshoot (sloppy) or pay for centralized state.

**Q [must]:** How do you handle the thundering-herd of clients all retrying after Retry-After?
**A:** Add jitter to Retry-After and require exponential backoff with randomization on the client, so retries spread out instead of synchronizing into a new spike.

**Q [must]:** How does the sliding-window counter behave at low traffic vs the log?
**A:** It assumes uniform request distribution within windows, so it can slightly over- or under-count at boundaries with bursty traffic — acceptable tradeoff for O(1) memory.

**Q [must]:** Rate limiter for a distributed system at 1M QPS — what dominates the design?
**A:** Minimizing the centralized-store round-trip: shard Redis by key, use local pre-checks, and accept sloppy counters. Network latency to the store, not the algorithm, is the bottleneck.

---

## URL Shortener

**Q [must]:** What are the two core operations of a URL shortener?
**A:** Write: shorten(longURL) → shortURL (low volume). Read: redirect(shortURL) → longURL (high volume). Read:write is heavily skewed, often 100:1, so optimize reads.

**Q [must]:** How long should the short code be, and why?
**A:** 7 base62 characters: 62^7 ≈ 3.5 trillion combinations. Enough for ~years at billions of URLs; 6 chars (56B) may be too few at scale, 7 is the standard answer.

**Q [must]:** What's base62 and why use it?
**A:** [a-zA-Z0-9] = 62 symbols, URL-safe and case-sensitive for density. Base62(id) turns a numeric ID into a short alphanumeric code without special characters needing escaping.

**Q [must]:** Approach 1: hashing the long URL — how and what's the catch?
**A:** Hash (MD5/SHA) the URL, take the first 7 base62 chars. Catch: collisions require detection (check DB, append/rehash on conflict), and identical URLs map to one code (may be undesirable).

**Q [must]:** Approach 2: counter + base62 encoding — how?
**A:** Use a global distributed counter (e.g. Snowflake/ZooKeeper/range allocator) to get a unique integer, then base62-encode it. No collisions by construction; codes are sequential/guessable.

**Q [must]:** Counter-based codes are guessable/enumerable — how to fix?
**A:** Base62-encode a non-sequential ID (e.g. Snowflake) or apply a reversible permutation/XOR before encoding, so consecutive IDs don't produce adjacent codes.

**Q [must]:** Approach 3: pre-generated key (KGS) — what is it?
**A:** A Key Generation Service pre-computes random unique 7-char keys into a DB, hands them out, and marks them used. Removes collision checks from the write path; needs concurrency control on key handout.

**Q [must]:** How does KGS avoid handing the same key to two servers?
**A:** Keys live in two tables (available/used); a server grabs a batch under a transaction or moves them atomically. Each app server caches a chunk of keys in memory to reduce contention.

**Q [must]:** What database fits a URL shortener and why?
**A:** A KV store / NoSQL (DynamoDB, Cassandra) keyed by shortCode — simple point lookups, no joins, massive read scale, easy horizontal sharding. The access pattern is pure key-value.

**Q [must]:** How do you make redirects fast?
**A:** Cache hot mappings in Redis/Memcached (80/20 — a few URLs get most traffic) and serve from edge/CDN. Cache hit avoids the DB; LRU eviction on the cache.

**Q [must]:** 301 vs 302 redirect — which and why?
**A:** 301 (permanent) lets browsers/CDN cache the redirect → fewer server hits but you lose click analytics. 302 (temporary) routes every click through you → accurate analytics but more load. Pick per analytics need.

**Q [must]:** How do you support custom aliases?
**A:** Let users supply a code; check uniqueness against the store (conditional insert / unique index). Reject on collision. Reserve a separate namespace or just enforce global uniqueness.

**Q [must]:** How do you handle URL expiration?
**A:** Store an expiry timestamp; a lazy check on read (return 404/410 if expired) plus a background TTL cleanup job. DynamoDB TTL can auto-delete expired rows.

**Q [must]:** Capacity: 100M new URLs/day — what's the write QPS and storage?
**A:** ~1160 writes/sec average (100M/86400). At ~500 bytes/record that's ~50GB/day, ~18TB/year. Reads at 100:1 ≈ 116k reads/sec.

**Q [must]:** How do you shard the URL database?
**A:** Hash-shard by shortCode (consistent hashing) for even read distribution. Range-sharding by sequential code would hot-spot the newest shard.

**Q [must]:** Why is hashing-the-URL bad for analytics-rich shorteners?
**A:** Same long URL → same code means you can't distinguish campaigns. Counter/KGS gives a unique code per shorten request, enabling per-link analytics.

**Q [must]:** How do you prevent abuse (malware/phishing links)?
**A:** Check submitted URLs against safe-browsing blocklists at creation and lazily at redirect; rate-limit creation per user/IP; allow takedown by invalidating the code.

**Q [must]:** How do you compute analytics (clicks) without slowing redirects?
**A:** Emit an async event (Kafka) on each redirect; aggregate offline. Never block the 302 on a synchronous analytics write.

---

## Pastebin

**Q [must]:** How is Pastebin different from a URL shortener?
**A:** Pastebin stores the actual content (text blobs, often large) and returns a key, whereas a shortener stores only a pointer to an external URL. Pastebin needs a blob store, not just a KV map.

**Q [must]:** Where do you store the paste content vs the metadata?
**A:** Metadata (key, createdAt, expiry, size) in a KV/SQL store; the actual paste blob in object storage (S3) or a blob column. Separating keeps the metadata store small and fast.

**Q [must]:** Why put large pastes in S3 rather than the database?
**A:** Object stores are cheap, durable (11 nines), and scale to large/variable blob sizes without bloating the DB. The DB row holds an S3 pointer; redirects/fetches stream from S3 (often via CDN).

**Q [must]:** How big a paste do you allow and why cap it?
**A:** Typically cap at ~10MB. Caps bound storage cost, prevent abuse, and keep single-object reads cheap; reject oversize at upload with a 413.

**Q [must]:** How is the paste key generated?
**A:** Same as URL shortener — KGS pre-generated keys or base62(counter)/hash, 7–8 chars. Collisions handled by conditional insert.

**Q [must]:** How do you handle paste expiration (e.g. "burn after reading")?
**A:** Store TTL/expiry in metadata; lazy-delete on read plus background cleanup. "Burn after reading" deletes the blob after the first successful fetch (atomic flag flip).

**Q [must]:** Read path for a popular paste?
**A:** CDN caches the immutable blob (content never changes), so most reads never hit origin. Metadata lookup hits cache → DB; blob served from CDN/S3.

**Q [must]:** Why is Pastebin content highly cacheable?
**A:** Pastes are immutable after creation — set long cache TTLs and CDN them freely. Only expiry/deletion invalidates, handled by the lazy 404/410 check.

**Q [must]:** Capacity: 1M pastes/day at avg 10KB — storage/year?
**A:** ~10GB/day raw content, ~3.65TB/year, plus metadata. Multiply by replication factor (3×) for actual provisioned storage.

**Q [must]:** How do you secure private/unlisted pastes?
**A:** Use long, random, unguessable keys (high entropy) so they can't be enumerated, plus optional auth/password. Don't rely on sequential keys for private content.

---

## Web Crawler

**Q [must]:** What are the core components of a web crawler?
**A:** URL frontier (queue), HTML downloader/fetcher, DNS resolver, content parser, duplicate detection (content + URL), and storage. Plus a politeness/scheduling layer.

**Q [must]:** What is the URL frontier and why is it more than a simple queue?
**A:** It's the to-be-crawled URL store with two goals: politeness (don't hammer one host) and priority (crawl important pages first). Implemented as front queues (priority) + back queues (per-host).

**Q [must]:** How does the frontier enforce politeness?
**A:** Back queues are mapped one-per-host with a delay; a worker pulls from a host's queue only after the per-host crawl-delay has elapsed, so one host is hit by at most one connection at a time.

**Q [must]:** What is a typical politeness delay between requests to the same host?
**A:** Honor robots.txt Crawl-delay if present, else a default like 1 request/sec/host (or adaptive based on the host's response time). Never parallelize aggressively against one domain.

**Q [must]:** How does robots.txt fit in?
**A:** Fetch and cache robots.txt per host (with its own TTL); respect Disallow rules and Crawl-delay before queuing any URL from that host. Caching avoids refetching it constantly.

**Q [must]:** How do you detect already-seen URLs at scale (billions)?
**A:** A Bloom filter for membership "seen?" — O(1), tiny memory, no false negatives. False positives mean you occasionally skip a new URL, an acceptable loss vs storing every URL hash.

**Q [must]:** Why a Bloom filter and not a hash set for URL dedup?
**A:** A billion-URL hash set is huge; a Bloom filter with ~10 bits/element gives ~1% false positive at ~1.2GB for 1B URLs. Tradeoff: false positives skip some URLs, never crawl a dup twice falsely-negative.

**Q [must]:** How do you detect duplicate content (not just duplicate URLs)?
**A:** Hash the page content (e.g. SHA-256) or use SimHash/MinHash for near-duplicate detection; compare against seen-content hashes so mirrored/syndicated pages aren't reprocessed.

**Q [must]:** What's the difference between URL dedup and content dedup?
**A:** URL dedup avoids re-fetching the same address; content dedup avoids re-storing the same bytes reached via different URLs (mirrors, session-id query params). You need both.

**Q [must]:** How do you handle crawler traps and infinite spaces?
**A:** Cap URL depth and path length, limit URLs per domain, detect repeating path patterns, and set a max pages per host. Calendars/faceted nav generate infinite URLs otherwise.

**Q [must]:** How does DNS become a bottleneck and how do you fix it?
**A:** Synchronous DNS resolution is slow (tens–hundreds of ms) and can serialize crawling. Use a local caching DNS resolver and async resolution to avoid blocking fetcher threads.

**Q [must]:** BFS vs DFS for crawling — which and why?
**A:** BFS (FIFO frontier) is standard — it spreads across hosts and surfaces high-quality pages near seeds first. Pure DFS would tunnel deep into one site and worsen politeness.

**Q [must]:** How do you prioritize which URLs to crawl first?
**A:** Front queues by priority signal (PageRank, freshness, inbound links, update frequency). Important/frequently-changing pages get higher priority and more frequent recrawls.

**Q [must]:** How do you keep the crawl fresh (recrawling)?
**A:** Track per-page change frequency; recrawl high-churn pages (news) often and static pages rarely. Adaptive recrawl based on observed change history (e.g. Poisson model of update rate).

**Q [must]:** How do you make the crawler distributed/horizontally scalable?
**A:** Shard the frontier by host (consistent hashing) so each worker owns a set of hosts — this naturally enforces politeness and avoids two workers hitting the same host.

**Q [must]:** Why shard the frontier by host rather than by URL hash?
**A:** Host-sharding keeps all of a host's URLs on one worker, so the per-host politeness delay is enforced locally without cross-worker coordination. URL-hash sharding would spread one host across workers.

**Q [must]:** How do you handle a slow or non-responsive server politely?
**A:** Per-host timeouts, exponential backoff on errors, and a max-retry cap; mark dead hosts and deprioritize. Adapt the crawl-delay up when the host is slow.

**Q [must]:** Storage scale: crawl 1B pages/month at 500KB avg — how much?
**A:** ~500TB/month of raw HTML. Compress (gzip ~5–10×) and store in a distributed FS/object store; keep only parsed text + metadata hot, archive raw.

**Q [must]:** How do you avoid re-downloading unchanged pages?
**A:** Use HTTP conditional requests — If-Modified-Since / ETag. A 304 Not Modified saves bandwidth and processing; store last ETag/Last-Modified per URL.

**Q [must]:** What's the role of a priority + politeness two-queue design (Mercator-style)?
**A:** Front queues select by priority; back queues enforce per-host rate. A router maps URLs front→back by host, and a heap times when each back queue is next eligible. Decouples "what to crawl" from "when to crawl it."

---

## Notification System

**Q [must]:** What channels must a notification system support and how do they differ?
**A:** Push (APNs/FCM), SMS (Twilio), Email (SES/SendGrid), and in-app. Each has different providers, latency, cost, and delivery guarantees, so abstract them behind a channel interface.

**Q [must]:** Sketch the high-level notification pipeline.
**A:** Service → notification API → message queue (Kafka/SQS) → per-channel workers → third-party provider → device. Queue decouples producers from rate-limited providers and absorbs spikes.

**Q [must]:** Why put a message queue between the API and the senders?
**A:** To decouple producers from provider rate limits, absorb bursts, retry failures independently per channel, and prevent a slow provider from blocking the request path. Also enables fan-out.

**Q [must]:** How do you prevent sending the same notification twice (idempotency)?
**A:** Attach a client-supplied idempotency/dedup key per notification; store sent keys (with TTL) and check before sending. Retries with the same key become no-ops.

**Q [must]:** Why is exactly-once delivery effectively impossible, and what do you target?
**A:** Network failures mean you can't atomically "send + record sent." Target at-least-once delivery with idempotency keys / client-side dedup, yielding effectively-once user experience.

**Q [must]:** Where does the dedup key get checked to make retries safe?
**A:** Before the provider call: a fast store (Redis) keyed by dedup-id with a TTL covering the retry window. If present → skip; else set and send. Make the check-and-set atomic.

**Q [must]:** What is fan-out and where does it appear?
**A:** Fan-out = one event → many recipient notifications (e.g. a post notifying 1M followers). It appears at the recipient-expansion stage; you enqueue per-recipient messages, often in batches.

**Q [must]:** Fan-out-on-write vs fan-out-on-read for notifications?
**A:** On-write (push): precompute and enqueue per follower at event time — fast reads, expensive for celebrities. On-read (pull): compute at fetch — cheap writes, slower reads. Hybrid for high-fan-out accounts.

**Q [must]:** How do you handle the celebrity/hot-key fan-out problem (millions of followers)?
**A:** Hybrid: precompute for most users but lazily pull for accounts with huge follower counts, and batch/throttle the enqueue so one event doesn't flood the queue. Spread fan-out across workers.

**Q [must]:** How do you handle provider rate limits (e.g. APNs/SMS throughput caps)?
**A:** Per-provider rate-limited worker pools and token buckets; queue backpressure when limits are hit. Shard sends across provider accounts if one account's quota is insufficient.

**Q [must]:** How do you retry failed notifications without hammering the provider?
**A:** Exponential backoff with jitter, capped retries, then a dead-letter queue for inspection. Distinguish retryable (5xx/timeout) from terminal (invalid token) failures — don't retry the latter.

**Q [must]:** What do you do with a permanently invalid device token?
**A:** On a hard-bounce/unregistered response from APNs/FCM, mark the token dead and stop sending; clean it from the device registry to avoid wasted sends.

**Q [must]:** How do you respect user notification preferences and opt-outs?
**A:** A preference/settings service checked before sending — per-channel and per-category opt-in/out, plus mandatory unsubscribe for email/SMS (compliance). Filter at enqueue or just before send.

**Q [must]:** How do you implement rate limiting per user (don't spam them)?
**A:** Per-user notification caps (e.g. max N/hour/category) and digest/batching so multiple events collapse into one notification. Apply before fan-out to suppress floods.

**Q [must]:** How do you prioritize urgent (OTP, security) vs marketing notifications?
**A:** Separate high-priority and bulk queues with dedicated workers; transactional/OTP traffic bypasses batching and gets first claim on provider throughput.

**Q [must]:** How do you guarantee ordering of notifications when it matters?
**A:** Partition the queue by user/recipient key so a single user's messages are processed in order by one consumer. Global ordering is impractical; per-key ordering is enough.

**Q [must]:** How do you track delivery status and analytics?
**A:** Emit state events (queued, sent, delivered, opened, failed) to an analytics pipeline; providers send delivery receipts/webhooks (APNs feedback, SMS DLRs) you ingest asynchronously.

**Q [must]:** How do you handle a notification template/content service?
**A:** A templating layer renders channel-specific content (localized, personalized) from a template ID + variables, decoupling content from delivery so non-engineers can edit templates.

**Q [must]:** How do you scale the system to spikes (e.g. breaking-news blast to 50M users)?
**A:** Queue absorbs the spike; autoscale channel workers; pre-shard recipients; throttle to provider limits so the blast drains over minutes rather than overwhelming providers. Backpressure protects upstream.

**Q [must]:** Why must the notification API call be async (fire-and-enqueue)?
**A:** The caller shouldn't wait on third-party providers' latency/failures. Accept, enqueue, return 202; do the actual delivery (and retries) asynchronously in workers.

**Q [must]:** How do you prevent duplicate notifications when a fan-out worker crashes mid-batch?
**A:** Idempotency keys per (event, recipient) plus at-least-once queue semantics: on redelivery, the dedup check suppresses already-sent ones, so a partial batch resumes safely.

**Q [must]:** Where would you use a CDC/outbox pattern in this system?
**A:** The transactional outbox: write the notification intent in the same DB transaction as the business event, then a relay publishes it to Kafka — avoids the "DB committed but queue publish failed" inconsistency.

---

## Cross-Cutting Rapid-Fire

**Q [curveball]:** When does a problem call for a Bloom filter vs an exact set?
**A:** When you need fast membership with huge cardinality and can tolerate false positives but not false negatives (crawler "seen URL", cache "definitely-not-present" check). Trades a little accuracy for massive memory savings.

**Q [curveball]:** When do you pick fail-open vs fail-closed in general?
**A:** Fail-open when availability > correctness for that path (rate limiter on a read API); fail-closed when correctness/security > availability (payment, auth, abuse-sensitive writes).

**Q [curveball]:** Idempotency key vs dedup key — same thing?
**A:** Functionally yes: a caller-supplied unique token letting the system safely collapse retries of the same logical operation into one effect. Store and check it before the side-effect.

**Q [curveball]:** Why does index locality make Snowflake/UUIDv7 beat UUIDv4 in databases?
**A:** Time-ordered keys append to the right edge of the B-tree (sequential inserts, fewer page splits, better cache hit). Random UUIDv4 scatters inserts across the tree, fragmenting it.

**Q [curveball]:** Consistent hashing — why does it recur in these designs?
**A:** It distributes keys (URLs, crawler hosts, cache entries, rate-limit shards) across nodes so adding/removing a node only remaps ~1/N keys, avoiding mass reshuffling and hot spots.

**Q [curveball]:** What's the single most common "signature" follow-up across these systems?
**A:** "What happens when the central component fails or the clock/network misbehaves?" — clock skew (Snowflake), Redis down (rate limiter), provider down (notifications), crawler trap (crawler). Always have the failure-mode answer ready.
