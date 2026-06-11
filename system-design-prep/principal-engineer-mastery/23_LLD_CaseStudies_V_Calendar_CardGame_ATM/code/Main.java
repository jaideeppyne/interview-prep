import java.util.*;

/**
 * Class 23 — Calendar/Scheduler, Card Game, ATM (runnable).
 *
 *   javac Main.java && java Main
 *
 * Demonstrates:
 *  1. Meeting scheduler: interval-overlap conflict detection + find-common-free-slot
 *  2. Card game: Fisher-Yates shuffle + poker-ish hand ranking (Strategy)
 *  3. ATM: State machine + hold → dispense → commit (release hold if dispense fails)
 */
public class Main {

    // =====================================================================
    // 1. MEETING SCHEDULER
    // =====================================================================
    record Interval(int start, int end) {
        boolean overlaps(Interval o){ return start < o.end && o.start < end; }
    }
    static final class Calendar {
        final String owner; final List<Interval> busy = new ArrayList<>();
        Calendar(String o){ owner = o; }
        boolean book(Interval slot){
            for (Interval b : busy) if (b.overlaps(slot)) return false;
            busy.add(slot); busy.sort(Comparator.comparingInt(Interval::start)); return true;
        }
    }

    static List<Interval> mergeBusy(List<Interval> all){
        if (all.isEmpty()) return all;
        all = new ArrayList<>(all);
        all.sort(Comparator.comparingInt(Interval::start));
        List<Interval> merged = new ArrayList<>();
        Interval cur = all.get(0);
        for (int i = 1; i < all.size(); i++) {
            Interval next = all.get(i);
            if (next.start() <= cur.end()) cur = new Interval(cur.start(), Math.max(cur.end(), next.end()));
            else { merged.add(cur); cur = next; }
        }
        merged.add(cur);
        return merged;
    }

    static Interval findCommonSlot(List<Calendar> cals, int duration, int dayStart, int dayEnd){
        List<Interval> allBusy = new ArrayList<>();
        for (Calendar c : cals) allBusy.addAll(c.busy);
        List<Interval> merged = mergeBusy(allBusy);
        int cursor = dayStart;
        for (Interval b : merged) {
            if (b.start() - cursor >= duration) return new Interval(cursor, cursor + duration);
            cursor = Math.max(cursor, b.end());
        }
        return (dayEnd - cursor >= duration) ? new Interval(cursor, cursor + duration) : null;
    }

    // =====================================================================
    // 2. CARD GAME
    // =====================================================================
    enum Suit { CLUBS, DIAMONDS, HEARTS, SPADES }
    record Card(int rank, Suit suit) {
        public String toString(){ String[] r = {"","","2","3","4","5","6","7","8","9","10","J","Q","K","A"};
            return r[rank] + suit.name().charAt(0); }
    }
    static final class Deck {
        private final List<Card> cards = new ArrayList<>();
        private long seed;
        Deck(long seed){ this.seed = seed; for (Suit s : Suit.values()) for (int r = 2; r <= 14; r++) cards.add(new Card(r, s)); }
        void shuffle(){
            for (int i = cards.size() - 1; i > 0; i--) { int j = nextInt(i + 1); Collections.swap(cards, i, j); }
        }
        List<Card> deal(int n){
            List<Card> hand = new ArrayList<>(cards.subList(0, n));
            for (int i = 0; i < n; i++) cards.remove(0);
            return hand;
        }
        int remaining(){ return cards.size(); }
        private int nextInt(int bound){ seed = (seed * 6364136223846793005L + 1442695040888963407L); return (int)(Long.remainderUnsigned(seed >>> 33, bound)); }
    }
    interface HandEvaluator { int score(List<Card> hand); String label(List<Card> hand); }
    static final class SimplePokerEvaluator implements HandEvaluator {
        public int score(List<Card> hand){
            Map<Integer,Integer> counts = new HashMap<>();
            for (Card c : hand) counts.merge(c.rank(), 1, Integer::sum);
            boolean flush = hand.stream().map(Card::suit).distinct().count() == 1;
            List<Integer> ranks = new ArrayList<>(new TreeSet<>(counts.keySet()));
            boolean straight = counts.size() == 5 && ranks.get(ranks.size()-1) - ranks.get(0) == 4;
            boolean wheel = counts.size() == 5 && counts.containsKey(14) && counts.containsKey(2)
                    && counts.containsKey(3) && counts.containsKey(4) && counts.containsKey(5);
            if (wheel) straight = true;
            int maxCount = Collections.max(counts.values());
            if (straight && flush) return 8; if (maxCount == 4) return 7;
            if (counts.size() == 2 && maxCount == 3) return 6;
            if (flush) return 5; if (straight) return 4; if (maxCount == 3) return 3;
            if (counts.values().stream().filter(v -> v == 2).count() == 2) return 2;
            if (maxCount == 2) return 1; return 0;
        }
        public String label(List<Card> hand){
            return switch (score(hand)) { case 8->"Straight Flush"; case 7->"Four of a Kind"; case 6->"Full House";
                case 5->"Flush"; case 4->"Straight"; case 3->"Three of a Kind"; case 2->"Two Pair"; case 1->"Pair"; default->"High Card"; };
        }
    }

    // =====================================================================
    // 3. ATM — State machine + hold → dispense → commit
    // =====================================================================
    static final class Hold { final long amountCents; Hold(long a){ amountCents = a; } }
    static final class Account {
        long balanceCents;
        long heldCents;
        Account(long cents){ balanceCents = cents; }
        Hold authorize(long amt){
            if (amt <= 0 || balanceCents - heldCents < amt) return null;
            heldCents += amt;
            return new Hold(amt);
        }
        void commit(Hold h){ heldCents -= h.amountCents; balanceCents -= h.amountCents; }
        void release(Hold h){ heldCents -= h.amountCents; }
    }
    static final class CashDispenser {
        int notes;
        boolean jamNext;
        CashDispenser(int notes){ this.notes = notes; }
        boolean canDispense(long amountCents){ return amountCents % 10000 == 0 && amountCents / 10000 <= notes; }
        void dispense(long amountCents){
            if (jamNext) { jamNext = false; throw new RuntimeException("dispenser jam"); }
            notes -= (int)(amountCents / 10000);
        }
        void armJam(){ jamNext = true; }
    }
    enum AtmState { IDLE, AUTHENTICATED }
    static final class ATM {
        private AtmState state = AtmState.IDLE;
        private Account account; private final CashDispenser dispenser;
        ATM(CashDispenser d){ dispenser = d; }
        void insertCardAndAuth(Account a, String pin){
            if (!"1234".equals(pin)) { System.out.println("    auth failed"); return; }
            account = a; state = AtmState.AUTHENTICATED;
            System.out.println("    authenticated; balance=$" + (account.balanceCents / 100.0));
        }
        void withdraw(long amountCents){
            if (state != AtmState.AUTHENTICATED) { System.out.println("    insert card first"); return; }
            if (!dispenser.canDispense(amountCents)) { System.out.println("    cannot dispense $" + (amountCents/100.0) + " (denomination/cash)"); return; }
            Hold hold = account.authorize(amountCents);
            if (hold == null) { System.out.println("    insufficient funds for $" + (amountCents/100.0)); return; }
            try {
                dispenser.dispense(amountCents);
                account.commit(hold);
                System.out.println("    dispensed $" + (amountCents/100.0) + "; balance=$" + (account.balanceCents/100.0));
            } catch (RuntimeException e) {
                account.release(hold);
                System.out.println("    dispense failed -> hold released; balance=$" + (account.balanceCents/100.0));
            }
        }
        void eject(){ account = null; state = AtmState.IDLE; }
    }

    // =====================================================================
    public static void main(String[] args) {
        System.out.println("== 1. Meeting Scheduler ==");
        Calendar alice = new Calendar("Alice"), bob = new Calendar("Bob");
        alice.book(new Interval(9*60, 10*60));
        alice.book(new Interval(11*60, 12*60));
        bob.book(new Interval(10*60, 10*60+30));
        System.out.println("    double-book 9:30-9:45 for Alice? " + alice.book(new Interval(9*60+30, 9*60+45)) + " (conflict rejected)");
        Interval slot = findCommonSlot(List.of(alice, bob), 30, 9*60, 17*60);
        System.out.println("    earliest common 30-min slot: " + (slot.start()/60) + ":" + String.format("%02d", slot.start()%60)
                + "-" + (slot.end()/60) + ":" + String.format("%02d", slot.end()%60));

        System.out.println("== 2. Card Game (Fisher-Yates + hand ranking) ==");
        Deck deck = new Deck(42);
        deck.shuffle();
        List<Card> hand = deck.deal(5);
        HandEvaluator eval = new SimplePokerEvaluator();
        System.out.println("    hand: " + hand + " -> " + eval.label(hand) + " (score " + eval.score(hand) + ")");
        System.out.println("    cards remaining in deck: " + deck.remaining());
        List<Card> flush = List.of(new Card(2,Suit.HEARTS), new Card(5,Suit.HEARTS), new Card(9,Suit.HEARTS), new Card(11,Suit.HEARTS), new Card(13,Suit.HEARTS));
        System.out.println("    " + flush + " -> " + eval.label(flush) + " (score " + eval.score(flush) + ")");
        List<Card> wheel = List.of(new Card(14,Suit.HEARTS), new Card(2,Suit.CLUBS), new Card(3,Suit.DIAMONDS), new Card(4,Suit.SPADES), new Card(5,Suit.HEARTS));
        System.out.println("    " + wheel + " -> " + eval.label(wheel) + " (score " + eval.score(wheel) + ") [wheel A-2-3-4-5]");

        System.out.println("== 3. ATM (State + hold → dispense → commit) ==");
        CashDispenser disp = new CashDispenser(10);
        ATM atm = new ATM(disp);
        Account acct = new Account(50000);
        atm.withdraw(10000);
        atm.insertCardAndAuth(acct, "1234");
        atm.withdraw(70000);
        atm.withdraw(15000);
        atm.withdraw(30000);
        disp.armJam();
        atm.withdraw(20000);
        atm.eject();
    }
}