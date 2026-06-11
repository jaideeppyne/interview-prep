# Gold-Standard LLD Mock — Design an In-Memory File System (L6/L7)

> **Focus:** Composite file tree, inode links, symlink loop guard.

---

**Interviewer:** Design an in-memory file system — mkdir, create file, read, write, ls, cd, symlinks. Detect symlink loops. Go.

**Candidate:** I'll use the **Composite pattern** for the directory tree, **inode-style hard links** for multiple names → same file, and **symlink resolution with cycle detection** (visited set + max depth). Out of scope: persistence, permissions ACLs.

**Assumptions:**
- Unix-like paths: `/foo/bar`, `.`, `..`
- **Hard links:** multiple directory entries, one `FileNode`, `linkCount`
- **Symlinks:** `LinkNode` stores target string; can be relative or absolute
- **Max symlink depth:** 40 (Linux `PATH_MAX` spirit)

**Interviewer:** Class diagram.

**Candidate:**

```
                    +------------------+
                    | FileSystemEntry  | <<abstract>>
                    |------------------|
                    | name: String     |
                    | parent: Dir|null |
                    +--------+---------+
                             |
              +--------------+--------------+
              v              v              v
       +------------+  +------------+  +------------+
       | Directory  |  | FileNode   |  | SymlinkNode|
       | (Composite)|  | (content)  |  | targetPath |
       |------------|  |------------|  |------------+
       | children:  |  | data: byte[]|  +------------+
       | Map<name,E>|  | inodeId    |
       +------------+  | linkCount  |
                       +------------+
              hard link entries in multiple dirs point to same FileNode
```

```java
abstract class FileSystemEntry {
    String name;
    Directory parent;

    abstract boolean isDirectory();
    abstract boolean isSymlink();
}

final class Directory extends FileSystemEntry {
    private final Map<String, FileSystemEntry> children = new HashMap<>();

    FileSystemEntry getChild(String name) { return children.get(name); }
    void addChild(FileSystemEntry e) {
        if (children.containsKey(e.name)) throw new EntryExistsException(e.name);
        e.parent = this;
        children.put(e.name, e);
    }
    void removeChild(String name) { children.remove(name); }
    List<String> listNames() { return new ArrayList<>(children.keySet()); }
    boolean isDirectory() { return true; }
    boolean isSymlink() { return false; }
}

final class FileNode extends FileSystemEntry {
    final long inodeId;
    byte[] data = new byte[0];
    int linkCount = 1;

    boolean isDirectory() { return false; }
    boolean isSymlink() { return false; }
}
```

**Interviewer:** Hard link vs symlink — implement `link` and `symlink`.

**Candidate:**

```java
final class SymlinkNode extends FileSystemEntry {
    String targetPath;   // "/etc/passwd" or "relative/dir"

    boolean isDirectory() { return false; }
    boolean isSymlink() { return true; }
}

final class InMemoryFileSystem {
    private final Directory root = new Directory();
    private final Map<Long, FileNode> inodeTable = new HashMap<>();
    private long nextInode = 1;

    /** Hard link: new directory entry name → existing inode (shared data, linkCount++) */
    public void hardLink(String existingPath, String newDirPath, String newName) {
        FileNode inode = inodeTable.get(resolveFile(existingPath).inodeId);
        Directory dir = resolveDirectory(newDirPath);
        FileNode entry = new FileNode(inode.inodeId); // shell: name differs per directory
        entry.name = newName;
        inode.linkCount++;
        dir.addChild(entry);                          // second name → same inodeId
    }

    public void symlink(String targetPath, String linkParent, String linkName) {
        Directory dir = resolveDirectory(linkParent);
        var link = new SymlinkNode();
        link.name = linkName;
        link.targetPath = targetPath;
        dir.addChild(link);
    }
}
```

**Production note:** `inodeTable` holds canonical `data` + `linkCount`; directory entries are name shells sharing `inodeId`. `unlink` decrements `linkCount` on the canonical inode; remove from table when 0.

**Interviewer:** Path resolution with symlink loop detection.

**Candidate:**

POSIX order: walk components left-to-right; resolve each symlink **before** advancing; only then apply `.` / `..` against the **current** directory. **Never** collapse `..` lexically ahead of symlink following — `foo/../bar` through a symlink to another subtree is not the same as `bar`.

```java
final class PathResolver {
    private static final int MAX_SYMLINK_DEPTH = 40;

    FileSystemEntry resolve(Directory root, String path) {
        return walk(root, root, path, new HashSet<>(), 0);
    }

    /** Walk path from `cwd`; `root` used when a symlink target is absolute. */
    private FileSystemEntry walk(Directory root, Directory cwd, String path,
                                 Set<SymlinkNode> seenLinks, int depth) {
        if (depth > MAX_SYMLINK_DEPTH)
            throw new SymlinkLoopException("max depth exceeded");

        boolean absolute = path.startsWith("/");
        Directory current = absolute ? root : cwd;
        String[] parts = path.split("/");

        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (".".equals(part)) continue;
            if ("..".equals(part)) {
                current = (current.parent != null) ? current.parent : root;
                continue;
            }
            FileSystemEntry next = current.getChild(part);
            if (next == null) throw new NotFoundException(part);

            next = followSymlinks(root, current, next, seenLinks, depth);
            if (!next.isDirectory())
                throw new NotADirectoryException(next.name); // can't traverse through file
            current = (Directory) next;
        }
        return current;
    }

    private FileSystemEntry followSymlinks(Directory root, Directory context,
                                           FileSystemEntry entry,
                                           Set<SymlinkNode> seenLinks, int depth) {
        while (entry.isSymlink()) {
            SymlinkNode link = (SymlinkNode) entry;

            // Track symlink *nodes* (identity), not target strings — diamond
            // (/a/link1 → /x and /b/link2 → /x) is legal; only revisiting the
            // same symlink inode is a cycle.
            if (!seenLinks.add(link))
                throw new SymlinkLoopException("cycle at symlink: " + link.name);

            depth++;
            if (depth > MAX_SYMLINK_DEPTH)
                throw new SymlinkLoopException("max depth exceeded");

            String target = link.targetPath;
            Directory base = target.startsWith("/") ? root : context;
            entry = walk(root, base, target, seenLinks, depth);
        }
        return entry;
    }
}
```

**Loop example:**
```
/a -> /b
/b -> /c
/c -> /a
```
Resolving `/a`: follows symlink `/a` → `/b` → `/c` → `/a`; the `/a` **symlink node** is revisited → **SymlinkLoopException**.

**Diamond (legal):**
```
/link1 -> /shared/target
/link2 -> /shared/target
```
Two different symlink nodes, same target string — `seenLinks` tracks nodes, so no false cycle.

**Interviewer:** `cd` into symlinked directory — behavior?

**Candidate:** **`cd` follows symlinks** to target directory (POSIX `cd` resolves). `pwd` may show logical or physical path — I'd expose `pwd -L` (logical) and `pwd -P` (physical after full resolution).

```java
public Directory cd(Directory cwd, String path) {
    FileSystemEntry resolved = resolver.resolve(root, combine(cwd, path));
    if (!resolved.isDirectory()) throw new NotADirectoryException();
    return (Directory) resolved;
}
```

**Interviewer:** `write` with hard links — two paths same inode.

**Candidate:**

```java
public void write(String path, byte[] content) {
    FileNode shell = resolveFile(path);
    FileNode inode = inodeTable.get(shell.inodeId);
    inode.data = content;   // canonical inode → visible via all hard link paths
}
```

All paths sharing `inodeId` see update — **one canonical inode in `inodeTable`**.

**Interviewer:** Delete one hard link path.

**Candidate:**

```java
public void unlink(String path) {
    FileSystemEntry entry = resolve(parentPath(path), name(path));
    Directory parent = entry.parent;
    parent.removeChild(entry.name);

    if (entry instanceof FileNode fn) {
        FileNode inode = inodeTable.get(fn.inodeId);
        inode.linkCount--;
        if (inode.linkCount == 0) inodeTable.remove(fn.inodeId);
    }
    // Symlink: just remove entry, no inode table
}
```

**Interviewer:** Composite pattern — why here?

**Candidate:** **Directory is a composite** — `list()`, `getChild()` treat files and subdirs uniformly through `FileSystemEntry`. Client (`ls`, `find`) doesn't branch on type except leaf vs composite. **Symlink is a leaf** that delegates on resolution, not a true composite child in storage.

**Open/Closed:** add `DeviceNode` or `PipeNode` as new `FileSystemEntry` subtype without changing `Directory` map logic.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **Composite tree** — uniform navigation. *Trade-off:* symlinks break pure tree (graph edges).

2. **Inode table for hard links** — shared storage, linkCount. *Trade-off:* inode indirection vs duplicating FileNode refs.

3. **Symlink resolution with symlink-node HashSet + depth cap** — detects real cycles, not diamond joins. *Trade-off:* must track inode identity, not target strings.

4. **Component-wise walk (symlink before `..`)** — POSIX-correct; lexical `..` collapse would break through symlinks.

5. **In-memory byte[]** — simple; large files would need chunking (out of scope).

**One-liner:** Composite directories, inode-shared hard links, and symlink following with a visited set so `/a→/b→/c→/a` fails fast instead of spinning forever.

**Interviewer:** Thanks — solid.

**Candidate:** Thank you — file systems are trees with intentional graph edges; symlinks are where pure Composite ends.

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
