# RAPID-FIRE Q&A — API Design, DI/IoC, Framework Extensibility & Machine Coding
## Tag Guide

Approximate distribution: ~85% `[must]`, ~12% `[deep]`, ~3% `[curveball]`.

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

> FAANG Principal/Staff LLD flashcard bank. Cover the answer, recall, then check. Each answer is 1-3 sentences.

---

## REST API Design

**Q [must]:** What makes an API "RESTful" beyond using HTTP verbs?
**A:** Resources identified by URIs, a uniform interface, statelessness (no server-side session per request), and ideally HATEOAS where responses link to valid next actions. Most "REST" APIs are really HTTP/JSON RPC and stop short of HATEOAS.

**Q [must]:** GET vs POST vs PUT vs PATCH vs DELETE — semantics in one line each?
**A:** GET reads (safe), POST creates/non-idempotent action, PUT replaces the full resource (idempotent), PATCH partially updates, DELETE removes (idempotent). "Safe" means no state change; "idempotent" means repeating yields the same end state.

**Q [must]:** Which HTTP methods are idempotent and which are safe?
**A:** Safe: GET, HEAD, OPTIONS. Idempotent: GET, HEAD, OPTIONS, PUT, DELETE. POST and PATCH are neither by default.

**Q [must]:** PUT vs PATCH — when do you choose each?
**A:** PUT when the client sends the complete resource representation and you replace it wholesale; PATCH when sending only the changed fields (or a JSON Patch/Merge Patch document). PUT is idempotent; PATCH usually is not unless designed to be.

**Q [must]:** Should resource names be nouns or verbs, singular or plural?
**A:** Nouns, plural collections: `/orders`, `/orders/{id}`. Verbs live in the HTTP method, not the path. Reserve verb-y endpoints only for actions that don't map to CRUD (`/orders/{id}:cancel`).

**Q [must]:** How do you model a sub-resource vs a query filter?
**A:** Use nested paths for ownership/containment (`/users/{id}/orders`) and query params for filtering/sorting/searching (`/orders?status=shipped&sort=-createdAt`). Don't put filters in the path.

**Q [must]:** When return 200 vs 201 vs 202 vs 204?
**A:** 200 OK with body for successful read/update; 201 Created (with Location header) for sync creation; 202 Accepted for async work queued; 204 No Content for success with empty body (e.g., DELETE).

**Q [must]:** 400 vs 401 vs 403 vs 404 vs 409 vs 412 vs 422?
**A:** 400 malformed request, 401 not authenticated, 403 authenticated but not authorized, 404 resource missing, **412 precondition failed** (ETag/`If-Match` mismatch on update), 409 conflict (idempotency-key body mismatch, duplicate key, business-state conflict), 422 syntactically valid but semantically invalid (validation failure).

**Q [must]:** 429 and 503 — what do they signal and what header pairs with them?
**A:** 429 Too Many Requests (rate limited) and 503 Service Unavailable both should carry a `Retry-After` header so clients back off intelligently.

**Q [must]:** When return 500 vs 502 vs 504?
**A:** 500 unhandled server error, 502 bad response from an upstream/gateway dependency, 504 upstream timed out. 502/504 specifically indicate gateway/proxy-layer failures.

**Q [must]:** Should you ever return 200 with an error inside the body?
**A:** No for true REST — it breaks caching, monitoring, and client error handling. GraphQL is the notable exception (200 + `errors` array) because it multiplexes partial successes.

**Q [must]:** What is HATEOAS and why is it rarely used?
**A:** Hypermedia As The Engine Of Application State — responses embed links to next valid transitions so clients navigate dynamically. Rarely used because it adds complexity and most clients hardcode flows; still useful for workflow/state-machine APIs.

**Q [must]:** How should error responses be structured?
**A:** Consistent machine-readable envelope: a stable error `code`, human `message`, optional `details`/`fields`, and a `traceId`. RFC 7807 `application/problem+json` is the standard shape.

**Q [must]:** What is content negotiation?
**A:** Client sends `Accept` (desired response type) and `Content-Type` (request body type); server picks a representation. Enables versioning via media types and multi-format (JSON/protobuf) responses.

**Q [must]:** How do you support partial responses / field selection?
**A:** A `fields=id,name,email` query param (sparse fieldsets) lets clients trim payloads, reducing bandwidth and over-fetching without GraphQL.

**Q [must]:** What HTTP caching headers matter for API design?
**A:** `Cache-Control` (max-age, no-store, private/public), `ETag` + `If-None-Match` for conditional GETs (304), and `Last-Modified` + `If-Modified-Since`. ETags also enable optimistic concurrency on writes.

**Q [must]:** How does ETag enable optimistic concurrency control?
**A:** Client reads resource + ETag, sends it back as `If-Match` on update; server returns 412 Precondition Failed if the resource changed meanwhile, preventing lost updates.

**Q [must]:** What is the difference between authentication and authorization in API design?
**A:** Authentication verifies identity (who you are — 401 on failure); authorization verifies permissions (what you may do — 403 on failure). Keep them as separate middleware layers.

**Q [must]:** Bearer token vs API key vs mTLS — when each?
**A:** Bearer/OAuth2 JWT for user-delegated access, API keys for simple server-to-server identification (not strong auth), mTLS for high-trust service-to-service where both ends present certificates.

**Q [must]:** How do you design a bulk/batch endpoint?
**A:** `POST /resources:batchCreate` taking an array, returning per-item status (often 207 Multi-Status), so partial failures are reported individually rather than failing the whole batch.

**Q [must]:** Why prefer `POST /search` over a huge GET query string?
**A:** GET URLs have length limits (~2-8KB) and complex filters don't encode cleanly; a search POST with a JSON body handles rich queries. Trade-off: you lose HTTP caching and pure GET semantics.

---

## Pagination & Versioning

**Q [must]:** Offset/limit pagination — how it works and its main flaw?
**A:** `?offset=40&limit=20` skips N rows then takes M. Flaws: O(N) scan cost on deep pages, and items shift if rows are inserted/deleted between requests (duplicates or skips).

**Q [must]:** Cursor (keyset) pagination — how it works and why it's better at scale?
**A:** Client passes an opaque cursor encoding the last-seen sort key (`WHERE id > :lastId ORDER BY id LIMIT 20`). Constant-time per page via index seek, and stable under concurrent inserts. Downside: no random page jumps and requires a stable sort key.

**Q [must]:** When is offset pagination still acceptable?
**A:** Small/bounded datasets, admin tables needing "jump to page N", or when total count and arbitrary page access matter more than scale.

**Q [deep]:** What should a cursor actually encode, and should it be opaque?
**A:** Encode the sort key(s) + direction + filter signature, base64'd and treated as opaque so clients don't parse it — letting you change the internal scheme without breaking them. Optionally sign it to prevent tampering.

**Q [deep]:** How do you paginate over data sorted by a non-unique column?
**A:** Use a composite cursor: the sort column plus a tiebreaker unique key (e.g., `(createdAt, id)`), so the keyset comparison is deterministic and no rows are dropped at boundaries.

**Q [must]:** How do you return pagination metadata?
**A:** Either a `Link` header (RFC 5988: rel="next"/"prev") or a JSON envelope `{ data: [...], page: { nextCursor, hasMore, total? } }`. Avoid computing exact `total` for cursor APIs — it's expensive.

**Q [must]:** What are the main API versioning strategies?
**A:** URI path (`/v1/orders`), header (`Accept: application/vnd.api.v2+json`), and query param (`?version=2`). Path versioning is most explicit/cache-friendly and most common; header versioning is "purest" REST but harder to test/debug.

**Q [must]:** What's a non-breaking change you can make without a version bump?
**A:** Adding optional fields, adding new endpoints, adding new optional query params, or relaxing validation. Clients must ignore unknown fields (tolerant reader pattern) for this to be safe.

**Q [must]:** What counts as a breaking change requiring a new version?
**A:** Removing/renaming a field, changing a type, tightening validation, changing default behavior, or altering error semantics. These break existing clients' assumptions.

**Q [must]:** How do you deprecate an API version gracefully?
**A:** Announce timeline, emit `Deprecation` and `Sunset` headers, log/monitor remaining callers, provide migration docs, then gradually 410 Gone. Never hard-cut without telemetry on usage.

**Q [must]:** How does semantic versioning apply to APIs vs libraries?
**A:** Libraries use full semver (major.minor.patch); public HTTP APIs typically expose only the major version in the URL and treat minor/patch as backward-compatible rolling changes.

---

## Idempotency

**Q [must]:** What is idempotency and why does it matter for APIs?
**A:** An operation is idempotent if performing it multiple times has the same effect as once. It matters because networks retry — clients can't tell a lost-response from a failed request, so safe retries prevent duplicate charges/orders.

**Q [must]:** How do you make a POST idempotent?
**A:** Require an `Idempotency-Key` header (client-generated UUID); server stores the key → response mapping and returns the cached result on replay instead of re-executing the side effect.

**Q [must]:** Walk through the server-side idempotency-key lifecycle.
**A:** On request, atomically insert the key (e.g., `INSERT ... ON CONFLICT`); if new, process and persist key→{status, response}; if existing-and-complete, return stored response; if existing-and-in-flight, return 409 or block until done.

**Q [deep]:** What's the race condition risk with idempotency keys and how do you fix it?
**A:** Two concurrent requests with the same key could both pass the "not seen" check and double-execute. Fix with a unique constraint / atomic upsert so only one wins; the loser waits or returns the in-progress state.

**Q [must]:** How long should idempotency keys be retained?
**A:** A bounded TTL (commonly 24h–7 days) matching the realistic retry window; long enough to cover client retries, short enough to bound storage. Document the window so clients don't reuse keys after expiry.

**Q [must]:** Should the idempotency key be scoped, and to what?
**A:** Scope it per endpoint + per authenticated client/account so one tenant's key can't collide with or hijack another's request, and the same key on a different operation isn't wrongly deduped.

**Q [must]:** What HTTP status do you return when a key is reused with a different request body?
**A:** 422 (or 409) — the key was already used for a different payload, signaling a client bug. The body fingerprint must match the original to safely replay.

**Q [must]:** Idempotency vs deduplication vs exactly-once — distinguish.
**A:** Idempotency makes repeated delivery harmless; deduplication detects and drops repeats; exactly-once is the (often unattainable) guarantee built by combining at-least-once delivery with idempotent processing.

**Q [must]:** How do you make a "transfer money" operation safe under retries?
**A:** Idempotency key on the request, persisted atomically with the ledger write in one transaction so the dedup record and the side effect commit or fail together. The response is cached against the key.

---

## gRPC & GraphQL

**Q [must]:** What is gRPC and when do you pick it over REST?
**A:** An RPC framework over HTTP/2 using Protobuf binary serialization with code-generated stubs. Pick it for low-latency, high-throughput internal service-to-service calls and streaming; REST/JSON stays better for public, browser-facing, human-debuggable APIs.

**Q [must]:** What are the four gRPC call types?
**A:** Unary (1 req/1 resp), server streaming (1 req/N resp), client streaming (N req/1 resp), and bidirectional streaming (N req/N resp over one connection).

**Q [must]:** Why is Protobuf efficient and how does it stay backward-compatible?
**A:** It's a compact binary format with field tags instead of names. Compatibility holds if you never reuse/renumber tags: add new fields with new tags, never remove required semantics — old readers skip unknown tags.

**Q [deep]:** What's the danger of removing a field number in Protobuf?
**A:** A later field could reuse that tag number and old serialized data would be misinterpreted. Mark removed fields `reserved` to prevent accidental reuse.

**Q [deep]:** How does HTTP/2 benefit gRPC?
**A:** Multiplexed streams over one TCP connection (no head-of-line blocking at the HTTP layer), binary framing, header compression (HPACK), and native bidirectional streaming.

**Q [must]:** Main downsides of gRPC?
**A:** Limited native browser support (needs gRPC-Web + proxy), binary payloads are hard to debug by eye, and it requires schema/codegen tooling. Load balancing needs L7 awareness since connections are long-lived.

**Q [must]:** What problem does GraphQL solve over REST?
**A:** Over-fetching and under-fetching: clients request exactly the fields they need in one round trip, avoiding multiple REST calls and fixed response shapes. Great for varied client UIs.

**Q [deep]:** What is the N+1 problem in GraphQL and how do you fix it?
**A:** Resolving a list then a nested field per item fires one query per item (N+1 DB hits). Fix with batching/caching via DataLoader, which coalesces per-tick requests into a single batched query.

**Q [must]:** Queries vs Mutations vs Subscriptions in GraphQL?
**A:** Queries read (parallel resolvers), Mutations write (executed serially to avoid races), Subscriptions push real-time updates over a persistent transport (typically WebSocket).

**Q [must]:** How does error handling differ in GraphQL?
**A:** It returns HTTP 200 with a partial `data` object plus an `errors` array, since one request can succeed for some fields and fail for others. Clients must inspect `errors`, not just the status code.

**Q [must]:** What are the security/operational risks of GraphQL?
**A:** Arbitrarily deep/expensive queries can DoS the server. Mitigate with query depth limits, complexity scoring/cost analysis, persisted queries (allowlist), and timeouts.

**Q [must]:** REST vs gRPC vs GraphQL — one-line decision guide?
**A:** REST for public/cacheable resource APIs, gRPC for internal high-performance/streaming RPC, GraphQL for client-driven aggregation across many data sources with flexible shapes.

---

## Dependency Injection & IoC

**Q [must]:** What is Inversion of Control (IoC)?
**A:** A design principle where the framework/container controls object creation and flow rather than your code calling concrete implementations directly. Dependency Injection is one way to implement IoC.

**Q [must]:** What is Dependency Injection in one sentence?
**A:** A pattern where an object receives its collaborators from the outside (injected) instead of constructing them itself, decoupling usage from instantiation.

**Q [must]:** Constructor vs setter vs field injection — trade-offs?
**A:** Constructor injection makes dependencies explicit, enables `final`/immutability, and guarantees a fully-initialized object — preferred. Setter injection suits optional deps. Field injection (reflection) is concise but hides dependencies, prevents immutability, and is hard to test without the container.

**Q [must]:** Why is constructor injection considered best practice?
**A:** It surfaces all required dependencies in the signature (impossible to construct an invalid object), supports final fields/thread-safety, and lets you unit-test with plain `new` and no DI framework.

**Q [must]:** What's the testability problem with field injection?
**A:** Private injected fields can't be set without reflection or the container, forcing you to spin up the framework or use `@InjectMocks` magic in tests instead of straightforward constructor calls.

**Q [must]:** What does a DI container actually do at a high level?
**A:** Reads registrations (type → implementation + lifetime), builds a dependency graph, resolves and instantiates objects in topological order injecting their dependencies, and manages their lifecycles/scopes.

**Q [must]:** What are the three common DI lifetimes/scopes?
**A:** Singleton (one instance per container), transient/prototype (new instance every resolve), and scoped/request (one per request or unit of work). Choosing wrong causes shared-state bugs or wasted allocations.

**Q [deep]:** What's the danger of injecting a scoped/transient bean into a singleton?
**A:** The singleton captures one instance forever (the "stale/captive dependency" problem), defeating the shorter scope. Fix with a provider/factory (`Provider<T>`, `ObjectFactory`) or proxy that resolves per use.

**Q [deep]:** How does a container detect circular dependencies?
**A:** During resolution it tracks the in-progress construction stack (or does a cycle check / topological sort on the graph); seeing a type already on the stack means a cycle, and it throws rather than recursing infinitely.

**Q [must]:** How can a framework still resolve a constructor-injection cycle — and should it?
**A:** It generally can't for constructor injection (neither object can be built first) and should fail fast. Setter/field injection or a lazy proxy can break the cycle, but a cycle usually signals a design smell to refactor (extract a third component / use events).

**Q [must]:** What is the Service Locator pattern and why is DI usually preferred?
**A:** Service Locator has code pull dependencies from a global registry (`Locator.get(Foo.class)`). It hides dependencies (they're not in the signature), couples code to the locator, and harms testability — DI pushes deps in instead.

**Q [must]:** How do containers handle multiple implementations of one interface?
**A:** Via qualifiers/named bindings (`@Qualifier("fast")`), primary/default markers, or injecting a collection/`List<T>` of all implementations (useful for strategy/plugin sets).

**Q [must]:** What is autowiring and what are its risks?
**A:** The container auto-resolves dependencies by type without explicit wiring. Risks: ambiguity with multiple candidates, "magic" that's hard to trace, and accidental coupling — explicit configuration is clearer at scale.

**Q [must]:** Eager vs lazy bean initialization — trade-off?
**A:** Eager (default for singletons) fails fast at startup if wiring is broken but slows boot; lazy defers creation until first use, speeding startup but surfacing misconfigurations later at runtime.

**Q [deep]:** How would you implement a minimal DI container?
**A:** A registry map of type→provider, a `resolve(type)` that reads constructor params reflectively, recursively resolves each param (with a visited-set for cycle detection), caches singletons, and instantiates. ~100 lines for the core.

**Q [must]:** What is the Composition Root?
**A:** The single place (near `main`/startup) where the entire object graph is wired up. Keeping all registration there means the rest of the app stays unaware of the container.

**Q [must]:** How does DI relate to the Dependency Inversion Principle (DIP)?
**A:** DIP says high-level modules depend on abstractions, not concretions; DI is the mechanism that supplies those abstractions' concrete implementations at runtime. They're related but distinct (principle vs technique).

---

## Framework Extensibility

**Q [must]:** What is the Java SPI (Service Provider Interface) mechanism?
**A:** A built-in plugin system: define an interface, providers ship implementations declared in `META-INF/services/<fqcn>`, and `ServiceLoader.load(Interface.class)` discovers and instantiates them at runtime via the classpath — no compile-time coupling.

**Q [must]:** API vs SPI — what's the distinction?
**A:** An API is the surface consumers call; an SPI is the contract third parties implement to plug into your framework (e.g., a JDBC `Driver`). API = "you call us", SPI = "we call you".

**Q [deep]:** How does ServiceLoader actually find implementations?
**A:** It scans the classpath for `META-INF/services/<interface-fqcn>` files, reads the listed implementation class names, and lazily instantiates each via its no-arg constructor. (Java 9+ modules use `provides ... with ...` in module-info.)

**Q [must]:** Limitations of ServiceLoader?
**A:** Requires a public no-arg constructor, no ordering/priority by default, no DI of dependencies into providers, and classpath-based discovery can be fragile in modular/OSGi or fat-jar setups (merge service files).

**Q [must]:** What is the Hollywood Principle and how does it relate to frameworks?
**A:** "Don't call us, we'll call you" — frameworks invoke your code at defined extension points (lifecycle hooks, callbacks), inverting control versus a library you call directly.

**Q [must]:** Library vs Framework — the core difference?
**A:** You call a library; a framework calls you. A framework owns the main control flow and main loop, invoking your plugged-in code at extension points (IoC), whereas a library is a passive toolbox.

**Q [must]:** What design patterns underpin plugin extensibility?
**A:** Strategy (swap algorithms), Template Method (fixed skeleton, overridable steps), Observer (event hooks), Factory/Abstract Factory (pluggable creation), and Chain of Responsibility (middleware pipelines).

**Q [must]:** How do you design a stable plugin/extension API?
**A:** Version the extension interface, prefer adding default methods (Java 8+) over new abstract methods to stay backward-compatible, isolate plugins (classloaders), and define clear lifecycle hooks (init/start/stop).

**Q [must]:** How do default methods on interfaces aid framework evolution?
**A:** They let you add new methods to an SPI/extension interface without breaking existing implementers, who inherit the default — critical for evolving public extension points.

**Q [must]:** How do middleware/interceptor chains work?
**A:** Each handler receives the request and a reference to the "next" handler, optionally does work before/after delegating — a Chain of Responsibility forming an onion of cross-cutting concerns (auth, logging, retries).

**Q [deep]:** How do you isolate plugins so one can't break the host?
**A:** Separate classloaders per plugin (avoids dependency clashes), sandbox via timeouts/resource limits, validate against a contract, and run risky plugins out-of-process. OSGi formalizes this with bundles.

**Q [must]:** What is the open/closed principle in the context of extensibility?
**A:** Software should be open for extension but closed for modification: new behavior is added via new plugins/strategies implementing an interface, not by editing core code. SPI is a concrete realization.

**Q [must]:** How would you let users register custom handlers at runtime vs compile time?
**A:** Compile-time: SPI/`ServiceLoader` or annotation scanning. Runtime: a registry with `register(key, handler)` plus dynamic classloading from a plugins directory — pick based on whether plugins ship with the app or are added later.

**Q [must]:** What is annotation-driven extensibility and how is it processed?
**A:** Frameworks scan for annotations (`@Component`, `@EventListener`) at startup (reflection/classpath scanning) or compile time (annotation processors generating code), wiring discovered classes automatically.

---

## Machine Coding

**Q [must]:** What does a machine-coding round actually evaluate?
**A:** Whether you can translate ambiguous requirements into a clean, working, extensible OO design in ~90 minutes — emphasizing modeling, SOLID, and working code over algorithmic cleverness.

**Q [must]:** What's the standard machine-coding rubric dimensions?
**A:** Working demo, requirement coverage, clean modeling/abstractions, SOLID & design patterns, extensibility for stated future requirements, code quality (naming, no dead code), and tests. Bonus: concurrency-safety and thoughtful trade-offs.

**Q [must]:** How should you spend the time budget in a machine-coding round?
**A:** ~10 min clarify requirements + sketch entities/APIs, ~60 min implement core happy path, ~15 min edge cases + a runnable demo/main, ~5 min quick tests/cleanup. Always have something runnable.

**Q [must]:** What's the single biggest mistake candidates make in machine coding?
**A:** Over-engineering early (building patterns/abstractions before any working flow) and running out of time with nothing executable. Get a vertical slice working first, then refactor.

**Q [must]:** How do you handle ambiguous requirements in the round?
**A:** State explicit assumptions out loud, scope to a clear MVP, confirm priorities with the interviewer, and call out what you're intentionally deferring (persistence, auth) rather than guessing silently.

**Q [must]:** What's a good package/class structure for a machine-coding solution?
**A:** Separate model/entities, service/manager (business logic), repository (in-memory store behind an interface), enums/constants, and a runner/main. Layering signals you can grow it to production.

**Q [must]:** Why put even an in-memory store behind a repository interface?
**A:** It demonstrates the Dependency Inversion Principle and lets you swap in a DB later without touching business logic — exactly the extensibility interviewers probe for.

**Q [must]:** How do you show extensibility without over-building?
**A:** Use interfaces/strategy at the one or two axes the prompt hints will change (e.g., pricing rules, parking-spot types), and keep everything else simple. Extend at the seams the requirements telegraph.

**Q [must]:** When should you introduce a design pattern in machine coding?
**A:** Only when it removes real duplication or a stated variation point — e.g., Strategy for swappable algorithms, Factory for object creation families, State for lifecycle transitions, Observer for notifications. Name the pattern and justify it.

**Q [must]:** How do you handle concurrency in a machine-coding solution?
**A:** Identify shared mutable state (inventory, seat booking), guard it with the minimal mechanism (`AtomicInteger`, `ConcurrentHashMap`, locks, or CAS), and mention optimistic vs pessimistic trade-offs even if you implement the simpler one.

**Q [must]:** How do you make booking/seat-allocation thread-safe?
**A:** Use a per-resource lock or compute-if-absent / compare-and-set so two threads can't grab the same seat; or a DB-style optimistic version check. Lock granularity (per-show vs global) is a key talking point.

**Q [must]:** Should you write tests in a machine-coding round?
**A:** Yes — even a few JUnit tests on core flows and one edge case demonstrate quality and verify your code runs. If time-boxed, a `main()` demonstrating each requirement is the minimum bar.

**Q [must]:** How do you model state transitions (e.g., order/ride lifecycle)?
**A:** A State pattern or an explicit enum with a transition table validating allowed moves, so illegal transitions throw — clearer and safer than scattered if/else on a status field.

**Q [must]:** What's your approach to error handling in machine coding?
**A:** Custom domain exceptions (`SeatAlreadyBookedException`), fail fast with clear messages, validate inputs at boundaries, and avoid swallowing exceptions. Don't over-do it — cover the realistic cases.

**Q [must]:** How do you decide what NOT to build in the time limit?
**A:** Defer persistence, networking, auth, and UI unless they're the point; stub them behind interfaces. Communicate these cuts explicitly so the interviewer sees intentional scoping, not omission.

**Q [must]:** How do you talk through trade-offs while coding?
**A:** Narrate decisions ("I'll use a map for O(1) lookup at the cost of memory", "in-memory now, repository interface so we can add Postgres later") — interviewers score reasoning, not just the final artifact.

**Q [must]:** How should you name things and structure code under time pressure?
**A:** Intention-revealing names, small single-responsibility classes/methods, no dead code or commented-out blocks. Readable code that compiles beats clever code that doesn't — clean code is an explicit rubric line.

**Q [must]:** Walk a typical machine-coding design flow end to end.
**A:** Clarify + list requirements → identify nouns→entities and verbs→behaviors → define core interfaces/APIs → implement the happy path vertically → add edge cases and one extensibility seam → demo via main/tests → discuss trade-offs and what you'd do with more time.

**Q [must]:** How do you design the public API/methods of your core service?
**A:** Start from the use cases (e.g., `bookSeat`, `cancelBooking`, `searchShows`), keep methods cohesive and return rich result objects or throw domain exceptions, and avoid leaking internal data structures.

**Q [must]:** What signals a "Staff/Principal-level" machine-coding submission?
**A:** Clean seams aligned to real change axes, explicit trade-off articulation, correct concurrency reasoning, minimal but meaningful tests, and disciplined scoping — depth and judgment over feature count.
