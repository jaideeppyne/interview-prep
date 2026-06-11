# Class 22 — Text Editor, In-Memory KV DB, File System (runnable)

Run:
```bash
cd 22_LLD_CaseStudies_IV_TextEditor_InMemoryDB_FileSystem/code
javac Main.java
java Main
```

Three LLD designs, runnable:

- **Text Editor** — gap-buffer representation (two char regions around a movable gap) with **undo/redo** via the Command pattern.
- **In-Memory KV Store** — `set/get` with **TTL expiry** (lazy on read + sampled active sweep, max 20 keys per cycle) and **LRU eviction** (access-ordered `LinkedHashMap`). Includes a `CommandRegistry` stub for open/closed command dispatch.
- **File System** — a **Composite** tree of `Directory`/`FileNode` with recursive `size()` and **O(path-depth) path resolution** including `.` and `..`.

> **Honesty note:** this demo implements the lecture's *core mechanisms* (gap buffer, sampled expiry, CommandRegistry stub) but not the full production depth (piece table/rope, AOF persistence, inode hard links). See `LECTURE.md` for those deeper choices and `PRINCIPAL_DEEPDIVE.md` for interview drilling.