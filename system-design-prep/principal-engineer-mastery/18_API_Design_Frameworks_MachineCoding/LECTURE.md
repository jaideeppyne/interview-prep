# Class 18 — API Design, Frameworks & Machine Coding

**Track:** LLD · **Duration:** ~4 hours · **Level:** Principal / Staff · **Code:** [`code/Main.java`](code/Main.java) (mini DI container)

> Goal: the "build something extensible" round. Principal candidates are expected to design clean **APIs** (REST/gRPC), understand **dependency injection** deeply enough to *build a container*, and ace **machine-coding** (a 90-minute working, extensible mini-system). This class ties Classes 11–17 into the skill of *designing for change*.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 45 min | REST API design (resources, verbs, status, versioning, pagination, idempotency) |
| B | 25 min | gRPC & API contracts; REST vs gRPC vs GraphQL recap |
| C | 45 min | Dependency Injection & IoC; build a mini container (runnable) |
| D | 35 min | Designing a mini framework / plugin architecture (extensibility) |
| E | 30 min | Machine coding: the rubric + a worked approach |
| — | 40 min | Code + exercises |

---

## A. REST API design

A great API is **predictable, consistent, evolvable**. Principal-level REST design:

**Resources & verbs.** Model **nouns** (resources), use HTTP **verbs** for actions:
| Verb | Use | Idempotent? | Safe? |
|------|-----|:-----------:|:-----:|
| GET | read | yes | yes |
| POST | create (server assigns id) / non-idempotent action | no | no |
| PUT | create/replace at a known id | yes | no |
| PATCH | partial update | no (usually) | no |
| DELETE | remove | yes | no |

- **URI design:** `/users/{id}/orders/{orderId}` — hierarchical, plural nouns, no verbs in paths (`/getUser` is wrong). Filtering/sorting via query params: `/orders?status=paid&sort=-createdAt`.
- **Status codes** (use them precisely): 200 OK, 201 Created (+ `Location`), 202 Accepted (async), 204 No Content, 400 Bad Request, 401 Unauthorized, 403 Forbidden, 404 Not Found, **412 Precondition Failed** (ETag/`If-Match` mismatch on update — RFC 9110), 409 Conflict (idempotency-key body mismatch, duplicate unique key, business-state conflict), 422 Unprocessable, 429 Too Many Requests, 500/503. Wrong status codes are a common signal of weak API sense.
- **Idempotency:** GET/PUT/DELETE are idempotent; make **POST idempotent** with an `Idempotency-Key` header (Class 09) so retries don't double-create.
- **Pagination:** offset/limit (simple, but drifts + slow deep pages) vs **cursor/keyset** (`?after=<cursor>` — stable, scalable; the principal choice for large/changing data). Return next-cursor + page metadata.
- **Versioning:** URI (`/v1/...`), header (`Accept: application/vnd.api.v2+json`), or query param. Prefer URI for simplicity; plan **backward-compatible evolution** (add fields, never remove/repurpose — Protobuf-style discipline). 
- **Errors:** consistent error envelope (`{code, message, details, traceId}`); never leak stack traces; include a correlation id (Class 10 tracing).
- **HATEOAS / hypermedia** (Richardson Maturity Model L3) — links in responses; rarely required but know it exists.
- **Filtering, partial responses (`?fields=`), rate limiting, auth (OAuth2/JWT), caching headers (ETag), content negotiation, bulk endpoints, async (202 + polling/webhook).**

> **Principal-level signals:** correct verb/status semantics, **cursor pagination**, **idempotency keys for POST**, **backward-compatible versioning discipline**, a consistent error envelope with a trace id, and knowing when *not* to be RESTful (an RPC-ish action endpoint is fine for a non-CRUD operation). Design the contract first; it drives the implementation.

---

## B. gRPC & contracts (recap of Class 02)

- **gRPC:** Protobuf-defined service contract → codegen for many languages; HTTP/2; unary + streaming; compact binary; strong schema **evolution** (number fields, never reuse tags). Internal microservices default.
- **GraphQL:** client picks fields; one endpoint; great for aggregating BFF screens; harder caching + query-cost control.
- **Choosing:** public/partner → REST; internal high-throughput/streaming → gRPC; client-driven field selection / many screens → GraphQL. (Full table in Class 02.)
- **Contract-first** design (OpenAPI/Protobuf) enables parallel client/server work, mocking, and validation — a principal practice.

---

## C. Dependency Injection & IoC — build a container

**Inversion of Control (IoC):** the framework, not your code, controls object creation and wiring. **Dependency Injection** is the most common IoC form: dependencies are **provided** to a class rather than constructed by it (Class 11 DIP).

**Injection styles:**
- **Constructor injection** (preferred): dependencies are `final`, the object is always valid, easy to test. 
- **Setter/field injection:** optional deps; field injection (`@Autowired` on a field) is convenient but hides dependencies and hurts testability — prefer constructor.

**Why DI:** testability (inject mocks), decoupling (depend on interfaces), single place to configure wiring, lifecycle/scopes (singleton/prototype/request), and cross-cutting concerns via proxies (AOP — logging/transactions).

**A container** maintains a **registry** of bindings (interface → implementation/provider), **resolves** a requested type by recursively constructing its dependencies (autowiring), manages **scopes** (cache singletons), and detects **cycles**. This is the core of Spring/Guice/Dagger.

```
 register(Service.class, ServiceImpl.class)
 register(Repo.class, InMemoryRepo.class)
 get(Service.class) -> sees ServiceImpl needs Repo -> resolves Repo -> InMemoryRepo
                    -> constructs ServiceImpl(repo) -> (singleton: cache it)
```

The runnable [`code/Main.java`](code/Main.java) is a **working mini DI container**: register bindings, autowire via the constructor (reflection), singleton scope, and cycle detection — built from scratch so you understand what Spring does.

> **Principal-level signals:** prefer **constructor injection** (valid objects, testable), explain **scopes** and **cycle detection**, and be able to **build a minimal container** (registry + reflective autowiring + singleton cache). Connect to DIP/OCP (Class 11) and Singleton-via-DI (Class 12).

---

## D. Designing a mini framework / plugin architecture

"Design an extensible X" (a tax calculator, a workflow engine, a validation framework, an e-commerce promotion engine). The goal is **Open/Closed at the framework level**: users add capabilities without modifying the core.

**Techniques:**
- **Plugin/SPI (Service Provider Interface):** define an interface; discover implementations at runtime (Java `ServiceLoader`, a registry, or DI). New plugin = new jar/class, zero core changes.
- **Strategy + Factory + Registry:** a registry maps a key → strategy; users register new strategies (the pattern behind most "rule engines").
- **Template Method / lifecycle hooks:** the framework owns the skeleton and calls user hooks (Hollywood Principle, Class 13).
- **Chain of Responsibility / middleware pipeline:** composable handlers (auth → validate → process) users can insert into (Class 13; the runnable middleware in Class 13's demo).
- **Events/Observer:** users subscribe to framework events.
- **Configuration over code:** declarative wiring (annotations/config) resolved by the container.

**Example — a validation framework:** `Validator<T>` interface; a `ValidationRegistry` mapping type → list of validators; users register custom validators; the engine runs all applicable validators and aggregates errors. Open/Closed: a new rule is a new `Validator`, never an edit to the engine.

> **Principal-level signals:** identify the **extension point** (the interface users implement), use a **registry + SPI** so additions are external, keep the **core closed**, and provide **lifecycle hooks**. The whole game is "where does change happen, and how do I let it happen without edits?"

---

## E. Machine coding — the rubric & approach

A 60–120 min exercise: build a **working, runnable, extensible** mini-system (e.g., Splitwise, a parking lot, a snake-&-ladder, an in-memory SQL/cache, a task scheduler). It's LLD under a clock with *executable* output expected.

**The rubric (what's scored):**
1. **Working code** — it compiles and runs the happy path + key edge cases.
2. **Clean OO model** — SOLID, right responsibilities, no god class (Class 11).
3. **Extensibility** — Strategy/State/interfaces at the variation points; the "add feature X" follow-up is cheap.
4. **Correctness & edge cases** — invariants, validation, error handling.
5. **Readability** — naming, small methods, structure (Class 11 clean code).
6. **Testability / a demo `main`** — a driver showing it works (like every `code/Main.java` here).
7. (Bonus) thread-safety, a few unit tests.

**The 90-minute approach:**
```
0–10  min: clarify scope, list FRs, pick what's in/out. Write assumptions.
10–25 min: sketch entities + interfaces (the model). Identify variation points.
25–75 min: implement core happy path first; keep it running incrementally.
75–85 min: edge cases, validation, a demo main with output.
85–90 min: quick refactor pass; note extensions you'd add with more time.
```
- **Build the simplest thing that runs, then extend.** Don't gold-plate; a running 70% beats a broken 100%.
- **Interfaces at variation points** so the inevitable "now add Y" is a new class.
- **A `main`/driver** that prints behavior is your proof (and what every demo in this course does).

> **Principal-level signals:** working + clean + extensible, in that priority; commentary on trade-offs and "what I'd add next"; in-memory data structures over real DBs (it's an OO exercise); a runnable demo. Use the patterns deliberately and name them.

---

## Common pitfalls

1. Verbs in REST paths (`/createUser`) and wrong status codes.
2. Offset pagination for large/changing datasets (drift, slow deep pages) — use cursors.
3. Non-idempotent POST with no idempotency key → duplicate creates on retry.
4. Breaking API changes (removing/repurposing fields) instead of additive evolution.
5. Field/setter injection everywhere (hidden deps, untestable) instead of constructor injection.
6. A "framework" that requires editing the core to add a feature (not Open/Closed).
7. Machine coding: over-designing the model before anything runs; ending with broken code.
8. No demo/driver → can't prove it works.

---

## Interview drill-down Q&A

1. **"Design a REST endpoint to create an order idempotently."** `POST /orders` with an `Idempotency-Key` header; server dedupes by key (returns the original 201/200); 409 on a key reused with a different body.
2. **"Offset vs cursor pagination?"** Offset is simple but drifts and slows on deep pages; cursor/keyset (`?after=token`) is stable under inserts and scales — use it for large/changing data.
3. **"How do you version an API without breaking clients?"** URI/header versioning + additive, backward-compatible evolution (add fields, never remove/repurpose); deprecate with timelines.
4. **"Which status code for a version conflict on update?"** 412 Precondition Failed (`If-Match` / ETag mismatch — RFC 9110). Reserve 409 for idempotency-key body mismatch and business-state conflicts, not optimistic-lock failures.
5. **"Constructor vs field injection?"** Constructor: dependencies explicit + final + valid object + testable; field injection hides deps and needs reflection/framework to test. Prefer constructor.
6. **"What does a DI container do?"** Holds bindings (interface→impl), resolves a type by recursively autowiring its constructor deps, manages scopes (singleton/prototype), detects cycles.
7. **"How do you make a framework extensible without core edits?"** Define an SPI/interface as the extension point + a registry/ServiceLoader; users add implementations externally; keep the core closed (OCP).
8. **"REST vs gRPC vs GraphQL?"** Public→REST; internal high-throughput/streaming→gRPC; client-driven field selection/aggregation→GraphQL (Class 02 table).
9. **"How do you handle long-running operations in REST?"** 202 Accepted + a status resource to poll, or a webhook/callback on completion.
10. **"Machine coding priorities?"** Working > clean > extensible; happy path first and keep it running; interfaces at variation points; a demo main as proof.
11. **"How do you detect a DI cycle?"** Track the in-progress resolution set; if you re-enter a type already being constructed, throw a clear circular-dependency error.
12. **"Design an extensible discount/promotion engine."** `PromotionRule` interface + a registry; the engine applies all matching rules; a new promo is a new rule class — never an engine edit.

---

## Practice exercises

1. Design the full REST API for a library system (books, members, loans): resources, verbs, status codes, pagination, idempotent checkout, and versioning plan.
2. Extend the runnable mini DI container with prototype scope and `@Named` qualifiers to disambiguate multiple impls of an interface.
3. Build a validation framework with a `Validator<T>` SPI + registry; register two custom validators and run them, aggregating errors.
4. Machine-coding drill (90 min, timed): build an in-memory key-value store with TTL, `get/set/delete`, and a pluggable eviction Strategy; include a demo main.
5. Design a plugin-based notification framework where new channels are added via ServiceLoader without touching the dispatcher.

---

## Further reading

- *RESTful Web APIs*, Richardson & Amundsen; the Richardson Maturity Model; Google/Microsoft/Stripe API design guides.
- gRPC + Protobuf docs (contract-first, schema evolution); OpenAPI/Swagger.
- Spring Framework reference (IoC container, scopes, AOP); Guice/Dagger docs (compile-time DI).
- *Dependency Injection*, Mark Seemann; Martin Fowler, "Inversion of Control Containers and the Dependency Injection pattern."
- Java `ServiceLoader` / SPI docs; *Effective Java* (constructor injection, builders, interfaces).
- See [`code/Main.java`](code/Main.java) for the runnable mini DI container (registry + reflective constructor autowiring + singleton scope + cycle detection).

---

## Graded Interview Exercise Addendum

Use this after the practice exercises. Treat it as the deliverable for a timed mock, not as extra reading.

### Timed exercise

45 minutes. Produce the smallest complete answer that preserves the core invariant of this module.

### Expected artifacts

- Scope and non-goals.
- Requirements and constraints.
- Back-of-the-envelope estimate or complexity analysis.
- API, class model, or operation contract.
- Data model and ownership boundaries.
- Architecture or object interaction diagram.
- Bottleneck table.
- Failure-mode table.
- Observability, test, or validation plan.
- Trade-off recap with one explicit alternative rejected.

### Passing criteria

- The main invariant is stated explicitly.
- The design handles the happy path and at least two realistic failures.
- The API/data model/class model is concrete enough to implement.
- The answer has one clear trade-off, not a list of technologies.
- The candidate can cut scope if interrupted.

### Strong-hire criteria

- Quantifies the design or complexity before optimizing.
- Defends a decision under pushback.
- Names migration, rollback, cost, security, or operability where relevant.
- Identifies what changes at 10x scale or stricter correctness.
- Includes a recovery plan for a wrong first answer.

### Red flags

- Starts drawing components before clarifying the invariant.
- Uses a tool, pattern, queue, cache, or consensus without explaining why.
- Ignores failure modes, testing, and observability.
- Gives a memorized answer that does not adapt to the prompt.
- Cannot explain what to cut in a shorter interview.

### Model answer outline

1. One-sentence framing.
2. Requirements and non-goals.
3. Estimate or complexity bound.
4. Core design.
5. Deep dive into the hardest mechanism.
6. Failure/operability plan.
7. Trade-off recap and alternative rejected.
