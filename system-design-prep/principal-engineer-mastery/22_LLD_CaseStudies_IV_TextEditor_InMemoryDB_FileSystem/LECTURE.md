# CLASS 22 — LLD Case Studies IV: Text Editor, In-Memory Key-Value DB & File System

> **Audience:** FAANG Principal / Staff (L6/L7) LLD interview prep.
> **Format:** ~4-hour deep-dive. Three "infrastructure-flavored" designs that interviewers love because they probe data-structure judgment AND OO modeling simultaneously.
> **Runnable code:** All compiling reference implementations live in `code/Main.java`. This lecture carries the *design reasoning*, class sketches, and the trade-off arguments that win the interview.

---

## 0. How These Three Differ From CRUD LLD

Most LLD questions (parking lot, elevator, vending machine) are *workflow / state-machine* problems. These three are **data-structure-first** problems wearing an OO costume. The trap: candidates jump to `HashMap<String,String>` and lose the signal. The Principal-level move is to **separate the abstract model (what the API promises) from the concrete representation (the data structure)** so the representation can evolve without breaking callers. Every one of the three below has that seam:

| Design | Abstract model (interface) | Swappable representation | The seam matters because… |
|---|---|---|---|
| Text Editor | `Document` (insert/delete/charAt) | gap buffer / piece table / rope | Edit pattern (typing vs. big paste vs. random) changes the optimal rep |
| KV DB | `RedisObject` + `Command` | per-type structure + encoding | Small collections want compact encodings; large ones want O(1) structures |
| File System | `FsNode` (Composite) | inode + block list | In-memory vs. on-disk vs. networked backends share the tree |

Keep this framing visible to the interviewer. It is the difference between "I know HashMaps" and "I design for change."

---

# DESIGN 1 — TEXT EDITOR

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_TEXT_EDITOR.md`](GOLD_STANDARD_MOCK_TEXT_EDITOR.md)

**Signature ask:** efficient localized edits + unbounded undo/redo. A naive `StringBuilder` is O(n) per edit and O(n·U) memory for undo — disqualifying for a "10MB file, type for an hour" scenario.

## 1.1 Requirements

**Functional:** insert/delete at cursor; move cursor; selection; cut/copy/paste; find / find-all / replace; undo/redo (unbounded, grouped); load/save; large files (100MB+).
**Non-functional:** edit near cursor is amortized O(1)–O(log n); undo is O(1) to push, O(edit-size) to apply; memory proportional to *edits*, not document size; (later) collaborative editing.
**Out of scope (state it):** rendering, syntax highlighting (a decorator on the view, not the model), font metrics.

> **Principal-level signal #1:** Immediately ask for the *edit distribution*. "Mostly sequential typing" → gap buffer. "Many cursors / random edits / huge files" → piece table or rope. The interviewer is testing whether you pick a structure for a workload, not from habit.

## 1.2 Entities & Responsibilities (GRASP)

- **`Document`** — *Information Expert* over text content; exposes `length(), charAt(i), insert(pos,s), delete(pos,len), substring(a,b)`. Hides the buffer representation. **Pure Fabrication** boundary: callers never see "gap" or "pieces."
- **`Buffer` (Strategy)** — the swappable representation (`GapBuffer`, `PieceTable`, `Rope`).
- **`Cursor` / `Selection`** — position + anchor; *Controller* for user intent; translates UI events to model ops.
- **`Command`** — reified edit (`InsertCommand`, `DeleteCommand`, `ReplaceCommand`); knows `execute()` / `undo()`.
- **`History`** — *Pure Fabrication*; two stacks of commands. Owns undo/redo grouping.
- **`Editor` (Façade)** — orchestrates Document + Cursor + History; the public API surface.
- **`FindEngine` (Strategy)** — naive / KMP / Boyer-Moore-Horspool / regex.

### Representation trade-offs (the core of this design)

| Rep | Insert/Delete near cursor | Random access charAt(i) | Memory | Undo friendliness | Best for |
|---|---|---|---|---|---|
| **StringBuilder / array** | O(n) shift | O(1) | tight | poor (copies) | tiny docs only |
| **Gap buffer** | O(1) amortized at gap, O(d) to move gap distance d | O(1) | tight (one gap) | medium | single-cursor sequential editing (Emacs) |
| **Piece table** | O(log n) w/ tree index; O(pieces) naive | O(log n) | original immutable + append-only add buffer | **excellent** (edits are pieces; undo = pointer swap) | large files, undo-heavy (MS Word, VS Code) |
| **Rope (balanced bin tree of substrings)** | O(log n) | O(log n) | O(n) + tree overhead | good (persistent ropes share subtrees) | very large files, concurrent / collaborative |

**The argument to make aloud:** Gap buffer is dead simple and great for the 90% case (a human typing in one place). But it degrades to O(distance) when the cursor jumps around, and the whole buffer is one contiguous allocation — bad for 100MB files and bad for undo (you'd snapshot bytes). **Piece table** is the Principal answer when undo + large files + multiple edit sites all matter: the **original file is loaded read-only and memory-mapped; every edit only appends to an "add" buffer and rewrites a small piece descriptor list.** Undo becomes a piece-list swap — no character copying. VS Code uses a piece *tree* (red-black indexed) for O(log n) line/offset lookup.

```
PIECE TABLE
 original (read-only, mmap): "The quick brown fox"
 add buffer (append-only) : "lazy "
 pieces:  [orig 0..10] -> [add 0..5] -> [orig 10..19]
 rendered: "The quick lazy brown fox"
 undo of the insert = drop the middle piece (O(1)); no bytes moved
```

## 1.3 Class Diagram (ASCII)

```
                 +----------------+        uses        +-------------+
                 |     Editor     |------------------->|   History   |
                 | (Façade/Ctrl)  |                    |  undo:Stack |
                 +----------------+                    |  redo:Stack |
                 | doc:Document   |                    +-------------+
                 | cursor:Cursor  |                          ^
                 | history        |        execute()/undo()  |
                 +----------------+                    +------+------+
                    |        |                         |  Command    |«interface»
        owns        |        | uses                    | execute()   |
                    v        v                          | undo()      |
            +-----------+  +-------------+              +------+------+
            | Document  |  | FindEngine  |        ______/   |    \______
            |           |  | «Strategy»  |       /          |           \
            | buffer ---+--+-------------+  +---------+ +---------+ +-----------+
            +-----------+          ^        | Insert  | | Delete  | | Replace   |
                 |                 |        | Command | | Command | | (composite|
                 v          +------+----+   +---------+ +---------+ |  of ins+del)|
          +------------+    | Naive/KMP |                          +-----------+
          | Buffer     |«I» | BMH/Regex |
          +-----+------+    +-----------+
          /     |     \
   GapBuffer PieceTable Rope
```

## 1.4 Patterns Used

- **Command** — every mutation is an object with `execute/undo`. Enables undo/redo, macros, and (later) operation logging for collaboration.
- **Memento** — for ops where computing the inverse is expensive (e.g., a regex replace-all touching 10k sites), store a memento of the affected range instead of a logical inverse. Hybrid: Command for cheap inverses, Memento for messy ones.
- **Strategy** — `Buffer` representation and `FindEngine` algorithm are pluggable.
- **Composite** — `MacroCommand` groups sub-commands (e.g., "replace all" = one undoable unit).
- **Flyweight** (extension) — share style runs / glyph metadata across the document.

## 1.5 Key Code Sketch

```java
interface Command { void execute(); void undo(); }

final class InsertCommand implements Command {
    private final Document doc; private final int pos; private final String text;
    InsertCommand(Document d, int pos, String text){ this.doc=d; this.pos=pos; this.text=text; }
    public void execute(){ doc.insert(pos, text); }
    public void undo()   { doc.delete(pos, text.length()); }   // logical inverse — no memento needed
}

final class DeleteCommand implements Command {       // inverse needs the deleted text -> Memento-ish
    private final Document doc; private final int pos; private final int len;
    private String removed;                          // captured on execute
    public void execute(){ removed = doc.substring(pos, pos+len); doc.delete(pos, len); }
    public void undo()   { doc.insert(pos, removed); }
}

final class History {
    private final Deque<Command> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    void push(Command c){ c.execute(); undo.push(c); redo.clear(); }   // new edit invalidates redo
    void undo(){ if(undo.isEmpty()) return; Command c=undo.pop(); c.undo(); redo.push(c); }
    void redo(){ if(redo.isEmpty()) return; Command c=redo.pop(); c.execute(); undo.push(c); }
}
```

**Undo grouping (the detail that separates seniors):** raw per-keystroke undo is awful UX. Coalesce by *time + locality*: consecutive `InsertCommand`s within ~500ms at adjacent positions merge into one. Implement via a `coalesceWith(Command prev)` hook checked before push, or a `MacroCommand` opened on a transaction boundary (word break, cursor jump, save).

## 1.6 Edge Cases

- Insert/delete at offset 0 and at `length()` (boundary off-by-one).
- Multi-byte / surrogate pairs / grapheme clusters — index by *code point* or *grapheme*, not `char`, or emoji deletion corrupts text. State your unit.
- Redo invalidation: any new edit clears the redo stack.
- Undo across a save: undo should still work; don't tie history to persistence.
- Selection inverted (anchor > caret) — normalize.
- Replace-all where replacement length ≠ match length — cursor/offset drift; apply right-to-left or track an offset delta.
- Memory cap on history: bound the undo stack or use a Memento ring buffer; oldest edits become non-undoable.

## 1.7 Extensions & Thread-Safety

- **Collaborative editing:** Commands → operations on the wire. Use **OT (Operational Transformation)** or **CRDT** (e.g., RGA/Yjs) to converge concurrent edits. The Command model is already the foundation — you transform incoming ops against local unacked ops.
- **Concurrency:** single-threaded model thread + an immutable snapshot handed to render/search threads (copy-on-write or a persistent rope). Don't lock the buffer per keystroke.
- **Large files:** piece table + memory-mapped original; lazy line-index built incrementally.
- **Persistence:** save = materialize pieces to a new file; crash recovery via an append-only edit journal (same Commands).

---

# DESIGN 2 — IN-MEMORY KEY-VALUE DB (Redis-lite)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK.md`](GOLD_STANDARD_MOCK.md) *(embedded multi-threaded variant — see problem-variant note at top of mock)*

**Signature ask:** a *clean, extensible command model* + correct *expiry*. The interviewer wants to add `LPUSH` later without editing a 200-case `switch`. They also want to see you reason about lazy vs. active expiry and eviction policy.

## 2.1 Requirements

**Functional:** `GET/SET/DEL/EXISTS`; types: string, list, hash, set, sorted-set (each with their ops `LPUSH/RPUSH/LRANGE`, `HSET/HGET`, `SADD`, `ZADD/ZRANGE`); `EXPIRE/TTL`; eviction under memory pressure; `MULTI/EXEC` transactions; persistence.
**Non-functional:** single-threaded command execution (Redis model) for lock-free correctness; O(1) dispatch; expiry must not require scanning all keys synchronously.

## 2.2 Entities & Responsibilities (GRASP)

- **`Database` / `Keyspace`** — *Information Expert*: `Map<String, RedisObject>` plus a parallel `Map<String, Long> expiries`. Owns get/set/del and TTL.
- **`RedisObject`** — wraps a typed value + encoding + `lastAccess`/`freq` metadata for eviction. Type checking lives here (`WRONGTYPE` errors).
- **`Command` (Command pattern)** — `execute(Database, args) -> Reply`. One class per command, **self-registering** into a `CommandRegistry`.
- **`CommandRegistry`** — name → Command. *Pure Fabrication* enabling open/closed dispatch.
- **`ExpiryManager`** — lazy check on access + active sampling sweep.
- **`EvictionPolicy` (Strategy)** — `LRU`, `LFU`, `RandomTTL`, `NoEviction`; picks a victim key.
- **`TransactionContext`** — queues commands between `MULTI` and `EXEC`.
- **`Persistence` (Strategy)** — `SnapshotStore` (RDB-like) + `AofLog`.

> **Principal-level signal #2:** the dispatch design. Juniors write `switch(cmd)`. The signal is a **registry of Command objects** — adding `SETEX` is a new class + one registration line, no edits to existing code (Open/Closed). Bonus: arity & type validation declared *per command* (`minArgs/maxArgs`), so the dispatcher stays dumb.

## 2.3 Class Diagram (ASCII)

```
        +------------------+        dispatch        +-------------------+
client->|   CommandRegistry|----------------------->|     Command  «I»  |
        |  name -> Command |                        |  name():String    |
        +------------------+                        |  arity():int      |
                 |                                   |  exec(db,args):Reply
                 | lookup                            +---------+---------+
                 v                                  ____/  |   |    \____
        +------------------+                       /       |   |         \
        |    Database      |                  +------+ +-------+ +-----+ +------+
        |  data:Map<K,RO>  |<-----------------|GetCmd| |SetCmd | |Lpush| |Expire|
        |  expires:Map<K,long>                +------+ +-------+ +-----+ +------+
        +---------+--------+
          |   |        |  uses
   owns   |   | uses   v
          v   v   +-------------+   +------------------+   +-----------------+
   +-----------+  |ExpiryManager|   | EvictionPolicy«S»|   | Persistence «S» |
   |RedisObject|  | lazy+active |   | LRU | LFU | None |   | Snapshot | AOF  |
   | value     |  +-------------+   +------------------+   +-----------------+
   | encoding  |
   | lastAccess/freq
   +-----------+
```

## 2.4 Patterns Used

- **Command + Registry** — extensible dispatch (the headline).
- **Strategy** — eviction policy, persistence backend, and per-type *encoding* (listpack vs. skiplist+hash, intset vs. hashtable).
- **State** (light) — a key's lifecycle (live → expired → evicted) and the connection's transaction state (`NORMAL → MULTI_QUEUEING → EXEC`).
- **Template Method** — a `BaseCommand.run()` does arity check → type check → call `doExec()`.
- **Observer** (extension) — keyspace notifications / pub-sub.

## 2.5 Key Code Sketch

```java
interface Command { String name(); int minArgs(); Reply exec(Database db, List<String> args); }

final class CommandRegistry {
    private final Map<String, Command> map = new HashMap<>();
    void register(Command c){ map.put(c.name().toUpperCase(), c); }
    Reply dispatch(List<String> tokens, Database db){
        Command c = map.get(tokens.get(0).toUpperCase());
        if (c == null) return Reply.error("ERR unknown command");
        if (tokens.size()-1 < c.minArgs()) return Reply.error("ERR wrong number of args");
        return c.exec(db, tokens.subList(1, tokens.size()));
    }
}

// ---- Expiry: lazy on read + active sampling sweep ----
final class Database {
    final Map<String,RedisObject> data = new HashMap<>();
    final Map<String,Long> expires = new HashMap<>();

    RedisObject get(String k){
        if (isExpired(k)) { data.remove(k); expires.remove(k); return null; } // LAZY
        RedisObject ro = data.get(k);
        if (ro != null) ro.touch();          // update LRU/LFU metadata
        return ro;
    }
    boolean isExpired(String k){ Long t = expires.get(k); return t != null && t <= now(); }

    // ACTIVE: run on a timer; Redis samples 20 keys, deletes expired, repeats while >25% expired
    void activeExpireCycle(){
        int checked=0, removed=0;
        for (var it=expires.entrySet().iterator(); it.hasNext() && checked<20; checked++){
            var e=it.next();
            if (e.getValue() <= now()){ data.remove(e.getKey()); it.remove(); removed++; }
        }
        if (removed*4 > checked) scheduleAnotherCycleSoon();   // keep going if hit-rate high
    }
}
```

**Why both lazy and active?** Lazy alone leaks memory for keys that are never read again (they sit expired forever). Active alone wastes CPU scanning live keys. Redis combines: lazy guarantees *correctness on read*, active *bounds memory* probabilistically without O(N) stop-the-world scans.

**Eviction (Strategy):** when `usedMemory > maxMemory`, call `policy.evict(db)`. True LRU needs a doubly-linked list + map (O(1)); Redis approximates with sampled-LRU (pick N random keys, evict the oldest `lastAccess`) to save the per-key list pointers. LFU swaps `lastAccess` for a probabilistic counter with time decay.

## 2.6 Edge Cases

- `WRONGTYPE`: `LPUSH` on a string key must error, not coerce.
- TTL semantics: `SET` clears TTL by default; `SET ... KEEPTTL` preserves; negative/zero TTL deletes immediately.
- Expiry during a transaction: keys are checked at `EXEC` time; document the snapshot semantics.
- Eviction with `NoEviction` policy: writes must return OOM error, not silently drop.
- Concurrency between active-expire thread and command thread (see below).
- Persistence consistency: AOF rewrite while serving writes; snapshot fork sees a point-in-time copy.

## 2.7 Transactions, Persistence, Thread-Safety

- **Transactions:** `MULTI` flips the connection to a queueing **State**; subsequent commands are validated-and-queued; `EXEC` runs them atomically (single-threaded → no interleaving); `DISCARD` drops the queue. Note: Redis `MULTI/EXEC` is **not** rollback-on-error — partial application is possible; mention `WATCH` for optimistic CAS.
- **Persistence:** **Snapshot (RDB)** = periodic fork + serialize the whole keyspace (compact, fast restart, may lose recent writes). **AOF** = append every *write* command to a log (durable, replayable, larger; periodically rewritten/compacted). Use both: AOF for durability, RDB for fast boot.
- **Thread-safety:** the *winning* answer is Redis's: **one command thread**, so individual command handlers need no locks. Background work (active expiry, AOF fsync, snapshot) runs on helper threads using copy-on-write (fork) or coordinated via a job queue. If the interviewer forces a multi-threaded server, shard the keyspace into N independent single-threaded partitions (hash-by-key) — avoids global locks and keeps each command lock-free.

---

# DESIGN 3 — FILE SYSTEM (in-memory)

> **Full mock transcript:** [`GOLD_STANDARD_MOCK_FILESYSTEM.md`](GOLD_STANDARD_MOCK_FILESYSTEM.md)

**Signature ask:** a **Composite tree** of files/dirs + correct **path resolution** (including `.`, `..`, symlinks, mount points). Bonus signal: inode separation so hard links and metadata work.

## 3.1 Requirements

**Functional:** create/read/write/delete files; mkdir; ls; cd; cat; path resolution (absolute & relative); hard & soft links; permissions (rwx, owner/group/other); find by name/glob; move/rename.
**Non-functional:** O(path-depth) resolution with O(1) child lookup per level; no duplicate content for hard links; pluggable storage backend.

## 3.2 Entities & Responsibilities (GRASP)

- **`Inode`** — *Information Expert* over metadata + data location: `id, type, permissions, owner, size, linkCount, timestamps`, and for files a block list / byte content. **Key insight:** the inode holds the data; *names* live in directory entries. This is what makes hard links natural.
- **`FsNode` (Composite)** — abstract; `File` (leaf) and `Directory` (composite). A node = a name pointing at an inode.
- **`Directory`** — `Map<String, FsNode> children`; the *namespace*. A composite.
- **`File`** — leaf; delegates content to its inode.
- **`SymbolicLink`** — a leaf whose "content" is a target *path string*, resolved at lookup time.
- **`PathResolver`** — *Pure Fabrication*; walks a path through the tree, handling `.`/`..`/symlinks/loops.
- **`PermissionChecker` (Strategy)** — POSIX rwx; pluggable for ACLs.
- **`FileSystem` (Façade)** — public API (`open, mkdir, ls, ln, find`), holds the root and the inode table.

> **Principal-level signal #3:** drawing the **name↔inode** split. Candidates who model `File { String content }` cannot do hard links and duplicate metadata. The split (directory entry → inode → data) is *the* file-system insight and mirrors real Unix. Hard link = second directory entry pointing at the same inode (`linkCount++`); delete = unlink entry + decrement; data freed only when `linkCount == 0`.

## 3.3 Class Diagram (ASCII)

```
              +------------------+
              |   FileSystem     |  (Façade)
              | root:Directory   |
              | inodes:Map<id,Inode>
              +--------+---------+
                       | uses
                       v
              +------------------+        resolves        +----------------+
              |   PathResolver   |---------------------->|    FsNode «C»  |«abstract»
              | resolve(path):FsNode                     | name           |
              +------------------+                       | inode:Inode    |
                                                         | parent:Directory
                                                         +-------+--------+
                                                  __________/    |    \__________
                                                 /               |               \
                                        +--------------+  +-------------+  +--------------+
                                        |  Directory   |  |    File     |  | SymbolicLink |
                                        | children:Map |  | (leaf)      |  | target:String|
                                        +------+-------+  +------+------+  +--------------+
                                               | 0..* (Composite)|
                                               +-----------------+
                                                      |  both reference
                                                      v
                                              +-----------------+
                                              |     Inode       |
                                              | id, type, perms |
                                              | owner, size     |
                                              | linkCount       |
                                              | blocks/content  |
                                              +-----------------+
   PermissionChecker «Strategy»: check(inode, user, access) for POSIX rwx / ACL
```

## 3.4 Patterns Used

- **Composite** — uniform `FsNode` tree; `Directory.add/remove/getChild`; operations like `find`, `du` (disk usage), `ls -R` recurse uniformly. `du()` is the classic composite recursion: leaf returns its size, composite sums children.
- **Strategy** — `PermissionChecker` (POSIX vs ACL), storage backend (in-memory vs block device).
- **Visitor** (extension) — traverse the tree for `find`, `chmod -R`, serialization without bloating node classes.
- **Iterator** — directory listing / tree walk.
- **Proxy** (extension) — symlink/mount as a proxy that forwards to the real subtree.

## 3.5 Key Code Sketch

```java
abstract class FsNode {
    String name; Inode inode; Directory parent;
    abstract boolean isDir();
}
final class Directory extends FsNode {
    final Map<String, FsNode> children = new HashMap<>();
    boolean isDir(){ return true; }
    long size(){                                  // Composite recursion (du)
        long total = 0;
        for (FsNode c : children.values()) total += c.isDir() ? ((Directory)c).size() : c.inode.size;
        return total;
    }
}
final class File extends FsNode { boolean isDir(){ return false; } }

final class PathResolver {
    private static final int MAX_SYMLINK = 40;     // loop guard, like Linux ELOOP
    FsNode resolve(Directory cwd, String path, int linkHops){
        Directory dir = path.startsWith("/") ? root : cwd;
        String[] parts = path.split("/");
        FsNode cur = dir;
        for (String p : parts){
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) { cur = ((dir=safeParent(cur))); continue; }
            FsNode next = ((Directory)cur).children.get(p);
            if (next == null) throw new NoSuchFile(p);
            if (next instanceof SymbolicLink sl){           // follow soft link
                if (linkHops > MAX_SYMLINK) throw new TooManyLinks();
                next = resolve(dir, sl.target, linkHops+1);  // target may be relative
            }
            cur = next;
            dir = cur.isDir() ? (Directory)cur : dir;
        }
        return cur;
    }
}

// Hard link: two names, one inode
void link(String existing, String newPath){
    FsNode src = resolver.resolve(root, existing, 0);
    if (src.isDir()) throw new IllegalArgumentException("no hardlink to dir"); // prevents cycles
    Directory d = parentOf(newPath);
    File hl = new File(); hl.name = baseName(newPath); hl.inode = src.inode;   // SHARE inode
    src.inode.linkCount++;
    d.children.put(hl.name, hl);
}
```

## 3.6 Edge Cases

- `..` at root → stays at root (parent of `/` is `/`).
- Symlink loops (`a -> b -> a`) → bound hops (ELOOP).
- Relative symlink targets resolved against the link's directory, not cwd.
- Hard link to a directory → forbidden (would create cycles + break tree invariant).
- Deleting an open file: unlink removes the name; inode + data persist until `linkCount==0` *and* no open handles (Unix "delete on close").
- Permission on traversal: need `x` on every directory in the path, plus the final-node permission.
- Case sensitivity / trailing slashes / `//` collapse / empty path.
- Rename across directories = move (re-parent the node).

## 3.7 Extensions & Thread-Safety

- **Mounts:** a directory node proxies to another `FileSystem` (Composite + Proxy).
- **Search/find:** Visitor over the tree; index by name (inverted index) for large trees; glob via converting pattern to regex.
- **Thread-safety:** lock granularity is the question. Global lock = simple, low throughput. Per-directory locks for the namespace + per-inode locks for content; acquire in **canonical order (by path depth / inode id)** to avoid deadlock on rename (which touches two dirs). Use a `ReadWriteLock` per directory (many `ls`, few `mkdir`). Reference counting on inodes must be atomic.
- **Persistence:** serialize the inode table + directory tree (Visitor); a journal for crash consistency mirrors a real FS log.

---

## 4. CROSS-CUTTING PRINCIPAL-LEVEL SIGNALS

1. **Model ≠ representation.** Each design hides a data structure behind an interface (`Document`/`Buffer`, `RedisObject`/encoding, `FsNode`/inode). Name the seam.
2. **Pick structures from workloads.** Gap buffer vs piece table; true vs sampled LRU; HashMap children vs trie. Always tie the choice to a stated access pattern.
3. **Open/Closed on the hot extension axis.** Commands self-register (editor + DB); new node types via Composite (FS). No god `switch`.
4. **Probabilistic correctness is a senior tool.** Sampled active expiry, sampled LRU — accepting "good enough" to avoid O(N) work is a Staff-level instinct, *stated explicitly*.
5. **Concurrency model is a design choice, not an afterthought.** Single-thread + snapshots (editor, Redis) vs fine-grained ordered locks (FS). Justify it.
6. **Reference counting / lifecycle.** Undo-stack memory bounds, inode linkCount, evictable objects — show you think about *when memory is freed*.

---

## 5. TWELVE INTERVIEW Q&A

**Q1. Why not just use `StringBuilder` for the editor?**
O(n) per insert/delete (shifting) and undo would require byte snapshots (O(n·U) memory). Fine for a chat box, disqualifying for a code editor. Gap buffer makes near-cursor edits O(1); piece table makes undo a pointer swap and supports 100MB files via an immutable mmap'd original.

**Q2. Piece table vs rope — when do you choose which?**
Piece table when the original is large/immutable and edits append (great undo, low copy). Rope when you need O(log n) *random* edits/concatenation, persistence/structural sharing, and concurrency (collaborative editing). Rope has more per-node overhead; piece table's piece list can fragment under many tiny edits (mitigate with a balanced piece *tree*).

**Q3. Command vs Memento for undo — which and why?**
Use Command when a cheap *logical inverse* exists (insert↔delete). Use Memento when the inverse is expensive/ambiguous (regex replace-all, formatting). Real editors are hybrid; group keystrokes into coalesced units for sane UX.

**Q4. How do you expire keys without scanning everything?**
Lazy expiry on read (guarantees correctness) + active sampling (bounds memory): sample ~20 keys per cycle, delete expired, repeat while the expired fraction stays high. O(1) amortized, no stop-the-world.

**Q5. Approximate vs exact LRU?**
Exact LRU needs an intrusive doubly-linked list + map (extra pointers per key). Redis-style sampled LRU evicts the oldest of N random keys — near-LRU quality at a fraction of the memory. Staff move: trade exactness for footprint, and say so.

**Q6. How do you make the DB command set extensible?**
`Command` interface + `CommandRegistry` (name→object). Each command declares its own arity/type rules (Template Method). Adding a command = new class + one `register()` call; the dispatcher never changes (Open/Closed).

**Q7. Are Redis transactions ACID? Rollback?**
`MULTI/EXEC` gives isolation (single-threaded, no interleave) and atomic batch execution, but **no rollback** on a runtime error mid-batch. `WATCH` adds optimistic concurrency (CAS): if a watched key changes before `EXEC`, the transaction aborts.

**Q8. Snapshot vs AOF persistence?**
Snapshot (RDB): periodic fork + full dump — compact, fast restart, can lose the last interval of writes. AOF: append each write command — durable, replayable, larger, needs periodic rewrite/compaction. Production uses both.

**Q9. Why separate inode from directory entry in the FS?**
The inode owns data + metadata; the directory entry is just a name→inode mapping. This enables hard links (multiple names, one inode, `linkCount`), correct "delete-on-last-link", and no metadata duplication. Modeling `File{content}` directly makes hard links impossible.

**Q10. Hard vs soft link?**
Hard link: another directory entry to the same inode; can't cross filesystems or link directories; survives deletion of the original. Soft (symbolic) link: a tiny file whose content is a *path*, resolved at lookup; can dangle, can cross filesystems, can point at directories; needs a hop limit to prevent loops.

**Q11. How do you resolve a path with `..` and symlinks safely?**
Split on `/`, walk level by level; `.`→skip, `..`→parent (root's parent is root), normal→child lookup; on a symlink, recursively resolve its target (relative to the link's dir) with a decrementing hop budget (ELOOP at ~40). Require `x` permission on each directory traversed.

**Q12. How would you make each design thread-safe?**
Editor: single model thread + immutable/COW snapshots for render & search. DB: single command thread (lock-free handlers) or hash-sharded single-threaded partitions; background threads for expiry/persistence. FS: per-directory RW locks + per-inode locks acquired in canonical order to avoid rename deadlock; atomic linkCount.

---

## 6. COMMON PITFALLS (call these out before the interviewer does)

- Reaching for `HashMap`/`StringBuilder` and never naming the model/representation seam.
- Undo implemented as full-document snapshots (memory blowup); no keystroke coalescing.
- Indexing text by `char` and corrupting emoji/surrogate pairs.
- A giant `switch(command)` in the DB — no Open/Closed story.
- Synchronous full-keyspace expiry scan; forgetting the lazy+active split.
- Confusing TTL semantics on `SET` (clearing vs keeping TTL).
- Modeling `File { String content }` → no hard links, duplicated metadata.
- No symlink loop guard; `..` at root crashing; ignoring traversal permissions.
- Claiming Redis `MULTI` rolls back (it doesn't).
- Hand-waving concurrency ("add a lock") instead of choosing a model and ordering locks.

---

## 7. FIVE EXERCISES

1. **Editor:** Implement a piece-table `Document` with `insert/delete/charAt` and wire Command-based undo so undo of an insert is an O(1) piece-list operation (no character copying). Add 500ms keystroke coalescing. *(Skeleton in `code/Main.java`.)*

2. **Editor:** Add `findAll(pattern)` using Boyer-Moore-Horspool and a `ReplaceAllCommand` (Composite of edits) that stays a single undo unit and keeps the cursor/offsets correct when replacement length ≠ match length.

3. **KV DB:** Extend the `CommandRegistry` with `ZADD/ZRANGE` backed by a skip-list or `TreeMap<score, members>` + `HashMap<member, score>`; enforce `WRONGTYPE`; add `EXPIRE` and verify lazy+active expiry with a fake clock.

4. **KV DB:** Implement a pluggable `EvictionPolicy` Strategy with both exact-LRU (linked-hash) and sampled-LRU (random N); benchmark hit-rate vs memory overhead and write up the trade-off.

5. **File System:** Build the inode-based FS with `mkdir/touch/ln/ln -s/ls/find`, a `PathResolver` handling `.`/`..`/symlink loops, POSIX `PermissionChecker`, and a `du` via Composite recursion. Add per-directory `ReadWriteLock`s and a deadlock-free `mv` across directories.

---

### Closing framing to say in the room
"All three are the same shape: a stable abstract model over a representation chosen for the workload, with the *extension axis* (edits / commands / node types) kept open via Command or Composite, and a deliberately chosen concurrency model. Once I fix those three decisions, the rest is filling in data structures." That sentence is the Principal-level summary the interviewer is listening for.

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
