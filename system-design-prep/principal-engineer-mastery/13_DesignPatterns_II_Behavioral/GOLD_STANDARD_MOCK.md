# Gold-Standard Mock Interview — Extensible Checkout (Strategy + State + Observer, 20 min)

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Compressed 20-minute transcript. **Interviewer** probes in bold.
> **Focus:** Behavioral patterns applied with intent — Strategy for payment, State for order lifecycle, Observer for notifications.

---

## 0. Framing (1 min)

**Interviewer:** You have 20 minutes. Design an extensible checkout system. New payment methods and new order states will be added by other teams. Go.

**Candidate:** I'll clarify scope in 60 seconds, identify the three change axes, assign one behavioral pattern per axis, sketch the classes, and code the core `checkout()` and `pay()` flows. My bar: **adding a payment method or order state is a new class, not an edit to a shared method.**

**Scope:** Single-process, in-memory. Cart → checkout → payment → confirmation. **In:** add items, select payment, place order, state transitions, notify on status change. **Out:** inventory reservation, tax, shipping, persistence (interfaces only).

**Interviewer:** Payment methods: credit card, PayPal, and more coming. Order states: created, paid, shipped, cancelled, refunded. Notifications: email and SMS, more later. Go.

---

## 1. Estimation — Change Axes, Not QPS (1 min)

**Candidate:** For a 20-min LLD round, I won't size QPS. I'll size **change axes** — that's what drives the pattern choice.

| Axis | Volatility | Pattern |
|------|------------|---------|
| Payment algorithm varies | High — other teams add methods | **Strategy** |
| Order behavior varies by lifecycle state | High — guarded transitions | **State** |
| Notification fan-out varies | Medium — new channels | **Observer** |

Three axes, three patterns. No more. If I reach for Command, Factory, or Chain of Responsibility here, I'm gold-plating.

**Interviewer:** Why those three specifically? I see candidates confuse Strategy and State constantly.

---

## 2. Architecture — Pattern Assignment with Intent (4 min)

**Candidate:** The litmus test: **do the variants know about each other and drive transitions?**

**Strategy (Payment):** Client picks a payment method; methods are **independent and interchangeable**. `PayPalStrategy` doesn't know about `CreditCardStrategy`. The checkout calls `payment.charge(amount)` — it doesn't care which one. **Who switches:** the caller / config at construction time.

**State (Order):** The order is a **self-transitioning machine**. `PaidState` knows it can go to `ShippedState` or `CancelledState`; `CreatedState` knows it can go to `PaidState`. Each state **owns its own rules**. **Who switches:** the current state object, in response to events.

**Observer (Notifications):** When the order changes state, **multiple listeners** react (email, SMS, analytics). The order shouldn't know their types. **Who switches:** the subject notifies; observers subscribe.

```
┌─────────────┐     uses      ┌──────────────────┐
│  Checkout   │──────────────▶│  PaymentStrategy  │  ← Strategy
│  Service    │               │  + charge(Money) │
└──────┬──────┘               └────────┬─────────┘
       │ creates                       │ implements
       ▼                    ┌──────────┼──────────┐
┌─────────────┐             │          │          │
│    Order    │──has-a──▶  Current    CreditCard  PayPal
│  (Context)  │   State    State      Strategy    Strategy
└──────┬──────┘             │
       │ notifies           │ implements
       ▼                    CreatedState → PaidState → ShippedState
┌─────────────┐                    ↕ CancelledState, RefundedState
│  Listeners  │  ← Observer
│ Email, SMS  │
└─────────────┘
```

**OCP sentence:** "Adding Apple Pay is a new `PaymentStrategy` class. Adding a `ProcessingState` is a new `State` class. Adding Slack notifications is a new `OrderListener`. Zero edits to `Order` or `CheckoutService`."

**Interviewer:** Code it. Core flows only.

---

## 3. Core Code (8 min)

**Candidate:**

**Strategy — payment (stateless, swappable):**

```java
public interface PaymentStrategy {
    PaymentResult charge(Money amount);
}

public record PaymentResult(boolean success, String transactionId, String error) {}

public class CreditCardStrategy implements PaymentStrategy {
    private final String cardToken;
    public CreditCardStrategy(String cardToken) { this.cardToken = cardToken; }
    public PaymentResult charge(Money amount) {
        // call card gateway
        return new PaymentResult(true, "cc_" + UUID.randomUUID(), null);
    }
}

public class PayPalStrategy implements PaymentStrategy {
    private final String paypalId;
    public PayPalStrategy(String paypalId) { this.paypalId = paypalId; }
    public PaymentResult charge(Money amount) {
        return new PaymentResult(true, "pp_" + UUID.randomUUID(), null);
    }
}
```

**State — order lifecycle (self-transitioning):**

```java
public interface OrderState {
    void pay(Order order, PaymentResult result);
    void ship(Order order);
    void cancel(Order order);
    String name();
}

public class CreatedState implements OrderState {
    public void pay(Order order, PaymentResult result) {
        if (result.success()) order.transitionTo(new PaidState());
        // else: stay in CreatedState, notify failure
    }
    public void ship(Order order) { throw new IllegalStateException("Cannot ship unpaid order"); }
    public void cancel(Order order) { order.transitionTo(new CancelledState()); }
    public String name() { return "CREATED"; }
}

public class PaidState implements OrderState {
    public void pay(Order order, PaymentResult result) { /* idempotent no-op or reject */ }
    public void ship(Order order) { order.transitionTo(new ShippedState()); }
    public void cancel(Order order) { order.transitionTo(new CancelledState()); /* triggers refund */ }
    public String name() { return "PAID"; }
}

public class ShippedState implements OrderState {
    public void pay(Order order, PaymentResult result) { throw new IllegalStateException("Already paid"); }
    public void ship(Order order) { /* no-op */ }
    public void cancel(Order order) { throw new IllegalStateException("Cannot cancel shipped"); }
    public String name() { return "SHIPPED"; }
}
```

**Observer — notifications (with leak prevention):**

```java
public interface OrderListener {
    void onStateChanged(Order order, String fromState, String toState);
}

public interface Subscription extends AutoCloseable {
    void close(); // unsubscribe
}

public class Order {
    private final String id;
    private final List<CartItem> items;
    private final Money total;
    private OrderState state;
    private final List<OrderListener> listeners = new CopyOnWriteArrayList<>();

    public Order(String id, List<CartItem> items, Money total) {
        this.id = id; this.items = items; this.total = total;
        this.state = new CreatedState();
    }

    public Subscription subscribe(OrderListener listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    void transitionTo(OrderState newState) {
        String from = state.name();
        this.state = newState;
        notifyListeners(from, newState.name());
    }

    private void notifyListeners(String from, String to) {
        for (OrderListener l : listeners) {
            try { l.onStateChanged(this, from, to); }
            catch (Exception e) { /* isolate — one bad observer doesn't break others */ }
        }
    }

    public void pay(PaymentResult result)  { state.pay(this, result); }
    public void ship()                      { state.ship(this); }
    public void cancel()                    { state.cancel(this); }
    public Money total()                    { return total; }
    public String id()                      { return id; }
    public String stateName()               { return state.name(); }
}
```

**Checkout service — wires Strategy + creates Order:**

```java
public class CheckoutService {
    public Order checkout(Cart cart, PaymentStrategy payment, List<OrderListener> listeners) {
        Order order = new Order(UUID.randomUUID().toString(), cart.items(), cart.total());
        for (OrderListener listener : listeners) {
            order.subscribe(listener);
        }

        PaymentResult result = payment.charge(cart.total());
        order.pay(result);

        return order;
    }
}
```

**Observer implementations:**

```java
public class EmailNotifier implements OrderListener {
    public void onStateChanged(Order order, String from, String to) {
        if ("PAID".equals(to)) sendEmail(order.id(), "Payment confirmed");
    }
}

public class SmsNotifier implements OrderListener {
    public void onStateChanged(Order order, String from, String to) {
        if ("SHIPPED".equals(to)) sendSms(order.id(), "Your order shipped");
    }
}
```

**Usage:**

```java
List<OrderListener> listeners = List.of(new EmailNotifier(), new SmsNotifier());
Order order = checkout.checkout(cart, new CreditCardStrategy("tok_abc"), listeners);
// Email fires on CREATED→PAID during checkout; SMS fires on later ship().
// For long-lived orders, keep Subscription handles and close() when done — prevents lapsed-listener leak.
```

**Interviewer:** Pushback. Fast.

---

## 4. Pushback Moments (4 min)

### Pushback 1 — "Strategy is overkill — just use an `if/else` on payment type."

**Candidate:** For two fixed methods, yes. But the prompt said **other teams add payment methods** — that means merge conflicts on a shared `if/else` in `CheckoutService` every sprint. Strategy makes each addition an isolated class with its own tests. The cost is one interface; the benefit is bounded blast radius. For N=2 I'd inline; for N=10 across teams, Strategy pays for itself. You told me N=10 is coming.

### Pushback 2 — "Why State and not a `status` enum with `switch`?"

**Candidate:** Behavior diverges per state: `ship()` is illegal in `CreatedState` but legal in `PaidState`; `cancel()` in `PaidState` must trigger refund logic. An enum means the **same `switch(status)` copy-pasted into `pay()`, `ship()`, `cancel()`, `refund()`** — change one transition rule, hunt four sites. State co-locates each state's rules in one class. If it were a 2-state toggle (`active`/`inactive`), I'd keep the enum and say so. Five states with guarded transitions = State.

### Pushback 3 — "Your Observer will leak memory."

**Candidate:** Right — the **lapsed-listener problem**. That's why `subscribe()` returns a `Subscription` handle the caller closes when done. For long-lived orders in a real system, I'd tie the subscription lifecycle to the request scope or use weak references (with the footgun that the listener must be retained elsewhere). I also isolate each `notify` in try/catch so one throwing observer doesn't break the broadcast. Mentioning the leak unprompted is the difference between L5 and L7.

### Pushback 4 — "Strategy and State look identical in UML. Are you just naming the same thing twice?"

**Candidate:** Structurally yes — context holds a reference, delegates behavior. The difference is entirely **intent**:
- **Strategy:** variants are **stateless algorithms** chosen by the client. They don't transition each other.
- **State:** variants are **stateful phases** that decide the **next** state. `PaidState.pay()` is a no-op; `CreatedState.pay()` transitions.
If I used Strategy for both, I'd end up with `PaidBehavior.pay()` that doesn't know about `ShippedBehavior` — transitions would leak back into `Order` as `if` statements, defeating the purpose. Correct pattern routing is the bar.

**Interviewer:** Add Apple Pay and a `ProcessingState` where payment is async. Show me it's a new class, not an edit.

---

## 5. Extension Demo (2 min)

**Candidate:**

**Apple Pay — new Strategy, zero edits:**

```java
public class ApplePayStrategy implements PaymentStrategy {
    private final String appleToken;
    public ApplePayStrategy(String appleToken) { this.appleToken = appleToken; }
    public PaymentResult charge(Money amount) {
        return new PaymentResult(true, "ap_" + UUID.randomUUID(), null);
    }
}
// Wire: checkout.checkout(cart, new ApplePayStrategy("ap_tok"))
```

**ProcessingState — new State, one-line edit to CreatedState only:**

```java
public class ProcessingState implements OrderState {
    public void pay(Order order, PaymentResult result) {
        if (result.success()) order.transitionTo(new PaidState());
        else order.transitionTo(new CreatedState());
    }
    public void ship(Order order) { throw new IllegalStateException("Payment processing"); }
    public void cancel(Order order) { order.transitionTo(new CancelledState()); }
    public String name() { return "PROCESSING"; }
}

// In CreatedState.pay(): if async, transitionTo(new ProcessingState()) first.
// That's the ONE edit — and it's a transition target, not a behavior branch.
```

**Slack notifier — new Observer, zero edits:**

```java
public class SlackNotifier implements OrderListener {
    public void onStateChanged(Order order, String from, String to) {
        postToSlack("#orders", order.id() + ": " + from + " → " + to);
    }
}
order.subscribe(new SlackNotifier());
```

**Interviewer:** 30 seconds. Wrap.

---

## 6. Closing Recap

**Candidate:** Three change axes, three patterns, each with distinct intent:
- **Strategy** for payment — interchangeable algorithms, client picks, no mutual awareness.
- **State** for order lifecycle — self-transitioning phases, guarded behavior per state.
- **Observer** for notifications — one-to-many broadcast, `Subscription` for leak prevention, isolated notify.

The OCP payoff: Apple Pay, ProcessingState, SlackNotifier are each a **new class**. `CheckoutService` and `Order` are stable. The meta-signal: I didn't reach for Command, Factory, or Mediator because no axis demanded them — pattern restraint is seniority.

**Interviewer:** Clear. Strong hire.

---

### Why this transcript reads as STRONG HIRE
- **Correctly routed three axes to three patterns** with intent, not UML similarity.
- **Articulated Strategy vs State** — the #1 confusable pair — with the transition litmus test.
- **Mentioned Observer leak** unprompted and showed the `Subscription` fix.
- **Isolated failing observers** — resilience detail most candidates miss.
- **Demonstrated OCP** with concrete extensions in < 2 min.
- **Showed restraint** — no pattern soup; named what was deliberately omitted.

---

## Interview Calibration Addendum

**Behavioral-patterns rubric (5 lines):** Pass = Observer for fan-out, Command for undo, State or Strategy for the main variation axis — each tied to intent. Strong hire = isolates failing observers, shows OCP extension in under 2 min, names omitted patterns. Over-engineering = pattern soup (Mediator + Memento + Visitor for a todo app). Cut = async delivery details. Deepen = refactor a switch-heavy class to State + Strategy with one coded slice.
