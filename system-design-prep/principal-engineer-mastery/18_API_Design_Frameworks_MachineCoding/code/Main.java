import java.lang.annotation.*;
import java.lang.reflect.*;
import java.util.*;

/**
 * Class 18 — a working mini Dependency-Injection container (from scratch).
 * Single-file, nested-class style like the chess_lld_java reference.
 *
 *   javac Main.java && java Main
 *
 * Demonstrates what Spring/Guice do at the core:
 *  - register bindings (interface -> implementation)
 *  - resolve a type by recursively autowiring its constructor dependencies
 *  - singleton and prototype scopes
 *  - circular-dependency detection
 */
public class Main {

    @Retention(RetentionPolicy.RUNTIME)
    @interface Singleton {}

    enum Scope { SINGLETON, PROTOTYPE }

    static final class Container {
        private final Map<Class<?>, Class<?>> bindings = new HashMap<>();
        private final Map<Class<?>, Scope> scopes = new HashMap<>();
        private final Map<Class<?>, Object> singletons = new HashMap<>();
        private final Set<Class<?>> resolving = new HashSet<>();

        <T> void register(Class<T> type, Class<? extends T> impl) { register(type, impl, Scope.SINGLETON); }
        <T> void register(Class<T> type, Class<? extends T> impl, Scope scope) {
            bindings.put(type, impl);
            scopes.put(impl, scope);
        }

        <T> T get(Class<T> type) {
            Class<?> impl = bindings.getOrDefault(type, type);
            Scope scope = scopes.getOrDefault(impl, impl.isAnnotationPresent(Singleton.class) ? Scope.SINGLETON : Scope.PROTOTYPE);
            if (scope == Scope.SINGLETON && singletons.containsKey(impl)) return type.cast(singletons.get(impl));
            if (!resolving.add(impl))
                throw new IllegalStateException("circular dependency detected at " + impl.getSimpleName());
            try {
                Object instance = construct(impl);
                if (scope == Scope.SINGLETON) singletons.put(impl, instance);
                return type.cast(instance);
            } finally {
                resolving.remove(impl);
            }
        }

        private Object construct(Class<?> impl) {
            Constructor<?> ctor = pickConstructor(impl);
            Class<?>[] paramTypes = ctor.getParameterTypes();
            Object[] args = new Object[paramTypes.length];
            for (int i = 0; i < paramTypes.length; i++) args[i] = get(paramTypes[i]);
            try { ctor.setAccessible(true); return ctor.newInstance(args); }
            catch (ReflectiveOperationException e) { throw new RuntimeException("cannot construct " + impl.getSimpleName(), e); }
        }

        private Constructor<?> pickConstructor(Class<?> impl) {
            Constructor<?>[] ctors = impl.getDeclaredConstructors();
            Arrays.sort(ctors, (a, b) -> Integer.compare(b.getParameterCount(), a.getParameterCount()));
            return ctors[0];
        }
    }

    interface OrderRepository { void save(String order); int count(); }
    @Singleton
    static final class InMemoryOrderRepository implements OrderRepository {
        private int n = 0;
        public InMemoryOrderRepository() {}
        public void save(String order) { n++; System.out.println("    [repo] saved: " + order); }
        public int count() { return n; }
    }

    interface PricingService { double price(double base); }
    static final class StandardPricing implements PricingService {
        public StandardPricing() {}
        public double price(double base) { return base * 1.18; }
    }

    @Singleton
    static final class OrderService {
        private final OrderRepository repo; private final PricingService pricing;
        public OrderService(OrderRepository repo, PricingService pricing) {
            this.repo = repo; this.pricing = pricing;
        }
        void placeOrder(String item, double base) {
            double total = pricing.price(base);
            repo.save(item + " @ $" + String.format("%.2f", total));
        }
        int orderCount() { return repo.count(); }
    }

    static final class RequestContext {
        final String requestId = UUID.randomUUID().toString().substring(0, 8);
        RequestContext() {}
    }

    static final class A { public A(B b) {} }
    static final class B { public B(A a) {} }

    public static void main(String[] args) {
        System.out.println("== Wire an object graph via the container ==");
        Container c = new Container();
        c.register(OrderRepository.class, InMemoryOrderRepository.class);
        c.register(PricingService.class, StandardPricing.class);
        c.register(OrderService.class, OrderService.class, Scope.SINGLETON);

        OrderService svc = c.get(OrderService.class);
        svc.placeOrder("Keyboard", 100);
        svc.placeOrder("Mouse", 50);
        System.out.println("    total orders = " + svc.orderCount());

        System.out.println("== Singleton scope: same instance returned twice ==");
        OrderService again = c.get(OrderService.class);
        System.out.println("    same OrderService instance? " + (svc == again));
        System.out.println("    repo shared (count persists)? count = " + again.orderCount());

        System.out.println("== Prototype scope: new instance every resolve ==");
        c.register(RequestContext.class, RequestContext.class, Scope.PROTOTYPE);
        RequestContext r1 = c.get(RequestContext.class);
        RequestContext r2 = c.get(RequestContext.class);
        System.out.println("    r1.id=" + r1.requestId + " r2.id=" + r2.requestId + " same? " + (r1 == r2));

        System.out.println("== Circular dependency detection ==");
        Container c2 = new Container();
        try {
            c2.get(A.class);
        } catch (IllegalStateException e) {
            System.out.println("    caught: " + e.getMessage());
        }
    }
}