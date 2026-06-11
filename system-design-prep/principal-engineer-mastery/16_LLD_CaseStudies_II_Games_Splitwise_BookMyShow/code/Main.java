import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Class 16 — Splitwise + BookMyShow seat CAS (full runnable LLD).
 * Single-file, nested-class style like the chess_lld_java reference.
 *
 *   javac Main.java && java Main
 *
 * Highlights:
 *  - Strategy: SplitStrategy (equal / exact / percent) with validation
 *  - Money in long cents (never double)
 *  - Net-balance model owned by ExpenseManager (Information Expert)
 *  - Greedy debt simplification (biggest creditor <-> biggest debtor)
 *  - BookMyShowSeat: AtomicReference CAS prevents double-booking
 */
public class Main {

    static final class User {
        final String id; final String name;
        User(String id, String name){ this.id = id; this.name = name; }
        public String toString(){ return name; }
    }

    static final class Split { final User user; final long cents; Split(User u, long c){ user=u; cents=c; } }

    interface SplitStrategy { List<Split> split(long totalCents, User paidBy, List<User> participants, double[] params); }

    static final class EqualSplit implements SplitStrategy {
        public List<Split> split(long totalCents, User paidBy, List<User> participants, double[] params){
            List<Split> out = new ArrayList<>();
            long each = totalCents / participants.size();
            long acc = 0;
            for (int i = 0; i < participants.size(); i++) {
                long amt = (i == participants.size()-1) ? totalCents - acc : each;
                acc += amt; out.add(new Split(participants.get(i), amt));
            }
            return out;
        }
    }
    static final class ExactSplit implements SplitStrategy {
        public List<Split> split(long totalCents, User paidBy, List<User> participants, double[] amounts){
            if (amounts.length != participants.size()) throw new IllegalArgumentException("amounts size mismatch");
            long sum = 0;
            for (double a : amounts) sum += Math.round(a * 100);
            if (sum != totalCents) throw new IllegalArgumentException("exact amounts must sum to total");
            List<Split> out = new ArrayList<>();
            for (int i = 0; i < participants.size(); i++) out.add(new Split(participants.get(i), Math.round(amounts[i] * 100)));
            return out;
        }
    }
    static final class PercentSplit implements SplitStrategy {
        public List<Split> split(long totalCents, User paidBy, List<User> participants, double[] percents){
            if (percents.length != participants.size()) throw new IllegalArgumentException("percents size mismatch");
            if (Math.abs(Arrays.stream(percents).sum() - 100.0) > 0.01) throw new IllegalArgumentException("percents must sum to 100");
            List<Split> out = new ArrayList<>();
            long acc = 0;
            for (int i = 0; i < participants.size(); i++) {
                long amt = (i == participants.size()-1) ? totalCents - acc : (totalCents * (long)percents[i]) / 100;
                acc += amt; out.add(new Split(participants.get(i), amt));
            }
            return out;
        }
    }

    static final class ExpenseManager {
        private final Map<User, Long> net = new LinkedHashMap<>();

        void addUser(User u){ net.putIfAbsent(u, 0L); }

        synchronized void addExpense(String desc, long totalCents, User paidBy, List<User> participants,
                                     SplitStrategy strategy, double[] params){
            List<Split> splits = strategy.split(totalCents, paidBy, participants, params);
            for (Split s : splits) {
                if (s.user == paidBy) continue;
                net.merge(s.user, -s.cents, Long::sum);
                net.merge(paidBy,  s.cents, Long::sum);
            }
            System.out.printf("  + '%s' $%.2f paid by %s, split %s%n", desc, centsToDollars(totalCents), paidBy,
                    strategy.getClass().getSimpleName());
        }

        void printBalances(){
            System.out.println("  balances (net):");
            net.forEach((u, bal) -> System.out.printf("    %-6s %+.2f %s%n", u.name, centsToDollars(bal),
                    bal > 0 ? "(is owed)" : bal < 0 ? "(owes)" : ""));
        }

        List<String> simplify(){
            List<Map.Entry<User,Long>> debtors = new ArrayList<>();
            List<Map.Entry<User,Long>> creditors = new ArrayList<>();
            net.forEach((u,b) -> { if (b < 0) debtors.add(Map.entry(u,-b)); else if (b > 0) creditors.add(Map.entry(u,b)); });
            debtors.sort((a,b)->Long.compare(b.getValue(),a.getValue()));
            creditors.sort((a,b)->Long.compare(b.getValue(),a.getValue()));
            long[] owe = debtors.stream().mapToLong(Map.Entry::getValue).toArray();
            long[] get = creditors.stream().mapToLong(Map.Entry::getValue).toArray();
            List<String> txns = new ArrayList<>();
            int i = 0, j = 0;
            while (i < owe.length && j < get.length) {
                long settle = Math.min(owe[i], get[j]);
                txns.add(String.format("%s pays %s $%.2f", debtors.get(i).getKey(), creditors.get(j).getKey(), centsToDollars(settle)));
                owe[i] -= settle; get[j] -= settle;
                if (owe[i] <= 0) i++;
                if (get[j] <= 0) j++;
            }
            return txns;
        }
    }

    // ---- BookMyShow: per-seat AtomicReference CAS (no double-booking) ----
    enum SeatStatus { AVAILABLE, HELD }
    static final class BookMyShowSeat {
        final String id;
        private final AtomicReference<SeatStatus> status = new AtomicReference<>(SeatStatus.AVAILABLE);
        BookMyShowSeat(String id){ this.id = id; }
        boolean tryHold(){ return status.compareAndSet(SeatStatus.AVAILABLE, SeatStatus.HELD); }
        SeatStatus getStatus(){ return status.get(); }
    }

    static void bookMyShowStressTest() throws InterruptedException {
        List<BookMyShowSeat> seats = new ArrayList<>();
        for (int i = 1; i <= 5; i++) seats.add(new BookMyShowSeat("S" + i));
        AtomicInteger wins = new AtomicInteger();
        int threads = 10;
        CountDownLatch start = new CountDownLatch(1);
        Thread[] ts = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            ts[t] = new Thread(() -> {
                try {
                    start.await();
                    for (BookMyShowSeat seat : seats) {
                        if (seat.tryHold()) {
                            wins.incrementAndGet();
                            System.out.println("    thread-" + tid + " held " + seat.id);
                        }
                    }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            ts[t].start();
        }
        start.countDown();
        for (Thread th : ts) th.join();
        long held = seats.stream().filter(s -> s.getStatus() == SeatStatus.HELD).count();
        System.out.println("    seats held = " + held + " (expected 5), CAS wins = " + wins.get() + " (expected 5)");
    }

    static double centsToDollars(long cents){ return cents / 100.0; }

    public static void main(String[] args) throws InterruptedException {
        User alice = new User("u1","Alice"), bob = new User("u2","Bob"),
             carol = new User("u3","Carol"), dave = new User("u4","Dave");
        ExpenseManager em = new ExpenseManager();
        for (User u : List.of(alice, bob, carol, dave)) em.addUser(u);

        System.out.println("== Add expenses ==");
        em.addExpense("Dinner", 12000, alice, List.of(alice, bob, carol, dave), new EqualSplit(), null);
        em.addExpense("Cab", 6000, bob, List.of(bob, carol, dave), new ExactSplit(), new double[]{0, 30, 30});
        em.addExpense("Hotel", 20000, carol, List.of(alice, carol, dave), new PercentSplit(), new double[]{50, 20, 30});

        System.out.println("== Balances ==");
        em.printBalances();

        System.out.println("== Simplified settle-up (greedy) ==");
        List<String> txns = em.simplify();
        txns.forEach(t -> System.out.println("    " + t));
        System.out.println("  total transactions = " + txns.size());

        System.out.println("== Validation: a bad percent split is rejected ==");
        try {
            em.addExpense("Bad", 10000, alice, List.of(alice, bob), new PercentSplit(), new double[]{40, 40});
        } catch (IllegalArgumentException e) {
            System.out.println("    rejected: " + e.getMessage());
        }

        System.out.println("== BookMyShow seat CAS (10 threads, 5 seats) ==");
        bookMyShowStressTest();
    }
}