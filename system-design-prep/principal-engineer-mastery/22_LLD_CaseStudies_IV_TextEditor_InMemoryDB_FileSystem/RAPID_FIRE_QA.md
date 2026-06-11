# RAPID-FIRE Q&A — Text Editor, In-Memory KV DB, File System
## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> Flashcard bank for FAANG Principal/Staff LLD interviews. Read the **Q**, answer aloud, then check **A**. Answers are deliberately terse and above standard interview level — they assume you can expand on demand.

---

## System: Text Editor

**Q [must]:** What are the three canonical text-buffer data structures and the one-line trade-off?
**A:** Gap buffer (simple, fast at one cursor), piece table (great for undo/redo + large files, immutable original), rope (balanced tree, fast random splits/concats at huge scale). Pick by edit-locality and size.

**Q [must]:** How does a gap buffer represent the document?
**A:** A single contiguous array holding text before the cursor, then a "gap" of unused slots, then text after the cursor. Insertions fill the gap; the gap moves to the edit point.

**Q [must]:** Cost of an insert in a gap buffer when the cursor is already at the gap?
**A:** O(1) amortized — just write into the gap and shrink it. No element shifting needed.

**Q [deep]:** What is the expensive operation in a gap buffer and why?
**A:** Moving the cursor far from the current gap: you must memmove the bytes between old and new positions, O(distance). Random-access editing degrades to O(n) per jump.

**Q [must]:** When does a gap buffer grow and what's the strategy?
**A:** When the gap closes to zero on insert; reallocate to a larger array (typically 1.5–2x) and re-center the gap, O(n) but amortized O(1).

**Q [must]:** Describe a piece table.
**A:** Two immutable-ish buffers — original file + an append-only "add" buffer — plus an ordered list (or tree) of pieces, each piece = (which buffer, start offset, length). The document is the concatenation of pieces.

**Q [must]:** Why are piece tables loved by editors like VS Code?
**A:** Original text is never mutated, so loading is cheap (mmap), edits only append to the add buffer, and undo/redo is just swapping piece-list versions. Memory is proportional to edits, not document size.

**Q [must]:** How is an insert done in a piece table?
**A:** Append the new text to the add buffer, then split the affected piece into up to three pieces (before, new, after) in the piece list. O(1) buffer write + O(log n) or O(n) list splice.

**Q [must]:** How is a delete done in a piece table?
**A:** Adjust or split pieces to exclude the deleted range — no bytes are physically removed; the underlying buffers stay intact. This is what makes undo trivial.

**Q [deep]:** What is the main weakness of a naive (array-backed) piece table?
**A:** The piece list can fragment into many tiny pieces, making position→piece lookup O(n); mitigate with a balanced BST / red-black tree or a piece-tree keyed by cumulative length.

**Q [must]:** What is a rope and what does each node store?
**A:** A balanced binary tree where leaves hold short string chunks and internal nodes cache the total length of their left subtree ("weight"), enabling O(log n) index, split, and concat.

**Q [deep]:** How does index lookup work in a rope?
**A:** Descend from root: if index < left weight go left, else subtract left weight and go right. Reach a leaf in O(log n) and offset into its chunk.

**Q [must]:** Why are ropes ideal for collaborative or very large documents?
**A:** Split and concat are O(log n) and produce new subtrees sharing unchanged nodes (structural sharing), which is friendly to immutability, snapshots, and concurrent edits.

**Q [must]:** Gap buffer vs piece table vs rope — decision rule in one sentence?
**A:** Single local cursor + small file → gap buffer; large file with undo/redo and append-mostly edits → piece table; massive file with frequent random splits/merges or collaboration → rope.

**Q [must]:** How do you map (line, column) to an absolute character offset efficiently?
**A:** Maintain a line-start index (array or Fenwick/BIT of line lengths) updated incrementally on edits, giving O(log n) line→offset; for ropes, store newline counts per node.

**Q [must]:** How do you support syntax highlighting without re-parsing the whole file per keystroke?
**A:** Incremental/region-based re-lexing: re-tokenize only the changed line(s) plus enough context, and cache tokenizer state at line boundaries so most lines are reused.

**Q [must]:** Which GoF pattern models a single user edit, and what are its two required methods?
**A:** Command pattern; each command exposes `execute()` and `undo()` (often plus `redo()`), encapsulating the change and the inverse data needed to reverse it.

**Q [must]:** Command vs Memento for undo — when do you use each?
**A:** Command stores the *operation + inverse* (compact, replayable); Memento stores a *snapshot of state* (simple but heavy). Use Command for fine edits, Memento for coarse/checkpoint state that's hard to invert.

**Q [must]:** How do undo and redo stacks interact?
**A:** `execute` pushes onto the undo stack and clears the redo stack; `undo` pops from undo, calls `command.undo()`, pushes onto redo; `redo` pops from redo, re-executes, pushes back onto undo.

**Q [must]:** Why does redo get cleared after a fresh edit?
**A:** Once you branch the history with a new command, the old redo path is unreachable in a linear-history model; keeping it would corrupt state. (Tree-based history editors keep it.)

**Q [must]:** How do you avoid one undo per keystroke?
**A:** Command coalescing/transactions: merge consecutive same-type commands (e.g., typed characters within a time/word boundary) into one undoable unit; break on caret jump, paste, or timeout.

**Q [must]:** A Memento exposes editor internals — how do you keep encapsulation?
**A:** The Originator creates and reads the Memento; the Caretaker (undo manager) only holds opaque references and never inspects the state, often enforced via a narrow interface or inner class.

**Q [must]:** How does cursor/selection state fit into undo?
**A:** Store pre- and post-edit caret/selection in the command so undo restores not just text but where the user was, which is what users actually expect.

**Q [must]:** How do you handle undo memory growth on a huge edit (e.g., delete 1M chars)?
**A:** With a piece table/rope, undo just restores a prior piece-list/tree version (O(1)-ish via structural sharing) instead of storing the deleted text verbatim.

**Q [must]:** How do you implement find-and-replace-all as a single undoable action?
**A:** Wrap all individual replacements in a composite/macro command whose `undo()` reverses them in LIFO order — one user-visible undo step.

**Q [must]:** What pattern lets a macro command contain sub-commands?
**A:** Composite command — a command holding a list of commands, executing/undoing them as a group; combines Command + Composite.

**Q [must]:** How do you keep typing latency low while persisting/autosaving?
**A:** Decouple edit thread from I/O: apply edits in-memory synchronously, enqueue a debounced async snapshot/diff write so disk latency never blocks keystrokes.

**Q [must]:** How would you add collaborative editing on top of this design?
**A:** Replace last-writer-wins with OT (operational transform) or CRDT so concurrent inserts/deletes converge; ropes/piece-tables map well because positions can be tracked as stable IDs.

**Q [must]:** Why are character-position-based commands fragile under collaboration?
**A:** Concurrent remote edits shift absolute offsets, so a queued local command targets the wrong span; you need transformed positions (OT) or position-independent IDs (CRDT).

---

## System: In-Memory KV DB (Redis-lite)

**Q [must]:** What core operations must the KV store expose?
**A:** GET, SET, DELETE, EXISTS, plus TTL-aware SET (SETEX/EXPIRE), and ideally typed ops (lists, hashes, sets) behind a uniform command interface.

**Q [must]:** What underlying structure backs the keyspace and why?
**A:** A hash map (open-addressing or chaining) for O(1) average GET/SET; production stores keep a secondary structure (e.g., expiry index) for TTL management.

**Q [must]:** What are the two TTL expiry strategies and why use both?
**A:** Lazy (passive) expiry: check-and-evict on access; Active expiry: a background sampler periodically deletes expired keys. Lazy alone leaks memory for never-accessed keys; active alone wastes CPU scanning — combine them.

**Q [must]:** Describe lazy expiry precisely.
**A:** On every read/write of a key, compare its stored expiry timestamp to now; if expired, delete it and treat the operation as a miss. Zero background cost, but dead keys linger until touched.

**Q [deep]:** Describe Redis-style active expiry.
**A:** Periodically sample N random keys from the expires dict; delete those expired; if >25% were expired, immediately repeat the sample — a probabilistic loop that bounds the stale fraction without full scans.

**Q [must]:** Why sample randomly instead of scanning all keys for expiry?
**A:** A full scan is O(n) and would stall the server; random sampling gives O(1)-per-cycle amortized cleanup that statistically keeps the expired ratio low.

**Q [must]:** How do you store TTL so checks are cheap?
**A:** Store an absolute expiry timestamp (monotonic or wall clock) alongside the value, or keep a separate expiry map/min-heap keyed by deadline for the active expirer.

**Q [deep]:** Min-heap vs random-sampling for active expiry — trade-off?
**A:** A min-heap by deadline gives exact, ordered expiry (pop while top ≤ now) but adds O(log n) per SET and memory overhead; random sampling is approximate but cheaper and is what Redis chose.

**Q [must]:** When does eviction (vs expiry) kick in?
**A:** When memory hits a configured maxmemory limit regardless of TTL; the store must evict keys to admit new writes, governed by an eviction policy.

**Q [must]:** Name the main eviction policies.
**A:** LRU, LFU, random, TTL-based (volatile-ttl), and noeviction (reject writes). Redis splits each into "allkeys-" vs "volatile-" (only keys with a TTL).

**Q [deep]:** How is approximate LRU implemented without a global linked list?
**A:** Each key stores a last-access clock; on eviction, sample K keys and evict the one with the oldest clock — O(1) memory per key, avoids maintaining an exact LRU order.

**Q [deep]:** Exact O(1) LRU design?
**A:** Hash map (key → node) + doubly linked list; on access move node to head, evict from tail. O(1) get/put but extra pointers per entry and harder to make lock-free.

**Q [must]:** Why might LFU beat LRU for a cache workload?
**A:** LRU evicts a once-popular item after one burst of new accesses (scan resistance fails); LFU keeps frequently-used keys, but needs frequency aging to avoid stale hot keys dominating forever.

**Q [must]:** How do you age frequencies in LFU?
**A:** Use a counter with probabilistic increment (log-scale) and a periodic halving/decay of counters so historically hot but now-cold keys lose priority.

**Q [must]:** Which pattern wraps each operation as a first-class object, and why here?
**A:** Command pattern — each request (SetCommand, GetCommand, ExpireCommand) becomes an object, enabling logging, queuing, AOF persistence, replication, and undo uniformly.

**Q [deep]:** How does the Command pattern enable persistence in a KV store?
**A:** Every mutating command is serialized to an append-only log (AOF) as it executes; replaying the log rebuilds state — the command IS the persistence record.

**Q [must]:** Snapshot (RDB) vs AOF persistence — core trade-off?
**A:** Snapshot = periodic point-in-time dump (fast restart, compact, but loses data since last dump); AOF = log every write (minimal data loss, larger files, slower replay). Many systems run both.

**Q [must]:** How is a snapshot taken without blocking writes?
**A:** Copy-on-write fork: child process serializes the frozen memory image while the parent keeps serving; only pages mutated during the dump are duplicated.

**Q [must]:** What is AOF rewrite and why is it needed?
**A:** Over time AOF accumulates redundant commands (100 SETs to one key); rewrite compacts it by emitting the minimal command set that recreates current state, bounding file size.

**Q [must]:** What are AOF fsync policies and the durability/perf trade-off?
**A:** `always` (fsync every write — safest, slowest), `everysec` (fsync once/second — at most 1s loss, default), `no` (let OS flush — fastest, least durable).

**Q [must]:** How do you make a single-threaded-engine KV store thread-safe for clients?
**A:** Serialize all commands through one event loop / single writer thread (Redis model) so the data structure is never touched concurrently — clients queue commands, no per-key locks.

**Q [must]:** If you DO go multi-threaded, how do you keep it correct and fast?
**A:** Sharded locking — partition the keyspace into N stripes each with its own lock (lock striping), or use a concurrent hash map; cross-key atomic ops still need coordination.

**Q [must]:** How do you implement atomic multi-key transactions (MULTI/EXEC)?
**A:** Queue commands then execute them atomically under the single-threaded loop (no interleaving), or with optimistic locking (WATCH) that aborts if a watched key changed.

**Q [must]:** What's the risk of compound commands like INCR under concurrency, and the fix?
**A:** Read-modify-write races (lost updates); fix by making INCR a single atomic command executed without yielding, not a client-side GET then SET.

**Q [must]:** How do you bound a single key's blast radius (hot key) in this design?
**A:** Detect via per-key access counters; mitigate with client-side caching, key splitting/sharding, or request coalescing — architectural, since one key lives on one shard.

**Q [must]:** How do blocking ops (e.g., BLPOP) fit a single-threaded model?
**A:** The command registers a waiter and returns control to the loop; when another command satisfies the condition, the waiter is signaled — cooperative blocking, never an OS thread block.

**Q [must]:** How do you expire keys consistently across a replica?
**A:** The master decides expiry and propagates an explicit DEL/expire to replicas; replicas don't independently expire on read to avoid returning stale-but-deleted-on-master data divergence.

**Q [must]:** Where does TTL precision break down and how do you bound it?
**A:** Active expiry runs on a cycle (e.g., 10Hz), so a key can survive briefly past its TTL; lazy expiry guarantees a *correct* answer on access, bounding observable staleness to zero.

---

## System: File System

**Q [must]:** Which GoF pattern models the file-system tree?
**A:** Composite — a common `FileSystemNode` interface with leaves (files) and composites (directories) that themselves contain nodes, enabling uniform recursive operations.

**Q [must]:** What methods belong on the Composite node interface?
**A:** Common ops like `getName()`, `getSize()`, `getPath()`; directory-only ops (`add`, `remove`, `listChildren`) either live on the directory subclass or throw on files (transparency vs safety trade-off).

**Q [must]:** Transparent vs safe Composite — which for a file system?
**A:** Safe is usually preferred: only Directory exposes `add/remove`, so a File can't accept children, catching errors at compile time at the cost of type checks/casts.

**Q [must]:** How is total directory size computed?
**A:** Recursive sum: a file returns its byte length, a directory returns the sum over its children — a natural Composite traversal, optionally cached and invalidated on writes.

**Q [must]:** What is an inode and what does it hold?
**A:** An inode is the file's metadata record: size, owner/group, permission bits, timestamps, link count, and pointers to the data blocks — but NOT the file name.

**Q [must]:** Where does the file name live, if not in the inode?
**A:** In the directory entry (dentry): a directory is a table mapping names → inode numbers. This separation is what makes hard links possible.

**Q [must]:** What is a hard link?
**A:** A second directory entry (name) pointing to the *same inode*; both names are equal first-class references to one file. The inode's link count tracks how many names point to it.

**Q [must]:** When is a file's data actually freed?
**A:** When the inode's link count drops to zero AND no process holds it open — `rm` removes a name and decrements the count; data persists while any link or open handle remains.

**Q [must]:** What is a symbolic (soft) link?
**A:** A special file whose data is a *path string* to another file; resolving it requires following the stored path. It can cross filesystems and point at directories.

**Q [must]:** Hard link vs soft link — three concrete differences?
**A:** (1) Hard links share an inode; soft links store a path. (2) Hard links can't cross filesystems or link directories; soft links can. (3) Deleting the target breaks a soft link (dangling) but not a hard link.

**Q [must]:** What happens when you `stat` vs `lstat` a symlink?
**A:** `stat` follows the link and returns the target's metadata; `lstat` returns the symlink's own metadata — critical when traversing trees to avoid loops.

**Q [must]:** How do you resolve an absolute path like `/a/b/c`?
**A:** Start at the root inode, look up `a` in root's dentry table → its inode, then `b` in that directory, then `c` — a sequence of directory lookups, each O(entries) or O(1) with hashed dirs.

**Q [must]:** How do `.` and `..` work in resolution?
**A:** Each directory contains entries `.` (itself) and `..` (parent); resolution treats them as navigation, and `..` at root resolves to root itself.

**Q [must]:** How do you resolve a relative path?
**A:** Begin at the current working directory's inode instead of root, then apply the same component-by-component lookup.

**Q [must]:** How do you prevent infinite loops from symlink cycles during resolution?
**A:** Cap the number of symlink dereferences (e.g., 40, ELOOP) and/or track visited inodes; never blindly recurse on `lstat`-detected links.

**Q [must]:** How do you canonicalize a path (realpath)?
**A:** Resolve each component, follow symlinks, and collapse `.`/`..` against the resolved prefix (not lexically) so the result reflects true inode structure.

**Q [must]:** Why is lexical `..` collapsing wrong in the presence of symlinks?
**A:** If a component is a symlink, `..` after it must back out of the *target's* parent, not the textual one; only inode-level resolution gets this right.

**Q [must]:** What do the three permission triads represent?
**A:** Owner, group, and others, each with read (r), write (w), execute (x) bits — 9 bits total, conventionally written as octal like 755.

**Q [must]:** What does the execute bit mean on a directory vs a file?
**A:** On a file: permission to run it. On a directory: permission to *traverse* it (enter / access entries by name) — you can't `cd` or resolve through a dir without `x`.

**Q [must]:** What does read on a directory grant?
**A:** The ability to list its entries (names); but without execute you can list names yet not stat or enter them — read and execute are independent on directories.

**Q [must]:** How is a permission check performed on access?
**A:** Compare the process's effective uid/gid to the inode's owner/group: if owner, use owner bits; else if in group, group bits; else others bits — first match wins (not most permissive).

**Q [must]:** Why must you have execute on every directory in a path?
**A:** Resolution traverses each ancestor directory; lacking `x` on any one blocks lookup of the next component regardless of the target file's own permissions.

**Q [must]:** What do setuid/setgid/sticky bits do (briefly)?
**A:** setuid/setgid: run a program with the file owner's/group's privileges; sticky on a directory (e.g., /tmp): only the file's owner can delete/rename it even if others have write.

**Q [must]:** How would you add ACLs on top of classic Unix permissions in your design?
**A:** Attach an optional access-control list (per-principal entries) to the inode, consulted after/instead of the 9-bit mode; design the check as a Strategy so mode-only vs ACL evaluation is pluggable.

**Q [must]:** How do you implement `mkdir -p` cleanly?
**A:** Resolve the path component by component, creating any missing intermediate directory nodes; idempotent if a component already exists as a directory, error if it exists as a file.

**Q [must]:** How do you make `move`/`rename` O(1) within a filesystem?
**A:** Remove the dentry from the source directory and add it to the destination directory — only name→inode mappings change; data blocks/inode are untouched. Cross-device move requires copy+delete.

**Q [must]:** How would you support a `find` / glob across the tree?
**A:** Composite depth-first traversal with a Visitor that tests each node against the predicate; prune subtrees you lack execute permission on or that match ignore rules.

**Q [must]:** Which pattern cleanly separates traversal from per-node operations (size, search, du)?
**A:** Visitor — the tree accepts a visitor that defines `visitFile`/`visitDirectory`, letting you add operations without modifying the node classes.

**Q [must]:** How do you model an in-memory FS for the interview without real disk blocks?
**A:** Files hold content as a byte array/StringBuilder, directories hold a `Map<String, Node>`; skip block allocation and focus on the tree, resolution, and permissions.

---

## System: Cross-cutting

**Q [curveball]:** Command pattern shows up in all three systems — name the use in each.
**A:** Text editor: undoable edits; KV DB: serializable/replayable operations for AOF and transactions; file system: reversible operations (create/move/delete) for a transactional shell or undo.

**Q [curveball]:** What's the relationship between Command and the undo/redo + AOF features?
**A:** A Command that knows its inverse gives undo/redo; a Command that's serializable gives an append-only log; the same encapsulation serves history, replication, and durability.

**Q [curveball]:** When do you reach for Composite across these designs?
**A:** Whenever you have a part-whole hierarchy treated uniformly: file-system tree, and a text-editor macro command (composite of commands). KV is flat, so no Composite there.

**Q [curveball]:** Memento vs Command for state restoration — restate the rule.
**A:** Use Memento when capturing a full snapshot is simpler than computing an inverse (coarse checkpoints, KV RDB-like restore); use Command when the inverse is cheap and you want fine-grained, replayable history.

**Q [curveball]:** Thread-safety strategy comparison: editor vs KV vs FS?
**A:** Editor: single UI thread owns the buffer, async I/O off-thread. KV: single-threaded event loop or lock striping. FS: per-inode/dentry locks or a global tree lock; reads can use RW locks.

**Q [curveball]:** How does copy-on-write recur across these systems?
**A:** KV snapshots (fork COW), rope/piece-table undo (share unchanged subtrees), and filesystem snapshots/links — all avoid deep copies by sharing immutable structure until mutation.

**Q [curveball]:** What's the common amortization theme in their hot paths?
**A:** Gap-buffer regrow, hash-map resize, and AOF rewrite are all O(n) operations made O(1) amortized by doing them rarely and proportionally to growth.

**Q [curveball]:** How do you choose between exact and approximate algorithms in these designs?
**A:** Exact (heap-based TTL, true LRU list, full piece-tree) costs per-op overhead; approximate (random sampling, sampled LRU clock) trades tiny correctness bounds for big throughput — pick by SLA, not by purity.

**Q [curveball]:** What single interface design principle unifies the three?
**A:** Program to a narrow abstraction (Node, Command, Buffer) so policies (eviction, persistence, link type, buffer impl) become swappable Strategies without touching callers.

**Q [curveball]:** Where does the Strategy pattern naturally appear in each system?
**A:** KV: eviction policy and expiry policy; FS: permission/ACL evaluation; editor: buffer implementation (gap/piece/rope) behind one Buffer interface.

**Q [curveball]:** How do you discuss scaling each beyond one machine in an LLD interview?
**A:** Editor → OT/CRDT for collaboration; KV → consistent-hash sharding + replication; FS → distributed metadata (separate inode/dentry service) and block storage — note the LLD→HLD boundary explicitly.

**Q [curveball]:** What's a strong closing point on testability for all three?
**A:** Because operations are Commands and structures sit behind interfaces, you can unit-test undo/redo, expiry, and path resolution deterministically with in-memory fakes and replayable command logs.
