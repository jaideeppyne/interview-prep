import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Class 17 — Rate Limiter, LRU Cache, Logger, Pub/Sub (all runnable).
 *
 *   javac Main.java && java Main
 */
public class Main {

    // =====================================================================
    // A. LRU Cache: HashMap + doubly-linked list, O(1) get/put, thread-safe.
    // =====================================================================
    static final class LRUCache<K, V> {
        private final class Node { K key; V val; Node prev, next; Node(K k, V v){ key=k; val=v; } }
        private final int capacity;
        private final Map<K, Node> map = new HashMap<>();
        private final Node head = new Node(null, null), tail = new Node(null, null);
        LRUCache(int cap){ capacity = cap; head.next = tail; tail.prev = head; }

        synchronized V get(K key){
            Node n = map.get(key);
            if (n == null) return null;
            moveToHead(n);
            return n.val;
        }
        synchronized void put(K key, V val){
            Node n = map.get(key);
            if (n != null){ n.val = val; moveToHead(n); return; }
            n = new Node(key, val); map.put(key, n); addFirst(n);
            if (map.size() > capacity){ Node lru = tail.prev; remove(lru); map.remove(lru.key); }
        }
        synchronized Set<K> keysMRUtoLRU(){ Set<K> s = new LinkedHashSet<>(); for (Node n = head.next; n != tail; n = n.next) s.add(n.key); return s; }
        private void addFirst(Node n){ n.prev = head; n.next = head.next; head.next.prev = n; head.next = n; }
        private void remove(Node n){ n.prev.next = n.next; n.next.prev = n.prev; }
        private void moveToHead(Node n){ remove(n); addFirst(n); }
    }

    // =====================================================================
    // B. Token-bucket rate limiter, atomic per-key refill-check-consume.
    // =====================================================================
    static final class TokenBucketRateLimiter {
        private final double capacity, refillPerMilli;
        private final Map<String, double[]> buckets = new ConcurrentHashMap<>();
        TokenBucketRateLimiter(double capacity, double refillPerSecond){
            this.capacity = capacity; this.refillPerMilli = refillPerSecond / 1000.0;
        }
        boolean allow(String key, long nowMillis){
            double[] b = buckets.computeIfAbsent(key, k -> new double[]{capacity, nowMillis});
            synchronized (b) {
                double elapsed = nowMillis - b[1];
                b[0] = Math.min(capacity, b[0] + elapsed * refillPerMilli);
                b[1] = nowMillis;
                if (b[0] >= 1.0) { b[0] -= 1.0; return true; }
                return false;
            }
        }
    }

    static void rateLimiterStressTest() throws InterruptedException {
        TokenBucketRateLimiter rl = new TokenBucketRateLimiter(3, 0); // no refill during burst
        long t = 0;
        AtomicInteger allowed = new AtomicInteger();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        Thread[] ts = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            ts[i] = new Thread(() -> {
                try {
                    start.await();
                    if (rl.allow("stressKey", t)) allowed.incrementAndGet();
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            ts[i].start();
        }
        start.countDown();
        for (Thread th : ts) th.join();
        System.out.println("    8 threads, capacity 3 -> allowed = " + allowed.get() + " (expected 3)");
    }

    // =====================================================================
    // C. Logging: sync Logger + AsyncLogger (queue + drainer thread).
    // =====================================================================
    enum Level { DEBUG, INFO, WARN, ERROR }
    interface Appender { void append(Level lvl, String msg); }
    static final class ConsoleAppender implements Appender {
        public void append(Level lvl, String msg){ System.out.println("    [" + lvl + "] " + msg); }
    }
    static final class CollectingAppender implements Appender {
        final List<String> lines = new ArrayList<>();
        public void append(Level lvl, String msg){ lines.add(lvl + ":" + msg); }
    }
    static final class Logger {
        private final Level threshold; private final List<Appender> appenders = new ArrayList<>();
        Logger(Level threshold){ this.threshold = threshold; }
        Logger add(Appender a){ appenders.add(a); return this; }
        void log(Level lvl, String msg){ if (lvl.ordinal() >= threshold.ordinal()) for (Appender a : appenders) a.append(lvl, msg); }
        void debug(String m){ log(Level.DEBUG, m); }  void info(String m){ log(Level.INFO, m); }
        void warn(String m){ log(Level.WARN, m); }    void error(String m){ log(Level.ERROR, m); }
    }

    static final class AsyncLogger {
        private final Level threshold;
        private final List<Appender> appenders = new ArrayList<>();
        private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(64);
        private final Thread drainer;
        private volatile boolean running = true;

        AsyncLogger(Level threshold){
            this.threshold = threshold;
            drainer = new Thread(() -> {
                while (running || !queue.isEmpty()) {
                    try {
                        String evt = queue.poll(50, TimeUnit.MILLISECONDS);
                        if (evt == null) continue;
                        int sep = evt.indexOf('|');
                        Level lvl = Level.valueOf(evt.substring(0, sep));
                        String msg = evt.substring(sep + 1);
                        for (Appender a : appenders) a.append(lvl, msg);
                    } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
            }, "log-drainer");
            drainer.setDaemon(true);
            drainer.start();
        }
        AsyncLogger add(Appender a){ appenders.add(a); return this; }
        void log(Level lvl, String msg){
            if (lvl.ordinal() < threshold.ordinal()) return;
            queue.offer(lvl + "|" + msg); // hot path: enqueue only
        }
        void info(String m){ log(Level.INFO, m); }
        void shutdown(){
            running = false;
            try { drainer.join(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    // =====================================================================
    // D. Pub/Sub: async per-subscriber queues + worker threads.
    // =====================================================================
    interface Subscriber { void onMessage(String topic, String msg); }
    static final class Subscription {
        final Subscriber sub;
        final BlockingQueue<String> queue = new ArrayBlockingQueue<>(16);
        final Thread worker;
        Subscription(Subscriber sub){
            this.sub = sub;
            worker = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        String item = queue.take();
                        int sep = item.indexOf('|');
                        sub.onMessage(item.substring(0, sep), item.substring(sep + 1));
                    } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    catch (RuntimeException e) { System.out.println("    (subscriber error isolated: " + e.getMessage() + ")"); }
                }
            });
            worker.setDaemon(true);
            worker.start();
        }
        void offer(String topic, String msg){ queue.offer(topic + "|" + msg); }
        void shutdown(){ worker.interrupt(); }
    }
    static final class Broker {
        private final Map<String, List<Subscription>> topics = new ConcurrentHashMap<>();
        void subscribe(String topic, Subscriber s){
            topics.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).add(new Subscription(s));
        }
        void publish(String topic, String msg){
            for (Subscription sub : topics.getOrDefault(topic, List.of())) sub.offer(topic, msg);
        }
    }

    // =====================================================================
    public static void main(String[] args) throws InterruptedException {
        System.out.println("== A. LRU Cache (capacity 3) ==");
        LRUCache<Integer,String> lru = new LRUCache<>(3);
        lru.put(1,"a"); lru.put(2,"b"); lru.put(3,"c");
        lru.get(1);
        lru.put(4,"d");
        System.out.println("    get(2) = " + lru.get(2) + " (evicted)");
        System.out.println("    get(1) = " + lru.get(1));
        System.out.println("    order MRU->LRU = " + lru.keysMRUtoLRU());

        System.out.println("== B. Token-bucket rate limiter (capacity 3, 1 token/sec) ==");
        TokenBucketRateLimiter rl = new TokenBucketRateLimiter(3, 1);
        long t = 0;
        for (int i = 1; i <= 5; i++) System.out.println("    req " + i + " @t0 -> " + (rl.allow("userA", t) ? "ALLOW" : "DENY"));
        System.out.println("    ... 2 seconds pass (refills 2 tokens) ...");
        for (int i = 6; i <= 8; i++) System.out.println("    req " + i + " @t+2s -> " + (rl.allow("userA", t + 2000) ? "ALLOW" : "DENY"));

        System.out.println("== B2. Rate limiter concurrency stress (8 threads) ==");
        rateLimiterStressTest();

        System.out.println("== C. Logger (threshold=INFO) ==");
        CollectingAppender file = new CollectingAppender();
        Logger log = new Logger(Level.INFO).add(new ConsoleAppender()).add(file);
        log.debug("this is dropped (below INFO)");
        log.info("service started");
        log.warn("disk 80% full");
        log.error("payment gateway timeout");
        System.out.println("    file appender captured " + file.lines.size() + " lines (debug filtered out)");

        System.out.println("== C2. AsyncLogger (queue + drainer) ==");
        CollectingAppender asyncFile = new CollectingAppender();
        AsyncLogger asyncLog = new AsyncLogger(Level.INFO).add(new ConsoleAppender()).add(asyncFile);
        asyncLog.info("async event 1");
        asyncLog.info("async event 2");
        asyncLog.shutdown();
        System.out.println("    async file captured " + asyncFile.lines.size() + " lines after flush");

        System.out.println("== D. Pub/Sub (async per-subscriber queues) ==");
        Broker broker = new Broker();
        Subscriber email = (topic, msg) -> System.out.println("    [email]   got '" + msg + "' on " + topic);
        Subscriber audit = (topic, msg) -> System.out.println("    [audit]   got '" + msg + "' on " + topic);
        Subscriber flaky = (topic, msg) -> { throw new RuntimeException("flaky down"); };
        broker.subscribe("orders", email); broker.subscribe("orders", audit); broker.subscribe("orders", flaky);
        broker.publish("orders", "order#1001 created");
        Thread.sleep(100); // let workers drain
        broker.publish("orders", "order#1002 created");
        Thread.sleep(100);
    }
}