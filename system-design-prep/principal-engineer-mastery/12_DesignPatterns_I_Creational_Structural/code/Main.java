import java.util.*;

/**
 * Class 12 — Creational & Structural design patterns, runnable demo.
 * Mirrors the single-file, nested-class style of the chess_lld_java reference.
 *
 *   javac Main.java && java Main
 *
 * Demonstrates: Builder, Simple Factory, Decorator, Adapter, Composite, Proxy.
 */
public class Main {

    // ----------------------------------------------------------------
    // CREATIONAL: Builder (immutable Pizza with optional fields)
    // ----------------------------------------------------------------
    static final class Pizza {
        private final String size;            // required
        private final boolean cheese;         // optional
        private final List<String> toppings;  // optional

        private Pizza(Builder b) {
            this.size = b.size;
            this.cheese = b.cheese;
            this.toppings = List.copyOf(b.toppings);
        }
        @Override public String toString() {
            return size + " pizza, cheese=" + cheese + ", toppings=" + toppings;
        }
        static final class Builder {
            private final String size;                 // required via ctor
            private boolean cheese = false;
            private final List<String> toppings = new ArrayList<>();
            Builder(String size) {
                if (size == null || size.isBlank()) throw new IllegalArgumentException("size required");
                this.size = size;
            }
            Builder cheese(boolean c) { this.cheese = c; return this; }
            Builder topping(String t) { this.toppings.add(t); return this; }
            Pizza build() { return new Pizza(this); }   // validation point
        }
    }

    // ----------------------------------------------------------------
    // CREATIONAL: Simple (static) factory — not Factory Method pattern.
    // A switch here is fine for teaching; adding a channel still edits this class.
    // True Factory Method would delegate creation to subclasses (e.g. EmailApp.createNotifier()).
    // ----------------------------------------------------------------
    interface Notifier { String send(String msg); }
    static final class EmailNotifier implements Notifier { public String send(String m){ return "EMAIL: " + m; } }
    static final class SmsNotifier   implements Notifier { public String send(String m){ return "SMS: "   + m; } }
    static final class PushNotifier  implements Notifier { public String send(String m){ return "PUSH: "  + m; } }
    enum Channel { EMAIL, SMS, PUSH }
    static final class NotifierFactory {
        static Notifier create(Channel c) {
            return switch (c) {                       // simple factory: one place to branch on type
                case EMAIL -> new EmailNotifier();
                case SMS   -> new SmsNotifier();
                case PUSH  -> new PushNotifier();
            };
        }
    }

    // ----------------------------------------------------------------
    // STRUCTURAL: Decorator (coffee cost, stackable add-ons)
    // ----------------------------------------------------------------
    interface Coffee { double cost(); String desc(); }
    static final class Espresso implements Coffee {
        public double cost(){ return 2.00; } public String desc(){ return "espresso"; }
    }
    static abstract class AddOn implements Coffee {
        protected final Coffee inner; AddOn(Coffee c){ this.inner = c; }
    }
    static final class Milk extends AddOn { Milk(Coffee c){ super(c); }
        public double cost(){ return inner.cost() + 0.50; } public String desc(){ return inner.desc() + "+milk"; } }
    static final class Sugar extends AddOn { Sugar(Coffee c){ super(c); }
        public double cost(){ return inner.cost() + 0.20; } public String desc(){ return inner.desc() + "+sugar"; } }

    // ----------------------------------------------------------------
    // STRUCTURAL: Adapter (incompatible 3rd-party logger -> our interface)
    // ----------------------------------------------------------------
    interface AppLogger { void log(String level, String msg); }
    static final class LegacyLogger {            // 3rd-party, can't change
        void write(String formatted){ System.out.println("    [legacy] " + formatted); }
    }
    static final class LegacyLoggerAdapter implements AppLogger {
        private final LegacyLogger legacy = new LegacyLogger();
        public void log(String level, String msg){ legacy.write(level.toUpperCase() + " :: " + msg); }
    }

    // ----------------------------------------------------------------
    // STRUCTURAL: Composite (file system size() recurses uniformly)
    // ----------------------------------------------------------------
    interface FsNode { int size(); String name(); }
    static final class FileNode implements FsNode {
        private final String name; private final int bytes;
        FileNode(String n, int b){ name=n; bytes=b; }
        public int size(){ return bytes; } public String name(){ return name; }
    }
    static final class Folder implements FsNode {
        private final String name; private final List<FsNode> kids = new ArrayList<>();
        Folder(String n){ name=n; }
        Folder add(FsNode n){ kids.add(n); return this; }
        public int size(){ return kids.stream().mapToInt(FsNode::size).sum(); }  // leaf+container uniform
        public String name(){ return name; }
    }

    // ----------------------------------------------------------------
    // STRUCTURAL: Proxy (lazy virtual proxy — defer expensive load)
    // ----------------------------------------------------------------
    interface Image { void display(); }
    static final class RealImage implements Image {
        private final String file;
        RealImage(String f){ this.file = f; System.out.println("    loading " + f + " from disk (expensive)"); }
        public void display(){ System.out.println("    displaying " + file); }
    }
    static final class ImageProxy implements Image {
        private final String file; private RealImage real;     // created on first use
        ImageProxy(String f){ this.file = f; }
        public void display(){ if (real == null) real = new RealImage(file); real.display(); }
    }

    // ----------------------------------------------------------------
    public static void main(String[] args) {
        System.out.println("== Builder ==");
        Pizza p = new Pizza.Builder("Large").cheese(true).topping("mushroom").topping("olive").build();
        System.out.println("  " + p);

        System.out.println("== Simple Factory ==");
        for (Channel c : Channel.values())
            System.out.println("  " + NotifierFactory.create(c).send("hello"));

        System.out.println("== Decorator ==");
        Coffee order = new Sugar(new Milk(new Espresso()));
        System.out.printf("  %s = $%.2f%n", order.desc(), order.cost());

        System.out.println("== Adapter ==");
        AppLogger logger = new LegacyLoggerAdapter();
        logger.log("info", "adapter routes to legacy logger");

        System.out.println("== Composite ==");
        Folder root = new Folder("root")
            .add(new FileNode("a.txt", 100))
            .add(new Folder("sub").add(new FileNode("b.txt", 200)).add(new FileNode("c.txt", 50)));
        System.out.println("  total size of '" + root.name() + "' = " + root.size() + " bytes");

        System.out.println("== Proxy (lazy) ==");
        Image img = new ImageProxy("photo.jpg");
        System.out.println("  proxy created (nothing loaded yet)");
        img.display();   // triggers the expensive load now
        img.display();   // reuses the loaded RealImage
    }
}
