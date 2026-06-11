# Gold-Standard Mock Interview — Plugin-Based Notification Rendering Library

> **Level:** Staff / Principal LLD  
> **Duration:** 45 minutes  
> **Core signal:** Uses creational and structural patterns only where they remove real change pressure; rejects pattern soup.

---

**Interviewer:** Design a library that renders and sends notifications across Email, SMS, and Push. Product teams should be able to add new channels and providers without rewriting the core.

**Candidate:** I will scope this as an in-process library used by backend services. I will separate rendering, channel selection, provider adapters, retries, and auditing. The design goal is extensibility without turning every class into a pattern demo.

Let me clarify:
- Channels: Email, SMS, Push initially.
- Providers: for example SES/SendGrid, Twilio, APNS/FCM.
- Templates: product teams provide template id and variables.
- Delivery: synchronous submit to provider, with retry policy delegated to caller or wrapper.
- Out of scope: a distributed campaign scheduler or Kafka pipeline. I will expose interfaces that can be used inside one.

**Interviewer:** Yes. Show the model.

**Candidate:** The core API should be small:

```java
NotificationRequest request = NotificationRequest.builder()
    .channel(Channel.EMAIL)
    .templateId("order_confirmed")
    .recipient(Recipient.email("a@example.com"))
    .putVariable("orderId", "O123")
    .idempotencyKey("order_confirmed:O123:a@example.com")
    .build();

DeliveryResult result = notificationClient.send(request);
```

Key objects:

```java
enum Channel { EMAIL, SMS, PUSH }

final class NotificationRequest {
    Channel channel;
    Recipient recipient;
    String templateId;
    Map<String, Object> variables;
    String idempotencyKey;
    Priority priority;
}

interface NotificationClient {
    DeliveryResult send(NotificationRequest request);
}

interface Renderer {
    RenderedMessage render(NotificationRequest request);
}

interface ProviderClient {
    ProviderResult send(RenderedMessage message, Recipient recipient);
}
```

I would use **Builder** for `NotificationRequest` because it has many optional fields, needs validation at construction, and should be immutable after creation.

**Interviewer:** Where do Factory and Abstract Factory fit?

**Candidate:** I see two creation problems:

1. **Channel factory**: choose the channel pipeline from `Channel`.
2. **Provider family factory**: for a channel/provider pair, construct compatible renderer, provider client, and validator.

For example:

```java
interface ChannelPipeline {
    DeliveryResult send(NotificationRequest request);
}

interface ChannelPipelineFactory {
    ChannelPipeline create(Channel channel);
}

interface ProviderFamilyFactory {
    Renderer renderer();
    ProviderClient providerClient();
    RecipientValidator recipientValidator();
}
```

Factory Method is enough if each channel has one provider. Abstract Factory earns its keep when a provider family must produce compatible collaborators: `SesEmailRenderer + SesEmailClient + SesEmailValidator`, or `TwilioSmsRenderer + TwilioSmsClient + SmsValidator`.

I would not expose `new SesEmailClient()` to product teams. They should register a provider plugin or select a configured provider.

**Interviewer:** You mentioned Adapter. Where?

**Candidate:** Provider SDKs are incompatible interfaces. I do not want Twilio or SendGrid SDK types leaking into the core.

```java
final class TwilioSmsAdapter implements ProviderClient {
    private final TwilioSdk sdk;

    public ProviderResult send(RenderedMessage message, Recipient recipient) {
        TwilioResponse r = sdk.messages().create(
            recipient.phoneNumber(),
            message.body()
        );
        return ProviderResult.fromProviderId(r.sid(), r.status());
    }
}
```

That is Adapter: convert a third-party interface into our stable `ProviderClient`.

**Interviewer:** Would you use Decorator?

**Candidate:** Yes, but only for cross-cutting behavior around `NotificationClient` or `ProviderClient`.

```java
NotificationClient client =
    new AuditingClient(
        new MetricsClient(
            new IdempotencyClient(
                new RetryClient(baseClient, retryPolicy))));
```

That is Decorator because each wrapper has the same interface and adds optional behavior: audit, metrics, idempotency, retry, rate limiting. These concerns are stackable and orthogonal, so Decorator fits better than subclassing `RetryingAuditedSmsClient`.

**Interviewer:** Is retry a Decorator or Strategy?

**Candidate:** The retry wrapper is a Decorator because it wraps the client. The retry policy inside it is a Strategy:

```java
interface RetryPolicy {
    boolean shouldRetry(ProviderResult result, int attempt);
    Duration nextDelay(int attempt);
}
```

So the structure is Decorator plus Strategy. I would not force Strategy into every part of the design, but here the algorithm varies independently.

**Interviewer:** Where would Proxy fit?

**Candidate:** Proxy fits if we need controlled access:

- A caching proxy for templates: `TemplateRepository` proxy caches compiled templates.
- A protection proxy for provider access: checks tenant/channel permissions before send.
- A lazy proxy for provider SDK initialization if SDK construction is expensive.

Example:

```java
final class CachingTemplateRepository implements TemplateRepository {
    private final TemplateRepository delegate;
    private final Cache<String, CompiledTemplate> cache;

    public CompiledTemplate get(String templateId) {
        return cache.get(templateId, () -> delegate.get(templateId));
    }
}
```

I would call this a caching proxy, not a decorator, because the intent is controlling access to a backing repository.

**Interviewer:** Facade?

**Candidate:** `NotificationClient` itself is the Facade. Product teams should not know about renderer, provider adapter, validator, idempotency store, metrics, and audit writer. They call one `send()` method. Internally the facade orchestrates the subsystem.

**Interviewer:** Composite?

**Candidate:** Composite fits template rendering if messages are represented as a tree of renderable components:

```java
interface TemplateNode { String render(RenderContext ctx); }
final class TextNode implements TemplateNode { ... }
final class VariableNode implements TemplateNode { ... }
final class SectionNode implements TemplateNode {
    List<TemplateNode> children;
}
```

That lets text, variables, conditionals, and sections render uniformly. I would only introduce this if we own template parsing/rendering. If we use Mustache/Handlebars, I would not reimplement Composite just to show it.

**Interviewer:** You are naming many patterns. Is this over-engineered?

**Candidate:** It would be over-engineered if I introduced all of them before the change axes are real. My minimal production design is:

- `NotificationRequest` with Builder.
- `NotificationClient` Facade.
- `ProviderClient` interface.
- Adapter per provider SDK.
- Decorators for retry, metrics, idempotency, and audit.
- Factory for configured channel/provider selection.

I would defer Composite unless we own template internals. I would defer Abstract Factory unless provider families require multiple compatible collaborators. I would avoid Singleton; configured instances should be injected, testable, and tenant-aware.

**Interviewer:** Add a new WhatsApp channel and a new provider for SMS. What changes?

**Candidate:** For WhatsApp:

- Add `Channel.WHATSAPP`.
- Implement `WhatsAppRecipientValidator`.
- Implement `WhatsAppRenderer` if formatting differs.
- Implement `WhatsAppProviderAdapter`.
- Register a `WhatsAppProviderFamilyFactory`.
- Add configuration mapping tenant/channel to provider.

No change to `NotificationClient` send flow if registration is map-based:

```java
Map<Channel, ChannelPipeline> pipelines;
return pipelines.get(request.channel()).send(request);
```

For a second SMS provider:

- Add a new adapter.
- Add provider config.
- Optional: add a routing Strategy to choose provider by tenant, region, failover, or cost.

```java
interface ProviderRoutingStrategy {
    ProviderClient choose(NotificationRequest request, List<ProviderClient> candidates);
}
```

**Interviewer:** How do you test it?

**Candidate:** I would test at three levels:

1. Unit tests:
   - Builder rejects missing recipient/template/channel.
   - Renderer resolves required variables and fails on missing variables.
   - Provider adapters translate provider errors into stable result codes.
   - Retry decorator retries only retryable errors and stops at budget.

2. Contract tests:
   - Each provider adapter must pass the same `ProviderClientContract`.
   - Each channel pipeline must produce audit and metrics exactly once.

3. Concurrency/idempotency tests:
   - Two identical requests with the same idempotency key produce one provider call.
   - Retry after timeout does not double-send if idempotency result is known.

**Interviewer:** Final recap.

**Candidate:** I would keep the public API simple: `NotificationClient.send(NotificationRequest)`. Builder handles immutable request construction. The Facade hides the rendering/provider/audit subsystem. Provider SDKs are Adapters. Cross-cutting retry, metrics, idempotency, and audit are Decorators. Factories create registered channel/provider pipelines. Composite is only justified if we own template ASTs. I avoid Singleton and pattern soup; each pattern maps to a specific change axis.

---

## Scoring Rubric

Must say to pass:
- Stable public API with immutable request object.
- Provider SDKs hidden behind adapters.
- Patterns justified by change axes, not named for decoration.
- Testability and dependency injection instead of hard singletons.
- Extension path for new channel and provider.

Strong-hire signals:
- Separates Facade, Adapter, Decorator, Factory, and Strategy by intent.
- Rejects Composite/Abstract Factory until the problem earns them.
- Mentions idempotency, retries, audit, metrics, and provider error normalization.
- Defines contract tests for provider adapters.

Possible over-engineering:
- Creating one abstract factory per simple class.
- Adding Composite while delegating templates to a mature template engine.
- Using Singleton for SDK clients instead of injected lifecycle-managed clients.
- Letting product teams depend on provider SDK types.

Common interviewer objections:
- "This is too many patterns."
- "Why not just a switch statement?"
- "How do we add WhatsApp?"
- "What prevents duplicate sends?"
- "How do you test provider-specific behavior without real SMS/email?"

What to cut if time is short:
- Template AST / Composite.
- Provider routing Strategy.
- Deep retry-policy details.

What to deepen if interviewer is Staff/Principal-level:
- Idempotency under timeout and unknown provider outcome.
- Tenant-level provider routing, failover, and rate limits.
- Contract tests and plugin registration.
- Cost/security controls per channel.

## Time-Boxed Versions

30-minute version:
- Scope library, not distributed campaign system.
- Draw request object, facade, provider adapter, decorators.
- Explain extension for new channel.
- Mention tests and idempotency.

45-minute version:
- Add provider-family factory, retry strategy, template rendering, audit/metrics.
- Walk through WhatsApp/new-SMS-provider extension.
- Defend against pattern-soup pushback.

60-minute version:
- Add provider routing, tenant configuration, idempotency store, failure states, rate limiting, contract tests, and rollout plan for a new provider.

## Flawed Answer Repair

Weak answer:
- "I will use Factory, Abstract Factory, Builder, Singleton, Adapter, Decorator, Facade, Proxy, and Composite everywhere."

Why it fails:
- It optimizes for pattern naming, not design judgment. Principal-level LLD requires restraint.

Strong repair:
- "I will use Builder for request construction, Facade for the public client, Adapter for provider SDKs, Decorator for cross-cutting behavior, and Factory for configured channel/provider creation. I will defer Composite and Abstract Factory until the template/provider-family complexity earns them, and I will avoid Singleton in favor of dependency injection."
