# Gold-Standard Mock Interview — Design Twitter / News Feed (L6/L7)

> A full transcript of a Principal/Staff-level system design interview, performed at clear **STRONG HIRE** level. The candidate drives, quantifies, names trade-offs, and defends decisions under pushback. Read it as a model of *how to perform*, not just *what to say*.

---

**Interviewer:** Thanks for joining. I'd like you to design Twitter. Specifically, the core experience: users post short messages, follow each other, and see a home timeline of posts from people they follow. Where do you want to start?

**Candidate:** Great, this is a classic but the interesting parts hide in the details, so let me first scope it tightly, then size it, then design, and we'll spend most of our time on the one decision that defines the whole system — how the home timeline gets assembled. Before I draw anything, let me confirm what we're building and what we're explicitly not.

Let me list the functional requirements I think are in-scope:

1. **Post a tweet** — text, up to 280 chars, optionally with media references.
2. **Follow / unfollow** a user — this builds the social graph.
3. **Home timeline** — the feed of tweets from people I follow. This is the read-heavy, latency-critical surface.
4. **User timeline** — the list of a single user's own tweets (their profile page).

And the things I'll consciously *defer* so we don't boil the ocean: search, DMs, trends, notifications, hashtags, the recommendation "For You" algorithmic feed beyond a basic ranking discussion, and content moderation. I'll mention where they hook in but won't design them. Does that scoping match what you have in mind, or is there a surface you specifically want me to prioritize?

**Interviewer:** That's the right scope. Home timeline is the heart of it — make sure we get deep there. Go ahead and state your assumptions.

**Candidate:** Will do. Let me write down the assumptions that drive the math, because the architecture is essentially a consequence of two numbers: the read:write ratio and the follower-count distribution.

**Assumptions:**

- **300M daily active users (DAU).** Roughly Twitter-scale.
- **Read-heavy.** People consume far more than they produce. I'll assume a user opens the app and refreshes their home timeline on the order of tens of times a day, but posts only a couple of times a day. I'll quantify this in a second — but the headline is reads dominate writes by ~50–100x.
- **Skewed follow graph.** This is the single most important assumption. The median user has maybe a few hundred followers, but the distribution has a brutal long tail: celebrities and brands have tens of millions, and the top accounts have **100M+ followers**. That power-law tail is what breaks the naive design, so I'm going to design *around* it from the start.
- **Eventual consistency is acceptable.** If my tweet shows up in a follower's feed a few seconds late, nobody cares and nobody can even tell. There's no correctness invariant being violated. I'll lean on that hard — it's what makes the whole thing affordable.
- **Timelines are recency-biased and bounded.** Nobody scrolls back 3 weeks in their home feed. I only need to keep a relatively small, fresh window materialized; the deep archive can be reconstructed on demand.

Let me now turn these into actual numbers, because the design follows the math.

**Interviewer:** Please. Show me the estimation.

**Candidate:** 

**Writes (tweets posted):**
- 300M DAU, assume each posts ~2 tweets/day on average (generous — most lurk, a few post a lot).
- 300M × 2 = **600M tweets/day**.
- 600M / 86,400 sec ≈ **~7,000 tweets/sec average**.
- Peak is spikier than that — big events (sports finals, breaking news) drive 5–10x. I'll provision for a **peak of ~50K–70K writes/sec**.

**Reads (home timeline fetches):**
- Say each DAU opens the app and pulls/refreshes their timeline ~20 times/day.
- 300M × 20 = **6B timeline reads/day**.
- 6B / 86,400 ≈ **~70,000 reads/sec average**, peak **~350K–700K reads/sec**.

So my **read:write ratio is ~50:1 to 100:1**. That asymmetry is the thesis of the whole design: **I should pay expensive work at write time so that reads are dirt cheap**, because reads are 100x more frequent. That's the argument for fan-out-on-write. Hold that thought — I'll complicate it shortly because of celebrities.

**Storage (tweets):**
- A tweet is small: ~280 chars of text, plus metadata (tweet_id, user_id, timestamp, media pointers, counters). Call it ~300 bytes of actual text, ~1 KB with all metadata and overhead.
- 600M tweets/day × 1 KB = **~600 GB/day** of raw tweet data.
- Over a year: ~220 TB/year. Over 5 years with replication (3x): order of **~3 PB**. That's large but extremely manageable for a sharded store — tweets are tiny and we never delete much. Media (images/video) is the real storage hog, and I'll push that entirely into a blob store + CDN, keeping it out of the tweet path.

**Timeline cache sizing — this one matters:**
- I'll materialize each user's home timeline as a list of **tweet IDs**, not full tweets. A tweet ID is 8 bytes.
- Cap each timeline at the most recent **~800 tweet IDs** (a few hundred is plenty for the active scroll window).
- 800 × 8 bytes = ~6.4 KB per user. But I only need to keep *active* users' timelines hot — say 300M active timelines.
- 300M × ~8 KB (with overhead) ≈ **~2.4 TB** of timeline-cache RAM. Sharded across a Redis fleet, that's a few dozen large nodes. Very affordable, and it's the thing that makes reads O(1).

That ID-only choice is deliberate and I'll come back to it — storing IDs instead of tweet bodies is what keeps the cache small and avoids massive duplication.

**Interviewer:** Good. Let me see the API and data model before we get into the architecture.

**Candidate:** 

**Public API** (REST-ish; I'd put a gateway in front for auth, rate-limiting, TLS):

```
POST   /v1/tweets
         body: { text, media_ids[] }
         auth: bearer token  ->  { tweet_id, created_at }

POST   /v1/follow        body: { followee_id }   -> 200
DELETE /v1/follow/{followee_id}                   -> 200

GET    /v1/feed/home?cursor=<opaque>&limit=50
         -> { tweets:[...hydrated...], next_cursor }

GET    /v1/users/{id}/tweets?cursor=&limit=50     -> user timeline
```

Two things I'm being intentional about:
- **Cursor-based pagination, not offset.** Offsets break when new tweets arrive at the head; an opaque cursor (encoding the last-seen tweet_id / timestamp) gives stable paging on a constantly-growing list.
- **The home feed read returns *hydrated* tweets**, but internally the timeline is stored as IDs and hydrated at read time. That split is core to the design.

**Data model:**

```
Tweet            (sharded by tweet_id)
  tweet_id   PK   (Snowflake: time-sortable 64-bit)
  author_id
  text
  media_ids[]
  created_at
  reply_to, counters (likes/retweets) — denormalized

User
  user_id PK, handle, display_name, ...

Follow graph   (the social graph — two access patterns!)
  followers(user_id) -> set of follower_ids   # who follows ME (fan-out targets)
  following(user_id) -> set of followee_ids   # who I follow (pull source)
  -> stored twice, both directions, because both queries are hot.

HomeTimeline   (the materialized cache, in Redis)
  key:   timeline:{user_id}
  value: capped sorted list of tweet_ids (most recent ~800)
```

Two design notes on the model. First, **tweet_id is a Snowflake ID** — a 64-bit ID with a timestamp prefix, so IDs are roughly time-sortable. That means I can merge and sort timelines by ID alone without a separate timestamp lookup, and pagination cursors are just IDs. Second, the **follow graph is stored bidirectionally**. When you post, I need *your followers* to fan out to. When I do a pull for celebrities, I need *who you follow*. Different directions, both hot, so I materialize both adjacency lists rather than doing expensive reverse lookups.

**Interviewer:** Makes sense. Draw me the architecture.

**Candidate:** Here's the high-level picture. I'll narrate the write path and the read path separately because they're almost two different systems joined at the timeline cache.

```
                          ┌──────────────┐
        Clients  ───────► │  API Gateway │  (auth, rate-limit, TLS)
                          └──────┬───────┘
                  ┌──────────────┴───────────────┐
                  ▼                               ▼
          ┌──────────────┐                ┌──────────────────┐
          │ Write Service│                │  Timeline Service │  (read path)
          │ (post tweet) │                │  (assemble feed)  │
          └──────┬───────┘                └─────┬────────┬────┘
                 │                               │        │
         writes tweet                     read home    pull recent
                 │                         timeline IDs  celeb tweets
                 ▼                               │        │
          ┌──────────────┐                       │        │
          │ Tweet Store  │◄──── hydrate IDs ─────┼────────┘
          │ (sharded DB) │                       │
          └──────┬───────┘                       ▼
                 │                        ┌───────────────┐
        emit "tweet created"             │ Home Timeline │
                 ▼                        │ Cache (Redis) │
          ┌──────────────┐               │  IDs per user │
          │  Fan-out      │──── push ───►└───────────────┘
          │  Service      │   tweet_id        ▲
          │ (async, Kafka)│   into each       │
          └──────┬────────┘   follower's      │
                 │            timeline         │
                 ▼                             │
          ┌──────────────┐                     │
          │ Follow-graph │─── who follows me ──┘
          │   Store      │
          └──────────────┘
```

**Write path:** Client POSTs a tweet → Write Service persists it to the sharded Tweet Store and assigns a Snowflake ID → it emits a `tweet_created` event onto a durable log (Kafka) → the **Fan-out Service** consumes that event, looks up the author's follower list, and **pushes the tweet_id into each follower's home-timeline list in Redis**. This is fan-out-on-write, and it's asynchronous so the user's POST returns in single-digit milliseconds without waiting for fan-out.

**Read path:** Client GETs home feed → Timeline Service reads that user's precomputed list of ~800 tweet_ids from Redis (one fast lookup) → **hydrates** those IDs into full tweet objects from the Tweet Store (mostly served from a tweet cache) → applies ranking → returns the page. Because the heavy lifting already happened at write time, the read is essentially "fetch a list, hydrate, return."

Now — that picture is the *push* model. The interesting question, and where I'd spend real design effort, is: **is push always the right move?** Let me make the central decision explicit.

**Interviewer:** Yes, that's exactly what I want to dig into. Fan-out-on-write versus fan-out-on-read. Walk me through it, and tell me what you'd actually build.

**Candidate:** This is the crux, so let me lay out both, why each one alone fails, and then the hybrid I'd actually ship.

**Option A — Fan-out-on-write (push):** When you tweet, I immediately write your tweet_id into every follower's timeline list. 
- *Pro:* Reads are O(1) and blazing fast — the timeline is already assembled. Given my 100:1 read:write ratio, optimizing the 100 at the cost of the 1 is the right economic trade.
- *Con:* Writes are amplified by your follower count. If you have 200 followers, one tweet = 200 cache writes. Fine. **But if you have 100M followers, one tweet = 100M cache writes.** That's the celebrity write-storm, and it's catastrophic.

**Option B — Fan-out-on-read (pull):** Store nothing precomputed. When you open your feed, I look up everyone you follow, fetch their recent tweets, merge-sort by time, and return.
- *Pro:* Writes are trivial — posting a tweet is one insert, no fan-out. Celebrities cost nothing extra to post.
- *Con:* Reads are brutally expensive and they're the 100x-more-common operation. If you follow 1,000 people, every single refresh becomes 1,000 lookups + a merge. At 70K reads/sec that's tens of millions of backend queries per second. It collapses.

So neither pure model works: **pure push dies on the celebrity write-storm; pure pull dies on the read amplification of the common case.** The answer is a **hybrid**, and the split is driven by exactly the skewed distribution I flagged in my assumptions.

**The hybrid I'd build:**

1. **Push for normal users.** For the vast majority of authors — anyone below a follower threshold, say **~10K–100K followers** — I fan out on write. Their follower count is small, so the write amplification is bounded and cheap, and their followers get O(1) reads.

2. **Pull for celebrities.** For the handful of accounts above that threshold, I **do not** fan out on write. Their tweets just go to the Tweet Store and a small per-celebrity "recent tweets" cache. At read time, when a user opens their feed, I take their precomputed (pushed) timeline AND **separately pull the recent tweets of the small number of celebrities they follow**, then **merge the two at read time**. Because any given user only follows a handful of celebrities (not thousands), this read-time pull is cheap — it's bounded by "celebrities-you-follow," which is tiny.

3. **Pull (don't push) for inactive users.** Even for a normal-sized author, pushing into the timeline of someone who hasn't opened the app in 3 months is wasted work — we're paying RAM and writes to maintain a feed nobody reads. So I **skip fan-out to inactive followers** and reconstruct their timeline on demand the next time they show up. This shaves a huge fraction of fan-out writes, since DAU is a subset of total registered users.

So the rule is: **push to active normal-user followers; pull celebrities and cold/inactive users at read time.** That hybrid is what makes the 100M-follower case survivable while keeping the common-case read O(1).

**Interviewer:** Let's make it concrete. A celebrity with 100M followers tweets. Walk me step by step through what happens in your system, and convince me it doesn't fall over.

**Candidate:** Good — this is the scenario the whole design exists to handle. In a naive push system, this is the apocalypse: one tweet → 100M cache writes, a multi-gigabyte write storm slamming the Redis fleet, fan-out lag spiking into minutes, and a hot-shard meltdown. So here's what happens in *my* hybrid instead:

1. **Post is cheap.** The celebrity POSTs. Write Service persists the tweet to the Tweet Store, assigns a Snowflake ID, returns 200 in a few ms. Done. **No fan-out is triggered** — the Fan-out Service checks the author's follower count, sees it's above the celebrity threshold, and *deliberately does nothing* beyond updating the celebrity's own "recent tweets" cache entry. So the write cost is **O(1), not O(100M).** The write storm simply never happens.

2. **The cost moves to read time, and it's distributed.** Now, when each of those 100M followers next opens their feed — which happens spread out over time, not all at once — the Timeline Service does its normal thing: read the user's pushed timeline from Redis, AND fetch the recent tweets of the celebrities they follow from the per-celebrity recent-tweets cache, then merge. 

3. **Why the read-side pull is cheap:** the celebrity's recent tweets are in a tiny, **extremely hot, heavily-cached** entry — it's a handful of tweet IDs, read-only, the perfect cache candidate. Every one of those 100M reads hits the *same* cached object, so it's served from memory and replicated across read replicas. One celebrity tweet that 100M people will see is **one cache write and N cache reads of a shared object** — which is exactly the access pattern caches are built for — instead of **N cache writes** of duplicated data.

So the magic is: **I turned a 100M-write fan-out storm into a single shared cached object that's read on demand.** The work is the same total eyeballs, but it's now (a) deferred so it's smeared across time instead of a thunderclap, (b) deduplicated into one hot object instead of 100M copies, and (c) absorbed by the cache tier, which is the cheapest place to absorb read load. That's why it doesn't fall over.

One more refinement: for a *borderline* mega-account, I can even **hybridize the hybrid** — push to their most-engaged/most-active followers (so those users get instant freshness) and pull for the long tail. But I'd only add that complexity if metrics showed celebrity-tweet freshness was a real user complaint.

**Interviewer:** You keep saying you cap the timeline at ~800 IDs. How exactly do you cap timeline storage, and what happens when someone scrolls past the cap?

**Candidate:** Right. The cap is what keeps the Redis fleet from growing unbounded, and the trick is that the cap only affects the *hot, materialized* window — never the user's access to history.

**How the cap works mechanically:** the home timeline in Redis is a capped, sorted structure — think a Redis sorted set or list scored by tweet_id (which is time-sortable). On every fan-out push, after inserting the new tweet_id, I **trim to the most recent ~800 entries** (`LTRIM` / `ZREMRANGEBYRANK`). So insertion is "push + trim," and the structure can never exceed the cap. That's how I bound it to my ~2.4 TB RAM budget regardless of how active people are.

**Why 800 is enough:** nobody actively scrolls back hundreds of tweets in a home feed in one session. A few hundred IDs covers easily more than a typical scroll session, plus headroom. It's a tunable knob — I'd set it from real session-depth metrics, not a guess.

**What happens past the cap:** when a user scrolls beyond the materialized window (rare), I **fall back to fan-out-on-read for the tail.** The cursor tells me where they are; I take the people they follow, query the Tweet Store for tweets older than the cursor, merge, and return. It's slower — but it's a cold, rare path, so paying pull cost there is completely acceptable. I optimize the hot 99% (the cached window) and tolerate slowness in the cold 1% (deep scroll). That's the same philosophy as the celebrity decision: spend where the volume is.

**A subtle benefit of capping IDs not bodies:** because the cache holds only tweet_ids, the cap is tiny *and* the cache never goes stale on tweet edits/deletes. If a tweet is deleted, I don't have to scrub 100M timelines — the ID is still there, but **hydration fails / filters it out at read time.** Deletion becomes a read-time filter instead of a write-time fan-out-delete storm. Same logic protects us when a tweet is edited or its counters change: the ID is stable, and I always hydrate fresh, so the rendered feed reflects current state without ever rewriting the timelines.

**Interviewer:** Let me push on that hydration. You're storing IDs and looking up full tweets at read time. Isn't that just reintroducing the read amplification you were trying to avoid? Now every feed read fans out into hundreds of tweet fetches.

**Candidate:** Fair challenge, and the distinction is important. Yes, hydration turns one feed read into ~50 tweet-by-ID lookups (one page). But there are three reasons that's totally different from fan-out-on-read amplification, and why it's the right call:

1. **It's a bounded, page-sized fetch — not a graph traversal.** Fan-out-on-read amplification is "fetch tweets from all 1,000 people you follow, for all their recent tweets, then merge-sort." Hydration is "fetch exactly the 50 tweet IDs on this page." It's O(page size), a fixed small constant, not O(followees × their tweets).

2. **It's a batched multi-get by primary key, the cheapest possible query.** I'm doing a single `MGET` of 50 tweet IDs against a tweet cache. These are point lookups on the hot set of recent tweets — and recent tweets have *enormous* cache hit rates because everyone is reading the same fresh tweets. So the vast majority of hydration is served from the tweet cache (Redis/memcached), not the database.

3. **It's why I store IDs in the first place.** If I stored full tweet bodies in every timeline, a celebrity tweet seen by 100M people would be duplicated 100M times in cache — gigabytes of duplication, and any edit/delete is unfixable. Storing IDs means **one copy of the tweet, referenced everywhere, hydrated on read from a shared hot cache.** The hydration cost is the price I pay for deduplication and consistency, and it's a price worth paying — it's a cheap batched key-lookup against a high-hit-rate cache. So no, it doesn't reintroduce the problem; it's a fundamentally cheaper class of operation.

If hydration ever became a bottleneck, the lever is obvious: bump the tweet-cache hit rate and replication. But at a ~95%+ hit rate on recent tweets, this is a solved problem.

**Interviewer:** Okay. Ranking — do you serve the feed chronologically, or do you rank it with ML? At our scale which would you do?

**Candidate:** I'd architect for ranked, but I'd *ship* chronological first and earn my way to ranking. Let me give you the reasoning and the architecture so it's not a binary.

**Start chronological (reverse-chron).** It's simple, predictable, debuggable, and because my timeline is stored as time-sortable Snowflake IDs, it's nearly free — the merge of pushed + pulled is already a time-sorted merge. For an MVP and for user trust, "newest first" is a perfectly good product.

**Architect so ranking is a pluggable layer, not a rewrite.** The key insight is to **decouple candidate generation from ranking.** My timeline cache produces a *candidate set* — "here are the ~800 tweets eligible for your feed." Ranking is then a **separate scoring stage** applied at read time over that candidate set, after hydration. That separation means I can evolve the ranker independently without touching fan-out or storage.

**Then move to ML ranking when the data justifies it.** A real ranking model scores each candidate on predicted engagement — features like author affinity, recency, your past interactions, content type, dwell-time predictions. At our scale, ranked feeds materially lift engagement, so the business case is strong. Architecturally it slots in as a scoring service the Timeline Service calls after hydration: `candidates → hydrate → score → sort → paginate`.

**The cost I'd flag honestly:** ranking adds read-path latency and a whole ML serving + feature-store dependency, and it makes the feed non-deterministic and harder to debug ("why did I see this?"). So I'd gate it behind real metrics and run it as an experiment against the chronological baseline. **Right answer for the architecture: separate candidate generation from ranking now, ship chronological, and make ranking a read-time scoring stage I can turn on per-experiment.** That way the expensive decision is reversible.

**Interviewer:** How fresh is the feed? If I follow you and you tweet, when do I see it — and is that acceptable?

**Candidate:** Let me answer per-path, because freshness differs by which fan-out mode applies, and then I'll defend why the variance is acceptable.

- **Normal author → active follower (push path):** end-to-end latency is POST → Kafka → Fan-out Service → Redis write. That's typically **sub-second to a couple of seconds** under normal load. Effectively real-time. Under a traffic spike, fan-out lag can grow because it's an async queue — but it degrades gracefully (the queue absorbs the burst) rather than dropping tweets.

- **Celebrity author (pull path):** freshness is bounded by the TTL/refresh of the per-celebrity recent-tweets cache — I'd keep that very short (seconds) since it's one hot key, so it's also near-real-time on the next refresh.

- **Inactive user coming back (on-demand reconstruction):** they get a freshly assembled feed when they return — by definition current as of that moment.

**Is eventual consistency acceptable here? Absolutely, and I want to defend that as a feature, not a flaw.** There is no correctness invariant in a social feed. If your tweet lands in my timeline 800ms or even 4 seconds later, (a) I have no way to even perceive the delay — I wasn't staring at an empty feed waiting for *your specific* tweet, and (b) nothing is *wrong*; the feed is just slightly stale, and it self-heals on the next refresh. Contrast that with a bank balance, where staleness is a real bug. **By accepting eventual consistency I get to make the whole system async, queue-buffered, and cache-served — which is exactly what makes 70K+ reads/sec affordable.** I'd hold a much firmer consistency line on the *write* itself (your tweet must be durably persisted before I return 200 — you should never lose a tweet you saw succeed), but for *propagation* into others' feeds, eventual is the correct and deliberate choice. I'd put an SLO on it — say p99 fan-out under ~5 seconds — and alarm on fan-out lag, rather than chase a consistency guarantee nobody needs.

**Interviewer:** One more pushback. This async fan-out via Kafka — what happens if the Fan-out Service crashes mid-fan-out, or Kafka has a hiccup? Don't you drop tweets out of people's feeds and never recover?

**Candidate:** Good — this is where async systems earn their keep or fall apart, so let me be precise about the durability story.

**The tweet itself is never at risk.** It's durably committed to the Tweet Store *before* the POST returns 200, and *before* the `tweet_created` event is emitted. So the source of truth is safe regardless of what fan-out does. The worst case is never "lost tweet" — it's "tweet exists but is temporarily missing from some timelines," which is recoverable.

**Fan-out is replayable because Kafka is a durable, ordered log.** The Fan-out Service is just a consumer with committed offsets. If it crashes mid-fan-out, it restarts and **resumes from its last committed offset** — the events are still in the log. So fan-out is at-least-once.

**I make fan-out idempotent so at-least-once is safe.** Re-pushing the same tweet_id into a timeline is a no-op because the timeline is a *set/sorted-set keyed by tweet_id* — inserting a duplicate ID just overwrites in place. So replaying after a crash can't create duplicate feed entries. At-least-once + idempotent = effectively exactly-once *effect*, which is all I need.

**And there's a backstop:** even if fan-out lost an event entirely, the **read path can self-heal.** Because I hydrate from the Tweet Store, and because the deep-scroll / cold path already does fan-out-on-read against the source of truth, a missing timeline entry surfaces on the next reconstruction. The materialized timeline is a *cache/optimization*, not the system of record — and treating it that way is what makes the system robust. The Tweet Store + follow graph are authoritative; everything downstream is rebuildable.

So: durable write, replayable idempotent fan-out, and a self-healing read path that can always fall back to the source of truth. No silent permanent tweet loss.

**Interviewer:** Where do ads fit in, since this is ultimately the business?

**Candidate:** Ads slot cleanly into the read path *because* I separated candidate generation from ranking. The feed assembly produces a ranked list of organic tweets; **ad insertion is a final stage that splices promoted content into that ranked list at defined slots** — e.g., positions 4, 12, 20 — calling out to an Ads Service that does its own targeting/auction. Crucially, ads are **never fanned out or stored in timelines** — they're decided fresh at read time, because ad eligibility, budget pacing, and targeting change by the second and must reflect live auction state. So the architecture is: `candidates → hydrate → rank organic → splice in ads at read time → paginate`. The same read-time-composition philosophy that handles celebrities and ranking also handles ads — none of it touches the write/fan-out path. That's a nice property: the expensive, business-critical, fast-changing decisions all live in the cheap-to-iterate read tier.

**Interviewer:** Let's wrap. Give me the trade-off recap — what you'd defend if a skeptical principal challenged your design.

**Candidate:** Here's the spine of the design and the trade-offs I'd defend:

1. **Optimize reads at the cost of writes** — because the workload is ~100:1 read:write. That's the economic foundation, and every decision flows from it.

2. **Hybrid fan-out, split by the follower-count power law.** Push for normal/active followers (O(1) reads), pull for celebrities and inactive users (avoid the write storm). *Trade-off:* added complexity of two code paths and a read-time merge, in exchange for surviving the 100M-follower case that kills both pure models. I'd defend that complexity as essential, not gold-plating — the skew is real and unavoidable.

3. **Store tweet IDs, hydrate at read.** *Trade-off:* read-time hydration cost (batched key lookups on a high-hit-rate cache) in exchange for deduplication, a tiny cache footprint (~2.4 TB), and free handling of edits/deletes as read-time filters.

4. **Cap timelines (~800 IDs) with read-time fallback for the tail.** Bounds RAM; pays pull cost only on the rare deep scroll.

5. **Eventual consistency for propagation, strong durability for the write.** *Trade-off:* feeds can be seconds stale (imperceptible, self-healing) in exchange for an async, queue-buffered, cache-served system that's affordable at scale. Never lose a tweet; tolerate slightly late delivery.

6. **Separate candidate generation from ranking**, so chronological ships first and ML ranking + ads insertion plug in as read-time stages — reversible, experiment-gated decisions rather than architectural rewrites.

7. **Treat materialized timelines as a rebuildable cache, not source of truth** — which makes fan-out replayable, idempotent, and self-healing.

The one-sentence summary I'd give the skeptical principal: **I pay a small, bounded cost at write time so reads are O(1) for the common case, I refuse to pay the celebrity write-storm by pulling that tiny tail at read time, and I lean on eventual consistency and a rebuildable cache so the whole thing is async, cheap, and robust.** The places I'd watch in production are fan-out lag under spikes, tweet-cache hit rate on hydration, and the celebrity threshold tuning — all of which are observable knobs, not architectural risks. If we had more time, the natural next deep-dives are search (an inverted-index path off the same tweet stream), the social-graph store at scale, and the ML ranking feature store.

**Interviewer:** That's a strong design. Thanks.

**Candidate:** Thank you — I enjoyed it. The fun of this problem is that it looks like a CRUD app and is really a study in workload asymmetry and tail distributions; almost every decision traces back to those two facts.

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
