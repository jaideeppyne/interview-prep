import java.util.*;

/**
 * Class 22 — Text Editor, In-Memory KV DB, File System (runnable).
 *
 *   javac Main.java && java Main
 *
 * Demonstrates:
 *  1. Text editor with gap-buffer + undo/redo (Command pattern)
 *  2. In-memory KV store with TTL expiry (lazy + sampled sweep) + LRU eviction
 *  3. File system as a Composite tree with path resolution (incl. ..)
 */
public class Main {

    // =====================================================================
    // 1. TEXT EDITOR — gap buffer (two char regions around a movable gap)
    // =====================================================================
    static final class GapBuffer {
        char[] buf = new char[64];
        int gapStart, gapEnd;
        GapBuffer(){ gapEnd = buf.length; }
        int length(){ return buf.length - (gapEnd - gapStart); }
        void moveGap(int pos){
            int len = length();
            if (pos < 0 || pos > len) throw new IndexOutOfBoundsException();
            if (pos < gapStart) {
                int shift = gapStart - pos;
                System.arraycopy(buf, pos, buf, gapEnd - shift, shift);
                gapStart -= shift; gapEnd -= shift;
            } else if (pos > gapStart) {
                int shift = pos - gapStart;
                System.arraycopy(buf, gapEnd, buf, gapStart, shift);
                gapStart += shift; gapEnd += shift;
            }
        }
        void insert(int pos, String s){
            moveGap(pos);
            ensureCapacity(s.length());
            System.arraycopy(s.toCharArray(), 0, buf, gapStart, s.length());
            gapStart += s.length();
        }
        void delete(int pos, int n){
            moveGap(pos);
            gapEnd += n;
        }
        String content(){
            StringBuilder sb = new StringBuilder(length());
            sb.append(buf, 0, gapStart);
            sb.append(buf, gapEnd, buf.length - gapEnd);
            return sb.toString();
        }
        private void ensureCapacity(int need){
            int free = gapEnd - gapStart;
            if (free >= need) return;
            char[] bigger = new char[buf.length * 2 + need];
            System.arraycopy(buf, 0, bigger, 0, gapStart);
            int tail = buf.length - gapEnd;
            System.arraycopy(buf, gapEnd, bigger, bigger.length - tail, tail);
            gapEnd = bigger.length - tail;
            buf = bigger;
        }
    }

    static final class Editor {
        final GapBuffer buf = new GapBuffer();
        int cursor = 0;
        private final Deque<Command> undo = new ArrayDeque<>();
        private final Deque<Command> redo = new ArrayDeque<>();
        void run(Command c){ c.execute(this); undo.push(c); redo.clear(); }
        void undo(){ if(!undo.isEmpty()){ Command c = undo.pop(); c.undo(this); redo.push(c); } }
        void redo(){ if(!redo.isEmpty()){ Command c = redo.pop(); c.execute(this); undo.push(c); } }
        public String toString(){ return buf.content(); }
    }
    interface Command { void execute(Editor e); void undo(Editor e); }
    static final class Insert implements Command {
        private final String s; private int at;
        Insert(String s){ this.s = s; }
        public void execute(Editor e){ at = e.cursor; e.buf.insert(at, s); e.cursor = at + s.length(); }
        public void undo(Editor e){ e.buf.delete(at, s.length()); e.cursor = at; }
    }
    static final class DeleteLast implements Command {
        private final int n; private String removed; private int at;
        DeleteLast(int n){ this.n = n; }
        public void execute(Editor e){ at = Math.max(0, e.cursor - n); removed = e.buf.content().substring(at, e.cursor); e.buf.delete(at, n); e.cursor = at; }
        public void undo(Editor e){ e.buf.insert(at, removed); e.cursor = at + removed.length(); }
    }

    // =====================================================================
    // 2. IN-MEMORY KV STORE: TTL (lazy + sampled sweep) + LRU eviction
    // =====================================================================
    static final class KVStore {
        private static final int SAMPLE_BUDGET = 20;
        private static final class Entry { String val; long expireAt; Entry(String v, long e){ val=v; expireAt=e; } }
        private final int capacity;
        private final LinkedHashMap<String, Entry> map;
        KVStore(int capacity){
            this.capacity = capacity;
            this.map = new LinkedHashMap<>(16, 0.75f, true) {
                protected boolean removeEldestEntry(Map.Entry<String, Entry> e){
                    if (size() > KVStore.this.capacity) { System.out.println("    [evict LRU] " + e.getKey()); return true; }
                    return false;
                }
            };
        }
        void set(String k, String v, long now, long ttlMillis){ map.put(k, new Entry(v, ttlMillis <= 0 ? Long.MAX_VALUE : now + ttlMillis)); }
        String get(String k, long now){
            Entry e = map.get(k);
            if (e == null) return null;
            if (now >= e.expireAt) { map.remove(k); System.out.println("    [lazy expire] " + k); return null; }
            return e.val;
        }
        int activeExpireSweep(long now){
            if (map.isEmpty()) return 0;
            List<String> keys = new ArrayList<>(map.keySet());
            Random rnd = new Random();
            int checked = 0, purged = 0;
            Set<String> seen = new HashSet<>();
            while (checked < SAMPLE_BUDGET && seen.size() < keys.size()) {
                String k = keys.get(rnd.nextInt(keys.size()));
                if (!seen.add(k)) continue;
                checked++;
                Entry e = map.get(k);
                if (e != null && now >= e.expireAt) { map.remove(k); purged++; }
            }
            return purged;
        }
    }

    interface KvCommand { String name(); String exec(KVStore db, List<String> args); }
    static final class CommandRegistry {
        private final Map<String, KvCommand> cmds = new HashMap<>();
        void register(KvCommand c){ cmds.put(c.name().toUpperCase(), c); }
        String dispatch(List<String> tokens, KVStore db){
            if (tokens.isEmpty()) return "ERR empty";
            KvCommand c = cmds.get(tokens.get(0).toUpperCase());
            if (c == null) return "ERR unknown command '" + tokens.get(0) + "'";
            return c.exec(db, tokens.subList(1, tokens.size()));
        }
    }

    // =====================================================================
    // 3. FILE SYSTEM as a Composite tree + path resolution (., ..)
    // =====================================================================
    interface FsNode { String name(); int size(); }
    static final class FileNode implements FsNode {
        private final String name; private String content = "";
        FileNode(String n){ name = n; }
        void write(String c){ content = c; }
        public String name(){ return name; } public int size(){ return content.length(); }
    }
    static final class Directory implements FsNode {
        private final String name; private final Map<String, FsNode> children = new LinkedHashMap<>();
        Directory(String n){ name = n; }
        public String name(){ return name; }
        public int size(){ return children.values().stream().mapToInt(FsNode::size).sum(); }
        Directory mkdir(String n){ Directory d = new Directory(n); children.put(n, d); return d; }
        FileNode touch(String n){ FileNode f = new FileNode(n); children.put(n, f); return f; }
        FsNode resolve(String path){
            Deque<Directory> stack = new ArrayDeque<>();
            stack.push(this);
            for (String part : path.split("/")) {
                if (part.isEmpty() || part.equals(".")) continue;
                if (part.equals("..")) {
                    if (stack.size() > 1) stack.pop();
                    continue;
                }
                Directory cur = stack.peek();
                FsNode child = cur.children.get(part);
                if (child == null) return null;
                if (child instanceof Directory d) stack.push(d);
                else return child;
            }
            return stack.peek();
        }
        void print(String indent){
            System.out.println("    " + indent + name + "/");
            for (FsNode c : children.values())
                if (c instanceof Directory d) d.print(indent + "  ");
                else System.out.println("    " + indent + "  " + c.name() + " (" + c.size() + "b)");
        }
    }

    // =====================================================================
    public static void main(String[] args) {
        System.out.println("== 1. Text Editor (gap buffer + undo/redo) ==");
        Editor ed = new Editor();
        ed.run(new Insert("Hello"));
        ed.run(new Insert(", World"));
        System.out.println("    text: '" + ed + "'");
        ed.run(new DeleteLast(6));
        System.out.println("    after delete 6: '" + ed + "'");
        ed.undo();
        System.out.println("    after undo:     '" + ed + "'");
        ed.undo();
        System.out.println("    after undo:     '" + ed + "'");
        ed.redo();
        System.out.println("    after redo:     '" + ed + "'");

        System.out.println("== 2. In-Memory KV (TTL + LRU, capacity 3) ==");
        KVStore kv = new KVStore(3);
        long t = 1000;
        kv.set("a", "1", t, 0);
        kv.set("b", "2", t, 500);
        kv.set("c", "3", t, 0);
        System.out.println("    get(b)@t1000 = " + kv.get("b", 1000));
        System.out.println("    get(b)@t1600 = " + kv.get("b", 1600) + " (expired)");
        kv.set("d", "4", 1600, 0);
        kv.get("a", 1600);
        kv.set("e", "5", 1600, 0);
        System.out.println("    get(c) = " + kv.get("c", 1600) + " (evicted)");
        System.out.println("    get(a) = " + kv.get("a", 1600));
        int swept = kv.activeExpireSweep(1600);
        System.out.println("    sampled sweep purged " + swept + " keys (budget " + 20 + ")");

        System.out.println("== 2b. CommandRegistry stub ==");
        CommandRegistry reg = new CommandRegistry();
        reg.register(new KvCommand() {
            public String name(){ return "GET"; }
            public String exec(KVStore db, List<String> args){ return db.get(args.get(0), 1600); }
        });
        reg.register(new KvCommand() {
            public String name(){ return "SET"; }
            public String exec(KVStore db, List<String> args){ db.set(args.get(0), args.get(1), 1600, 0); return "OK"; }
        });
        System.out.println("    " + reg.dispatch(List.of("SET", "x", "42"), kv));
        System.out.println("    " + reg.dispatch(List.of("GET", "x"), kv));

        System.out.println("== 3. File System (Composite + path resolution) ==");
        Directory root = new Directory("");
        Directory home = root.mkdir("home");
        Directory user = home.mkdir("user");
        user.touch("notes.txt").write("hello fs");
        user.mkdir("projects").touch("Main.java").write("class Main {}");
        root.print("");
        FsNode n = root.resolve("/home/user/notes.txt");
        System.out.println("    resolve(/home/user/notes.txt) -> " + (n == null ? "NOT FOUND" : n.name() + " (" + n.size() + "b)"));
        System.out.println("    resolve(/home/user/../user/notes.txt) -> " + (root.resolve("/home/user/../user/notes.txt") == null ? "NOT FOUND" : "found"));
        System.out.println("    resolve(/home/user/missing)   -> " + (root.resolve("/home/user/missing") == null ? "NOT FOUND" : "found"));
        System.out.println("    total size under root = " + root.size() + "b");
    }
}