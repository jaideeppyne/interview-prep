# API Design, DI/IoC, Framework Extensibility & Machine-Coding — Principal/Staff Deep Dive

> Interview-only material, one level above standard LLD prep. Fundamentals (HTTP basics, what a class is, basic SOLID)
> assumed known. This is about **designing for change** and **executing the machine-coding round** at L6/L7 altitude.

---

## The Machine-Coding 90-Minute Playbook

The round is graded on: **working > clean > extensible**. A clean, extensible design that doesn't run scores below
an ugly thing that runs. Optimize for *something demoable at every checkpoint*.

**Timebox (90 min):**

| Min | Phase | Output | Trap to avoid |
|-----|-------|--------|---------------|
| 0–8 | Clarify + nail scope | 3–5 core entities, 4–6 ops, explicit non-goals stated aloud | Designing for requirements they didn't ask for |
| 8–15 | Domain model + interfaces | Entities, repository interface, service interface, enums | Starting with frameworks/DB instead of domain |
| 15–25 | **Vertical slice #1** | ONE end-to-end op working with in-memory store + a `main()`/test that prints output | Building all entities before any flow runs |
| 25–70 | Remaining ops, one vertical slice at a time | Each commit leaves the system runnable | Big-bang integration at the end |
| 70–82 | Extensibility seam + 1 edge case | Strategy/SPI for the axis they'll push on; concurrency or validation | Adding seams nobody asked about |
| 82–90 | Tests + dry-run narration | 2–3 unit tests on core logic; talk through extension | Silent coding; no demonstration |

**Rules of execution:**
- **In-memory first.** `ConcurrentHashMap` as the repo behind a `Repository` interface. Never touch a real DB; the
  interface *is* the extensibility story ("swap for JDBC impl, nothing else changes").
- **Keep it running.** After each op, run `main()` / a test. Green at every step. If you're 60 min in and nothing
  runs, you are failing regardless of design quality.
- **Narrate trade-offs as you cut them.** "I'm using optimistic locking via a version field; pessimistic would need a
  lock manager I'll skip for time." This is what separates L6 from L4 in the *same* code.
- **One extensibility axis, done well.** Pick the axis the problem screams (payment methods, notification channels,
  discount rules) and make it OCP via Strategy + a registry. Don't gold-plate the other axes.

**Scoring rubric (what the bar-raiser checks):**
1. Does it run and produce correct output for the happy path + 1–2 edge cases? (gate)
2. Is the domain model coherent? Names mean things, no god class, no anemic-yet-leaky models.
3. Is there a clear seam for the obvious change, demonstrated by *adding* a variant live without editing existing code?
4. Concurrency / idempotency / validation handled where it matters, *skipped explicitly* where it doesn't.
5. Tests on the logic that can actually break.

> Staff signal: you state the rubric back to the interviewer ("I'll prioritize a working vertical slice, then the
> extension axis around X") and then *self-narrate against it*.

---

## Killer Follow-Up Questions & Model Answers

**1. How do you make POST idempotent?**
Client sends `Idempotency-Key: <uuid>`. Server stores `(key → hash(request body), response, status)` in a dedup table
with TTL. On retry with same key + same body hash → replay stored response (200/201). Same key + *different* body →
`409 Conflict` (key reuse violation). First request must persist the key *and* the result in the same transaction (or
use a "reserved" row to fence concurrent retries). The natural-key alternative: dedup on a business key (e.g.
`orderId`), but explicit keys decouple retries from business semantics.

```
POST /payments  Idempotency-Key: 3f2a...
-> store key+bodyHash, charge, return 201 + stored
Retry same key+body -> 201 replayed (no double charge)
Same key, body differs -> 409 {error:"idempotency_key_reuse"}
```

**2. Cursor vs offset pagination?**
Offset (`LIMIT 20 OFFSET 10000`) is simple but (a) **drifts**: inserts/deletes between pages shift rows → dup or
skipped items; (b) **deep-page cost**: DB scans+discards `OFFSET` rows → O(offset). Cursor (keyset): `WHERE (sort_key,
id) > (:lastKey, :lastId) ORDER BY sort_key, id LIMIT 20`. Cursor is stable under concurrent writes and O(limit) via
index. Cost: no random page jumps, no total count for free. Use cursor for feeds/large sets; offset only for small,
bounded, admin-style tables. Encode the cursor opaque (base64 of sort_key+id) so clients can't construct it.

**3. How do you version an API without breaking clients?**
Default to **additive, backward-compatible** evolution: new optional fields, new endpoints, new enum values clients
must tolerate. **Never remove or repurpose** an existing field's meaning. Reserve major version bumps (`/v2`, or
`Accept: application/vnd.x.v2+json`) for genuinely breaking shape changes, and run v1/v2 in parallel with a deprecation
window + sunset header. Tolerant reader pattern on consumers. URI versioning is most visible; media-type versioning is
cleaner but less ops-friendly. Pick one and be consistent.

**4. Status codes — get them exactly right.**
- `201 Created` — synchronous create succeeded; return `Location` + body.
- `202 Accepted` — accepted for async processing, not done yet; return a status resource URL.
- `412 Precondition Failed` — optimistic concurrency failure (`If-Match` / ETag mismatch on update — RFC 9110).
- `409 Conflict` — idempotency-key body mismatch, duplicate unique key, business-state conflict (e.g., copy already on loan).
- `422 Unprocessable Entity` — syntactically valid JSON but semantically invalid (business rule fails). `400` is for
  malformed/unparseable.
- `429 Too Many Requests` — rate limited; include `Retry-After` and rate-limit headers.

**5. REST vs gRPC vs GraphQL — how do you choose?**
REST: public/partner APIs, cacheable, broad tooling, resource-shaped. gRPC: internal service-to-service, low latency,
streaming, strict contracts (protobuf), polyglot codegen. GraphQL: client-driven aggregation over many backends,
mobile bandwidth, avoiding over/under-fetching — at the cost of caching difficulty, N+1 risk (needs dataloader), and
harder rate limiting (query cost analysis). Decision driver = **who the consumer is and who controls the contract**.

**6. Long-running operation over HTTP?**
`POST /jobs` → `202 Accepted` + `Location: /jobs/{id}`. Client polls `GET /jobs/{id}` → `{status: PENDING|RUNNING|
SUCCEEDED|FAILED, result?}`, or register a **webhook** for push completion. The op resource is first-class so it
survives client disconnect and supports retries/cancellation (`DELETE /jobs/{id}`). Never hold the request open for
minutes.

**7. What does a DI container actually do?**
Four jobs: (a) **registry** of type → provider bindings; (b) **recursive autowiring** — to build A it resolves A's
constructor deps, recursively, depth-first; (c) **scope management** — singleton/prototype/request/session lifecycles
and caching of singletons; (d) **cycle detection** — track the in-progress resolution stack; if a type reappears,
throw (or break via lazy proxy). It inverts control: objects declare *what* they need, the container decides *how* to
build and wire them.

**8. Constructor vs field injection?**
Constructor injection: dependencies are explicit, the object is **immutable and always valid** (no half-constructed
state), and it's **trivially testable** (`new Service(mockRepo)` with zero framework). Field/`@Autowired`-on-field:
hides deps, allows NPEs from missing wiring, requires reflection or the container to test, and enables circular deps to
sneak in. Staff answer: constructor injection always; field injection is a code smell that signals a class with too
many deps.

**9. Singleton-via-DI vs Singleton pattern?**
GoF Singleton (static `getInstance()`) hardcodes the global, can't be mocked, couples every caller to the concrete
type, and breaks under classloaders/tests. "Singleton" as a DI **scope** gives you one instance *managed by the
container*, injected via interface — same single-instance guarantee, but swappable, mockable, and lifecycle-controlled.
Singleton-the-scope: good. Singleton-the-pattern: avoid.

**10. How do you build a framework others extend without forking?**
Define an **SPI** (interface in your core), discover impls via `ServiceLoader` reading `META-INF/services/<iface>`, and
keep a **registry** keyed by a discriminator. Core code depends only on the SPI; plugins live in separate jars on the
classpath. This is OCP at the *framework* boundary: new behavior = new jar, **zero edits to core**.

```java
public interface PaymentProcessor { boolean supports(String type); Receipt charge(Charge c); }
// plugin jar: META-INF/services/com.x.PaymentProcessor -> com.plugin.StripeProcessor
ServiceLoader.load(PaymentProcessor.class).forEach(p -> registry.put(p));
```

**11. How do cross-cutting concerns compose?**
A **middleware pipeline** = Chain of Responsibility. Each handler does pre-work, calls `next`, does post-work
(auth → rate-limit → logging → tracing → handler). Order matters and is explicit. Lets you add concerns without
touching handlers and short-circuit (auth rejects → never reaches handler).

```java
interface Middleware { Response handle(Request r, Chain next); }
// chain.next() invokes the next middleware or the terminal handler
```

**12. What's in an error response?**
A stable **error envelope**: `{ "error": { "code": "idempotency_key_reuse", "message": "...", "traceId": "abc-123",
"fields": {...} } }`. Machine-readable `code` (clients branch on it, never on `message`), human `message`, a
**trace/correlation id** that ties to logs/distributed traces, and field-level details for `422`. The trace id is
returned on *success* too (header) and propagated downstream (W3C `traceparent`).

**13. Where do auth and rate limiting live?**
At the **gateway/edge**, not in each service: centralized authN (validate JWT/mTLS), coarse authZ, and rate limiting
(token bucket per API key) before traffic hits services. Services still enforce fine-grained authZ (resource
ownership) because the gateway can't know domain rules. Defense in depth: edge does the cheap, broad checks; service
does the contextual ones.

**14. How do you rate limit fairly across tenants?**
Token bucket per key (refill rate = sustained limit, bucket size = burst). Distributed: Redis with atomic
Lua check-and-decrement, or a sliding-window-counter. Return `429` + `Retry-After` + `X-RateLimit-Remaining`. For
fairness under contention, add per-tenant quotas so one noisy tenant can't starve others (separate buckets, or
weighted fair queueing).

**15. PUT vs PATCH, and is PUT really idempotent?**
PUT = full replace, idempotent (same body N times = same end state). PATCH = partial; idempotent *only if* the patch is
absolute (set field = X), **not** if it's relative (`increment by 1`). JSON Merge Patch is idempotent; JSON Patch with
`add` to an array is not. Say this — most candidates claim "PATCH is non-idempotent" without the nuance.

---

## Interviewer Pushback → Your Defense

**1. "Just use offset pagination, it's simpler."**
Fine for a bounded admin table. For a feed with concurrent writes, offset gives duplicated/skipped rows on page
boundaries and O(offset) deep-page scans. Cursor is O(limit) and stable. I'll start offset only if the set is small and
static, and call out the migration path.

**2. "Why not just bump to /v2 for this new field?"**
A new optional field is backward-compatible — existing clients ignore it. Bumping the major version forces every client
to migrate and doubles our maintenance surface for nothing. I reserve /v2 for shape-breaking changes only.

**3. "Idempotency keys are over-engineering for a create."**
Without them, a client timeout + retry double-charges. The cost is one dedup table with TTL; the failure mode is real
money. I'd keep it for any non-idempotent side-effecting POST (payments, orders), skip it for pure reads.

**4. "Your DI container is overkill — just `new` the objects."**
For a 3-class toy, yes. The container earns its keep when wiring graphs get deep, scopes diverge (singleton repo,
request-scoped context), and tests need to swap impls. I'd still hand-wire in `main()` for the machine-coding scope and
*describe* the container — don't build a framework when asked for an app.

**5. "ServiceLoader is magic — why not a switch on type?"**
A switch means every new type edits core code (OCP violation) and the core must compile-depend on every impl.
ServiceLoader lets a plugin jar register itself with zero core changes. The "magic" is one well-understood JDK
mechanism, and I can make discovery explicit by logging registered providers at startup.

**6. "Constructor injection with 8 args is ugly."**
The ugliness is the *signal*: that class has 8 responsibilities. The fix is decomposition or a parameter object, not
hiding the deps with field injection. Field injection makes the same problem invisible and untestable.

**7. "GraphQL would let the client get exactly what it wants — use it everywhere."**
Over-fetching isn't our pain here, and GraphQL costs us HTTP caching, brings N+1 (needs dataloader), and makes rate
limiting a query-cost problem. For a public CRUD API, REST + sparse fieldsets (`?fields=`) gets 90% of the benefit at
10% of the complexity.

**8. "Why an error envelope? Just return a string."**
A string forces clients to parse human text and breaks when we reword it. A stable `code` lets clients branch
reliably, the `traceId` ties a user's report to our logs, and field errors drive form UIs. The envelope is the
*contract* — graceful, additive evolution depends on it.

---

## L5 vs L7 Answer Deltas

**1. Pagination.**
L5: "Use `LIMIT/OFFSET`." L7: "Cursor/keyset for feeds — stable under writes, O(limit); offset only for small static
tables. Cursor is opaque-encoded so the scheme stays evolvable."

**2. Extensibility.**
L5: "Add an `if/switch` for the new payment type." L7: "SPI + ServiceLoader registry so new types are new jars, zero
core edits. OCP at the framework boundary, with a fallback/`supports()` contract."

**3. Versioning.**
L5: "Make a `/v2`." L7: "Additive evolution by default; major bump only for breaking shape changes, run in parallel
with a sunset header and deprecation window. Consumers are tolerant readers."

**4. Idempotency.**
L5: "The DB unique constraint stops dupes." L7: "Idempotency-Key with body-hash dedup, 409 on key reuse with different
body, persisted atomically with the result to fence concurrent retries; TTL for cleanup."

**5. DI.**
L5: "`@Autowired` the field." L7: "Constructor injection for immutability/testability; container = registry + recursive
autowiring + scopes + cycle detection. Singleton as a *scope*, never the GoF pattern."

**6. Error handling.**
L5: "Return 500 with a message." L7: "Typed error envelope with machine-readable code + traceId propagated via W3C
traceparent; precise codes (409/422/429); never leak stack traces."

**7. Machine-coding approach.**
L5: "Code all entities, then wire them." L7: "Vertical slice first, runnable at every checkpoint, one extensibility
axis done well, the rest explicitly scoped out and narrated against the rubric."

---

## Design Drills (worked)

### Drill 1 — Idempotent create endpoint
`POST /orders`, header `Idempotency-Key`. Flow:
```
1. key = header; if missing -> 400.
2. row = dedupStore.getOrReserve(key)   // atomic putIfAbsent of a RESERVED marker
3. if row existed:
     if row.bodyHash != hash(body) -> 409 (key reuse, different body)
     if row.status == DONE -> replay row.response (201/200)
     if row.status == RESERVED -> 409/425 "in progress, retry"   // concurrent retry fenced
4. else (we reserved it):
     create order in same txn; row.bodyHash, row.response, status=DONE committed atomically
     return 201 + Location
```
Key points to say: reservation row fences concurrent duplicate requests; body-hash distinguishes legit replay from
key-reuse abuse; TTL on keys; the dedup write and the domain write share one transaction (or use an outbox if the
charge is external).

### Drill 2 — Plugin extension point for a rules/validation engine
Core defines the SPI; rules are discovered, ordered, and composed. Each rule is closed for modification; adding a rule
= adding a class/jar.
```java
public interface ValidationRule {
    boolean appliesTo(Context ctx);         // gate
    int order();                            // deterministic composition
    Result validate(Order o, Context ctx);  // PASS | FAIL(code,msg) | SKIP
}
public final class ValidationEngine {
    private final List<ValidationRule> rules;            // injected, sorted by order()
    ValidationEngine(List<ValidationRule> rules){ this.rules = rules.stream()
        .sorted(comparingInt(ValidationRule::order)).toList(); }
    public List<Result> run(Order o, Context ctx){
        return rules.stream().filter(r -> r.appliesTo(ctx))
                   .map(r -> r.validate(o,ctx)).filter(Result::isFailure).toList();
    }
}
// discovery: ServiceLoader.load(ValidationRule.class) OR DI collects all beans of the type
```
Say: fail-fast vs collect-all is a policy flag; rules are pure (no side effects) so they're trivially testable and
reorderable; `appliesTo` keeps rules decoupled from a central dispatch switch.

### Drill 3 — Minimal DI resolve with cycle detection
```java
class Container {
  private final Map<Class<?>, Class<?>> bindings = new HashMap<>();   // iface -> impl
  private final Map<Class<?>, Object> singletons = new HashMap<>();
  <T> void bind(Class<T> iface, Class<? extends T> impl){ bindings.put(iface, impl); }

  <T> T resolve(Class<T> type){ return resolve(type, new ArrayDeque<>()); }

  @SuppressWarnings("unchecked")
  private <T> T resolve(Class<T> type, Deque<Class<?>> stack){
    if (singletons.containsKey(type)) return (T) singletons.get(type);
    if (stack.contains(type))
        throw new IllegalStateException("Cycle: " + stack + " -> " + type);
    stack.push(type);
    Class<?> impl = bindings.getOrDefault(type, type);
    Constructor<?> ctor = impl.getDeclaredConstructors()[0];          // pick the wired ctor
    Object[] args = Arrays.stream(ctor.getParameterTypes())
                          .map(p -> resolve(p, stack)).toArray();     // recursive autowiring
    Object instance;
    try { ctor.setAccessible(true); instance = ctor.newInstance(args); }
    catch (Exception e){ throw new RuntimeException(e); }
    stack.pop();
    if (impl.isAnnotationPresent(Singleton.class)) singletons.put(type, instance);
    return (T) instance;
  }
}
```
Narrate: `stack` is the in-progress resolution path → O(1)-ish cycle check; singletons cached after first build;
extend with scopes by keying the cache per-scope (request thread-local). Lazy proxies would let you *break* a cycle
instead of failing — mention but don't build it.

---

## Curveballs & "Extend the Design"

1. **"Add a new resource type (e.g. refunds) without touching orders."** New aggregate, own repo behind the existing
   `Repository<T>` interface, own service, own routes. Shared concerns (auth, idempotency) already live in middleware →
   no edits to existing code.

2. **"Support a new auth scheme (API key alongside JWT)."** Auth is a middleware + a `Authenticator` SPI with
   `supports(request)`; add an `ApiKeyAuthenticator` impl, register it. The chain tries each → first that supports wins.
   Zero edits to handlers.

3. **"Add a new notification channel (SMS) via ServiceLoader."** `NotificationChannel` SPI with `supports(Channel)`.
   Drop an `SmsChannel` jar, `META-INF/services` entry; registry picks it up at startup. Existing channels untouched.

4. **"Make the request context request-scoped, repo singleton."** Container scopes: repo bound `@Singleton` (one
   instance cached), `RequestContext` bound prototype/request-scope (new per request via a thread-local or per-request
   child container). Show the cache is keyed by scope.

5. **"Now the create must be async."** Switch the endpoint to `202 + Location: /jobs/{id}`, enqueue a command, return
   the job resource. Idempotency-Key now dedups *job submission*; the worker is at-least-once so the downstream effect
   must itself be idempotent.

6. **"Add a bulk endpoint."** `POST /orders:batch` with per-item results (`207 Multi-Status`-style envelope:
   `[{index, status, body|error}]`). Partial success is explicit; one bad item doesn't fail the batch. Apply per-item
   idempotency keys.

7. **"A plugin needs to short-circuit the whole pipeline."** That's the Chain of Responsibility contract: a middleware
   returns a response *without* calling `next` (e.g., rate-limiter returns 429). Document that handlers must be safe to
   skip; order the chain so security short-circuits run first.

---

## Instant Red Flags (+ fixes)

- **Verbs in REST paths** (`/getUser`, `/createOrder`, `/users/123/delete`). → Resources + HTTP verbs:
  `GET /users/123`, `POST /orders`, `DELETE /users/123`. Verbs only for true RPC actions (`POST /orders/123:cancel`).
- **Breaking changes shipped silently** (removing a field, changing a type, repurposing meaning). → Additive only;
  deprecate with sunset headers; major bump + parallel run for real breaks.
- **Field injection everywhere** (`@Autowired` on privates). → Constructor injection; hidden deps and untestable
  classes are the smell.
- **Framework that needs core edits for every new plugin** (central `switch` on type). → SPI + ServiceLoader/registry;
  OCP at the boundary.
- **Over-designing before anything runs** (abstract factories, generics, config DSL, no working flow at min 60). →
  Vertical slice first; earn abstractions after the second concrete case.
- **Returning 200 for everything** (errors in a 200 body). → Correct status codes; envelope with code + traceId.
- **Catch-and-swallow / leaking stack traces to clients.** → Typed errors, log with traceId, return safe envelope.
- **Mutable shared singletons with no concurrency story.** → Immutable config, `ConcurrentHashMap`, or explicit
  locking; state the choice.

---

## Memorize-Cold Cheat Sheet

**HTTP verbs — safe (no state change) / idempotent (N calls = 1 effect):**

| Verb | Safe | Idempotent | Use |
|------|------|-----------|-----|
| GET | yes | yes | read |
| HEAD | yes | yes | metadata |
| PUT | no | yes | full replace |
| DELETE | no | yes | remove (404 vs 204 on repeat = policy) |
| PATCH | no | only if absolute | partial update |
| POST | no | no (unless Idempotency-Key) | create / action |

**Status codes:** 200 ok · 201 created(+Location) · 202 accepted(async) · 204 no content · 400 malformed · 401 unauth ·
403 forbidden · 404 not found · 412 precondition-failed(ETag/If-Match) · 409 conflict(idempotency-body-mismatch/dup/state) · 422 semantic-invalid · 429 rate-limited(+Retry-After) ·
500 server · 503 unavailable.

**Pagination:** offset = simple, drifts, O(offset) deep cost. cursor/keyset = stable, O(limit), opaque-encoded, no random jump/total.

**REST vs gRPC vs GraphQL:**

| | REST | gRPC | GraphQL |
|---|------|------|---------|
| Best for | public/partner, cacheable | internal svc-to-svc, low latency, streaming | client-driven aggregation |
| Contract | OpenAPI | protobuf (strict) | schema |
| Caching | HTTP-native | weak | hard (POST) |
| Pain | over/under-fetch | browser support | N+1, query-cost limiting |

**DI container = ** registry + recursive autowiring + scope mgmt (singleton/proto/request) + cycle detection. Constructor injection. Singleton = scope, not pattern.

**SPI/plugin recipe:** core interface → `META-INF/services/<iface>` → `ServiceLoader.load` → registry keyed by `supports()`. New behavior = new jar, zero core edits (OCP at the boundary).

**Idempotent POST:** `Idempotency-Key` → store key+bodyHash+response, TTL. Same key+body → replay. Same key+diff body → 409. Persist atomically with the effect; reservation row fences concurrent retries.

**Async op:** `202` + `Location: /jobs/{id}` → poll status resource or webhook → DELETE to cancel.

**Error envelope:** `{error:{code, message, traceId, fields}}` — branch on `code`, propagate traceId (W3C traceparent).

**Machine-coding rubric:** working > clean > extensible. Vertical slice first, runnable at every checkpoint, one extensibility axis done well, narrate trade-offs against the rubric.
