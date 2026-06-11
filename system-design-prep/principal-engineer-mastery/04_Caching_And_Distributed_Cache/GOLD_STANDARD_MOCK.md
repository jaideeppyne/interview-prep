# Gold-Standard Mock Interview — Design a Distributed Cache (Redis/Memcached-class)

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person, showing ideal phrasing, sequencing, and ownership.
> **What "strong hire" looks like here:** the candidate drives, quantifies everything, names explicit trade-offs, defends under pushback without ego, and lands the failure-mode deep dives cold.

---

## 0. Framing & Scope (first 3 minutes)

**Interviewer:** I'd like you to design a distributed in-memory cache — think Redis or Memcached at scale. Where would you like to start?

**Candidate:** Great problem. Before I draw anything, let me make sure I'm solving the *right* cache, because "distributed cache" covers a wide design space and the choices fork hard depending on intent. Let me ask five clarifying questions, state my assumptions, then do back-of-envelope sizing, and only then design. I'll keep checking in so we spend our time where you want it.

Five questions:

1. **Is this a look-aside cache or a system of record?** I'm assuming a *look-aside cache fronting a durable database* — losing a key means a cache miss and a DB read, not data loss. That single assumption relaxes my durability bar enormously. Is that right?
2. **What's the access pattern?** Simple `GET`/`SET`/`DEL` on opaque values, or do we need rich data structures (sorted sets, lists, counters)? I'll assume **mostly KV with atomic counters and TTLs**, Memcached-plus, and call out where Redis-style structures change things.
3. **Read/write ratio and latency target?** I'll assume **read-heavy, ~10:1**, with a **p99 < 1ms server-side** SLO inside a single region.
4. **Single region or global?** I'll assume **multi-AZ within one region** as the primary target, then sketch cross-region at the end as an extension.
5. **Consistency expectation?** I'll assume the org is willing to accept **eventual consistency on replicas and best-effort cache semantics** in exchange for latency and availability — which is the normal bargain for a cache. I'll flag exactly where that bites.

**Interviewer:** All reasonable. Let's go with look-aside, KV plus counters and TTLs, read-heavy, multi-AZ single region. Treat global as a stretch. Don't assume strong consistency.

**Candidate:** Perfect. Then my north star is: **low and predictable tail latency, high availability, horizontal scalability, and graceful degradation under failure** — durability is explicitly *not* a top-tier goal because the DB is the source of truth. I'll let that priority order make my hard calls for me. Let me size it.

---

## 1. Estimation Math (driving with numbers)

**Candidate:** Let me put concrete numbers down so every later decision is grounded. I'll narrate the arithmetic.

**Traffic.**
- Assume a large product surface: **1M cache ops/sec** at peak, 10:1 read:write → **~900K GET/s, ~100K SET/s**.
- Design headroom 2x for failover + spikes → provision for **~2M ops/s**.

**Working set / hot-set size.**
- Suppose **500M distinct hot keys**.
- Average entry: key ~50 bytes + value ~1KB + overhead (TTL, metadata, allocator slack) ~200 bytes ≈ **~1.25 KB/entry**.
- Raw hot set: `500M × 1.25KB ≈ 625 GB`.
- Add replication factor **RF=2** (one replica): **~1.25 TB** of RAM in the fleet.
- Add fragmentation + free-list headroom, target ~70% memory utilization → provision **~1.8 TB RAM**.

**Node count.**
- Use memory-optimized nodes with **~128 GB usable RAM** for cache data (leave room for OS, buffers, replication backlog).
- `1.8 TB / 128 GB ≈ 14 primary-equivalents`. With RF=2 that's **~28 nodes**. Round to **32 nodes** across 3 AZs for clean balancing and AZ-loss tolerance.

**Per-node throughput sanity check.**
- 2M ops/s / 16 primaries ≈ **125K ops/s per primary**. A single Redis-class thread does ~100–200K ops/s for small payloads; with multiple I/O threads / sharded event loops this is comfortable. Memory bandwidth and NIC, not CPU, are the real ceilings — let me check the NIC.

**Bandwidth.**
- Read bandwidth: `900K GET/s × 1.25KB ≈ 1.1 GB/s ≈ 9 Gbps` fleet-wide; per node ~0.6 Gbps. Fine on 10–25 Gbps NICs.
- The danger isn't *average* bandwidth — it's a **hot key** concentrating onto one node. I'll design for that explicitly; flagging it now.

**Takeaways I'll carry forward:**
- ~32 nodes, RAM-bound not CPU-bound.
- Hot keys and node failure are the two scary regimes; uniform load is easy.
- 625 GB hot set means partitioning is mandatory — no single node holds it.

**Interviewer:** Good, I like that you flagged the hot key early. Show me the API and the architecture.

---

## 2. API

**Candidate:** I'll keep the client-facing API deliberately small and orthogonal. RESP-style, but the shape is what matters:

```
# Core KV
GET    key                      -> value | NIL
SET    key value [TTL seconds] [IF_ABSENT|IF_PRESENT] [cas <version>]
DEL    key                      -> count
MGET   key1 key2 ...            -> [values]        # batched, same-slot or scatter-gather
MSET   k1 v1 k2 v2 ...

# Atomic primitives (server-side, avoids read-modify-write races)
INCRBY key delta                -> new_value
EXPIRE key ttl
TTL    key                      -> seconds | -1 (no ttl) | -2 (missing)

# Optimistic concurrency
CAS    key expected_version new_value   -> ok | conflict

# Admin / topology (control plane)
CLUSTER SLOTS                    -> slot -> {primary, replicas} map
```

Design notes I'd say out loud:
- **`SET` carries TTL inline** so the common path is one round trip; no separate `EXPIRE`.
- **`INCRBY` and `CAS` are first-class** because a distributed cache without server-side atomics forces clients into lost-update bugs. This is the difference between a toy and a production cache.
- **`MGET` is the throughput workhorse** for read-heavy clients; I'll make the client library smart enough to split a multi-key request by destination node and scatter-gather.
- I deliberately **omit multi-key transactions across slots** in v1 — cross-shard transactions are where caches go to die. I'll explain that trade-off if you want to push there.

---

## 3. Architecture

**Candidate:** Here's the high-level picture. Two design commitments up front: **(1) a thick, topology-aware client / smart proxy** so the data path is one network hop, and **(2) decentralized cluster membership via gossip** so there's no single coordinator in the hot path.

```
                          ┌───────────────────────────────────────────┐
                          │              APPLICATION TIER               │
                          │   ┌─────────────────────────────────────┐   │
                          │   │  Smart Client Library (per app pod)  │   │
                          │   │   • hashes key -> slot                │   │
                          │   │   • caches CLUSTER SLOTS map          │   │
                          │   │   • routes to primary, retries on     │   │
                          │   │     MOVED/ASK redirect                │   │
                          │   │   • request coalescing for hot keys   │   │
                          │   └─────────────────────────────────────┘   │
                          └─────────────────┬─────────────────────────┘
                                            │ 1 hop, RESP over TCP
        ┌───────────────────────────────────┼───────────────────────────────────┐
        │                                   │                                   │
   ┌────▼─────┐  AZ-a                 ┌──────▼────┐  AZ-b               ┌─────────▼┐ AZ-c
   │ Shard 1  │                       │ Shard 2   │                     │ Shard N  │
   │ ┌──────┐ │   async repl          │ ┌──────┐  │                     │ ┌──────┐ │
   │ │PRIMARY│─┼──────────────►┐       │ │PRIMARY│ │                     │ │PRIMARY│ │
   │ └──────┘ │               │       │ └──────┘  │                     │ └──────┘ │
   │ ┌──────┐ │               ▼       │ ┌──────┐  │                     │ ┌──────┐ │
   │ │REPLICA│ │  (cross-AZ)           │ │REPLICA│ │                     │ │REPLICA│ │
   │ └──────┘ │                       │ └──────┘  │                     │ └──────┘ │
   └──────────┘                       └───────────┘                     └──────────┘
        ▲                                   ▲                                   ▲
        └───────────────── GOSSIP (membership, health, slot map) ──────────────┘
                                            │
                          ┌─────────────────▼─────────────────┐
                          │   CONTROL PLANE (off hot path)     │
                          │   • orchestrates resharding         │
                          │   • drives failover / promotion     │
                          │   • config store (Raft-backed)      │
                          │   • exposes topology to clients     │
                          └────────────────────────────────────┘
```

The key architectural idea: **the hot path (client → primary) never touches a coordinator.** The control plane and gossip handle membership and rebalancing *out of band*. A request is: hash key → look up slot in locally cached map → one TCP hop to the owning primary. p99 < 1ms is achievable because there's nothing else in the path.

**Interviewer:** Walk me through partitioning. Why your scheme over the obvious `hash(key) % N`?

---

## 4. Data Model & Partitioning — Consistent Hashing + Vnodes

**Candidate:** `hash(key) % N` is the trap answer. The moment you add or remove a node, `N` changes and **almost every key remaps** — you'd cold-flush the entire cache and hammer the database. For a 32-node cluster, adding one node remaps ~31/32 of keys. Catastrophic.

So I use **consistent hashing**, and specifically the **fixed-slot variant** (Redis Cluster's model) because it's operationally cleaner than a pure hash ring.

**The scheme:**
1. Hash space carved into a fixed number of **slots — 16,384**. `slot = CRC16(key) mod 16384`.
2. Each **primary owns a contiguous-ish set of slots** (a bucket of vnodes). 16 primaries → ~1024 slots each.
3. The **slot → node map** is the cluster's shared truth, propagated by gossip and cached by every client.

**Why slots instead of a raw hash ring:**
- **Rebalancing moves slots, not keys.** Adding a node = reassign ~N slots from existing nodes to the new one. Only those slots' keys migrate; everything else stays put. For 32→33 nodes, roughly `1/33` of keys move — minimal cache churn.
- **Vnodes via slots fix load skew.** A pure ring with one token per node gives lumpy ownership; you'd need many virtual nodes per physical node to smooth it. The 16,384-slot grid *is* the vnode mechanism — fine-grained, uniform, and each slot is independently movable. That also lets a powerful node own more slots (weighted) than a small one.
- **Cheap, explicit ownership lookup.** A slot map is a 16K-entry array — trivial to gossip, diff, and reason about. Migration is "slot 5000 is moving from A to B," which is a clean, resumable unit of work.

**Hash tags for co-location.** If a client needs `MGET user:42:profile user:42:cart` to hit one node, I support **hash tags**: `{user:42}:profile` hashes only the braced part, forcing both onto the same slot. This is how you get multi-key ops without cross-shard fan-out — but it's opt-in, because over-using it recreates hot partitions.

**Interviewer:** Now the hard part. Replication and HA. What happens when a node dies *mid-write*?

---

## 5. Replication & HA

**Candidate:** Let me first state the replication model, then walk the mid-write failure frame by frame, because that's where the consistency truth lives.

**Model:**
- Each primary has **RF-1 replicas** (I sized RF=2, so one replica), placed in a **different AZ** so a single-AZ loss never takes out both copies of a slot.
- Replication is **asynchronous by default.** Primary applies the write to its own memory, acks the client, and streams the mutation to replicas via a replication log. This is the *deliberate* choice for a cache: it keeps writes at memory speed and keeps the write path available even if a replica is lagging or down.
- Replicas are **read-eligible** (optional). For read-heavy workloads, serving stale-tolerant reads from replicas multiplies read capacity — but I'd gate that behind a per-request flag because it weakens consistency.

### Deep-Dive Probe 1 — "A node dies mid-write."

**Candidate:** Let me be precise about *which* write and *when*, because the answer differs:

**Case A — client sent SET, primary crashes before acking.**
The client's RPC times out. It does **not** know whether the write landed. The client retries against the *new* primary after failover. Because the operations I exposed are idempotent or made idempotent (`SET` is naturally idempotent on value; `INCRBY` is *not*, so for counters I require a `CAS`/version or a dedup token — I'll come back to that), the retry is safe. Worst case for a plain `SET`: the value is written twice, which is identical to writing it once.

**Case B — primary acked the client, then crashed before replicating.**
This is the honest soft spot of async replication. That write existed **only** in the dead primary's RAM. On failover, a replica is promoted that **never saw the write** → the write is **lost**. The client believes it succeeded.

Here's why I accept that for a cache and how I bound the blast radius:
- **It's a look-aside cache.** A "lost" write means the cache now holds a stale value or a miss. The *database* still has the truth. The standard write pattern is **write-to-DB-then-invalidate-cache** (or write-through). If the cache mutation is lost, the next read misses, falls through to the DB, and repopulates. **No durable data is lost** — only a cache optimization.
- The **window is tiny** — the replication lag, typically sub-millisecond to low single-digit ms intra-region. I monitor replication backlog and alarm if lag exceeds a threshold.
- If a *specific* workload genuinely cannot tolerate even that window — say, a rate-limiter counter where a lost increment lets through extra requests — I offer **`WAIT`-style semi-synchronous replication on a per-write basis**: the primary blocks the ack until at least one replica confirms. You pay ~1 RTT of latency on those writes only. This is a **knob, not a global mode**, so 99% of traffic stays fast and the 1% that needs it pays for it.

**Failover mechanics (the "node died" recovery):**
1. Replicas and peers **gossip-detect** the primary as unreachable: a node is marked `PFAIL` (suspected) by whoever first misses heartbeats.
2. Gossip propagates suspicion; once a **quorum of primaries** agrees, it's promoted to `FAIL`. The quorum requirement is what prevents a network partition from triggering a spurious failover.
3. The replica for the failed slot-range **initiates an election**, gets a majority vote from the other primaries (epoch-based, monotonically increasing to prevent split-brain), and promotes itself to primary.
4. It **broadcasts the new slot ownership** via gossip; clients learn the new map either through gossip-fed proxies or by hitting the old address and getting a `MOVED` redirect, which triggers a map refresh.
5. Total detection + failover budget: I target **a few seconds**. During that window, requests to those slots fail fast and either retry-with-backoff or fall through to the DB. **Fail fast, never hang** — a hung cache client cascades into app-tier thread exhaustion, which is the real outage.

The principle: **availability and bounded latency over durability**, because the DB is the system of record and the cache's job is to fail gracefully, not perfectly.

**Interviewer:** You said quorum prevents split-brain. Convince me this can't go split-brain during a partition.

**Candidate:** The guarantee comes from **two things working together: majority voting + monotonic config epochs.**

- Promotion requires votes from a **majority of primary nodes**. In a partition, only the side holding the majority of primaries can elect new primaries. The minority side **cannot promote** anyone.
- Each successful promotion stamps a **new, higher config epoch**. When the partition heals, nodes reconcile by **highest epoch wins** — the stale primary on the minority side sees a higher epoch for its slots, realizes it's been superseded, and **demotes itself to replica**, discarding its divergent writes.
- A primary on the **minority side that keeps serving** is the dangerous case (it thinks it's still authoritative). I bound this with **majority-required-to-serve-writes** for consistency-sensitive deployments, *or* I accept that a minority-side primary may serve slightly stale reads/writes that get reconciled away on heal — which, for a cache, is tolerable. So: no two primaries for the same slot can *both* believe they won an election, because elections need a majority and there's only one majority. That's the anti-split-brain core.

**Interviewer:** Is this system linearizable?

### Deep-Dive Probe 2 — "Is this linearizable?"

**Candidate:** **No — and I chose that deliberately. Let me be exact about what guarantees I *do* offer**, because hand-waving here is a red flag.

- **Single key, primary-only reads:** I get **linearizability on a key as long as you only read from its primary** and writes are synchronously applied before ack on that primary. The primary is a single serialization point per slot.
- **The moment I enable async replication + replica reads, I lose linearizability.** A read on a lagging replica can return a value older than an already-acknowledged write. What I actually provide there is **read-your-writes only if you pin to primary**, and **eventual consistency** across replicas. I'd describe the replica-read mode as **bounded-staleness**: stale by at most the replication lag, which I monitor.
- **No cross-key consistency / no global snapshot.** Two keys on different shards have **no ordering guarantee** between them. There is no distributed transaction, no global clock. If a workload needs "either both writes are visible or neither," this cache won't give it — and I'd push that requirement back to the database layer rather than bolt 2PC onto a cache.
- **Atomicity within a single key/slot is guaranteed** — `INCRBY`, `CAS`, single-key multi-field ops are atomic because they execute on one primary's single-threaded (or per-slot-serialized) execution.

So the honest one-liner: **per-key linearizable on the primary; eventually consistent across replicas; no multi-key guarantees.** For a look-aside cache that's the *correct* point on the spectrum — paying for linearizability across the whole keyspace would mean consensus on every write, blowing the p99 < 1ms SLO by an order of magnitude. CAP-wise, on partition I lean **AP for reads** and let consistency-sensitive writes opt into a CP-ish path via `WAIT` + majority. I'm choosing the trade-off per-operation rather than globally, which is the Staff-level move.

**Interviewer:** Eviction. The cache is full. What do you do?

---

## 6. Eviction & TTL

**Candidate:** Two separate mechanisms — **TTL-based expiry** (correctness/freshness) and **memory-pressure eviction** (capacity) — and people conflate them.

**TTL expiry:**
- **Lazy expiry:** on access, if `now > expiry`, treat as miss and delete. Zero background cost, but dead keys squat on RAM if never touched.
- **Active sampling:** a background loop samples N random keys with TTLs per tick, evicts the expired ones, and adapts its rate to the observed expired-fraction. This bounds the dead-key memory overhead probabilistically without the cost of scanning every key.

**Memory-pressure eviction** (when at `maxmemory`):
- Default policy **`allkeys-LRU`**, but implemented as **approximate LRU via sampling** — sample K keys (e.g., 5–10), evict the one with the oldest access time. True LRU needs a doubly-linked list touched on *every* access, which is a write-amplification and memory-overhead tax; sampled LRU gets ~95% of the quality at a fraction of the cost. This is a deliberate **accuracy-for-throughput trade**.
- I'd offer **LFU as an option** (`allkeys-LFU`) for workloads with a stable hot set, because LRU gets fooled by a scan that touches many one-shot keys and evicts genuinely hot data ("cache pollution from a sequential scan"). LFU with a decaying counter resists that.
- Policy is **configurable per deployment**, because the right eviction policy is workload-dependent and I won't pretend one size fits all.

**One subtle correctness point:** on eviction of a key under memory pressure, that's a **silent cache miss** later — fine for look-aside. But I never let eviction touch keys mid-`CAS`; eviction respects in-flight atomic ops.

**Interviewer:** Membership and failure detection — you keep saying "gossip." Defend that over a central registry.

---

## 7. Membership & Gossip

**Candidate:** I use **gossip (epidemic protocol)** for membership, health, and slot-map dissemination because of three properties a central registry can't match at this tier:

1. **No single point of failure or bottleneck in the membership path.** A central registry (or even a single coordinator) becomes the thing whose outage takes down the cluster's ability to react to *other* outages. Gossip is decentralized — every node holds and spreads the view.
2. **Scales sub-linearly in message overhead.** Each node periodically exchanges state with a few random peers. Information about a node failure spreads in **O(log N)** rounds. For 32 nodes it's effectively instant; it stays cheap at 300 nodes too.
3. **Partition-tolerant convergence.** Views reconcile automatically when partitions heal, using version numbers / heartbeat counters per node so the freshest info wins.

**What's gossiped:** node liveness (incrementing heartbeat counter + last-seen), `PFAIL`/`FAIL` suspicion flags, config epoch, and slot-ownership deltas.

**Failure detection** uses the **`PFAIL` → `FAIL`** two-phase scheme I described: one node *suspecting* a peer isn't enough (could be a local network blip), but once a **majority of primaries** independently suspect it, it's promoted to confirmed-failed and triggers election. This **two-threshold design suppresses false positives** that would otherwise cause flapping failovers — which in practice cause more downtime than the original faults.

**Why not Raft/ZooKeeper for everything?** I *do* use a Raft-backed config store in the **control plane** for things that genuinely need consensus — authoritative cluster config, reshard plans, admin operations — because those are low-frequency and correctness-critical. But I keep it **off the data path.** Putting Raft in the hot path would serialize cache ops behind consensus and destroy latency. So: **gossip for fast, eventually-consistent membership in the hot path; Raft for slow, strongly-consistent control-plane decisions.** Right tool, right tier.

**Interviewer:** Now the big one. Hot key. One celebrity key gets 500K req/s. Your scheme says it lives on one node. That node melts. Fix it.

---

## 8. Hot-Key Handling

### Deep-Dive Probe 3 — "How do you avoid a hot-key meltdown?"

**Candidate:** Right — and consistent hashing *makes this worse*, not better, because a single key deterministically lands on one node no matter how many nodes I add. Sharding doesn't help a single key. This needs a **layered defense**, and I'd apply them in order of cheapness:

**Layer 1 — Client-side request coalescing / in-flight dedup.**
At the smart-client layer, if many concurrent requests for the same key are outstanding, collapse them into **one in-flight request** and fan the result back out. This alone crushes the "thundering herd" on a hot key from a single app pod. Cheap, no topology change.

**Layer 2 — Client-side micro-cache (L1).**
For genuinely hot read keys, the client library keeps a **tiny TTL'd local cache** (e.g., 50–200ms). At 500K req/s for one key, a 100ms client cache means each app pod hits the cache server **~10 times/sec instead of thousands**. The trade-off is **bounded staleness up to the micro-cache TTL** — acceptable for celebrity-read data, and I'd make the TTL configurable and short. This is the single highest-leverage fix.

**Layer 3 — Read replicas for the hot slot.**
Promote extra **read replicas for the hot slot** and let clients fan reads across them. This multiplies read capacity for that key by the replica count. Cost: more memory and replicas serving slightly stale data.

**Layer 4 — Hot-key detection + ephemeral replication/splitting.**
The server tracks per-key access frequency (sampled, e.g., count-min sketch to avoid per-key counters). When a key crosses a hotness threshold, the control plane can **replicate that key to multiple nodes under salted keys** (`hotkey#1..hotkey#K`) and have clients randomly pick a shard — turning one hot key into K warm keys. This is automated and ephemeral; when the key cools, it collapses back. Cost: writes must fan out to all K copies (fine, since hot keys are usually read-hot, write-light).

**Layer 5 — Admission / backpressure.**
The owning node enforces **per-key rate limiting and load shedding**. If a key exceeds a safety budget, excess requests get a fast "served-stale" or a typed error that the client handles by falling back to its micro-cache or the DB — **never an unbounded queue**. Protecting the node's p99 for *every other key* on it matters more than perfectly serving the one hot key.

**The principle:** hot keys are a **traffic-shaping problem, not a partitioning problem.** I solve them as close to the client as possible (coalescing + micro-cache handle 99% of cases), and only escalate to server-side splitting for the extreme tail. And I'd point out the nastier cousin — the **hot-key + expiry stampede**: when a hot key's TTL fires, every client misses simultaneously and stampedes the DB. I handle that with **probabilistic early recomputation** (refresh the key slightly *before* expiry, jittered) plus a **per-key recompute lock** so exactly one client repopulates while others serve the stale value. That converts a cliff into a smooth handoff.

**Interviewer:** Pushback. You're leaning hard on a client-side micro-cache. That means every app instance has its own slightly-different view of the data. Isn't that just an inconsistency nightmare you're sweeping under the rug?

---

## 9. Pushback Moments

### Pushback 1 — "The client micro-cache makes everything inconsistent."

**Candidate:** That's a fair challenge, and I want to be honest rather than defend reflexively. You're right that the micro-cache **adds a second staleness layer**, and I should quantify it, not hand-wave it.

Here's my defense and where I'd adjust:
- The staleness is **explicitly bounded by the micro-cache TTL**, which I set in the **tens-to-low-hundreds of milliseconds**. So the contract is "you may read data up to ~100ms old." For the workloads where micro-caching pays off — celebrity reads, config blobs, feature flags, hot product data — **100ms of staleness is semantically invisible.** Nobody notices a like-count is 100ms behind.
- It's **opt-in per key-class**, not global. Data that genuinely needs read-your-writes — a user's own just-updated profile — **bypasses the micro-cache and pins to primary.** So I'm not blanket-applying it; I'm applying it exactly where the staleness is free.
- **Where I'd adjust:** if you told me this cache fronts data where even 100ms staleness causes user-visible wrongness (say, financial balances), I'd **drop Layer 2 entirely** and lean on Layers 3–4 (replicas + server-side key splitting), which keep a single authoritative copy per read. I'd trade some hot-key headroom for the consistency you need. The micro-cache is a tool I reach for *because* the default workload tolerates it — remove that assumption and I remove the tool.

So I'm not sweeping it under the rug; I'm **making a bounded, opt-in, workload-justified staleness trade**, and I'll surrender it the moment the workload doesn't justify it.

### Pushback 2 — "RF=2 is cheap of you. One replica? A correlated failure loses data."

**Candidate:** You're testing whether I picked RF=2 to save money or because I reasoned about it. Let me reason about it.

- RF=2 survives **any single node failure** and, with cross-AZ placement, **any single-AZ failure** — because no slot has both copies in the same AZ. For a **look-aside cache**, that's the right bar: a correlated double-failure means a cache cold-spot, which degrades to DB reads, **not data loss.**
- The cost of RF=3 is **+50% RAM on a 1.8 TB fleet** — that's real money (another ~16 nodes) to protect data that *the database already durably holds.* I won't pay 50% more to add a nine of durability to a tier whose entire premise is that durability lives elsewhere.
- **Where I'd adjust:** if specific slots hold data that's genuinely expensive to recompute on miss — say a key whose cache-miss triggers a 2-second ML inference, and a cold-flush of that key would brown out the DB — I'd selectively run **RF=3 for that slot class** or back it with a persistence option (AOF/snapshot to disk for warm restart). So I'd go **heterogeneous RF by data criticality** rather than uniformly expensive. RF=2 is the *default*, not a religion.

### Pushback 3 — "Why build this at all? Just use managed Redis/ElastiCache."

**Candidate:** I'd genuinely ask that first in a real org — **buy-vs-build is a Staff responsibility.** For 95% of cases, **use the managed product**; rolling your own distributed cache is a multi-year investment with a long tail of failover and resharding bugs.

I'd only justify building when there's a **concrete capability the managed offering can't give:** e.g., (a) a custom eviction/admission policy tied to proprietary ML signals, (b) embedding the cache in a unikernel/sidecar for a latency floor below what a network hop allows, (c) extreme scale where per-node licensing or cross-AZ data-transfer cost dominates and a custom replication topology saves millions, or (d) a data model the off-the-shelf product doesn't support. **Absent one of those, building this is a strategic mistake**, and I'd say so to the room even though the prompt is "design a cache." The interview answer and the real-world recommendation can differ, and I'd name that explicitly.

**Interviewer:** Good. Anything you'd want to mention on observability and rollout before we wrap?

---

## 10. Observability, Rollout, Operability (quick hits)

**Candidate:** Briefly, because operability is what makes this survivable:
- **Metrics that matter:** hit ratio (the single most important business metric — a cache with low hit ratio is just expensive latency), p50/p99/p999 per op, per-node memory + eviction rate, replication lag, gossip convergence time, hot-key sketch top-N.
- **The alarm I care most about:** **hit-ratio drop**, because it front-runs a DB overload. A sudden hit-ratio cliff means a reshard went wrong, a node flapped, or a TTL bug is flushing keys.
- **Resharding is online and incremental:** migrate slot-by-slot; during a slot's migration the source serves reads and forwards writes, clients get `ASK` redirects for in-flight keys. **Throttle migration** to protect the live workload — a reshard that saturates the NIC is a self-inflicted outage.
- **Rollout:** new node versions go canary → one AZ → fleet, with **automatic rollback on p99 or hit-ratio regression.** Schema/protocol changes are backward-compatible for at least one version so client and server can deploy independently.

---

## 11. Closing 60-Second Trade-off Recap

**Interviewer:** Sell me the design in 60 seconds.

**Candidate:** A **look-aside, in-memory KV cache**, ~32 nodes across 3 AZs, sized from **1M ops/s and a 625 GB hot set**, RAM-bound by design.

**The five decisions and what each one buys and costs:**
1. **Consistent hashing with 16,384 slots (vnodes)** — adding/removing a node remaps a *fraction* of keys instead of all of them; the cost is a slot map to gossip and maintain.
2. **Async replication, RF=2, cross-AZ** — writes at memory speed and AZ-fault tolerance; the cost is a tiny window where an acked write can be lost on failover, which I accept *because the DB is the source of truth* and offer `WAIT` for the writes that can't.
3. **Per-key linearizable on primary, eventually consistent on replicas, no cross-key guarantees** — sub-millisecond p99; the cost is no global snapshot, which I push to the DB rather than bolt onto the cache.
4. **Gossip for hot-path membership, Raft only in the control plane** — no SPOF and O(log N) failure propagation without paying consensus latency per op.
5. **Layered hot-key defense (coalesce → micro-cache → replicas → key-split → shed)** — survives a 500K-req/s celebrity key; the cost is bounded, opt-in staleness I surrender whenever a workload can't tolerate it.

The through-line: **availability and predictable tail latency over durability and strong consistency**, justified entirely by the look-aside premise. Every knob — `WAIT`, replica reads, RF, micro-cache, eviction policy — is **per-workload, not global**, so the common path stays fast and the demanding minority pays only for what it needs. And in the real world, I'd reach for managed Redis first and only build this if we had a concrete capability it can't provide.

**Interviewer:** That's a strong hire. Thanks.

---

### Why this transcript reads as STRONG HIRE
- **Drove the problem:** scoped, sized, then designed — never waited to be led.
- **Quantified everything:** ops/s, GB, node count, bandwidth, failover budget, staleness windows.
- **Owned the hard truths:** said "no" to linearizability and explained the spectrum; admitted the async-replication data-loss window instead of hiding it.
- **Made trade-offs per-operation, not globally** — the Staff/Principal signature.
- **Took pushback without ego:** defended with numbers, and named exactly when they'd *change* the design.
- **Connected to reality:** buy-vs-build, observability, online resharding, rollback — the things that separate a whiteboard from a system that survives.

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
