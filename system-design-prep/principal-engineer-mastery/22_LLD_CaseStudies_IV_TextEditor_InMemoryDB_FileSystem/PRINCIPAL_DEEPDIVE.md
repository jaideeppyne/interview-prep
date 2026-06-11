# LLD Case Studies IV — Text Editor, In-Memory KV DB, File System

> Principal/Staff (L6/L7) deep-dive. Assumes you already know the textbook answer. This is the layer above: build order under time pressure, the trade-off you defend out loud, and the deltas that separate an L5 "it works" from an L7 "here's the boundary and why."

---

## The 90-Minute Build Order (per system)

The interviewer judges *sequencing* as much as code. Lead with the interface, defer the representation. Announce the seam where the data structure can swap.

### Text Editor (~30 min slice)
1. **Interface first (3m):** `insert(pos, str)`, `delete(pos, len)`, `charAt(pos)`, `length()`, `undo()`, `redo()`. Cursor is a separate concern — keep it out of the buffer.
2. **Buffer behind an interface (8m):** start with `StringBuilder`/gap buffer; declare `interface TextBuffer`. Variation point: this is where rope/piece-table plugs in if file size grows.
3. **Edit as Command (8m):** `InsertCmd`, `DeleteCmd`, each `execute()/undo()`. Undo/redo = two stacks of commands. Reach for: **two `Deque<Command>`**.
4. **Grouping / coalescing (5m):** transaction wrapper so a paste or a word-run is one undo unit.
5. **Stretch (6m):** selection, find/replace as composite command, large-file lazy load.
- **Reach-for table:** small editable text → **gap buffer**; huge immutable-ish docs / collab → **rope** or **piece table**; undo → **Command + two stacks**.

### In-Memory KV DB (~30 min slice)
1. **Interface first (3m):** `get/set/delete`, then `setWithTTL`, then transactions (`begin/commit/rollback`).
2. **Core store (5m):** `HashMap<String,Entry>`; `Entry` holds value + `expiryAt`. Reach for: **`HashMap` + `Entry`**.
3. **Expiry (7m):** lazy check on read; declare an active sweeper as a separate collaborator. Reach for: **min-heap or bucketed `DelayQueue`** keyed by expiry.
4. **Eviction (5m):** LRU via **`HashMap` + doubly-linked list** (or `LinkedHashMap`). Integrate with expiry: expired entries are evicted first, free.
5. **Commands + transactions (7m):** every mutation is a `Command` with inverse; transaction = ordered command log + undo log for rollback.
6. **Stretch (3m):** thread-safety strategy, persistence (snapshot vs AOF).
- **Reach-for table:** point lookups → **`HashMap`**; LRU → **map + DLL**; TTL → **expiry heap / time buckets**; range queries (if asked) → **skip list / TreeMap**.

### File System (~30 min slice)
1. **Interface first (3m):** `mkdir`, `create`, `read`, `write`, `ls`, `rm`, `mv`, then `link`/`symlink`.
2. **Composite tree (7m):** `abstract Node` → `File`, `Directory`. Directory holds `Map<String,Node>` children. Reach for: **Composite pattern**.
3. **Path resolution (7m):** split on `/`, walk segment by segment; O(path-depth) hash lookups. Handle `.`/`..`. This is the function that gets stress-tested.
4. **Inodes + links (8m):** introduce `Inode` (data + refcount + metadata); directory entries are **name → inode**, not name → bytes. Hard link = second dirent to same inode; symlink = special node holding a path string.
5. **Permissions (3m):** rwx bits + owner/group on inode; check on resolve.
6. **Stretch (2m):** quotas, journaling, mount points.
- **Reach-for table:** hierarchy → **Composite**; dedupe/links → **inode + refcount**; fast child lookup → **`HashMap` per directory**; ordered `ls` → **`TreeMap`**.

---

## Killer Follow-Up Questions & Model Answers

**1. Gap buffer vs piece table vs rope — pick one and defend.**
- *Gap buffer:* one contiguous array with a "gap" at the cursor. Insert/delete near cursor O(1) amortized; moving the gap costs O(distance). Cache-friendly, dead simple. Best for **single-cursor local editing** (vi/emacs).
- *Piece table:* original buffer + append-only add buffer + ordered list of "pieces" (spans). Original text is never mutated → trivial undo and **near-free large-file open** (mmap original, never copy). Edits add pieces; pathological fragmentation over a long session. Best for **word processors, huge files** (used by VS Code).
- *Rope:* balanced tree of string chunks. All ops O(log n), splits/concats cheap, supports **persistent/immutable snapshots** → ideal substrate for collab/CRDT and very large docs. Higher constant factor & complexity.
- *Decision rule:* terminal editor → gap buffer; open-a-1GB-file → piece table; concurrent/collaborative or huge structured doc → rope.

**2. Undo/redo design.**
Command + Memento. Each edit is a `Command` with `execute()`/`undo()`. Memento captures *only* the inverse delta (deleted text + position), not a full snapshot — snapshots are O(doc) memory. Two stacks: push to undo on execute, move to redo on undo, **clear redo on any new edit** (branching history is the classic bug). Group with a `MacroCommand`/transaction so typing a word or a paste is one undo unit; coalesce consecutive single-char inserts within a time/whitespace window.

**3. Open a 4GB file in the editor.**
Don't load it. **Piece table over a memory-mapped original** so open is O(1). For viewport rendering, index line offsets lazily (build a line-start index in a background pass, or compute on scroll). Edits live in the add buffer; original is untouched. Save = serialize the piece sequence (or rewrite if you need a flat file).

**4. KV TTL: lazy vs active expiry — which, and why both?**
Lazy alone (check expiry on access) leaks memory for keys never read again. Active alone (scan all keys) is O(n) and bursty. Redis's answer — and the right one — is **both**: lazy on every read for correctness, plus a **randomized sampling sweep** (sample N keys from the expiry set, delete expired, repeat if hit-ratio high). For determinism use a **min-heap / bucketed `DelayQueue`** keyed by `expiryAt` so the sweeper pops only entries that are actually due — O(log n) not O(n).

**5. How does expiry integrate with eviction (LRU)?**
They share the entry. On a `get`, check expiry *first* — an expired entry is logically absent, so it never counts as a fresh LRU touch. Under memory pressure, eviction policy = **expired-first, then LRU tail**. Keep one `Entry` carrying both the DLL node pointer (recency) and `expiryAt`; don't build two parallel indexes that can drift.

**6. KV command pattern — why, and how does it buy you transactions?**
Model every mutation (`SetCmd`, `DelCmd`, `IncrCmd`) as a `Command` with an `execute()` and a captured **inverse**. A transaction is then an ordered list of commands plus an **undo log**. Commit = apply in order; rollback = replay inverses in reverse. This gives atomicity without a storage engine and makes new operations a one-class extension (Open/Closed). MULTI/EXEC semantics fall out naturally.

**7. KV atomicity for a multi-key transaction.**
Buffer writes in a per-transaction workspace; on commit, take the needed locks (sorted by key to avoid deadlock), validate (optimistic: check versions touched haven't changed — Redis WATCH/CAS), then apply atomically and append to the undo log only long enough to guarantee rollback-on-failure. Single-threaded execution (next answer) makes EXEC trivially atomic.

**8. KV thread-safety: per-key lock vs single-threaded event loop.**
- *Single-threaded (Redis model):* commands run on one thread → zero locking, transactions atomic for free, trivially correct. Scale out with sharding/multiple instances, not threads. Best default answer.
- *Per-key / striped locks:* a `ReadWriteLock` per shard (lock striping, e.g. 256 stripes) for multi-core throughput. Risk: cross-key transactions need ordered lock acquisition to avoid deadlock; correctness burden is real.
- *Say this:* "I'd start single-threaded for correctness and simplicity, shard for scale, and only introduce striped locks if profiling shows a single core is the bottleneck."

**9. Persistence: snapshot (RDB) vs append-only log (AOF).**
- *Snapshot:* periodically fork + dump the whole map. Compact, fast restart, but **loses everything since last snapshot**; fork stalls on huge heaps.
- *AOF:* append every mutating command; replay on restart. Durable to the last `fsync`, but the log grows unbounded → needs **compaction/rewrite** (rebuild a minimal command set). Replay is O(history).
- *Real systems do both:* periodic snapshot as a baseline + AOF since the snapshot for the durability window. Tune `fsync` (always / everysec / no) per RPO.

**10. File system path resolution cost.**
`/a/b/c/d` → walk one hash lookup per segment in each directory's child map → **O(path-depth)**, independent of total file count. `..` pops to parent (store parent pointer), `.` is a no-op. Cache hot dirent lookups (dentry cache) to skip repeated walks. Symlinks force a **recursive re-resolve** mid-walk — cap the depth (e.g. 40) to break loops.

**11. Hard link vs soft link.**
- *Hard link:* a second directory entry pointing at the **same inode**; inode has a **refcount**. `rm` decrements; data freed only at refcount 0. Cannot cross filesystems, cannot link directories (cycle risk).
- *Soft (sym) link:* a special file whose contents are a **path string**. Resolution re-walks that path. Can dangle (target deleted), can cross filesystems, can point at directories. Costs an extra resolve.

**12. Permissions model.**
Store `owner`, `group`, and **rwx triplets** (owner/group/other) on the **inode** (not the dirent — links must share permissions). Check on resolve: traversing a directory needs **x** (execute/search) on every component; reading file needs **r**; writing/creating needs **w** on the *parent directory*, not the file. Mention richer models (ACLs, capabilities) as the L7 extension.

**13. Concurrent edits / file locking.**
Advisory vs mandatory locks. Offer **range locks** (byte-range, like `fcntl`) for partial-file concurrency, or a reader-writer lock per inode for whole-file. For the editor: optimistic concurrency with version vectors, or operational transform / CRDT for true collaboration (see curveballs). State your consistency target explicitly before choosing.

**14. Why inodes instead of name→bytes directly?**
Decouples *naming* from *data*. Enables hard links (many names, one data), cheap rename (rewrite a dirent, not the file), and centralizes metadata + refcount. The dirent is `name → inode#`; the inode table is `inode# → {data, meta, refcount}`.

**15. KV: support range queries / "get all keys with prefix."**
Hash map can't range. Add a secondary **`TreeMap`/skip list** ordered index, or switch the primary to a skip list if range is a first-class requirement. Be explicit about the write-amplification cost of maintaining two indexes and keep them updated in the same command.

---

## Interviewer Pushback → Your Defense

1. **"A full snapshot per undo is simpler."** → Memento stores the *inverse delta*, O(edit) not O(doc). On a 100MB file your snapshot approach OOMs after a few keystrokes. Delta undo is both simpler-at-scale and correct.
2. **"Just `synchronized` the whole KV map."** → Correct but serializes all readers and kills multi-core. I'd start single-threaded (lock-free, atomic transactions) and shard for scale; global lock is the thing I'm specifically avoiding.
3. **"Store file bytes right in the directory entry."** → Then hard links and O(1) rename are impossible and metadata duplicates across names. The inode indirection is what makes links and cheap rename work — it's load-bearing, not ceremony.
4. **"Scan all keys every second for expiry."** → O(n) and bursty; tail-latency spikes at scale. Expiry heap pops only due keys (O(log n)); randomized sampling bounds the sweep cost. Lazy-on-read covers correctness.
5. **"Why a rope? A string array is fine."** → For local edits, agreed — I'd use a gap buffer. Rope earns its complexity only for huge docs or collaborative editing where cheap immutable snapshots matter. I won't pay for it unless the requirement is there.
6. **"Recursion for path resolution is cleaner."** → Iterative walk avoids stack overflow on deep paths and makes symlink-loop detection (depth cap) explicit. I keep recursion only for symlink re-resolution, bounded.
7. **"AOF is enough, drop snapshots."** → Then restart replays the entire history (O(all writes ever) after compaction lapses). Baseline snapshot bounds replay time; AOF covers the durability window. They're complementary, not redundant.
8. **"Graceful change: add line-numbers / column tracking to the editor."** → Keep the buffer character-addressed; layer a **line index** (offsets of `\n`) on top, rebuilt incrementally on edit. Don't pollute the buffer interface with line semantics — it's a view concern, swappable.

---

## L5 vs L7 Answer Deltas

1. **Undo.** L5: two stacks of commands. L7: + redo-clear-on-edit invariant, command coalescing, Memento storing inverse deltas, and a stated memory bound.
2. **TTL.** L5: check expiry on read. L7: lazy + active sampling sweep, expiry heap for O(log n) due-key extraction, and expiry/eviction sharing one entry.
3. **Thread-safety.** L5: "I'll synchronize it." L7: single-threaded-by-default rationale, shard-to-scale, striped locks only when profiled, ordered acquisition for deadlock-freedom.
4. **File data.** L5: directory maps name → file object. L7: inode indirection, refcount semantics, link/rename consequences spelled out.
5. **Buffer choice.** L5: `StringBuilder`. L7: names gap buffer / piece table / rope and gives the decision rule + the open-a-huge-file consequence.
6. **Persistence.** L5: "write to disk." L7: snapshot vs AOF trade, fsync/RPO knob, compaction, fork-stall, hybrid default.
7. **Extensibility.** L5: adds an `if` per new op. L7: Command pattern → new op = new class (Open/Closed), and the same abstraction underpins transactions and undo.

---

## Implementation Drills (worked)

### Drill 1 — Undo/redo stack correctness
```java
interface Command { void execute(); void undo(); }

final class Editor {
  private final TextBuffer buf;
  private final Deque<Command> undo = new ArrayDeque<>();
  private final Deque<Command> redo = new ArrayDeque<>();

  void run(Command c) {
    c.execute();
    undo.push(c);
    redo.clear();              // INVARIANT: any new edit kills the redo branch
  }
  void undo() { if (!undo.isEmpty()) { Command c = undo.pop(); c.undo(); redo.push(c); } }
  void redo() { if (!redo.isEmpty()) { Command c = redo.pop(); c.execute(); undo.push(c); } }
}

final class InsertCmd implements Command {     // Memento = inverse delta only
  private final TextBuffer b; private final int pos; private final String text;
  InsertCmd(TextBuffer b, int pos, String text){ this.b=b; this.pos=pos; this.text=text; }
  public void execute(){ b.insert(pos, text); }
  public void undo(){ b.delete(pos, text.length()); }   // delete is the inverse
}
```
Correctness points to say aloud: redo cleared on new edit; undo of insert is a delete of exactly the inserted span; a `MacroCommand` wrapping N commands undoes them in reverse for one-keystroke grouping.

### Drill 2 — TTL lazy + active expiry
```java
final class Store {
  record Entry(Object val, long expiryAt) {}        // expiryAt = 0 → no TTL
  private final Map<String,Entry> map = new HashMap<>();
  private final PriorityQueue<long[]> due =          // [expiryAt, gen] min-heap; here key via parallel map
      new PriorityQueue<>((a,b) -> Long.compare(a[0], b[0]));
  private final Map<Long,String> heapKey = new HashMap<>();
  private long gen = 0;

  Object get(String k) {                              // LAZY
    Entry e = map.get(k);
    if (e == null) return null;
    if (e.expiryAt() != 0 && e.expiryAt() <= now()) { map.remove(k); return null; }
    return e.val();
  }
  void setEx(String k, Object v, long ttlMs) {
    long exp = now() + ttlMs;
    map.put(k, new Entry(v, exp));
    long g = gen++; heapKey.put(g, k); due.add(new long[]{exp, g});
  }
  void activeSweep(int budget) {                      // ACTIVE: pop only due keys, O(log n) each
    long t = now();
    while (budget-- > 0 && !due.isEmpty() && due.peek()[0] <= t) {
      long[] top = due.poll(); String k = heapKey.remove(top[1]);
      Entry e = map.get(k);
      if (e != null && e.expiryAt() == top[0]) map.remove(k);   // skip stale heap entries (overwritten)
    }
  }
  private long now(){ return System.currentTimeMillis(); }
}
```
Key subtlety: a key re-`set` with a new TTL leaves a **stale heap entry**; the `expiryAt() == top[0]` guard ignores it. Heap pops are bounded by `budget` so the sweep never stalls the event loop.

### Drill 3 — Path resolution with links
```java
abstract class Node { String name; Inode inode; Directory parent; }
final class Inode { byte[] data; int refcount; int perms; String symTarget; /* non-null ⇒ symlink */ }
final class Directory extends Node { Map<String,Node> children = new HashMap<>(); }

Node resolve(Directory root, String path, int hops) {
  if (hops > 40) throw new RuntimeException("ELOOP");
  Directory cur = path.startsWith("/") ? root : cwd;
  String[] segs = path.split("/");
  Node node = cur;
  for (String s : segs) {
    if (s.isEmpty() || s.equals(".")) continue;
    if (s.equals("..")) { node = (cur.parent != null) ? cur.parent : cur; cur = (Directory) node; continue; }
    // permission: need execute/search bit on cur to traverse
    require(cur.inode, X_OK);
    Node child = cur.children.get(s);                 // O(1) hash lookup per segment ⇒ O(depth) total
    if (child == null) return null;
    if (child.inode.symTarget != null)                // symlink ⇒ recursive re-resolve, bounded
      child = resolve(root, child.inode.symTarget, hops + 1);
    node = child;
    if (node instanceof Directory) cur = (Directory) node;
  }
  return node;
}
```
Say aloud: O(path-depth), not O(file-count); `..` uses the parent pointer; symlink triggers bounded recursion with an ELOOP cap; **x-bit checked per traversed directory**, r/w checked at the leaf.

---

## Curveballs & "Extend the Design"

1. **Collaborative editing (Google Docs).** Move off mutable buffers to **OT or CRDT**. CRDT (e.g. RGA/Logoot): each char gets a globally-ordered, immutable position id; concurrent inserts converge without a server arbiter; deletes are tombstones. Rope is the natural local substrate. Trade-off: CRDT metadata bloat vs OT's central-server transform complexity.
2. **KV pub/sub.** Add a `channel → Set<subscriber>` registry; `publish(channel, msg)` fans out. Keep it off the command/transaction path (publish is best-effort, not part of EXEC atomicity). Backpressure via per-subscriber bounded queues; slow consumer → drop or disconnect.
3. **FS quotas.** Per-user byte counter on write; check against limit before allocating. Hard vs soft quota (grace period). Charge the **inode owner**, and decide hard-link accounting (charge once, or split — name the policy).
4. **FS journaling / crash consistency.** Write-ahead a journal of metadata ops (create/rename/unlink) → on crash, replay or roll back partial ops. Ordered vs full data journaling (metadata-only is the common, cheaper default). This is the FS analog of the KV's AOF.
5. **KV secondary indexes / queries.** Maintain a `TreeMap` per indexed field; update inside the same command for consistency. Cost: write amplification, memory. Offer it only when range/secondary lookup is a stated requirement.
6. **Editor syntax highlighting / large-paste.** Tokenize incrementally over the line index; re-lex only the dirty range (edit affects a bounded window). Large paste = single coalesced command; lex off the critical path.
7. **FS snapshots / copy-on-write.** Immutable inode trees with structural sharing (like a rope/btrfs): snapshot = O(1) pointer to current root; writes copy the path to the changed node. Refcount blocks for GC.

---

## Instant Red Flags (and the fix)

- **Undo stores full document snapshots.** → Store inverse deltas (Memento). Fix: command captures only what it changed.
- **Forgetting to clear redo on a new edit.** → Corrupts history into an impossible branch. Fix: `redo.clear()` in `run()`.
- **Global lock on the whole KV.** → Serializes everything. Fix: single-threaded default or striped locks.
- **Expiry sweep that scans all keys.** → O(n) latency spikes. Fix: expiry heap + sampled sweep, lazy-on-read.
- **Directory entry owns the bytes.** → Kills hard links and cheap rename. Fix: inode indirection + refcount.
- **Recursive path walk with no symlink depth cap.** → Infinite loop on cyclic symlinks. Fix: ELOOP at depth 40.
- **`StringBuilder` for a "open any size file" requirement.** → OOM on large files. Fix: piece table over mmap.
- **Permissions on the dirent, not the inode.** → Hard links get divergent perms. Fix: perms live on inode.
- **Two parallel maps for recency + expiry that drift.** → Stale state bugs. Fix: one `Entry` carrying both.
- **Transactions implemented with ad-hoc `if`s.** → Not atomic, not extensible. Fix: command log + inverse undo log.

---

## Memorize-Cold Cheat Sheet

**Editor — buffer structures**
- Gap buffer: contiguous array + gap at cursor; insert/delete near cursor O(1) amortized, move-gap O(distance). → local editing.
- Piece table: original (immutable, mmap) + add buffer + ordered pieces; O(1) open, free undo. → huge files, word processors.
- Rope: balanced tree of chunks; all ops O(log n), cheap immutable snapshots. → collab / very large.
- Undo: Command + Memento(inverse delta), two `Deque`, clear-redo-on-edit, MacroCommand grouping.

**KV — command / expiry / eviction**
- Store: `HashMap<String,Entry>`, `Entry{val, expiryAt, dllNode}`.
- Command: `Set/Del/Incr` with inverse → transactions = command log + undo log; rollback replays inverses reversed.
- Expiry: lazy-on-read (correctness) + active sampled sweep over expiry min-heap/`DelayQueue` (O(log n) due-key pop).
- Eviction: map + doubly-linked list (LRU); expired-first then LRU-tail; expiry & recency share one `Entry`.
- Concurrency: single-threaded default → atomic txns free; shard to scale; striped RW locks only if profiled.
- Persistence: snapshot (compact, lossy) + AOF (durable, replay+compact); hybrid; fsync tunes RPO.

**FS — Composite / inode**
- Composite: `Node` → `File` / `Directory{Map<String,Node>}`.
- Resolve: per-segment hash lookup → O(path-depth); `..` via parent ptr; symlink → bounded recursive re-resolve (ELOOP@40).
- Inode: `{data, perms, owner/group, refcount, symTarget?}`; dirent = name → inode.
- Hard link: extra dirent → same inode, refcount++; free at 0; no dirs, no cross-FS.
- Soft link: file holding a path string; can dangle / cross FS / point at dirs.
- Perms: rwx triplets on inode; x on every traversed dir, w on parent to create/delete, r on leaf to read.
- Extend: journaling (metadata WAL), quotas (per-owner counter), CoW snapshots (structural sharing).
