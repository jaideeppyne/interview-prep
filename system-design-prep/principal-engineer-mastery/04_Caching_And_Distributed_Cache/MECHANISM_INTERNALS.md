# Caching — Mechanism Internals (L6/L7 Deep Reference)

> The "go deeper into the internals" layer. Assumes you already know cache-aside vs write-through and TTLs.
> This document is about the *machinery*: how Redis actually expires keys, how eviction sampling really works,
> the exact math behind stampede prevention and Bloom sizing, and the cluster-level slot mechanics.

---

## Why This Matters In The Room

At L6/L7 the interviewer assumes you can draw a cache box. What separates the bar-raiser signal is whether you
can answer the *follow-up*: "Redis is at 90% maxmemory and p99 just spiked to 40ms — what's happening?" The
correct answer requires knowing that `allkeys-lru` triggers eviction sampling *synchronously on the command path*,
that a concurrent `BGSAVE` fork tripled RSS via copy-on-write page faults under write load, and that active
expiry runs in `serverCron` at 10Hz and can stall if >25% of sampled keys are expired. None of that is in the
"cache 101" answer. The questions below are the ones where a Staff candidate keeps talking confidently and an
L5 goes quiet.

Three internals themes recur across FAANG loops:
1. **Single-threaded determinism** — why Redis is fast *and* why one O(N) command (`KEYS *`, big `HGETALL`) is a latency bomb for *every* client.
2. **Approximation under memory pressure** — LRU/LFU are sampled, not exact; you trade accuracy for O(1) memory.
3. **Coordination-free correctness** — stampede, hot keys, and cluster slot moves are all "how do many clients/nodes avoid stepping on each other without a lock."

---

## Redis Single-Threaded Event Loop

Redis executes all commands on **one thread** via an event loop (`ae.c`) over `epoll` (Linux) / `kqueue` (BSD).

- **Reactor pattern.** The loop calls `aeProcessEvents`: `epoll_wait` returns ready FDs → for each readable client FD, read into the query buffer, parse complete RESP commands, execute, queue reply into the client's output buffer; writable FDs flush output. No command runs concurrently with another → **every single command is atomic** with no locks. This is *why* `INCR`, `SETNX`, Lua `EVAL`, and `MULTI/EXEC` give atomicity for free.
- **Implication — head-of-line blocking.** A single O(N) command blocks the whole server. `KEYS *` over 10M keys, `SMEMBERS` on a 1M-element set, `DEL` of a 5GB key — all freeze every other client for the command's duration. Mitigations: `SCAN`/`HSCAN` (cursor-based, O(1) amortized per call), `UNLINK` (frees memory in a background thread), `lazyfree` config.
- **"Threaded" Redis 6+ is I/O-threaded only.** Multiple threads do socket `read()`/`write()` and RESP parsing; **command execution is still single-threaded**. So you get more throughput on network-bound workloads but the same serialization guarantees. `io-threads 4` is typical; helps when NIC/parse is the bottleneck, not when CPU-in-command is.
- **Background threads (bio).** Three: close-file, AOF-fsync, lazy-free. These offload `fsync()` and large frees so the main thread isn't blocked. This is the *only* real concurrency in the data path.

### RESP protocol (the wire format)
- Request: array of bulk strings. `SET foo bar` → `*3\r\n$3\r\nSET\r\n$3\r\nfoo\r\n$3\r\nbar\r\n`.
- Reply types prefixed by a byte: `+` simple string, `-` error, `:` integer, `$` bulk string, `*` array. RESP3 adds `%` map, `~` set, `,` double, `#` boolean, plus push messages for client-side caching invalidation.
- **Pipelining** exploits RESP being a stream: client sends N requests without waiting; server replies in order. Saves N-1 RTTs. At 1ms RTT, 100 sequential `GET`s = 100ms; pipelined ≈ 1ms + server time. This is throughput, not concurrency — replies are still serialized.

---

## Data-Structure Encodings (Memory Internals)

Redis stores each value as a `robj` with an **encoding** that changes based on size thresholds. Small collections use compact contiguous layouts; large ones promote to hash tables / skiplists. The promotion is **one-way** (never demotes).

| Type | Compact encoding | Promotes to | Threshold knobs (defaults) |
|------|------------------|-------------|----------------------------|
| String | `int` (shared 0–9999), `embstr` (≤44 bytes, single alloc) | `raw` | >44 bytes → raw |
| Hash | `listpack` (was ziplist) | `hashtable` | `hash-max-listpack-entries 128`, `-value 64` |
| List | `listpack` → `quicklist` (linked list of listpacks) | always quicklist for big | `list-max-listpack-size 128` |
| Set | `intset` (sorted int array, binary search) or `listpack` | `hashtable` | `set-max-intset-entries 512`, `set-max-listpack-entries 128` |
| ZSet | `listpack` | `skiplist` + dict | `zset-max-listpack-entries 128`, `-value 64` |

- **listpack/ziplist:** contiguous byte array, entries with prev-length + encoding + data. O(N) lookup but cache-friendly and tiny — for ≤128 elements, scanning beats pointer-chasing. Old ziplist had a **cascade-update** pathological case (changing one entry's length forces re-encoding all following entries, O(N²)); listpack fixed this.
- **intset:** sorted array of 16/32/64-bit ints, upgraded in place when a larger int is inserted. Membership = binary search O(log N). Beats a hashtable on memory for small integer sets.
- **skiplist:** probabilistic balanced structure. Each node has up to 64 levels; level chosen randomly with p=0.25, so expected O(log N) search and O(log_4 N) levels. Redis pairs the skiplist with a dict (member→score) so `ZSCORE` is O(1) while range/rank ops are O(log N). Chosen over a balanced BST because it's simpler to implement lock-free-ish and range scans are trivial (follow level-0 forward pointers).
- **dict (hashtable):** open hashing with chaining. **Incremental rehashing**: when load factor >1 (or >5 if BGSAVE forking), it allocates a second table 2× size and migrates buckets a few at a time on each access — so rehashing a 100M-key dict never blocks. During rehash, lookups check both tables. This is a classic L7 detail: "how does Redis resize a huge hash without a stall?"

**Interview hook:** "We store 50M small objects." If each is a separate `embstr` you pay ~90 bytes overhead per key (dictEntry + robj + SDS header + jemalloc rounding). Bucketing 100 fields into one `listpack` hash slashes per-element overhead from ~90B to ~10B — a real ~5–10× memory win Instagram famously documented.

---

## Expiration Algorithm (Active + Lazy)

A key with a TTL is *not* deleted at its expiry instant. Two mechanisms:

1. **Lazy (passive) expiry.** On every key access, `expireIfNeeded` checks the expires dict; if past TTL, delete and return nil. Free, but a key never accessed again leaks memory forever.
2. **Active expiry.** `activeExpireCycle` runs in `serverCron` at `hz` (default 10 → every 100ms). Per DB it samples up to `ACTIVE_EXPIRE_CYCLE_LOOKUP` (20) keys from the expires dict:
   - Delete the expired ones.
   - **If >25% of the sampled 20 were expired, loop again immediately** (the DB is "expiry-heavy"). Repeat until the expired fraction drops below 25% or a time budget (`CPU` percent, default 25% of one tick, ~25ms) is hit.
   - This adaptive loop bounds *stale memory* at ~25% of TTL'd keys statistically while bounding *CPU* via the time cap.

**The math of the 25% rule.** If you keep looping while expired-fraction p > 0.25, the steady state holds p ≤ 0.25, i.e. at any moment at most a quarter of keys-with-TTL are expired-but-undeleted. Each cycle removes ~p·20 keys; geometric convergence.

**Replica nuance:** replicas do **not** independently expire keys. The master propagates an explicit `DEL`/`UNLINK` when it expires a key. A replica serving reads can return a logically-expired value until the master's DEL arrives — a real consistency gotcha. (Reads on replicas treat expired keys as absent for correctness in modern versions, but the key physically persists.)

**`maxmemory` interaction:** active expiry reduces eviction pressure, but if writes outpace expiry you hit `maxmemory` and the eviction path kicks in synchronously.

---

## maxmemory Eviction — The Sampling Pool

When `used_memory > maxmemory`, before executing a *write* command, `freeMemoryIfNeeded` evicts until back under the limit. Policies: `noeviction` (errors), `allkeys-lru/lfu/random`, `volatile-lru/lfu/random/ttl`.

Redis does **not** maintain a global LRU/LFU ordering (too expensive — would need a linked list touched on every access). Instead:

- Each `robj` has a 24-bit `lru` field. For LRU it stores a coarse timestamp (resolution ~1s, wraps every ~194 days). For LFU it stores 8 bits counter + 16 bits last-decrement-time.
- **Eviction pool (size 16).** On each eviction, sample `maxmemory-samples` keys (default **5**) and merge them into a pool kept sorted by idle-time (LRU) or ascending frequency (LFU). Evict the best candidate from the pool. The pool persists across calls so good candidates seen earlier aren't lost.

**Accuracy vs samples (LRU).** With samples=5 Redis approximates true LRU well; samples=10 is near-exact at ~2× CPU. The classic chart: with N keys and the access pattern, the probability the sampled set contains a true-LRU candidate rises with sample size — diminishing returns past 10.

```
samples=5  → close to true LRU (default, good tradeoff)
samples=10 → almost indistinguishable from exact LRU, ~2x cost
samples=3  → noticeably worse, evicts some hot keys
```

---

## LRU vs LFU vs W-TinyLFU

### Approximate LRU (above)
Recency-based, sampled. Weakness: a **scan** (one-time bulk read of many keys) pollutes the cache — every scanned key looks "recently used" and evicts genuinely hot keys. This is *LRU's cache-pollution / sequential-flooding problem.*

### LFU (logarithmic counter + decay)
Frequency-based. The 8-bit counter would overflow instantly at high QPS, so Redis uses a **probabilistic logarithmic counter**:
- On access, increment with probability `p = 1 / ((counter - LFU_INIT_VAL) * lfu_log_factor + 1)`. With `lfu-log-factor 10` (default), counter ≈ 10 maps to ~10 accesses, counter 100 maps to ~thousands of accesses, 255 ≈ ~1M accesses. So 8 bits cover a million-access dynamic range.
- **Decay:** `lfu-decay-time 1` (minutes). Every elapsed minute since last access halves... actually decrements the counter by N for N idle minutes, so old-but-once-popular keys fade. Without decay LFU would never forget.
- New keys start at `LFU_INIT_VAL = 5` so they aren't instantly evicted before proving themselves (a small grace).

### W-TinyLFU (the academic state-of-the-art; Caffeine, not core Redis)
Combines recency and frequency with tiny memory. Core idea: **admission control** — when the cache is full and a new item wants in, don't blindly insert; only admit it if its *estimated frequency* exceeds the eviction victim's.

Components:
- **Count-Min Sketch (CMS)** as a frequency estimator. A 2D array of counters, `d` hash functions (rows). To increment item x: bump `CMS[i][h_i(x)]` for each row i. To query: take the **min** over rows (min reduces overestimation from collisions). Uses 4-bit counters → 1/8th the memory of full counts.
- **Aging / reset:** when total increments reach a sample size S, halve all counters (preserves relative frequency, bounds counter growth, gives recency). This is the "Tiny" — fixed memory regardless of key cardinality.
- **Admission window (the "W").** A small LRU segment (~1% of capacity) admits *all* newcomers first. Survivors of the window are promoted to the main SLRU region only if they win the TinyLFU admission contest. This rescues **bursty / sparse-but-recent** items that pure LFU would reject — fixing LFU's cold-start weakness.
- **Doorkeeper.** A Bloom filter in front of the CMS: first sighting of a key only sets the Bloom bit (doesn't touch CMS); subsequent sightings increment CMS. This keeps long-tail one-hit keys out of the sketch entirely, cutting CMS noise and memory by ~2×.
- **Result:** W-TinyLFU matches/beats LRU and LFU across virtually all real traces (DB, search, web, OLTP) with O(1) per-op and a few KB of sketch — which is why Caffeine/Guava use it.

**One-liner for the room:** "TinyLFU answers 'is the new key more valuable than the one I'd evict?' using a count-min sketch with periodic halving for aging; the admission window plus doorkeeper fix LFU's cold-start and one-hit-wonder weaknesses."

---

## Cache Stampede / Thundering Herd (XFetch Math)

**Problem:** a hot key expires; thousands of concurrent requests miss simultaneously and all hit the DB to recompute — the **dogpile**. Three families of fixes:

1. **Locking / single-flight.** First miss acquires a per-key mutex (`SET key lock NX EX 10`); others wait or serve stale. Risk: lock holder dies → need TTL + fencing.
2. **Probabilistic early expiration (XFetch / "early recompute").** Each requester *probabilistically* decides to recompute *before* the key actually expires, so the recomputation is spread out and done by (usually) one early request while the value is still cacheable.

**XFetch formula.** Store with the value: `delta` = time the last recompute took, and an absolute `expiry`. On read at time `now`, recompute if:

```
now − delta · beta · ln(rand())  ≥  expiry
```

where `rand()` ∈ (0,1] uniform, `beta` ≥ 1 (default 1). Since `ln(rand())` is negative, `−delta·beta·ln(rand())` is a positive random "lead time." As `now` approaches `expiry`, the probability of triggering rises smoothly toward 1. Expensive-to-compute keys (large `delta`) get recomputed earlier, giving more lead time — *proportional to cost*. Tuning `beta`>1 recomputes earlier (less stampede risk, more wasted recomputes); `beta`<1 later.

**Why it works (intuition):** the expected early-recompute time is offset by `delta·beta` before expiry, and because each client draws an independent `rand()`, the probability that *no* client has yet triggered decays exponentially — so almost always exactly one client refreshes ahead of the cliff, and there is *never* a synchronized miss at expiry.

**Worked:** value took `delta=2s` to compute, TTL 60s, beta=1. At `now = expiry − 1s`, trigger if `−2·ln(rand()) ≥ 1` → `ln(rand()) ≤ −0.5` → `rand() ≤ e^{-0.5}=0.606`. So ~61% chance any given reader recomputes 1s early. With 1000 readers/sec, the herd is flattened to near-zero synchronized misses.

3. **Stale-while-revalidate.** Serve the stale value immediately, kick off async refresh. Best UX; needs "soft TTL" (serve-stale window) < "hard TTL" (evict).

---

## Consistent Hashing for the Cache Cluster

Naive `hash(key) % N` remaps ~all keys when N changes (add/remove a node) → mass cache miss + DB stampede. **Consistent hashing** maps keys and nodes onto a ring `[0, 2^32)`; a key belongs to the first node clockwise.

- Adding the (N+1)th node only remaps ~`K/N` keys (the arc it now owns), not all K.
- **Virtual nodes (vnodes).** Real nodes get V ring positions each (e.g. 100–256). Without vnodes, ring imbalance can leave one node owning 2–3× the average arc. With V vnodes the load std-dev shrinks ~`1/√V`; at V=100, imbalance ≈ ±10%; at V=256, ≈ ±6%. Vnodes also smooth re-distribution: when a node dies, its arcs scatter across many survivors instead of dumping onto one neighbor.
- **Bounded-load consistent hashing** (Google/Vimeo): cap each node at `(1+ε)·average`; on overflow, probe forward. Prevents a hot vnode from overloading one server.
- **Rendezvous (HRW) hashing** is the alternative: `node = argmax_n hash(key, n)`. No ring, O(N) per lookup but perfect minimal disruption and trivial weighting. Used when N is small.

**Memcached note:** clients (not the server) do consistent hashing (libketama). Memcached servers are independent and shared-nothing.

---

## Redis Cluster — 16384 Hash Slots

Redis Cluster does **not** use a hash ring. It partitions the keyspace into a fixed **16384 slots**: `slot = CRC16(key) mod 16384`. Each master owns a contiguous-ish subset of slots.

- **Why 16384, not more?** Each node gossips a bitmap of owned slots in heartbeats. 16384 bits = 2KB per message; 65536 would be 8KB — too heavy for frequent gossip with hundreds of nodes. 16384 is also plenty to spread across the practical max (~1000 nodes), giving ~16 slots/node minimum granularity.
- **Hash tags.** `{user123}.profile` and `{user123}.cart` both hash only the substring inside `{}` → same slot → multi-key ops and transactions work. Essential for `MGET`/Lua across related keys.
- **Gossip protocol.** Nodes exchange cluster state over a separate bus port (data port + 10000) via Ping/Pong every ~1s + on suspicion. A node is marked `PFAIL` (possible fail) by one node, promoted to `FAIL` once a **majority of masters** agree → replica failover (raft-like epoch election). No central coordinator.
- **Client redirection.**
  - **`MOVED <slot> <ip:port>`** — the slot has *permanently* migrated; client updates its slot→node map and retries. Smart clients cache the full slot map so steady-state requests hit the right node directly (no extra hop).
  - **`ASK <slot> <ip:port>`** — slot is *mid-migration*; this specific key already moved but the slot isn't fully transferred. Client sends `ASKING` then retries on the target *once*, without updating its map. ASK = "one-shot redirect for a key in flight"; MOVED = "permanent, update your map."
- **No multi-key across slots** unless same hash tag. Cross-slot `MGET` → `CROSSSLOT` error.

---

## Hot-Key Detection + Mitigation

A single key (celebrity user, viral post) can exceed one shard's capacity — the **hot-key problem**. Consistent hashing doesn't help: one key = one slot = one node.

**Detection:**
- **`redis-cli --hotkeys`** uses LFU counters (requires `maxmemory-policy *lfu`) to report top-frequency keys.
- **Sampling at the proxy/client.** Count-min sketch or reservoir sampling over the request stream; flag keys whose estimated QPS exceeds a threshold (e.g. >1% of node QPS). Twitter/Facebook do this at the mcrouter/proxy layer.
- **LFU/`OBJECT FREQ`** on suspected keys.

**Mitigation:**
- **Read replicas / replication of the hot key** — fan reads across N replicas; QPS divides by N.
- **Key splitting / local replicas:** store `hotkey#0..hotkey#9` (10 copies, possibly on different shards via hash tags) and have clients read a random suffix → 10× read capacity. Writes must update all copies (acceptable for read-heavy hot keys).
- **Client-side / L1 caching:** cache the hot value in app-process memory with a 1–5s TTL. RESP3 **client-side caching** with server-pushed invalidation (`CLIENT TRACKING`) makes this safe: server tracks which keys a client cached and pushes an invalidation message on change.
- **Promote to a CDN / edge** if it's HTTP-cacheable.

---

## Negative Caching + Bloom Filter Sizing

**Cache penetration:** requests for keys that **don't exist** (e.g. `user/0`, fuzzing) always miss the cache and hammer the DB. Two fixes:

1. **Negative caching.** Cache the "not found" result with a short TTL (e.g. 30–60s). Risk: an attacker enumerating random IDs fills the cache with junk null entries → cache pollution. Bound with a separate small null-cache or short TTL.
2. **Bloom filter** in front of the cache/DB: if "definitely not in the set," skip the DB entirely. No false negatives; tunable false positives.

**Bloom math (memorize this derivation):**
- `m` bits, `n` inserted items, `k` hash functions.
- Optimal `k = (m/n)·ln 2`.
- False-positive rate `p ≈ (1 − e^{−kn/m})^k`. At optimal k: `p = (1/2)^k`, equivalently `m = − n·ln p / (ln 2)² ≈ −2.08 · n · ln p`.
- **Bits per element** `= m/n = −1.44 · log₂ p`.

**Worked sizing.** Want `p = 1%` (0.01) for `n = 100M` keys:
- bits/elem `= −1.44·log₂(0.01) = −1.44·(−6.64) = 9.6 bits` → ~**120 MB** total. `k = 0.69·9.6 ≈ 7` hashes.
- For `p = 0.1%`: 14.4 bits/elem → ~180 MB, `k ≈ 10`.
- Rule of thumb to memorize: **~10 bits/element ≈ 1% FP; +4.8 bits/elem per 10× lower FP; k ≈ 0.7·(bits/elem).**

**Counting Bloom / Cuckoo filter** if you need deletes (standard Bloom can't delete). Cuckoo filter: stores fingerprints, supports delete, ~similar space, better locality. Redis has `BF.*` (RedisBloom module) and Cuckoo `CF.*`.

---

## Memcached — Slab Allocator + LRU

Memcached avoids malloc fragmentation with a **slab allocator**:
- Memory is carved into 1MB **pages**. Each page belongs to a **slab class**; a class holds fixed-size **chunks** (e.g. 96B, 120B, 152B... growing by `growth factor` ~1.25 up to 1MB).
- An item is placed in the *smallest chunk class that fits it*. A 100B item in a 120B chunk wastes 20B — **internal fragmentation**, the price of zero external fragmentation and O(1) alloc/free (free list per class).
- **Slab calcification (the classic gotcha):** once a page is assigned to a class, it historically stayed there. If your workload shifts (small items → large items), large-class evicts heavily while small-class pages sit idle → low hit rate despite free memory. Fixed by **slab automove / slab rebalancing** (background thread reassigns underused pages).
- **Per-class LRU.** Each slab class has its own LRU. Modern memcached uses a **segmented LRU**: HOT → WARM → COLD queues with a background `lru_crawler` + `lru_maintainer` thread that reclaims expired items proactively and demotes/promotes between segments (prevents one-hit items from evicting hot ones — same spirit as TinyLFU's SLRU).
- **Multithreaded.** Unlike Redis, memcached is genuinely multithreaded (libevent per-thread event loops), so it scales across cores natively — but each item is just an opaque blob (no server-side data structures, no atomic field ops beyond `incr`/`decr`/`cas`).
- **`cas` (compare-and-swap):** every item has a 64-bit version; `cas` updates only if the version matches → optimistic concurrency without locks.

**Redis vs memcached internals one-liner:** memcached = multithreaded slab cache of opaque blobs, simpler, scales on cores for pure KV; Redis = single-threaded rich data structures, persistence, replication, cluster, Lua — pick memcached for raw blob throughput, Redis for structure/atomicity/durability.

---

## Persistence Internals — RDB Fork + AOF Rewrite

### RDB snapshot (point-in-time)
- `BGSAVE` calls `fork()`. The child shares parent pages **copy-on-write (COW)**. Child serializes the snapshot from its frozen view while the parent keeps serving.
- **COW memory math:** if the parent writes to W fraction of pages during the snapshot, RSS grows by ~W·dataset. Worst case (heavy write load, all pages touched) → **2× memory**. This is why "Redis needs 2× RAM headroom for BGSAVE" — an L7 must cite this when sizing instances. Mitigate with `vm.overcommit_memory=1` (else fork can fail under pressure) and disabling Transparent Huge Pages (THP makes COW faults copy 2MB at a time → huge latency spikes).
- Fork itself is O(pages) to copy page tables — on a 50GB instance, fork can take **hundreds of ms**, stalling the single thread. Big instances → painful fork latency.

### AOF (append-only file)
- Logs every write command. `appendfsync everysec` (fsync once/sec via bio thread — lose ≤1s on crash) vs `always` (fsync per write — safe, slow) vs `no` (OS-decides).
- **AOF rewrite (`BGREWRITEAOF`):** the AOF grows unbounded (1000 `INCR`s = 1000 lines). Rewrite forks a child that writes a *minimal* AOF representing current state (1 `SET` instead of 1000 `INCR`s). Writes during rewrite go to a buffer, appended after the child finishes. Same COW fork cost as RDB.
- **Multi-part AOF (Redis 7+):** a base RDB + incremental AOF files + a manifest — combines RDB's compactness with AOF's durability.
- **Hybrid persistence** (`aof-use-rdb-preamble yes`): AOF file starts with an RDB blob then appends commands → fast reload + low data loss.

---

## Cache Math (Worked)

**1. Effective latency / hit ratio.**
`L_avg = h·L_cache + (1−h)·L_miss` where L_miss usually = L_cache + L_db (you check cache first).
- h=0.95, L_cache=0.5ms, L_db=20ms → `0.95·0.5 + 0.05·(0.5+20) = 0.475 + 1.025 = 1.5ms`.
- h=0.99 → `0.99·0.5 + 0.01·20.5 = 0.495 + 0.205 = 0.7ms`. **Going 95%→99% halves average latency.** The marginal 4% is worth fighting for — this is why hot-key/stampede work matters.

**2. DB QPS surviving the cache.** At 100k req/s and h=0.99, DB sees `(1−0.99)·100k = 1000 QPS`. Drop to h=0.95 → **5000 QPS** (5×). A small hit-ratio regression is a *multiplicative* DB load spike — frame outages this way.

**3. Stampede / XFetch** — see XFetch section. Key number: recompute prob at `expiry−t` is `1 − rand` threshold `e^{−t/(delta·beta)}`; with delta=2s, beta=1, t=1s → ~61% per reader, ≈0 synchronized misses.

**4. Bloom sizing:** `m/n = −1.44·log₂ p`. p=1% → 9.6 bits/elem (~120MB for 100M). p=0.1% → 14.4 bits/elem. `k = 0.69·(m/n)`.

**5. Working-set / memory:** to hold the hot set at hit ratio h under a Zipfian access dist with skew s≈1, the top ~`(1−h)`-tail of keys carries the misses; empirically caching the top ~20% of keys captures ~80–90% of accesses (Zipf). Size cache to the *working set*, not the *dataset*.

**6. TTL vs staleness vs DB load tradeoff:** DB write QPS from refreshes ≈ `(#hot keys)/TTL`. 1M hot keys, TTL 60s → ~16.7k refresh QPS floor. Halving TTL doubles DB refresh load but halves max staleness — an explicit dial.

---

## The Internals Questions That Separate L7

**Q1. Redis is single-threaded — why is it fast, and what's the failure mode?**
Fast: no lock contention, no context switches, all data in RAM, O(1) structures, epoll multiplexing. Failure mode: one O(N) command (`KEYS`, big `HGETALL`, `DEL` of huge key, slow Lua) blocks *every* client → p99 spikes. Mitigate with `SCAN`, `UNLINK`/lazyfree, breaking up big keys, `slowlog` monitoring, and never running `KEYS *` in prod.

**Q2. Redis at 90% maxmemory, p99 spiked. Walk the internals.**
Two candidates: (a) eviction sampling now runs synchronously on the write path (sample 5, merge pool, evict) — costs CPU per write; raise headroom or switch to a cheaper policy. (b) A concurrent `BGSAVE`/`BGREWRITEAOF` fork under write load is COW-faulting pages, possibly with THP enabled (2MB copies) → latency spikes and RSS bloat that pushed you toward the limit. Check `rdb_last_cow_size`, disable THP, ensure 2× headroom, consider `everysec` not `always`.

**Q3. Difference between MOVED and ASK?**
MOVED = slot permanently relocated → client updates its cached slot map and retries (steady state). ASK = slot mid-migration, *this key* already moved but transfer incomplete → client sends `ASKING` + retries the target *once*, does **not** update its map (next key may still be on the source). ASK is transient/per-key; MOVED is durable/per-slot.

**Q4. How does Redis approximate LRU without a global ordering, and what breaks it?**
24-bit per-object clock + sample `maxmemory-samples` (5) keys into a 16-slot pool sorted by idle time; evict the idlest. Breaks under **sequential scans** (cache flooding) — every scanned key looks recent, evicting truly hot keys. LFU (frequency, not recency) is immune; switch to `allkeys-lfu` for scan-heavy workloads.

**Q5. LFU counter is only 8 bits — how does it not overflow at 1M QPS?**
Probabilistic logarithmic increment: increment prob = `1/((count−5)·log_factor + 1)`. The counter saturates logarithmically, so 255 represents ~1M accesses (with log-factor 10); counter 100 ≈ thousands. Plus `lfu-decay-time` halves... decrements idle counters over minutes so stale-popular keys age out. 8 bits → million-access dynamic range + aging.

**Q6. Derive why consistent hashing remaps only K/N keys, and why vnodes.**
With N nodes evenly on the ring, each owns arc `1/N` of `2^32`. Adding a node inserts one point that splits one existing arc, capturing `≈1/(N+1)` of keys from its clockwise neighbor → only ~K/N keys move (vs ~all for `mod N`). Vnodes: a single random point per node yields high arc-length variance (some nodes 2–3× avg); V points per node averages out, std-dev ~1/√V, and on node death its V arcs scatter across many survivors instead of dumping on one.

**Q7. Explain W-TinyLFU's count-min sketch and admission window.**
CMS = d rows × w cols of 4-bit counters; increment all d cells (one per hash row), query = min over rows (min cancels collision overestimation). Reset: halve all counters every S increments → fixed memory + aging. Admission: on full cache, admit newcomer only if CMS(new) > CMS(victim). Window: ~1% LRU front segment admits all newcomers first so bursty/recent items aren't rejected by frequency alone; doorkeeper Bloom keeps one-hit-wonders out of the CMS entirely.

**Q8. Size a Bloom filter for 1B keys at 0.1% FP. Numbers.**
bits/elem = −1.44·log₂(0.001) = −1.44·(−9.97) = 14.4 → 14.4 Gbit ≈ **1.8 GB**; k = 0.69·14.4 ≈ 10 hashes. If you need deletes, use a counting Bloom (4× memory) or a Cuckoo filter (similar memory, supports delete, better cache locality).

**Q9. How do you prevent a stampede *and* a thundering herd on a viral key — both?**
Stampede on expiry: XFetch probabilistic early recompute (`now − delta·beta·ln(rand) ≥ expiry`) so one client refreshes ahead of the cliff; or single-flight lock + serve-stale. Herd from raw QPS (key never expiring but too hot for one shard): replicate the key across N replicas / key-split into `key#0..N` on different slots / L1 in-process cache with RESP3 invalidation. They're orthogonal: XFetch fixes the *time-correlated* miss, replication fixes the *spatial* concentration.

**Q10. Why 16384 slots and how does failover decide?**
16384 keeps the gossiped slot bitmap at 2KB/heartbeat (65536 would be 8KB — too heavy at scale) while giving enough granularity for ~1000 nodes. Failover: a node marks a master `PFAIL` on missed pongs; once a **majority of masters** concur it becomes `FAIL`; the failed master's replicas run an epoch-based (raft-like) election, the winner takes over its slots and gossips the new ownership. No central coordinator.

---

## Memorize-Cold Internals Cheat Sheet

| Mechanism | Number / Rule |
|-----------|---------------|
| Redis threads | 1 command thread; I/O threads (6+) only parse/socket; bio threads for fsync/lazyfree |
| Active expiry | `serverCron` @ hz=10 (100ms); sample 20/db; loop while >25% expired; ~25ms CPU cap |
| Eviction sampling | `maxmemory-samples 5`; 16-slot pool; 10≈exact LRU at 2× cost |
| LRU clock | 24-bit, ~1s resolution, wraps ~194 days |
| LFU counter | 8-bit log counter; 255≈1M accesses, 100≈thousands (log-factor 10); decay in minutes; init=5 |
| Encodings | listpack≤128 entries/≤64B value; intset≤512; embstr≤44B; skiplist p=0.25, ≤64 levels |
| Dict rehash | incremental; trigger LF>1 (>5 during fork); 2× table, migrate per-access |
| RDB/AOF fork | COW → up to 2× RAM; disable THP; `vm.overcommit_memory=1`; everysec ≤1s loss |
| Cluster slots | 16384 = CRC16(key) mod 16384; 2KB gossip bitmap; hash tag `{...}` |
| MOVED vs ASK | MOVED=permanent (update map); ASK=transient per-key (`ASKING`, retry once, don't update) |
| Consistent hashing | add node remaps ~K/N; vnodes V=100–256, imbalance ~1/√V |
| XFetch | recompute if `now − delta·beta·ln(rand()) ≥ expiry`; beta≥1 earlier |
| Bloom | bits/elem = −1.44·log₂(p); k=0.69·(m/n); 1%→9.6b, 0.1%→14.4b |
| Hit ratio → DB | DBqps = (1−h)·QPS; 99%→1%, 95%→5% (5× spike) |
| Memcached | 1MB pages, slab classes ×1.25 growth; per-class segmented LRU; multithreaded; cas versioning |
| W-TinyLFU | CMS 4-bit counters, min-query, halve every S; admission window ~1%; doorkeeper Bloom |
| Hot key fixes | replicas, key-split `#0..N`, L1 + RESP3 invalidation, CDN |

> **Closing frame for the room:** caching internals are three recurring ideas — *single-thread determinism* (atomicity + HOL blocking), *approximation under memory pressure* (sampled LRU/LFU, count-min sketches, Bloom — trade exactness for O(1) space), and *coordination-free correctness* (XFetch, consistent hashing, gossip slots — many actors avoid collisions with no lock). Name the idea, then the mechanism, then the number.
