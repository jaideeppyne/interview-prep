# Gold-Standard LLD Mock — Design a Text Editor (Piece Table / Command Pattern) (L6/L7)

> **Focus:** Piece table vs gap buffer, Command undo/redo, grapheme clusters.

---

**Interviewer:** Design the core of a text editor — insert, delete, cursor, undo/redo. Unicode-aware. Where do you start?

**Candidate:** I'll clarify scope: **single-document, in-process editor** (not collaborative — that's OT/CRDT). Core decisions: **buffer structure** (piece table primary, gap buffer for small docs), **Command pattern for undo/redo**, and **grapheme-cluster cursor** so we don't split emoji.

**Assumptions:**
- Documents up to **~50 MB** (code files); occasional larger logs.
- **UTF-8** storage; user-facing cursor moves by **grapheme cluster**.
- Undo/redo unbounded within session (cap at 10K commands pragmatically).

**Interviewer:** Piece table vs gap buffer — pick and defend.

**Candidate:**

**Gap buffer:** one contiguous `char[]` with a movable gap at cursor. Insert/delete at cursor = O(1). Move cursor far = O(n) gap slide. **Best for small docs, simple implementation.**

**Piece table:** document = **ordered list of pieces**, each piece = `(buffer_id, start, length)` pointing into **original buffer** (read-only) or **add buffer** (append-only). Edit = split pieces + splice. **O(1) insert at cursor** after piece lookup O(log n) or O(p) with small p; **no mass copy** on edit in middle of huge file.

| | Gap buffer | Piece table |
|---|---|---|
| Insert at cursor | O(1) amortized | O(p) piece splice, no char copy |
| Jump cursor to line 50K | O(n) gap move | O(log n) line index |
| Memory | 1× doc + gap | 1× original + add buffer + piece list |
| Undo | snapshot or command | command-friendly |

**My choice:** **Piece table** as default for Principal-level (scales to large files); **gap buffer fallback** if `doc.length < 64KB` — strategy by size.

**Interviewer:** Class diagram and piece table structure.

**Candidate:**

```
+-------------+       +------------------+
|   Editor    │──────►|   Document       |
|-------------|       |------------------|
| cursor      |       | pieces: List<Piece>|
| selection   |       | origBuf, addBuf   |
| undoStack   |       | lineIndex (opt)   |
| redoStack   |       +--------+---------+
+------+------+                |
       | executes               │ composed of
       v                        v
+-------------+          +-------------+
|  Command    |          |   Piece     |
| <<interface>>|         |-------------|
| execute()   |          | bufId       |
| undo()      |          | start, len  |
+------+------+          +-------------+
       ^
+------+------+------+
| InsertCmd | DeleteCmd | ...
```

```java
final class Piece {
    final int bufferId;  // 0 = original, 1 = add
    final int start;
    final int length;
}

final class Document {
    private final String originalBuffer;   // immutable snapshot at load
    private final StringBuilder addBuffer = new StringBuilder();
    private final List<Piece> pieces = new ArrayList<>();
    private LineIndex lineIndex;           // piece_id → line starts, rebuilt lazily

    /** Logical offset → (pieceIndex, offsetInPiece) */
    Position resolve(int logicalOffset) { /* walk or binary search on prefix sums */ }

    void insert(int logicalOffset, String text) {
        int addStart = addBuffer.length();
        addBuffer.append(text);
        splicePieces(logicalOffset, 0, new Piece(1, addStart, text.length()));
        lineIndex.invalidate(logicalOffset);
    }

    void delete(int logicalOffset, int graphemeCount) {
        int byteLen = graphemeByteLength(logicalOffset, graphemeCount);
        splicePieces(logicalOffset, byteLen, /* remove */);
    }

    String getText() {
        var sb = new StringBuilder();
        for (Piece p : pieces) {
            var buf = p.bufferId == 0 ? originalBuffer : addBuffer.toString();
            sb.append(buf, p.start, p.start + p.length);
        }
        return sb.toString();
    }
}
```

**Interviewer:** Command pattern undo/redo — show insert and how redo works.

**Candidate:**

```java
interface Command {
    void execute(Editor editor);
    void undo(Editor editor);
}

final class InsertCommand implements Command {
    private final int offset;      // logical (grapheme) offset at execute time
    private final String text;

    public void execute(Editor e) {
        e.document().insert(e.toByteOffset(offset), text);
        e.setCursor(offset + graphemeCount(text));
    }

    public void undo(Editor e) {
        int byteOff = e.toByteOffset(offset);
        int byteLen = text.getBytes(StandardCharsets.UTF_8).length;
        e.document().deleteBytes(byteOff, byteLen);
        e.setCursor(offset);
    }
}

final class Editor {
    private final Deque<Command> undoStack = new ArrayDeque<>();
    private final Deque<Command> redoStack = new ArrayDeque<>();

    public void execute(Command cmd) {
        cmd.execute(this);
        undoStack.push(cmd);
        redoStack.clear();   // new branch kills redo
    }

    public void undo() {
        if (undoStack.isEmpty()) return;
        Command cmd = undoStack.pop();
        cmd.undo(this);
        redoStack.push(cmd);
    }

    public void redo() {
        if (redoStack.isEmpty()) return;
        Command cmd = redoStack.pop();
        cmd.execute(this);
        undoStack.push(cmd);
    }
}
```

**Why Command not Memento snapshot:** piece table edits are **small structural deltas**; snapshot 50 MB doc per keystroke = death. Command stores **inserted text only** — O(edit size) memory.

**Macro command:** `CompoundCommand` for "smart paste" — one undo reverses all.

**Interviewer:** Grapheme clusters — user hits Backspace after "👨‍👩‍👧". What happens?

**Candidate:** **Never use `codePointCount` or `charAt` for user ops.** Use **Unicode grapheme cluster boundaries** (UAX #29):

```java
final class GraphemeUtils {
    private static final BreakIterator clusterIter =
        BreakIterator.getCharacterInstance(Locale.ROOT);

    static int prevGraphemeOffset(String s, int byteIndex) {
        clusterIter.setText(s);
        // map byteIndex to char index, previous boundary
        return previousBoundary(s, byteIndex);
    }

    static int graphemeCount(String s) {
        int count = 0;
        clusterIter.setText(s);
        int end = clusterIter.last();
        for (int start = clusterIter.first();
             start != BreakIterator.DONE;
             start = clusterIter.next()) {
            if (start < end) count++;
        }
        return count;
    }
}
```

**Cursor model:** store **both** `graphemeOffset` (user-facing) and cache `byteOffset` invalidated on edit. Arrow left: `graphemeOffset--`, map to byte via cluster walk on rendered line.

**"👨‍👩‍👧"** = 1 grapheme, multiple code points (ZWJ sequence). Backspace deletes entire cluster — one `DeleteCommand(1 grapheme)`.

**Interviewer:** Piece table insert in middle of 10 MB file — walk through.

**Candidate:** Doc loaded: one piece `(orig, 0, 10MB)`. Cursor at logical offset 5,000,000. Insert "hello":

1. `resolve(5000000)` → piece 0, offset 5M.
2. **Split piece** into `(orig, 0, 5M)` + `(orig, 5M, 5M)`.
3. Append "hello" to addBuffer at index 0.
4. Insert middle piece `(add, 0, 5)`.
5. Piece list: `[orig 0..5M] [add 0..5] [orig 5M..10M]`.

**No 10 MB copy.** Original buffer untouched. Undo = `DeleteCommand` removing 5 bytes at offset.

**Interviewer:** Line/column query — line 10,000?

**Candidate:** **Augmented piece list** or **line index** rebuilt every K edits:
- Each piece stores `lineCount` and `firstLineOffset` in prefix array.
- Binary search piece by line → O(log pieces).
- Within piece, scan newlines — O(line length) worst case; cache line starts per piece on first access.

**Interviewer:** DeleteCommand and selection delete — 3 graphemes highlighted.

**Candidate:**

```java
final class DeleteSelectionCommand implements Command {
    private final int startGrapheme;
    private final int countGraphemes;
    private final String deletedText;  // captured at execute for undo

    public void execute(Editor e) {
        int byteStart = e.toByteOffset(startGrapheme);
        deletedText = e.document().sliceBytes(byteStart, graphemeByteLen(countGraphemes));
        e.document().deleteBytes(byteStart, deletedText.length());
        e.setCursor(startGrapheme);
    }

    public void undo(Editor e) {
        e.document().insert(e.toByteOffset(startGrapheme), deletedText);
        e.setCursor(startGrapheme);
    }
}
```

**Macro:** paste 500 chars = one `InsertCommand` — one undo reverts all.

**Interviewer:** Redo stack memory — cap at 10K commands, 50 MB doc session.

**Candidate:** **Cap undo depth** at 10K commands; oldest dropped. **Coalesce** adjacent single-char inserts within 500ms into one `InsertCommand` (IDE behavior) — cuts stack 5× for typing bursts.

**Memory bound:** worst case 10K × avg 20 bytes inserted = **~200 KB** undo stack — trivial.

**Interviewer:** Thread safety — two threads editing same Document?

**Candidate:** **Out of scope for core** — single UI thread owns Editor. For collaborative: **either** OT/CRDT layer *above* piece table **or** document per branch. Piece table mutations are **not** thread-safe without external lock — Document is not shared.

**Interviewer:** Piece table vs rope (Xi editor) — brief compare.

**Candidate:**

| | Piece table | Rope (balanced tree of strings) |
|---|---|---|
| Structure | Linked list of spans | Tree with weight leaves |
| Index | Prefix on piece list | Tree weight for offset |
| Cache | Good for sequential edit | Good for random jump |
| Complexity | Simpler (VS Code uses piece tree variant) | More complex balance |

**VS Code uses piece tree** (red-black on pieces) for O(log n) offset lookup — I'd upgrade from linked list to **tree-backed piece table** if piece count explodes (>10K pieces from heavy editing).

**Interviewer:** UTF-16 vs UTF-8 internal storage?

**Candidate:** **UTF-8** for storage (compact ASCII code); **grapheme iteration** via BreakIterator on UTF-8 decoded string or `UTF8`-aware walker. Java `String` is UTF-16 internally — acceptable for interview; production Rust/C++ often UTF-8 native. **Surrogate pairs:** never split in piece boundaries mid-codepoint — split only on codepoint boundaries when dividing pieces.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **Piece table for large docs** — O(edit) not O(doc). *Trade-off:* piece list bookkeeping vs gap buffer simplicity.

2. **Command pattern undo** — O(edit) memory. *Trade-off:* command must be invertible; complex ops need CompoundCommand.

3. **Grapheme-cluster cursor** — correct Unicode UX. *Trade-off:* BreakIterator cost; dual offset mapping.

4. **Gap buffer <64KB** — fast path for tiny buffers.

5. **Add buffer append-only** — original immutable → safe sharing for undo snapshots of piece list state.

**One-liner:** Piece table avoids copying megabytes on every keystroke; Command captures edits for undo; grapheme clusters keep the cursor honest in emoji/ZWJ text.

**Interviewer:** Strong LLD. Thanks.

**Candidate:** Thank you — editors are piece lists + invertible commands wearing a UI.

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
