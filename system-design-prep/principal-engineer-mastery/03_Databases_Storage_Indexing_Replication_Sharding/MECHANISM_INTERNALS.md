# Database Mechanism Internals — L6/L7 Deep Reference

> The "go one level deeper" layer. Assumes you already know *what* a B-tree and an LSM are.
> This is about the **machinery**: page bytes, fanout math, amplification arithmetic, version
> chains, lock tables, Merkle diffs, and TrueTime uncertainty windows. Numbers are concrete
> on purpose — in an L7 room, "it amplifies writes" loses to "size-tiered amplifies writes by
> ~O(levels), leveled by ~10x the fanout, here's the integral."

---

## Why This Matters In The Room

- **Staff/Principal signal is mechanism fluency, not vocabulary.** Anyone can say "Cassandra uses
  LSM trees." The hire signal is: "a 256 MB memtable flushes to an L0 SSTable; with leveled
  compaction and fanout 10, a key written once is rewritten ~`(T+1)·L ≈ 11·6 = 66` times over its
  lifetime to the bottom level — that's why we provision SSD endurance at 60–70x logical write rate."
- **Trade-offs must be quantified.** "Leveled has better read amp" is a B-answer. "Leveled bounds a
  point read to ≤1 SSTable per level (~`L+1` Bloom checks) vs size-tiered's `O(runs)` overlapping
  SSTables per level — at the cost of ~10x write amplification" is the L7 answer.
- **Edge cases are where systems die in prod.** Txn-ID wraparound froze prod at Sentry/Mailchimp.
  fsync semantics caused the 2018 "fsyncgate" Postgres data-loss class. Knowing these *cold*
  signals you've operated at scale, not just read the Designing-Data-Intensive-Applications chapter.
- **The interviewer escalates until you stop knowing.** This doc is built to keep you talking two
  levels past where most candidates run out.

---

## B-Tree Internals

### Page / node layout (the actual bytes)
- Storage unit is a **page** (Postgres 8 KB, InnoDB 16 KB, SQLite 4 KB default). The buffer pool
  caches pages; everything is addressed by page-id.
- Postgres heap/btree page layout (8192 bytes):
  - **PageHeader** (24 B): LSN, checksum, free-space pointers (`pd_lower`, `pd_upper`), flags.
  - **ItemId array** (line pointers, 4 B each): grows down from the header. Indirection lets you
    move a tuple within the page without rewriting index pointers (HOT updates, ctid stability).
  - **Free space** in the middle.
  - **Tuples/items**: grow up from the end.
  - **Special space** at the very end (16 B for btree: left/right sibling page-ids, level, flags).
- A B+tree (what every real DB uses, not a plain B-tree) stores **all values in leaves**; internal
  nodes hold only separator keys + child pointers. Leaves are **doubly-linked** → range scans are
  sequential leaf walks without re-descending.

### Fanout & height math (memorize this)
- Fanout = `floor(page_size / (key_size + pointer_size))`.
- 8 KB page, 8 B key + 8 B child pointer = 16 B/entry → fanout ≈ **512** (minus header ≈ ~500).
- Height `h` to index `N` keys: `h ≈ ceil(log_fanout(N))`.
  - Fanout 500: `500^2 = 250K`, `500^3 = 125M`, `500^4 = 62.5B`.
  - **So a 4-level B-tree indexes ~62 billion rows.** Top 1–2 levels are essentially always in the
    buffer pool → a point lookup is **~1–2 physical I/Os** even on huge tables. This is the single
    most important B-tree number to have ready.
- Larger keys (e.g., 64 B composite) → fanout ~120 → need height 5 for the same N. This is why
  "fat indexes / wide composite keys" quietly cost you a tree level and an extra I/O.

### Splits, merges, fill factor
- **Insert into full leaf → split**: allocate new leaf, move ~half the entries, push median
  separator up. If the parent is full, split propagates up; root split increases height by 1
  (the *only* way a B+tree grows taller — always at the root, keeping it balanced).
- **Right-most-append optimization**: monotonic keys (auto-increment, timestamps) always split the
  rightmost leaf. Postgres/InnoDB detect this and do a **90/10 split** (not 50/50) so the left page
  stays packed → near-100% fill instead of the ~50% you'd get from random-insert 50/50 splits.
- **Random UUID v4 keys** = worst case: inserts scatter, pages average ~69% full (the classic
  ln 2 ≈ 0.69 random-fill result), buffer pool thrashes because every insert dirties a different
  page. **Use UUID v7 / ULID (time-ordered)** to recover append behavior. This is a top-tier
  "why are writes slow" diagnosis.
- **FILLFACTOR** (Postgres default 90 for tables, 90 for btrees historically): leave free space per
  page so updates can do **HOT (Heap-Only Tuple)** updates in-place without touching indexes. Lower
  fillfactor (70) for hot-update tables trades space for far less index churn and bloat.
- **Merge / rebalance on delete**: when a node drops below ~min-fill (typically 50%), borrow from a
  sibling or merge. **Postgres B-trees do NOT merge eagerly** — they leave half-empty pages and rely
  on VACUUM to delete fully-empty pages and reuse them. Lazy delete is why Postgres index bloat is a
  real operational problem and why `REINDEX CONCURRENTLY` exists.

### Buffer pool & eviction
- Pages live in a fixed-size **buffer pool** (`shared_buffers`; InnoDB `innodb_buffer_pool_size`).
  Classic LRU has a flaw: a single big sequential scan evicts your entire hot working set.
- **InnoDB** uses a **midpoint-insertion LRU**: list split into "young" (5/8) and "old" (3/8)
  sublists. New pages enter at the **head of the old** sublist; only promoted to young if accessed
  again after a time window (`innodb_old_blocks_time`). Scans churn the old sublist and never
  pollute young. This is the canonical "how do you make LRU scan-resistant" answer (alternatives:
  **LRU-K**, **2Q**, **CLOCK-Pro**).
- **Postgres** uses **clock-sweep** (a CLOCK approximation of LRU): each buffer has a usage_count
  (0–5); the sweep hand decrements on pass, evicts at 0. Plus a small **ring buffer** for big
  seq scans / VACUUM so they don't evict shared_buffers.
- **Dirty page write-back**: evicting a dirty page requires writing it first. Background writer +
  checkpointer flush dirty pages so foreground queries rarely block on a write during eviction.

### WAL: redo + undo, and why you need both
- **Write-Ahead Logging invariant**: the log record for a change must hit durable storage *before*
  the dirty data page is written back. Guarantees you can replay/rollback after a crash.
- **Redo** (REDO log): "page P, offset O, new bytes B" — physical/physiological. Used to roll
  **forward** committed transactions whose dirty pages hadn't been flushed at crash time.
- **Undo**: "to reverse this, restore old value V" — used to roll **back** transactions that were
  in-flight at crash, and (in MVCC engines like InnoDB/Oracle) to **reconstruct old row versions**
  for readers. Postgres is the outlier: it keeps old versions **in the heap itself** (no undo log),
  which is why it needs VACUUM instead of an undo-purge thread.
- **ARIES** is the canonical recovery algorithm — three phases:
  1. **Analysis**: scan from last checkpoint forward, rebuild the dirty-page table + transaction
     table; find the **RedoLSN** (earliest log needed).
  2. **Redo** (repeating history): replay **all** logged changes ≥ RedoLSN — even those of
     transactions that later aborted — to restore exact pre-crash state.
  3. **Undo**: roll back the losers, writing **CLRs (Compensation Log Records)** so undo is itself
     idempotent/restartable if you crash *during* recovery.
- **Each page stores the LSN** of the last log record applied to it (`pd_lsn`). During redo, if
  `page.LSN ≥ record.LSN`, the change is already there → skip. This is how redo is made idempotent.

### Checkpointing
- A **checkpoint** flushes dirty buffers and writes a checkpoint record so recovery can start there
  instead of from the beginning of the log → bounds recovery time and lets WAL be recycled.
- **Fuzzy checkpoint** (ARIES): don't stop the world; record the dirty-page table + min recovery LSN
  and flush in the background. Trade-off: **frequent checkpoints** = short recovery + steady I/O but
  more total writes (a page dirtied repeatedly gets flushed each interval); **rare checkpoints** =
  bursty I/O storms + long recovery. Postgres `checkpoint_completion_target=0.9` spreads the flush
  over 90% of the interval to avoid the I/O spike.

### fsync — the durability cliff
- A `write()` only lands in the OS page cache. **`fsync()`** forces it to the device. WAL commit =
  append record + `fsync` the WAL file. Group commit batches many txns' fsyncs into one to amortize.
- **fsyncgate (2018)**: on Linux, if an async writeback fails *after* a successful write but before
  fsync, the kernel could mark the page clean and **fsync would return success despite lost data**.
  Postgres/MySQL changed to **PANIC and recover from WAL** on fsync error rather than retry. The
  L7 point: durability is only as strong as the weakest fsync semantics in the stack (also: lying
  disk write caches, `O_DIRECT` vs page cache, battery-backed RAID controllers).

---

## LSM-Tree Internals

### Write path & memtable
- Writes go to (1) the **WAL** (durability) and (2) an in-memory **memtable**. When the memtable
  fills (e.g., 64–256 MB), it's frozen, a new one opens, and the frozen one **flushes** to an
  immutable on-disk **SSTable** at L0. Writes never do random disk I/O — sequential WAL append +
  in-memory insert. That's the whole point: **O(1) sequential write, no in-place update**.
- **Memtable = skiplist** (not a balanced tree) in RocksDB/LevelDB. Why skiplist:
  - O(log n) search/insert *probabilistically*, like a balanced BST, but...
  - **Lock-free / concurrent inserts** are far easier (CAS on forward pointers) — no rotations,
    no whole-subtree locks. Critical because the memtable takes the full concurrent write load.
  - Cache-friendlier and simpler than a concurrent red-black/AVL tree.
- Tombstones: deletes write a **tombstone marker**, not an in-place erase. The key is only truly
  gone once compaction past the tombstone's level confirms no older live version remains.

### SSTable block format
- An SSTable is sorted immutable key→value, laid out as:
  - **Data blocks** (~4–64 KB each, often compressed: Snappy/LZ4/Zstd). Keys within a block use
    **prefix compression** (store delta from previous key) since they're sorted.
  - **Index block**: one entry per data block → the *first/last key* of that block + its offset.
    This is the **sparse index** — you don't index every key, only block boundaries.
  - **Bloom filter block**: per-SSTable (often per-block) filter over the keys.
  - **Footer**: fixed-size, points to index block + bloom + metadata. Read footer → seek index →
    binary search to the right block → load + scan that one block.
- **Point read cost** = 1 sparse-index lookup (in memory) + 1 block read (often cached) **after**
  the Bloom filter says "maybe present." Bloom filter is what makes negative lookups nearly free.

### Bloom filter sizing math (have these formulas cold)
- For `n` keys, `m` bits, `k` hash functions:
  - Optimal `k = (m/n) · ln 2 ≈ 0.693 · (m/n)`.
  - False-positive rate `p ≈ (1 − e^(−kn/m))^k`.
  - Bits per key for target `p`: `m/n = −ln(p) / (ln 2)^2 ≈ −1.44 · log2(p)`.
- **Memorize the table**:
  | Target FP rate | bits/key | hash fns k |
  |---|---|---|
  | 10% (0.1) | ~4.8 | 3 |
  | 1% (0.01) | ~9.6 | 7 |
  | 0.1% (0.001) | ~14.4 | 10 |
  | 0.01% | ~19.2 | 13 |
  - **Rule of thumb: ~10 bits/key buys ~1% FP.** Default RocksDB `bits_per_key=10`.
- **Why FP rate matters quantitatively**: a false positive forces a wasted block read. With
  leveled compaction touching `L+1` ≈ 7 filters per negative point lookup at `p=0.01`, expected
  wasted reads ≈ `7 · 0.01 = 0.07` per query — negligible. Drop to 1 bit/key (`p≈0.63`) and you do
  ~4.4 wasted block reads per miss — your read path collapses. This is the trade you tune.

### Compaction strategies + amplification MATH

**Definitions (state these crisply):**
- **Write amplification (WA)** = bytes written to disk / bytes of logical data written.
- **Read amplification (RA)** = SSTables/blocks consulted per read.
- **Space amplification (SA)** = bytes on disk / bytes of live logical data.

**Size-tiered (STCS)** — Cassandra default historically:
- When `~T` SSTables of similar size accumulate (T = tiering threshold, commonly 4), merge them
  into one larger SSTable at the next tier.
- **WA ≈ O(log_T(N/memtable))** — each byte is rewritten roughly once per tier it climbs, and there
  are `log_T` tiers. Lower WA than leveled.
- **RA**: a key can exist in **multiple overlapping SSTables within a tier** → a point read may
  check `O(tiers · runs)` SSTables; Bloom filters mitigate but range scans must merge all of them.
  Worse read amp than leveled.
- **SA: bad — up to ~2x or worse.** Right before a big tier merge, you can have two near-full copies
  of the data (the old tier + the emerging merge output) → transient ~50% wasted space. The classic
  STCS failure: a major compaction needs **as much free disk as the table size**.

**Leveled (LCS)** — RocksDB default, modern Cassandra option:
- Levels L1..Ln, each ~`T`× bigger than the previous (**fanout T**, default **10**). **Within a
  level, SSTables are non-overlapping** (each level is effectively one sorted run, partitioned into
  fixed-size files, e.g. 64 MB). L0 is the exception (overlapping flushes).
- **WA ≈ T per level × number of levels ≈ T · L.** Intuition: pushing one L_i file down merges it
  with the ~`T` overlapping files in L_{i+1}, rewriting ~`T+1` files. Over `L` levels: **WA ≈
  ~10–11 per level transition, total tens (commonly cited 10–30x)**.
  - Worked: fanout 10, 6 levels → a key is rewritten ~`(10+1)` bytes per level it descends; the
    canonical bound is **WA ≈ T · L** but practitioners quote **~10× the number of levels**.
- **RA: good — ≤1 SSTable per level** (non-overlapping) → point read checks ≤ `L+1` SSTables,
  filtered further by Bloom. Range scans merge ≤ `L` runs.
- **SA: good — ~1.1x** (only ~10% overhead, dominated by the bottom level which holds ~90% of data;
  the classic `1 + 1/T + 1/T^2 + ... ≈ T/(T−1) ≈ 1.11` for T=10).

**The trade-off in one line (say this):**
> *Leveled trades ~10x more write amplification for bounded read amplification (~1 SSTable/level)
> and tight space amplification (~1.1x). Size-tiered minimizes write amplification but pays with
> read amp (overlapping runs) and up to ~2x transient space amplification. Write-heavy ingest →
> size-tiered/tiered; read-heavy or space-constrained → leveled.*

- **Hybrid / FIFO / time-windowed (TWCS)**: time-series with TTL → group SSTables by time window,
  drop whole expired windows without rewriting. Near-zero compaction WA for append-only TTL data.
- **Level fanout tuning**: bigger fanout (T=20) → fewer levels (lower RA) but more WA per merge;
  smaller fanout → opposite. There's no free lunch — this is the **RUM conjecture** (Read, Update,
  Memory: optimize any two, pay on the third).

### Bottom-level dominance
- Because each level is `T`× the previous, the **bottom level holds ~`(T−1)/T` = 90%** of all data
  (T=10). Corollary: nearly all compaction *bytes written* are at the bottom level, and that's where
  most of your write amplification budget goes. Tuning the bottom level (compression, larger files)
  has outsized impact.

---

## MVCC Internals

### Version chains & tuple headers
- Every row version (tuple) carries **`xmin`** (txn that created it) and **`xmax`** (txn that
  deleted/superseded it; 0 if live). An **UPDATE = insert new tuple + set old tuple's xmax**.
- **Postgres**: old versions live **in the heap**, chained via `t_ctid` pointing to the successor
  version (HOT chains stay within a page). No undo segment.
- **InnoDB/Oracle**: current version in-place in the B-tree; **old versions reconstructed on the fly
  from the undo log** via `DB_ROLL_PTR`. Readers walk back the undo chain to find the version visible
  to their snapshot. Trade-off below.

### Snapshot & visibility rules (the algorithm)
- A **snapshot** at read time captures: `xmin` (lowest still-active txn id), `xmax` (next id to be
  assigned), and the **list of in-progress txn ids** (`xip`).
- A tuple version is **visible to my snapshot** iff:
  1. Its `xmin` **committed** and is **≤ my snapshot's xmax** and **not in my in-progress list**
     (i.e., it committed *before* my snapshot started), **AND**
  2. Its `xmax` is either 0, or belongs to a txn that **had not committed** as of my snapshot
     (i.e., the delete isn't visible to me yet).
- **Commit status** is checked against the **commit log (CLOG / pg_xact)** — 2 bits per txn id.
  A hint-bit cache on the tuple avoids re-checking CLOG after first visibility resolution.
- This gives **snapshot isolation**: each reader sees a consistent point-in-time view, **readers
  never block writers, writers never block readers.**

### VACUUM & bloat (Postgres-specific operational reality)
- Dead tuples (xmax committed, invisible to all snapshots) are **not reclaimed immediately** —
  they're the cost of in-heap MVCC. **VACUUM** scans, marks dead-tuple space reusable (updates the
  **Free Space Map**), and updates the **Visibility Map** (pages where all tuples are visible to
  everyone → enables **index-only scans** and lets VACUUM skip them next time).
- **Bloat** = accumulated dead tuples that VACUUM hasn't reclaimed (or can't, because a **long-running
  transaction holds an old snapshot** that still "needs" those versions). The classic prod incident:
  one idle-in-transaction connection pins the xmin horizon → VACUUM can't remove *anything* newer →
  tables and indexes balloon, query plans degrade. **`VACUUM FULL`** rewrites the table (exclusive
  lock); **`autovacuum`** runs continuously, triggered by dead-tuple thresholds.
- **InnoDB contrast**: the **purge thread** removes undo versions once no snapshot needs them — no
  user-visible heap bloat, but **long readers bloat the undo log / history list length** instead,
  and reads pay to walk long undo chains. Same problem, different surface.

### Transaction-ID wraparound (the "froze prod" edge case)
- Postgres txn ids are **32-bit** → only ~**4.2 billion** before wraparound. Visibility uses
  *modulo-2^31* comparison (a txn is "in the past" if within 2 billion behind). If a live tuple's
  xmin ages more than ~2^31 txns into the past without being **frozen**, it would suddenly appear
  to be in the *future* → **data effectively disappears.**
- **Freezing**: VACUUM rewrites very old xmins to a special **FrozenXID** sentinel meaning
  "visible to everyone, forever." `autovacuum_freeze_max_age` (default 200M) forces an
  **aggressive anti-wraparound VACUUM**.
- **Failure mode**: if autovacuum can't keep up (huge tables, long txns blocking it, disabled
  autovacuum), at ~**1M txns remaining** Postgres goes **read-only / refuses new txns** to prevent
  corruption. Real outages: Sentry, Mailchimp, Adjust. **Postgres is moving to 64-bit txn ids**
  to kill this class. Knowing this cold = strong operational signal.

---

## Concurrency Control: 2PL vs SSI Internals

### Two-Phase Locking (2PL / strict 2PL)
- **Growing phase**: acquire locks; **shrinking phase**: release. **Strict 2PL** (what real DBs do)
  holds **all** locks until commit/abort → guarantees serializability *and* recoverability.
- **Lock manager**: a hash table keyed by resource id (row/page/table) → a queue of lock requests
  with modes (S/X/IS/IX/SIX). **Multi-granularity locking** uses **intention locks** (IX on table
  before X on a row) so a table-level locker can detect row-level conflicts without scanning rows.
- **Range locks / predicate locks / next-key locks**: needed to prevent **phantoms**. InnoDB uses
  **next-key locks** (lock the row + the gap before it) under REPEATABLE READ — locks gaps in the
  index so a concurrent insert can't appear in your range.
- **Deadlock detection**: build a **waits-for graph** (txn A waits for txn B's lock). A **cycle** =
  deadlock. DB periodically (or on each wait) runs cycle detection; on cycle, **abort the victim**
  (usually the txn with the least work done / fewest locks / youngest). Alternative: **timeout-based**
  (`innodb_lock_wait_timeout`) — simpler, but aborts innocents and is slow to react.
- **Cost**: lock bookkeeping + blocking. Under contention, throughput collapses (lock convoys).
  Reads block writes and vice versa unless paired with MVCC for read-only snapshots.

### Serializable Snapshot Isolation (SSI) — Postgres SERIALIZABLE
- Built **on top of snapshot isolation** — **optimistic**, no read locks, no blocking. The insight
  (Cahill 2008): every SI anomaly contains a **"dangerous structure"** of two **rw-antidependencies**
  forming a specific pattern in the conflict graph (`T_in → T_pivot → T_out`, where `→` is an
  rw edge and the pivot has both an incoming and outgoing rw conflict).
- **Mechanism**: track **rw-dependencies** using **SIREAD locks** (not real locks — predicate-ish
  markers recording "this txn read this data"). When a write conflicts with a prior read marker, flag
  the rw-edge. If a transaction becomes a **pivot** with both in and out rw-conflicts and the right
  commit ordering, **abort one** of the participants.
- **Trade-off vs 2PL**:
  - SSI: no blocking, great under low-conflict / read-heavy; but **false-positive aborts**
    (it's conservative — aborts some serializable schedules) and **memory for SIREAD tracking**
    (can run out → escalates to coarser granularity → more false aborts).
  - 2PL: no spurious aborts, but **blocking + deadlocks** and worse read/write concurrency.
- **One-liner**: *2PL is pessimistic (block to prevent conflicts); SSI is optimistic (run on
  snapshots, detect the dangerous rw-antidependency pattern, abort a pivot). SSI wins read-heavy,
  loses under high write contention where its abort rate spikes.*

---

## Quorum, Read-Repair & Merkle Anti-Entropy

### Quorum math
- `N` replicas, `W` write quorum, `R` read quorum. **Strong (read-your-writes) consistency iff
  `W + R > N`** (read and write sets must overlap by at least one node).
- Common: `N=3, W=2, R=2` → overlap guaranteed, tolerate 1 failure for both reads and writes.
- **Tuning**: `W=1,R=N` = fast writes/slow reads (write-heavy logs); `W=N,R=1` = fast reads.
- **Sloppy quorum + hinted handoff**: if a home replica is down, write to the *next available* node
  with a **hint** ("this belongs to node X"); replay the hint when X recovers. Boosts availability
  but **`W+R>N` no longer guarantees overlap** during failures → weaker consistency.

### Read repair
- On a read, the coordinator fetches from `R` replicas (or all, in background). If versions diverge
  (compare timestamps / vector clocks), it **returns the newest and writes the merged value back**
  to stale replicas. Two modes: **blocking** (foreground, on the read path, slower but repairs hot
  data) and **async** (background sample, e.g. Cassandra `read_repair_chance`).
- Read repair only fixes data that **gets read**. Cold/unread data drifts forever without...

### Merkle-tree anti-entropy (the background repair)
- Each replica builds a **Merkle (hash) tree** over its key range: leaves = hash of a small key
  sub-range's data; internal nodes = hash of children; root = hash of everything.
- Two replicas **compare roots**. Equal → ranges identical, done in **O(1)**. Differ → recurse only
  into the **subtrees whose hashes differ** → pinpoint the divergent ranges in **O(log n)** hash
  exchanges instead of streaming the whole dataset.
- **Cost math**: comparing 10M keys naively = ship 10M keys. With a Merkle tree of, say, depth 15
  (32K leaves), a single diverged range costs ~15 hash comparisons + transfer of only that leaf's
  keys. **This is why Dynamo/Cassandra/Riak use it for `nodetool repair`.**
- **Trade-offs / gotchas**: tree granularity (leaf range size) controls precision vs memory — too
  coarse a leaf means a 1-key diff forces re-syncing a whole large range (over-streaming); too fine
  blows up tree size. Rebuilding trees is CPU-heavy → repair is throttled and scheduled off-peak.

---

## Partition Rebalancing Internals

### The fundamental rule
- **Never use `hash(key) mod N` with N = number of nodes.** Adding/removing a node changes N → **almost
  every key remaps** → near-total reshuffle. Quantify it: going 4→5 nodes with `mod N` moves
  **~80% of keys**. This is the trap they want you to name and avoid.

### Fixed number of partitions (Cassandra-vnodes-ish, Riak, Elasticsearch)
- Create a **large fixed** partition count `P` (e.g., 1024 or 256) at cluster creation, `P >> nodes`.
  Map `key → partition = hash(key) mod P` (P fixed forever), then **assign partitions to nodes**.
- Adding a node: it **steals whole partitions** from existing nodes until balanced. Only the **moved
  partitions' data** transfers — roughly **`data / new_node_count`** moves, not 80%.
  - 10 nodes, 1024 partitions (~102/node). Add 11th node → it takes ~`1024/11 ≈ 93` partitions, one
    from ~each existing node → **moves ~9% of data** (1/11), not the whole cluster.
- **Trade-off**: `P` is fixed → partition size grows with data; choosing `P` is a permanent capacity
  decision. Too small `P` → can't spread across many nodes / coarse balance; too large → per-partition
  overhead (metadata, open files, compaction units).

### Consistent hashing (Dynamo, Cassandra vnodes, Chord)
- Hash both **keys and nodes** onto a ring (2^m space). A key belongs to the **first node clockwise**.
  Adding a node only reassigns keys **between it and its predecessor** → **~`1/N` of keys move**, and
  only from neighbors. Removing a node hands its range to the **next clockwise node**.
- **Problem: naive consistent hashing is lumpy** — random node placement gives load variance of
  **O(log N)** ≈ ±large skew, and a node's whole range dumps onto one successor on failure (hotspot).
- **Fix: virtual nodes (vnodes)** — each physical node owns **V** points on the ring (V = 128–256 in
  Cassandra). Load variance shrinks to **~O(1/√V)**; on failure, the dead node's V ranges spread
  across **many** successors (parallel rebalance, no single hotspot). Cost: V× more ring metadata and
  more routing-table entries.
- **Bounded-load consistent hashing** (Mirror/Google): cap any node at `(1+ε)·average`; on overflow,
  spill to the next node. Bounds skew with far fewer vnodes.

### Movement-math summary (say the numbers)
- `mod N`: adding 1 node → ~`(N−1)/N`·(reshuffle) ≈ **most keys move**.
- Fixed-P / consistent hashing: adding 1 node → **~`1/(N+1)` of keys move**, taken evenly from
  existing nodes. That's the entire reason these schemes exist.

---

## Spanner TrueTime & Commit-Wait Internals

### TrueTime
- TrueTime returns an **interval** `[earliest, latest]`, not a point — `TT.now()` guarantees the
  true absolute time lies within. The width `ε = (latest − earliest)/2` is the **uncertainty**,
  bounded by GPS + atomic-clock references in each datacenter. **Typical ε ≈ 1–7 ms, ~`2ε` ≈ up to
  ~10 ms worst case.** Clocks are disciplined frequently to keep ε small.

### Commit-wait (the key trick)
- To guarantee **external consistency (linearizability across the globe)**, a read-write txn:
  1. Acquires locks (it's 2PL underneath for read-write txns).
  2. Picks commit timestamp `s = TT.now().latest` (the *latest* bound — so `s` is guaranteed ≥ the
     true time of any earlier-committed txn).
  3. **Commit-wait**: before releasing locks / acking the client, **waits until `TT.now().earliest > s`**
     — i.e., waits out the uncertainty so that *every* later observer's clock is provably past `s`.
- **Cost**: commit latency includes a mandatory **~`2ε` (≈ up to ~14 ms, typically ~1–10 ms) wait**
  *per read-write transaction*. **Shrinking ε directly shrinks commit latency** — which is precisely
  why Google invests in GPS/atomic clocks per datacenter. This is the whole "why does Spanner need
  special hardware" answer.
- **Read-only transactions are lock-free**: pick a read timestamp `s_read` and read a consistent
  **MVCC snapshot** at `s_read` from any replica that has applied through `s_read` (Paxos-replicated,
  with **safe-time** tracking). No commit-wait, no locks → cheap global consistent reads.
- **Why the interval, intuitively**: if two txns commit at "the same time" on different continents,
  bounding the error and *waiting it out* makes timestamp order match real-world causal order
  **without** a global clock or a coordinator round-trip per read. **Spanner trades a few ms of
  write latency for globally-linearizable, externally-consistent transactions.**

---

## Amplification & Cost Math (worked numbers table)

| Quantity | Formula / Rule | Worked example | Result |
|---|---|---|---|
| B-tree fanout | `page / (key+ptr)` | 8KB / 16B | ~500 |
| B-tree height | `log_fanout(N)` | 125M rows, fanout 500 | 3 levels |
| Point lookup I/O (B-tree) | height − cached top | 4-level, top 2 cached | ~1–2 I/O |
| Random-fill page util | `ln 2` | random UUID inserts | ~69% full |
| Bloom bits/key for 1% | `−1.44·log2(p)` | p=0.01 | ~9.6 bits |
| Bloom k optimal | `0.693·(m/n)` | m/n=10 | ~7 hashes |
| Leveled WA | `~T · L` | T=10, L=6 | ~tens (10–30x) |
| Leveled SA | `T/(T−1)` | T=10 | ~1.11x |
| Leveled bottom-level share | `(T−1)/T` | T=10 | ~90% of data |
| Size-tiered SA (transient) | up to ~2x | pre-major-compaction | ~2x disk needed |
| Size-tiered WA | `~log_T(N)` | fewer rewrites | low |
| Quorum strong consistency | `W + R > N` | N=3,W=2,R=2 | overlap ≥1 |
| `mod N` rebalance | `~(N−1)/N` keys move | 4→5 nodes | ~80% move |
| Consistent-hash rebalance | `~1/(N+1)` keys move | add 1 of 10 | ~9% move |
| Consistent-hash load var | naive O(log N), vnodes O(1/√V) | V=256 | tight |
| Postgres txn id space | 2^32, wrap risk at ~2^31 | 32-bit | ~4.2B / freeze@200M |
| TrueTime commit-wait | `~2ε` per RW txn | ε≈1–7ms | ~few–14 ms latency |

---

## The Internals Questions That Separate L7

**Q1. A Postgres table's point queries got 3x slower after switching the PK from bigint serial to
UUID v4. No schema/data-size change. Why, mechanically?**
> Serial keys append to the rightmost B-tree leaf → 90/10 splits → ~100% page fill, hot pages stay
> in buffer pool. UUID v4 inserts scatter across the keyspace → random leaf splits → pages average
> ~69% full (more pages, more I/O), and **every insert dirties a different, likely-evicted page** →
> buffer-pool thrash + WAL full-page-writes. Index is ~30% larger and cold. Fix: **UUID v7/ULID**
> (time-ordered) to restore append locality, or a separate monotonic surrogate key.

**Q2. Walk me through exactly why ARIES redoes the changes of transactions that ultimately aborted.**
> ARIES "repeats history": redo restores the **exact pre-crash page state**, including uncommitted
> changes, so the database is consistent with the log. *Then* undo rolls back losers using the undo
> chain, writing **CLRs** so undo is idempotent and restartable. Redoing-then-undoing is simpler and
> provably correct vs trying to selectively redo only winners (which breaks the page-LSN invariant
> and CLR-based restart logic).

**Q3. Derive the write amplification difference between size-tiered and leveled compaction and tell
me when each loses.**
> Size-tiered: a byte is rewritten ~once per tier, ~`log_T(N)` tiers → **low WA**, but overlapping
> runs → **high read amp** and **~2x transient space amp** (needs free space = table size for a
> major compaction → can run you out of disk). Leveled: pushing an L_i file merges with ~`T`
> overlapping L_{i+1} files → **WA ≈ T·L (~tens)**, but **≤1 SSTable/level read amp** and **~1.1x
> space**. Size-tiered loses on read-heavy/space-constrained workloads; leveled loses on
> write-heavy ingest (SSD endurance, compaction CPU). It's the RUM conjecture made concrete.

**Q4. One idle connection is causing unbounded table bloat in Postgres. Mechanism and fix?**
> `idle in transaction` pins the **xmin horizon**: that txn holds a snapshot, so VACUUM cannot remove
> any dead tuple newer than its snapshot — across *all* tables. Dead tuples accumulate → heap + index
> bloat → plan degradation. Fix: kill/timeout the txn (`idle_in_transaction_session_timeout`), then
> `VACUUM`/`REINDEX`. The deeper point: **in-heap MVCC makes long readers a global liability**;
> InnoDB has the same issue as undo-history-length growth + long undo-chain reads.

**Q5. Why does Spanner *wait* after picking a commit timestamp, and what determines how long?**
> Commit-wait waits until `TT.now().earliest > s` so the chosen timestamp is provably in the past for
> every future observer → preserves **external consistency** without a global clock. Duration ≈ **2ε**
> (the TrueTime uncertainty, ~1–10 ms). Smaller ε (better GPS/atomic clocks) → shorter waits → that's
> the hardware ROI. Read-only txns skip this entirely via MVCC snapshot reads at a safe timestamp.

**Q6. SSI aborts a transaction that 2PL would have allowed to commit. Is SSI broken? Explain.**
> No — SSI is **conservative**. It detects the "dangerous structure" (a pivot txn with both incoming
> and outgoing **rw-antidependencies**), which is *necessary* but not *sufficient* for a true anomaly,
> so it sometimes aborts serializable schedules (**false positives**). Trade: zero blocking and no
> read locks vs a nonzero spurious-abort rate that **rises with write contention** and with SIREAD
> memory pressure (granularity escalation → more false positives).

**Q7. You're sizing a Bloom filter for an LSM with mostly-miss point lookups. How much memory, and
what happens if you halve it?**
> Target ~1% FP → **~10 bits/key, k≈7**. For 1B keys that's ~1.25 GB of filter. Halving to 5 bits/key
> pushes FP from ~1% to **~10%** → ~10x more wasted block reads on misses → with ~7 levels you go from
> ~0.07 to ~0.7 wasted reads per missing-key query, roughly **10x read I/O amplification on the miss
> path**. Bloom memory is the cheapest read-latency insurance in an LSM.

**Q8. Cluster grows 10→11 nodes. Contrast data movement under `hash mod N`, fixed-partition, and
consistent hashing with vnodes — with numbers.**
> `mod N` (N=node count): adding a node remaps almost everything — **~80–90% of keys move**, cluster
> meltdown. Fixed-P (P=1024): new node steals ~`1024/11≈93` whole partitions, one from each peer →
> **~9% (1/11) of data moves**, evenly. Consistent hashing + vnodes (V=256): new node's 256 ring
> points pull **~1/11 of keys from many neighbors in parallel** → ~9% moves, no single-successor
> hotspot, low load variance (~O(1/√V)). The 9% vs 80% gap is the entire reason for these schemes.

**Q9. Explain how a single fsync error can cost committed data, and what modern DBs changed.**
> Pre-2018 Linux could clear the dirty bit on a *failed* async writeback; a later `fsync` then
> returned **success** though the data never reached disk → silent loss of "committed" txns. Postgres
> and MySQL now **PANIC on fsync error and recover from WAL** instead of retrying (which would fsync a
> page the kernel already gave up on). Lesson: durability == the weakest fsync/disk-cache semantics in
> the whole stack (also watch lying drive caches, RAID without BBU, `O_DIRECT` choices).

**Q10. Why does Cassandra's `nodetool repair` use Merkle trees instead of just comparing key lists,
and what's the cost knob?**
> Comparing root hashes is **O(1)** when replicas agree; on mismatch you recurse only into
> hash-divergent subtrees → **O(log n)** hash exchanges + transfer of just the divergent leaf ranges,
> vs streaming the whole dataset. The knob is **leaf granularity**: coarse leaves over-stream (a 1-key
> diff re-syncs a big range), fine leaves blow up tree memory + build CPU. Repair is throttled because
> tree construction is CPU-heavy. It's the same `O(log n)` divergence-localization idea as Git/Dynamo.

---

## Memorize-Cold Internals Cheat Sheet

- **B-tree page**: header + line-pointer array (grows down) + tuples (grow up) + special. Page 8KB
  (PG) / 16KB (InnoDB).
- **Fanout ≈ 500** (8KB/16B). **4 levels → 62B rows. Point read ≈ 1–2 I/O** (top levels cached).
- **Monotonic keys → 90/10 split → ~100% fill. Random/UUIDv4 → ~69% fill + buffer thrash. Use UUIDv7.**
- **Postgres B-tree doesn't merge eagerly** → bloat → VACUUM/REINDEX.
- **InnoDB buffer pool = midpoint LRU (young 5/8, old 3/8) — scan-resistant. Postgres = clock-sweep.**
- **WAL invariant: log before data page.** Redo = roll forward; undo = roll back + (InnoDB) old
  versions. **ARIES = Analysis → Redo (repeat history) → Undo (CLRs). Page-LSN makes redo idempotent.**
- **fsync before commit ack. fsyncgate → PANIC-and-recover-from-WAL on fsync error.**
- **Memtable = skiplist (lock-free concurrent inserts). SSTable = data blocks + sparse index +
  bloom + footer. Sparse index = one entry per block.**
- **Bloom: 10 bits/key ≈ 1% FP, k≈7. `m/n = −1.44·log2(p)`. `k=0.693·m/n`.**
- **Size-tiered: low WA, high read amp, ~2x transient space. Leveled: WA≈T·L (~tens), read amp ≤1
  SSTable/level, space ~1.1x, fanout T=10, bottom level ≈90% of data.**
- **RUM conjecture: pick 2 of Read/Update/Memory.**
- **MVCC: xmin/xmax + snapshot (xmin,xmax,in-progress list) + CLOG. Visible iff xmin committed
  before snapshot AND xmax not yet committed-to-me. Readers never block writers.**
- **PG old versions in heap (→VACUUM); InnoDB old versions in undo (→purge thread + long undo chains).**
- **Long/idle txn pins xmin horizon → global bloat.**
- **Txn-id wraparound: 32-bit, danger ~2^31, freeze@200M, read-only at ~1M left. Frozen tuples =
  visible-forever. Real outages.**
- **2PL = pessimistic, waits-for graph, abort victim on cycle, next-key locks for phantoms. Strict
  2PL holds locks to commit.**
- **SSI = optimistic on SI, SIREAD markers, abort pivot with in+out rw-antidependencies. False
  positives under write contention.**
- **Quorum: strong iff W+R>N. N=3/W=2/R=2. Sloppy quorum + hinted handoff = availability over
  consistency.**
- **Read repair fixes read data; Merkle anti-entropy fixes the rest in O(log n) hash diffs.**
- **Never hash mod N. Fixed-P or consistent-hashing+vnodes (V=128–256) → ~1/(N+1) keys move.
  Vnodes cut load variance to ~O(1/√V) and avoid failover hotspots.**
- **Spanner: TrueTime interval [earliest,latest], ε≈1–7ms. Commit-wait ≈ 2ε per RW txn to get
  external consistency. RO txns = lock-free MVCC snapshot reads. Smaller ε → faster commits.**
