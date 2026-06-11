# GOLD STANDARD MOCK — Design an In-Memory Key-Value Store (Redis-lite)

> **Format:** Live LLD mock interview transcript. FAANG Principal/Staff (L6/L7).
> **Verdict target:** STRONG HIRE.
> **Scope:** In-memory KV store with TTL, eviction, multiple data types, thread-safety, transactions, and an extensible command model.
>
> **Problem variant:** This mock is for an **embedded multi-threaded library** called from many JVM threads. For a **networked Redis-like server**, default answer is single-threaded event loop + client-side sharding (see LECTURE §C).

---

**Interviewer:** Let's do a design exercise. I'd like you to design an in-memory key-value store — think Redis-lite. It should support TTL on keys, eviction when memory is constrained, and more than one data type. Take it wherever you want. Where do you start?

**Candidate:** Before I touch a class, I want to nail down scope, because "Redis-lite" can mean three very different interviews. Let me ask a handful of clarifying questions, group them, and then state my assumptions so we're aligned.

First, the **deployment model**: are we designing a single embedded library (one process, called via method invocation), or a networked server with a wire protocol and multiple clients? That changes whether I worry about a request loop and connection handling.

**Interviewer:** Single process. Assume an in-process library, but it must be safe under many concurrent application threads. No network protocol needed.

**Candidate:** Good — that focuses us on the data model, concurrency, expiry, and eviction, and lets me skip the RESP protocol and socket plumbing. Three more:

1. **Data types** — you said multiple. I'll assume the Redis core set: String, List, Hash, and Sorted Set. Each with type-appropriate commands (GET/SET, LPUSH/LRANGE, HSET/HGET, ZADD/ZRANGE). Is that the right ambition?
2. **TTL semantics** — per-key expiry via EXPIRE/TTL, absolute deadline internally. When a key expires, it's gone for both reads and the keyspace. Agreed?
3. **Eviction** — a configurable max-memory (or max-key) budget, and when we exceed it we evict per a policy (LRU, LFU, or random). Pluggable policy?

**Interviewer:** Yes to all three. Add: I care a lot about how you keep it correct under concurrency and how you keep it *extensible* — adding a command or a data type shouldn't require surgery on the core.

**Candidate:** That last sentence is the real grading rubric, so let me restate my design tenets up front:

- **Open/Closed for commands and data types.** A new command is a new class. A new eviction policy is a new class. The store core never changes.
- **Single source of truth for concurrency.** I'll commit to *one* concurrency model and defend it, rather than sprinkling locks ad hoc.
- **Expiry is a cross-cutting concern**, handled in one place (lazy on access + active background sweep), not duplicated in every command.

Here are my explicit **assumptions**:

| Assumption | Value |
|---|---|
| Process model | Single JVM, embedded library |
| Concurrency | Many app threads; must be linearizable per command |
| Data types | String, List, Hash, SortedSet |
| TTL | Per-key absolute deadline; millisecond resolution |
| Eviction | Pluggable; default LRU; triggered by max-entries budget |
| Persistence | Out of scope initially; I'll show a clean seam for it |
| Clustering/sharding | Out of scope; single shard logical store |

Let me sketch entities, then the class diagram, then code.

---

**Interviewer:** Go ahead — entities and responsibilities first.

**Candidate:** Here are the core entities and the single responsibility each owns:

- **`KvStore`** — the facade. Routes a `Command` to execution, owns the keyspace map, applies cross-cutting concerns (expiry check, eviction trigger, access tracking). It does *not* know what any command means.
- **`ValueEntry`** — the storage cell for one key: holds a typed `RedisObject`, an optional expiry deadline, and bookkeeping (last-access time, access count) for eviction.
- **`RedisObject`** — the type model. A sealed hierarchy: `RedisString`, `RedisList`, `RedisHash`, `RedisSortedSet`. Carries its `DataType` tag so commands can type-check.
- **`Command`** — the operation abstraction (Command pattern). One class per operation. Declares the key(s) it touches and executes against a `KvStore` context, returning a `Result`.
- **`ExpiryManager`** — owns TTL: lazy expiry on access plus an active background sweep.
- **`EvictionPolicy`** (Strategy) — picks a victim key when over budget. `LruEvictionPolicy`, `LfuEvictionPolicy`, `RandomEvictionPolicy`.
- **`KeyLockManager`** — provides per-key striped locks for the concurrency model.
- **`Transaction` / `MultiExecContext`** — queues commands and executes them atomically.

The key insight: **`Command` is the extension axis for behavior, `RedisObject` is the extension axis for state, `EvictionPolicy` is the extension axis for memory management.** Each is open for extension, and `KvStore` stays closed.

---

**Interviewer:** Show me the class diagram.

**Candidate:**

```
                         +-----------------------------+
                         |          KvStore            |
                         |-----------------------------|
                         | - map: Map<String,ValueEntry>|
                         | - expiry: ExpiryManager      |
                         | - eviction: EvictionPolicy   |
                         | - locks: KeyLockManager      |
                         | - maxEntries: int            |
                         |-----------------------------|
                         | + execute(Command): Result   |
                         | + get(key): RedisObject      |  <-- context API used by Commands
                         | + put(key, obj, ttl)         |
                         | + delete(key): boolean       |
                         | + touchAccess(key)           |
                         +-------------+---------------+
                                       |
        +------------------+-----------+-----------+------------------+
        |                  |                       |                  |
        v                  v                       v                  v
+---------------+  +----------------+    +------------------+  +----------------+
| ExpiryManager |  | KeyLockManager |    |  EvictionPolicy  |  |   ValueEntry   |
|---------------|  |----------------|    |   <<interface>>  |  |----------------|
| +isExpired()  |  | +lockFor(key)  |    |------------------|  | - object       |
| +activeSweep()|  +----------------+    | +recordAccess()  |  | - expireAtMs   |
+---------------+                        | +recordInsert()  |  | - lastAccessMs |
                                         | +evictCandidate()|  | - accessCount  |
                                         +--------+---------+  +-------+--------+
                                                  |                    |
                            +---------------------+----+               | holds
                            |          |               |               v
                            v          v               v        +--------------+
                     +----------+ +----------+   +------------+  | RedisObject  |
                     |   Lru    | |   Lfu    |   |   Random   |  | <<abstract>> |
                     |  Policy  | |  Policy  |   |   Policy   |  |--------------|
                     +----------+ +----------+   +------------+  | +type():Type |
                                                                 +------+-------+
                                                                        |
                  +----------------+----------------+--------------------+
                  v                v                v                    v
          +-------------+  +-----------+   +-----------+        +----------------+
          | RedisString |  | RedisList |   | RedisHash |        | RedisSortedSet |
          +-------------+  +-----------+   +-----------+        +----------------+

         Command (Command pattern) — orthogonal extension axis:

          +-----------------------+
          |   Command <<iface>>   |
          |-----------------------|
          | +keys(): List<String> |
          | +execute(KvStore):Res |
          | +isWrite(): boolean   |
          +-----------+-----------+
                      |
   +----------+-------+--------+-----------+-----------+------------+
   v          v                v           v           v            v
+------+  +------+         +--------+  +--------+  +--------+  +-----------+
| Get  |  | Set  |   ...   | Expire |  | LPush  |  | HSet   |  | ZAdd ...  |
+------+  +------+         +--------+  +--------+  +--------+  +-----------+
```

The diagram makes the OCP story visual: adding `ZAdd` adds a leaf under `Command`; adding `RedisStream` adds a leaf under `RedisObject`; adding `LfuPolicy` adds a leaf under `EvictionPolicy`. The boxes in the top half never change.

---

**Interviewer:** Let's see code. Start with the type model and the store core.

**Candidate:** The type model first — a sealed hierarchy with a `DataType` tag, so commands can fail fast on a type mismatch (Redis returns `WRONGTYPE`).

```java
public enum DataType { STRING, LIST, HASH, SORTED_SET }

public abstract class RedisObject {
    public abstract DataType type();
}

public final class RedisString extends RedisObject {
    private volatile String value;
    public RedisString(String v) { this.value = v; }
    public String get() { return value; }
    public void set(String v) { this.value = v; }
    @Override public DataType type() { return DataType.STRING; }
}

public final class RedisList extends RedisObject {
    private final Deque<String> deque = new ArrayDeque<>();
    public void lpush(String v) { deque.addFirst(v); }
    public void rpush(String v) { deque.addLast(v); }
    public String lpop() { return deque.pollFirst(); }
    public List<String> range(int start, int stop) { /* index math */ return List.copyOf(deque); }
    @Override public DataType type() { return DataType.LIST; }
}

public final class RedisHash extends RedisObject {
    private final Map<String,String> fields = new HashMap<>();
    public void put(String f, String v) { fields.put(f, v); }
    public String get(String f) { return fields.get(f); }
    @Override public DataType type() { return DataType.HASH; }
}

public final class RedisSortedSet extends RedisObject {
    // member -> score, plus a score-ordered index for ZRANGE
    private final Map<String,Double> scores = new HashMap<>();
    private final NavigableSet<Member> ordered =
        new TreeSet<>(Comparator.comparingDouble((Member m) -> m.score)
                                .thenComparing(m -> m.member));
    public void add(String member, double score) {
        Double old = scores.put(member, score);
        if (old != null) ordered.remove(new Member(member, old));
        ordered.add(new Member(member, score));
    }
    public List<String> range(int start, int stop) { /* index walk */ return List.of(); }
    @Override public DataType type() { return DataType.SORTED_SET; }
    record Member(String member, double score) {}
}
```

Note: the *internal* concurrency of these objects doesn't need to be thread-safe on its own — I'll guarantee single-writer access through the store's locking, which I'll defend in a moment. That keeps the data structures simple and fast.

Now `ValueEntry` and the store:

```java
public final class ValueEntry {
    final RedisObject object;
    volatile long expireAtMs;     // 0 == no expiry
    volatile long lastAccessMs;   // for LRU
    volatile int  accessCount;    // for LFU

    ValueEntry(RedisObject object, long expireAtMs) {
        this.object = object;
        this.expireAtMs = expireAtMs;
        this.lastAccessMs = System.currentTimeMillis();
    }
    boolean hasExpiry() { return expireAtMs != 0; }
}
```

```java
public final class KvStore {
    private final ConcurrentHashMap<String, ValueEntry> map = new ConcurrentHashMap<>();
    private final ExpiryManager expiry;
    private final EvictionPolicy eviction;
    private final KeyLockManager locks = new KeyLockManager(256);
    private final int maxEntries;

    public KvStore(EvictionPolicy eviction, int maxEntries) {
        this.eviction = eviction;
        this.maxEntries = maxEntries;
        this.expiry = new ExpiryManager(this);
        this.expiry.startActiveSweep();
    }

    /** Single public entry point. All operations go through a Command. */
    public Result execute(Command cmd) {
        // Lock all keys the command touches, in a stable order to avoid deadlock.
        List<String> keys = cmd.keys().stream().sorted().distinct().toList();
        List<Lock> held = new ArrayList<>(keys.size());
        try {
            for (String k : keys) { Lock l = locks.lockFor(k); l.lock(); held.add(l); }
            return cmd.execute(this);
        } finally {
            for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
        }
    }

    // ----- Context API the Commands call. Assumes caller holds the key lock. -----

    public RedisObject get(String key) {
        ValueEntry e = map.get(key);
        if (e == null) return null;
        if (expiry.isExpired(e)) { map.remove(key, e); return null; }   // lazy expiry
        e.lastAccessMs = System.currentTimeMillis();
        e.accessCount++;
        eviction.recordAccess(key);
        return e.object;
    }

    public void put(String key, RedisObject obj, long ttlMs) {
        long deadline = (ttlMs > 0) ? System.currentTimeMillis() + ttlMs : 0;
        map.put(key, new ValueEntry(obj, deadline));
        eviction.recordInsert(key);
        enforceBudget();
    }

    public boolean delete(String key) {
        eviction.recordRemove(key);
        return map.remove(key) != null;
    }

    public boolean setExpiry(String key, long ttlMs) {
        ValueEntry e = map.get(key);
        if (e == null || expiry.isExpired(e)) return false;
        e.expireAtMs = System.currentTimeMillis() + ttlMs;
        return true;
    }

    private void enforceBudget() {
        while (map.size() > maxEntries) {
            String victim = eviction.evictCandidate();
            if (victim == null) break;
            map.remove(victim);
            eviction.recordRemove(victim);
        }
    }

    Map<String, ValueEntry> rawMap() { return map; }   // package-private, for ExpiryManager
}
```

The store's public surface is two things: `execute(Command)` for the outside world, and a small **context API** (`get/put/delete/setExpiry`) that commands use. Crucially, `KvStore` contains *zero* command-specific logic.

---

**Interviewer:** Show me the Command side and how, say, GET and SET and ZADD plug in.

**Candidate:**

```java
public interface Command {
    List<String> keys();                 // for locking + future sharding
    Result execute(KvStore store);
    default boolean isWrite() { return true; }
}

public final class Result {
    public final Object value;
    public final boolean ok;
    private Result(Object v, boolean ok) { this.value = v; this.ok = ok; }
    public static Result of(Object v) { return new Result(v, true); }
    public static Result error(String msg) { return new Result(msg, false); }
}
```

```java
public final class GetCommand implements Command {
    private final String key;
    public GetCommand(String key) { this.key = key; }
    @Override public List<String> keys() { return List.of(key); }
    @Override public boolean isWrite() { return false; }
    @Override public Result execute(KvStore store) {
        RedisObject o = store.get(key);
        if (o == null) return Result.of(null);
        if (o.type() != DataType.STRING) return Result.error("WRONGTYPE");
        return Result.of(((RedisString) o).get());
    }
}

public final class SetCommand implements Command {
    private final String key; private final String value; private final long ttlMs;
    public SetCommand(String key, String value, long ttlMs) {
        this.key = key; this.value = value; this.ttlMs = ttlMs;
    }
    @Override public List<String> keys() { return List.of(key); }
    @Override public Result execute(KvStore store) {
        store.put(key, new RedisString(value), ttlMs);
        return Result.of("OK");
    }
}

public final class ZAddCommand implements Command {
    private final String key; private final String member; private final double score;
    public ZAddCommand(String key, String member, double score) {
        this.key = key; this.member = member; this.score = score;
    }
    @Override public List<String> keys() { return List.of(key); }
    @Override public Result execute(KvStore store) {
        RedisObject o = store.get(key);
        if (o == null) { o = new RedisSortedSet(); store.put(key, o, 0); }
        else if (o.type() != DataType.SORTED_SET) return Result.error("WRONGTYPE");
        ((RedisSortedSet) o).add(member, score);
        return Result.of(1L);
    }
}
```

This is the OCP payoff. **`ZAddCommand` is a brand new class. I did not edit `KvStore`, `GetCommand`, or any existing type.** To register commands for a parser later, I'd use a `Map<String, CommandFactory>` so even the dispatch table is open for extension.

---

**Interviewer:** Deep dive one — TTL. How do expired keys actually get reclaimed? Walk me through lazy versus active and why you need both.

**Candidate:** Great, this is the classic Redis design and I'll defend the same choice.

**Lazy expiry** happens on the read path — you saw it in `KvStore.get`: every access checks `isExpired` and removes the entry if the deadline passed. It's free for hot keys and guarantees *correctness*: an expired key is never returned, regardless of the sweeper.

But lazy alone has a memory leak: a key that's set with a TTL and then *never accessed again* sits in the map forever, consuming memory and skewing eviction. So we also need **active expiry** — a background task that samples and reclaims.

I copy Redis's randomized-sampling sweep rather than scanning the whole keyspace (which would be O(N) and stall everything):

```java
public final class ExpiryManager {
    private final KvStore store;
    private final ScheduledExecutorService scheduler =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "expiry-sweeper"); t.setDaemon(true); return t;
        });
    private static final int SAMPLE_SIZE = 20;
    private static final double CONTINUE_THRESHOLD = 0.25;

    public ExpiryManager(KvStore store) { this.store = store; }

    public boolean isExpired(ValueEntry e) {
        return e.hasExpiry() && e.expireAtMs <= System.currentTimeMillis();
    }

    public void startActiveSweep() {
        scheduler.scheduleAtFixedRate(this::sweepCycle, 100, 100, TimeUnit.MILLISECONDS);
    }

    private void sweepCycle() {
        // Repeat sampling while the expired ratio stays high (adaptive, like Redis).
        boolean keepGoing = true;
        while (keepGoing) {
            List<String> sample = sampleKeysWithTtl(SAMPLE_SIZE);
            if (sample.isEmpty()) return;
            int expiredCount = 0;
            for (String key : sample) {
                ValueEntry e = store.rawMap().get(key);
                if (e != null && isExpired(e)) {
                    store.rawMap().remove(key, e);   // CAS-style remove; safe w/o key lock
                    expiredCount++;
                }
            }
            keepGoing = (double) expiredCount / sample.size() > CONTINUE_THRESHOLD;
        }
    }

    private List<String> sampleKeysWithTtl(int n) { /* random sample of keys with expiry set */
        return List.of();
    }
}
```

The adaptive loop is the elegant part: if 25%+ of a sample was expired, the keyspace is "dirty," so we keep sweeping; otherwise we stop and yield until the next tick. This bounds CPU while keeping stale memory low. Note the sweeper uses `map.remove(key, e)` — a compare-and-remove — so it doesn't need the per-key lock and can't accidentally delete a key that was just rewritten.

**Interviewer:** Pushback — why not just put everything in a min-heap keyed by expiry deadline and pop expired entries? That's exact, not probabilistic.

**Candidate:** I considered it and rejected it for three reasons. First, **write amplification**: every `EXPIRE`/`SET-with-TTL` and every `PERSIST` would have to update the heap — an O(log N) heap mutation on the hot write path, plus you need a decrease/remove-key heap, which Java's `PriorityQueue` doesn't support cheaply, so you end up with lazy-deletion tombstones anyway. Second, **memory**: a parallel heap roughly doubles the per-TTL-key overhead. Third, **contention**: the heap is a single hot structure that every TTL write contends on, which fights the per-key locking I want for throughput.

The randomized sampler trades exactness for O(1) amortized cost and near-zero write-path overhead, and lazy expiry already guarantees we never *serve* a stale key — so the only thing active expiry buys is timely *memory* reclamation, where "probably within a few sweep cycles" is completely acceptable. That's the same tradeoff Redis ships, and it scales to tens of millions of keys. If a workload genuinely needed exact eviction-at-deadline (say, a scheduler), I'd add a `TimerWheelExpiryManager` as a new strategy behind the same interface — without changing the store.

---

**Interviewer:** Deep dive two — make GET/SET correct *and* fast under high concurrency. You mentioned per-key locks. Defend that against the alternative of a single-threaded event loop like real Redis.

**Candidate:** This is the central architectural fork, so let me lay out both and justify my pick for *this* problem.

**Option A — single-threaded event loop (real Redis).** One thread owns all data; commands queue and execute serially. Pros: zero locking, trivially linearizable, no deadlocks, simplest possible reasoning. Cons: a single core ceiling, and one slow command (e.g., a big `ZRANGE`) head-of-line-blocks everything.

**Option B — striped per-key locking (my choice here).** A fixed array of locks; a key hashes to a stripe. Commands lock only the stripe(s) for the keys they touch. Pros: scales across cores; independent keys proceed in parallel. Cons: must acquire multi-key locks in a canonical order to avoid deadlock, and you reason about memory visibility.

I chose **B** because the prompt specified an *embedded library called from many application threads in one JVM*. In that setting a single-thread loop wastes the host's cores and forces every caller through a hand-off queue, adding latency. Striped locking lets independent keys — the overwhelming common case — run fully parallel.

```java
public final class KeyLockManager {
    private final ReentrantLock[] stripes;
    public KeyLockManager(int stripeCount) {
        // power of two for cheap masking
        int size = Integer.highestOneBit(stripeCount - 1) << 1;
        stripes = new ReentrantLock[size];
        for (int i = 0; i < size; i++) stripes[i] = new ReentrantLock();
    }
    public Lock lockFor(String key) {
        int h = key.hashCode();
        h ^= (h >>> 16);                       // spread bits
        return stripes[h & (stripes.length - 1)];
    }
}
```

Two correctness details I'm deliberate about:

1. **Deadlock avoidance.** In `KvStore.execute` I sort the command's keys before locking, so any two commands touching keys {A,B} acquire stripes in the same global order. This is what makes multi-key commands like `MSET` or a future `ZADD`-into-multiple safe.
2. **Visibility.** The backing map is a `ConcurrentHashMap`, and `ValueEntry`'s mutable fields are `volatile`, so even the lock-free sweeper sees a consistent view. The locks give me *atomicity across a read-modify-write* (e.g., `ZAddCommand` does get-then-mutate); the concurrent map gives me *safe publication*.

**Interviewer:** With striped locks, two different keys that hash to the same stripe block each other unnecessarily — false contention. Isn't that a real throughput bug?

**Candidate:** It's a real effect, and it's a *tunable* one rather than a *correctness* one — which is exactly why I like the design. False sharing of a stripe only costs throughput, never correctness. I size the stripe array well above the expected concurrency (256 here, often `8–16× core count`); with a good hash spread the collision probability per concurrent op is low. If profiling shows hot-stripe contention, I have three escalations, none of which touch the data model: increase stripe count, switch to a `StampedLock` for optimistic reads on the GET-heavy path, or go fully lock-free for reads using the `ConcurrentHashMap` directly and reserve locks for writers. Compare that to the single-thread loop, where the *only* knob is "buy a faster core." I'd rather own a design whose contention I can dial down than one whose ceiling is fixed.

And to be explicit about when I'd flip to Option A: if this were a *networked* server where I also wanted to eliminate all locking bugs and the workload was latency-uniform, the single-thread-plus-IO-multiplexing model is genuinely simpler and I'd ship it — possibly with Redis-style "one loop per shard" to use multiple cores. The right answer is workload-dependent, and I've stated mine for the embedded-library constraint we agreed on.

---

**Interviewer:** Deep dive three — eviction. Show me the Strategy and how LRU and LFU differ, and make sure adding a new policy doesn't touch the store.

**Candidate:** Eviction is a pure Strategy. The store calls three hooks — on access, on insert, on remove — and asks for a victim when over budget. The policy owns its own bookkeeping so the store never grows policy-specific fields.

```java
public interface EvictionPolicy {
    void recordAccess(String key);
    void recordInsert(String key);
    void recordRemove(String key);
    String evictCandidate();        // null if nothing to evict
}
```

**LRU** via an access-ordered structure. A `LinkedHashMap` in access order gives O(1) victim selection (the eldest):

```java
public final class LruEvictionPolicy implements EvictionPolicy {
    // access-ordered; we only use the key ordering, value is a placeholder
    private final LinkedHashMap<String, Boolean> order =
        new LinkedHashMap<>(16, 0.75f, /*accessOrder=*/ true);

    @Override public synchronized void recordAccess(String key) { order.get(key); }
    @Override public synchronized void recordInsert(String key) { order.put(key, Boolean.TRUE); }
    @Override public synchronized void recordRemove(String key) { order.remove(key); }
    @Override public synchronized String evictCandidate() {
        Iterator<String> it = order.keySet().iterator();
        return it.hasNext() ? it.next() : null;   // eldest = least recently used
    }
}
```

**LFU** tracks frequency and evicts the least-frequently-used, with a min-frequency pointer for O(1) victim lookup (the classic LFU bucket design):

```java
public final class LfuEvictionPolicy implements EvictionPolicy {
    private final Map<String, Integer> freq = new HashMap<>();
    private final TreeMap<Integer, LinkedHashSet<String>> buckets = new TreeMap<>();

    @Override public synchronized void recordAccess(String key) { bump(key); }
    @Override public synchronized void recordInsert(String key) {
        freq.put(key, 1);
        buckets.computeIfAbsent(1, k -> new LinkedHashSet<>()).add(key);
    }
    @Override public synchronized void recordRemove(String key) {
        Integer f = freq.remove(key);
        if (f != null) removeFromBucket(f, key);
    }
    @Override public synchronized String evictCandidate() {
        if (buckets.isEmpty()) return null;
        var lowest = buckets.firstEntry();                 // least-frequent bucket
        return lowest.getValue().iterator().next();        // oldest within it (tie-break LRU)
    }
    private void bump(String key) {
        Integer f = freq.get(key); if (f == null) return;
        removeFromBucket(f, key);
        freq.put(key, f + 1);
        buckets.computeIfAbsent(f + 1, k -> new LinkedHashSet<>()).add(key);
    }
    private void removeFromBucket(int f, String key) {
        var set = buckets.get(f);
        if (set != null) { set.remove(key); if (set.isEmpty()) buckets.remove(f); }
    }
}
```

`LfuEvictionPolicy` and `RandomEvictionPolicy` are **new classes**; `KvStore.enforceBudget()` never changed — it only knows the interface. That's OCP holding for the third extension axis.

One honest caveat I'll flag proactively: my eviction policies use their own `synchronized` because their structures are touched both under per-key locks and by the budget enforcer. The cleanest production move is to make eviction recording *sampled and asynchronous* (Redis uses approximate LRU with a 24-bit per-object clock rather than an exact linked list) so the hot path doesn't pay this synchronization. I'd model that as an `ApproxLruEvictionPolicy` that reads `ValueEntry.lastAccessMs` and samples — again, a new class, not a rewrite.

---

**Interviewer:** Now transactions. Sketch MULTI/EXEC atomicity. How does it compose with your locking?

**Candidate:** A transaction queues commands and then executes them as one atomic, isolated unit. With my locking model I get a clean implementation: collect the union of all keys across the queued commands, lock that set in canonical order *once*, run them all, unlock. No other thread can interleave on those keys.

```java
public final class Transaction {
    private final List<Command> queue = new ArrayList<>();
    public Transaction queue(Command c) { this.queue.add(c); return this; }

    public List<Result> exec(KvStore store) {
        // Union of all touched keys, sorted & deduped -> deadlock-free lock order.
        List<String> keys = queue.stream()
            .flatMap(c -> c.keys().stream()).sorted().distinct().toList();
        List<Lock> held = new ArrayList<>();
        try {
            for (String k : keys) { Lock l = store.lockFor(k); l.lock(); held.add(l); }
            List<Result> out = new ArrayList<>(queue.size());
            for (Command c : queue) out.add(c.execute(store));   // execute in-context, no re-lock
            return out;
        } finally {
            for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
        }
    }
}
```

I'll note the semantic boundary honestly: Redis transactions are **atomic and isolated but not rolling-back** — if command 3 fails with WRONGTYPE, commands 1, 2, 4 still apply, because Redis doesn't roll back. My sketch matches that. If the requirement were *true* all-or-nothing with rollback, I'd add an **undo-log / WAL** layer: each `execute` records an inverse operation, and on any failure I replay the inverses in reverse. That's a `TransactionalKvStore` decorator wrapping the store — another new class, core untouched. I'd surface that as a question to the interviewer rather than silently assume rollback, because the two semantics are genuinely different products.

**Interviewer:** Pushback — locking the whole key union for the duration of EXEC could hold a lot of locks and hurt concurrency for big transactions.

**Candidate:** Correct, and that's the inherent tax of serializable isolation — you can't get atomic-across-N-keys without somehow excluding conflicting writers on those N keys. The mitigations: transactions in practice touch a small key set, so the union is small; I lock in canonical order so I never deadlock regardless of size; and I hold locks only for the *execution* window, not while the client is queuing commands (queuing is lock-free; only `exec` locks). If someone needs large-scope, low-contention transactions, that's a different consistency model — optimistic concurrency with `WATCH`/version-check-and-retry, which Redis also offers. I'd implement `WATCH` by snapshotting a per-key version stamp at watch time and aborting EXEC if any watched key's version changed — optimistic, lock-free on the read path, and again additive. So the answer is: pessimistic locking for the default small-transaction case, optimistic `WATCH` as an opt-in for the large-scope case.

---

**Interviewer:** Last one — how would you add persistence without disturbing this design?

**Candidate:** Two industry-standard flavors, and my design already has the seam for both because **every mutation flows through `Command` objects and the `execute` entry point** — that's my interception point.

1. **AOF (append-only file / write-ahead log).** Wrap the store: every `isWrite()` command gets serialized to an append-only log *before* (or just after, configurably) it's applied. On restart, replay the log to rebuild state. This is a `PersistentKvStore` decorator implementing the same `execute(Command)` surface:

```java
public final class AofKvStore {
    private final KvStore delegate;
    private final AppendLog log;
    public Result execute(Command cmd) {
        if (cmd.isWrite()) log.append(cmd);   // durable record of intent
        return delegate.execute(cmd);
    }
}
```

Because commands are first-class, serializable objects, the WAL is almost free — I log the command, not a diff of internal state. Replay is just `for (cmd : log) delegate.execute(cmd)`.

2. **Snapshotting (RDB-style).** Periodically fork a consistent point-in-time copy of the keyspace and write it compactly. With my per-key locks I can do copy-on-write snapshotting or a brief global quiesce; the cleaner path is to serialize `RedisObject`s, each of which I'd give a `serialize()/deserialize()` — again extending the type hierarchy, not the store.

The two compose exactly like Redis: periodic RDB snapshot as a baseline plus AOF for the delta since the last snapshot, bounding both replay time and log size. The decisive design property is that I never have to teach `KvStore` about disks — persistence is a decorator over the command stream and a serialization concern on the type hierarchy. Open for extension, closed for modification, one more time.

---

**Interviewer:** Good. Give me a 60-second recap.

**Candidate:** I designed an embedded in-memory KV store around three orthogonal extension axes, each a clean abstraction so the core never changes:

- **Behavior → the `Command` pattern.** Every operation is a self-describing object that declares the keys it touches and executes against a small store context API. New commands and new data types are new classes; `KvStore` stays closed.
- **State → a sealed `RedisObject` type hierarchy** (String/List/Hash/SortedSet) with a `DataType` tag for fast WRONGTYPE checks.
- **Memory → an `EvictionPolicy` Strategy** with LRU and LFU implementations and O(1) victim selection, plus a path to Redis-style approximate LRU.

For **TTL**, I combined lazy expiry on the read path — which guarantees we never serve a stale key — with an adaptive, randomized active sweeper for timely memory reclamation, and I defended that over an exact min-heap on write-amplification and contention grounds.

For **concurrency**, I committed to striped per-key locking with canonical lock ordering for deadlock-freedom, sized to dial down false contention, and I was explicit about when I'd instead choose a single-thread event loop.

**Transactions** reuse the locking model — lock the key union once, execute atomically — matching Redis's no-rollback semantics with a clear upgrade path to WAL-backed rollback or optimistic `WATCH`.

And **persistence** drops in as a decorator over the command stream (AOF) plus serialization on the type hierarchy (RDB) — no surgery on the core. The whole design is one rule applied consistently: stable core, extension at the edges.

**Interviewer:** That's a strong design. Thanks.

**Candidate:** Thank you — happy to drill into the approximate-LRU clock, the `WATCH` version-stamp mechanics, or sharding for a multi-core networked variant if useful.

---

### Appendix — Why this is a STRONG HIRE

| Signal | Where demonstrated |
|---|---|
| Scopes before designing | Opening clarifying questions + assumptions table |
| Names the real rubric | "Adding a command/type shouldn't require core surgery" → OCP tenets |
| Clean abstractions | Three orthogonal extension axes, each an interface |
| Depth on tradeoffs | Lazy vs active expiry; heap rejection; striped locks vs event loop |
| Defends under pushback | False contention, heap exactness, large-transaction locking |
| Production realism | Adaptive sweep, approximate LRU, AOF+RDB, WATCH/OCC |
| Extensions are additive | ZAdd, LfuPolicy, AofKvStore, TimerWheelExpiry — all new classes |
| Honest about boundaries | No-rollback transaction semantics surfaced explicitly |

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
