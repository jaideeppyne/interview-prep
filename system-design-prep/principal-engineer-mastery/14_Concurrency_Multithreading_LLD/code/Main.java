import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Class 14 — Concurrency & multithreading, runnable demo.
 *
 *   javac Main.java && java Main
 *
 * Demonstrates:
 *  1. Race condition vs AtomicInteger (atomicity)
 *  2. volatile gives visibility but NOT atomicity for count++
 *  3. LongAdder for high-contention counters
 *  4. Producer-consumer via BlockingQueue
 *  5. Thread pool (ExecutorService) with Futures
 *  6. CompletableFuture parallel composition with fallback
 *  7. Deadlock avoidance via consistent lock ordering
 */
public class Main {

    static void raceVsAtomic() throws InterruptedException {
        final int THREADS = 8, INCREMENTS = 100_000;
        int[] unsafe = {0};
        AtomicInteger safe = new AtomicInteger();
        Runnable unsafeJob = () -> { for (int i = 0; i < INCREMENTS; i++) unsafe[0]++; };
        Runnable safeJob   = () -> { for (int i = 0; i < INCREMENTS; i++) safe.incrementAndGet(); };

        runConcurrently(THREADS, unsafeJob);
        runConcurrently(THREADS, safeJob);
        int expected = THREADS * INCREMENTS;
        System.out.println("  expected      = " + expected);
        System.out.println("  unsafe ++     = " + unsafe[0] + "  (lost updates: " + (expected - unsafe[0]) + ")");
        System.out.println("  AtomicInteger = " + safe.get() + "  (correct)");
    }

    // volatile fixes visibility, NOT atomicity — count++ is still read-modify-write.
    static volatile int volatileCount;
    static void volatileCountRace() throws InterruptedException {
        final int THREADS = 8, INCREMENTS = 100_000;
        volatileCount = 0;
        Runnable job = () -> { for (int i = 0; i < INCREMENTS; i++) volatileCount++; };
        runConcurrently(THREADS, job);
        int expected = THREADS * INCREMENTS;
        System.out.println("  expected       = " + expected);
        System.out.println("  volatile ++    = " + volatileCount + "  (still loses updates — visibility != atomicity)");
    }

    static void longAdderDemo() throws InterruptedException {
        final int THREADS = 8, INCREMENTS = 100_000;
        LongAdder adder = new LongAdder();
        Runnable job = () -> { for (int i = 0; i < INCREMENTS; i++) adder.increment(); };
        runConcurrently(THREADS, job);
        System.out.println("  LongAdder sum  = " + adder.sum() + "  (correct; stripes to reduce CAS contention)");
    }

    static void runConcurrently(int n, Runnable job) throws InterruptedException {
        Thread[] ts = new Thread[n];
        for (int i = 0; i < n; i++) { ts[i] = new Thread(job); ts[i].start(); }
        for (Thread t : ts) t.join();
    }

    static void producerConsumer() throws InterruptedException {
        BlockingQueue<Integer> queue = new ArrayBlockingQueue<>(4);
        final int ITEMS = 10;
        final Integer POISON = -1;

        Thread producer = new Thread(() -> {
            try {
                for (int i = 1; i <= ITEMS; i++) { queue.put(i); System.out.println("    produced " + i); }
                queue.put(POISON);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        Thread consumer = new Thread(() -> {
            try {
                int sum = 0, v;
                while ((v = queue.take()) != POISON) { sum += v; System.out.println("    consumed " + v); }
                System.out.println("    consumer total = " + sum);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        producer.start(); consumer.start();
        producer.join(); consumer.join();
    }

    static void threadPool() throws Exception {
        // newFixedThreadPool is an intentional demo simplification; production uses a named,
        // bounded pool with an explicit RejectedExecutionHandler and lifecycle hooks.
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            final int n = i;
            futures.add(pool.submit(() -> n * n));
        }
        int sum = 0;
        for (Future<Integer> f : futures) sum += f.get();
        System.out.println("  sum of squares 1..6 = " + sum);
        pool.shutdown();
        pool.awaitTermination(2, TimeUnit.SECONDS);
    }

    static void completableFutures() {
        CompletableFuture<Integer> a = CompletableFuture.supplyAsync(() -> slow("A", 30));
        CompletableFuture<Integer> b = CompletableFuture.supplyAsync(() -> slow("B", 50));
        CompletableFuture<Integer> c = CompletableFuture
                .supplyAsync(() -> { if (true) throw new RuntimeException("C failed"); return 1; })
                .handle((v, ex) -> ex != null ? 0 : v);
        int combined = a.thenCombine(b, Integer::sum).thenCombine(c, Integer::sum).join();
        System.out.println("  combined (A+B+fallback) = " + combined);
    }
    static int slow(String name, int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return name.charAt(0);
    }

    static final Object LOCK_1 = new Object(), LOCK_2 = new Object();
    static void transfer(Object first, Object second, String label) {
        Object a = System.identityHashCode(first) <= System.identityHashCode(second) ? first : second;
        Object b = (a == first) ? second : first;
        synchronized (a) {
            synchronized (b) {
                System.out.println("    " + label + " acquired both locks safely");
            }
        }
    }
    static void deadlockAvoidance() throws InterruptedException {
        Thread t1 = new Thread(() -> transfer(LOCK_1, LOCK_2, "t1"));
        Thread t2 = new Thread(() -> transfer(LOCK_2, LOCK_1, "t2"));
        t1.start(); t2.start(); t1.join(); t2.join();
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== 1. Race vs AtomicInteger ==");        raceVsAtomic();
        System.out.println("== 2. volatile ++ (visibility, not atomicity) =="); volatileCountRace();
        System.out.println("== 3. LongAdder (striped counter) ==");   longAdderDemo();
        System.out.println("== 4. Producer-Consumer (BlockingQueue) =="); producerConsumer();
        System.out.println("== 5. Thread pool (Futures) ==");        threadPool();
        System.out.println("== 6. CompletableFuture (parallel+fallback) =="); completableFutures();
        System.out.println("== 7. Deadlock avoidance (lock ordering) =="); deadlockAvoidance();
        System.out.println("done.");
    }
}