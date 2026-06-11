import java.util.*;

/**
 * Class 13 — Behavioral design patterns, runnable demo.
 * Single-file, nested-class style (like the chess_lld_java reference).
 *
 *   javac Main.java && java Main
 *
 * Demonstrates: Strategy, State, Observer, Command (with undo), Chain of Responsibility.
 */
public class Main {

    // ----------------------------------------------------------------
    // STRATEGY: interchangeable pricing algorithms, swappable at runtime
    // ----------------------------------------------------------------
    interface PricingStrategy { double price(double base); String name(); }
    static final class Regular implements PricingStrategy { public double price(double b){ return b; }        public String name(){ return "regular"; } }
    static final class Gold    implements PricingStrategy { public double price(double b){ return b * 0.80; } public String name(){ return "gold(-20%)"; } }
    static final class Clearance implements PricingStrategy { public double price(double b){ return b * 0.50; } public String name(){ return "clearance(-50%)"; } }
    static final class Checkout {
        private PricingStrategy strategy;
        Checkout(PricingStrategy s){ this.strategy = s; }
        void setStrategy(PricingStrategy s){ this.strategy = s; }
        double total(double base){ return strategy.price(base); }
        String strategyName(){ return strategy.name(); }
    }

    // ----------------------------------------------------------------
    // STATE: vending machine; states transition between themselves
    // ----------------------------------------------------------------
    interface MachineState {
        MachineState insertCoin(VendingMachine m);
        MachineState pressButton(VendingMachine m);
    }
    static final class Idle implements MachineState {
        public MachineState insertCoin(VendingMachine m){ System.out.println("    coin accepted"); return new HasMoney(); }
        public MachineState pressButton(VendingMachine m){ System.out.println("    insert a coin first"); return this; }
    }
    static final class HasMoney implements MachineState {
        public MachineState insertCoin(VendingMachine m){ System.out.println("    already have a coin"); return this; }
        public MachineState pressButton(VendingMachine m){ System.out.println("    dispensing item"); return new Idle(); }
    }
    static final class VendingMachine {
        private MachineState state = new Idle();
        void insertCoin(){ state = state.insertCoin(this); }
        void pressButton(){ state = state.pressButton(this); }
        String stateName(){ return state.getClass().getSimpleName(); }
    }

    // ----------------------------------------------------------------
    // OBSERVER: stock ticker notifies subscribed displays
    // ----------------------------------------------------------------
    interface PriceObserver { void update(String sym, double price); }
    static final class Stock {
        private final String sym; private double price;
        private final List<PriceObserver> observers = new ArrayList<>();
        Stock(String s, double p){ sym=s; price=p; }
        Runnable subscribe(PriceObserver o){
            observers.add(o);
            return () -> observers.remove(o);
        }
        void unsubscribe(PriceObserver o){ observers.remove(o); }
        void setPrice(double p){ price = p; for (PriceObserver o : observers) o.update(sym, p); }
    }
    static final class Display implements PriceObserver {
        private final String label;
        Display(String l){ label = l; }
        public void update(String sym, double price){ System.out.printf("    [%s] %s -> $%.2f%n", label, sym, price); }
    }

    // ----------------------------------------------------------------
    // COMMAND: editor with undo via a history stack
    // ----------------------------------------------------------------
    interface Command { void execute(); void undo(); }
    static final class Document { final StringBuilder text = new StringBuilder(); public String toString(){ return text.toString(); } }
    static final class AppendCommand implements Command {
        private final Document doc; private final String s;
        AppendCommand(Document d, String s){ this.doc = d; this.s = s; }
        public void execute(){ doc.text.append(s); }
        public void undo(){ doc.text.setLength(doc.text.length() - s.length()); }
    }
    static final class Editor {
        private final Deque<Command> history = new ArrayDeque<>();
        void run(Command c){ c.execute(); history.push(c); }
        void undo(){ if (!history.isEmpty()) history.pop().undo(); }
    }

    // ----------------------------------------------------------------
    // CHAIN OF RESPONSIBILITY: request passes through handlers
    // ----------------------------------------------------------------
    static abstract class Handler {
        protected Handler next;
        Handler setNext(Handler n){ this.next = n; return n; }
        abstract boolean handle(Request r);
        protected boolean forward(Request r){ return next == null || next.handle(r); }
    }
    static final class Request { final boolean authed; int rateRemaining; final String body;
        Request(boolean a, int rate, String b){ authed=a; rateRemaining=rate; body=b; } }
    static final class AuthHandler extends Handler {
        boolean handle(Request r){ if(!r.authed){ System.out.println("    rejected: not authenticated"); return false; }
            System.out.println("    auth ok"); return forward(r); } }
    static final class RateLimitHandler extends Handler {
        boolean handle(Request r){ if(r.rateRemaining <= 0){ System.out.println("    rejected: rate limited"); return false; }
            System.out.println("    rate ok (" + r.rateRemaining + " left)"); return forward(r); } }
    static final class BusinessHandler extends Handler {
        boolean handle(Request r){ System.out.println("    handled: " + r.body); return true; } }

    // ----------------------------------------------------------------
    public static void main(String[] args) {
        System.out.println("== Strategy ==");
        Checkout co = new Checkout(new Regular());
        for (PricingStrategy s : List.of(new Regular(), new Gold(), new Clearance())) {
            co.setStrategy(s);
            System.out.printf("  %-16s $100 -> $%.2f%n", co.strategyName(), co.total(100));
        }

        System.out.println("== State ==");
        VendingMachine vm = new VendingMachine();
        System.out.println("  state=" + vm.stateName()); vm.pressButton();          // too early
        vm.insertCoin(); System.out.println("  state=" + vm.stateName());
        vm.pressButton(); System.out.println("  state=" + vm.stateName());           // dispensed -> Idle

        System.out.println("== Observer ==");
        Stock acme = new Stock("ACME", 10.00);
        Display web = new Display("web"), mobile = new Display("mobile");
        acme.subscribe(web);
        Runnable unsubMobile = acme.subscribe(mobile);
        acme.setPrice(11.25);
        unsubMobile.run();   // unsubscribe mobile via token
        acme.setPrice(12.00);   // only web updates now

        System.out.println("== Command (undo) ==");
        Document doc = new Document(); Editor ed = new Editor();
        ed.run(new AppendCommand(doc, "Hello"));
        ed.run(new AppendCommand(doc, ", World"));
        System.out.println("  after appends: '" + doc + "'");
        ed.undo();
        System.out.println("  after undo:    '" + doc + "'");

        System.out.println("== Chain of Responsibility ==");
        Handler chain = new AuthHandler();
        chain.setNext(new RateLimitHandler()).setNext(new BusinessHandler());
        System.out.println("  request A (good):");      chain.handle(new Request(true, 5, "GET /orders"));
        System.out.println("  request B (no auth):");   chain.handle(new Request(false, 5, "GET /orders"));
        System.out.println("  request C (rate-limited):");chain.handle(new Request(true, 0, "GET /orders"));
    }
}
