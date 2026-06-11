# The LLD Pattern Language — 20 Reusable Patterns That Answer Every Machine-Coding Question

> **How to use this file:** every LLD/OOD/machine-coding prompt is a composition of 3–6 of these. Scan the prompt for **trigger cues**, fire the patterns, and you have the class model + the thread-safety story + the extension points before you write a line. Each entry: **Trigger → Shape (incl. thread-safety) → Recurs in → Killer follow-ups.** The HLD twin of each pattern (where one exists) is cross-referenced to [`HLD_PATTERNS.md`](HLD_PATTERNS.md).

---

## The trigger scan (read the prompt like this)

| Prompt cue | Fire |
|---|---|
| two actors race for one resource ("no double-X") | L1 Atomic Conditional Transition (+L13 ladder) |
| reserve now, confirm later | L2 Hold-with-TTL |
| "support multiple/new kinds of X" | L3 Strategy, L10 Registry/SPI |
| entity moves through phases | L4 State Machine |
| undo / replay / audit / queue the action | L5 Command |
| "when X happens, notify Y, Z…" | L6 Isolated Observer |
| O(1) cache / recency / frequency | L7 Map+DLL (and freq buckets) |
| throttle / quota / burst | L8 Token Bucket |
| caller must not block on slow work | L9 Queue + Drainer |
| money / quantities / time ranges | L12 Immutable Value Objects, L17 Interval Engine |
| retries / double-click / at-least-once | L14 Idempotency Dedup |
| TTL / expiry / sessions | L15 Lazy+Active Expiry |
| files-in-folders / nested structures | L16 Composite |
| minimize transactions / best match | L18 Greedy Settlement |
| shuffle / random fairness | L19 Fisher–Yates |
| many optional params / invariants at construction | L20 Builder |
| (always) who owns this behavior? | L11 Information Expert |

---

## L1 — Atomic Conditional State Transition *(HLD twin: P9)*

- **Trigger:** "no double-booking", "only one winner", "exactly one thread dispenses" — any race for a scarce resource.
- **Shape:** the mutation is a **compare-and-set on the resource itself**: `AtomicReference.compareAndSet(AVAILABLE, HELD(user))`, or `synchronized` check-then-set on the *entity*, or SQL `UPDATE … WHERE status='AVAILABLE'`. Exactly one winner; losers get a fast deterministic failure. Never check-then-act in two steps (TOCTOU). Thread-safety: the atomicity lives on the contended object, not a god-lock on the controller.
- **Recurs in:** BookMyShow seats, parking-spot assignment, vending-machine dispense, ATM withdrawal, inventory decrement, driver-accepts-ride, auction bid acceptance.
- **Killer follow-ups:** "show me the race in your first version" (narrate the TOCTOU interleaving); "why not synchronize `park()`?" (serializes the whole lot — see L13); "distributed version?" (conditional DB update / lock + fencing → P23).

## L2 — Hold-with-TTL + Sweeper *(HLD twin: P10)*

- **Trigger:** reservation precedes slow confirmation: "select seats then pay", "cart holds stock", "driver gets 15 s to accept."
- **Shape:** state machine `AVAILABLE → HELD(holder, holdId, expiresAt) → CONFIRMED`, with expiry returning to AVAILABLE via a background sweeper **plus** lazy validation on read (belt and braces). Conversion validates `holdId` *and* non-expiry atomically — guard against the expired-hold-resurrection race. 
- **Recurs in:** seat booking, cart reservation, meeting-room hold, ride-offer window, OTP validity, distributed-lock leases in miniature.
- **Killer follow-ups:** "payment callback arrives after expiry?" (CAS fails → refund saga; never resurrect); "sweeper thread dies?" (lazy check covers it); "why holdId, not just userId?" (same user's *second* hold must not be confirmable by the first hold's flow).

## L3 — Strategy at the Variation Point *(OCP made concrete)*

- **Trigger:** interchangeable policies: pricing rules, split types, payment methods, eviction policies, dispatch algorithms — or the interviewer's guaranteed "now add a new kind of X."
- **Shape:** isolate the varying computation behind an interface (`FeeStrategy`, `SplitStrategy`, `EvictionPolicy`), injected into the stable engine. New behavior = new class + registration; the engine never changes. Validate per-strategy invariants inside the strategy (percent splits sum to 100). Modern form: a lambda where the strategy is a single function.
- **Recurs in:** parking fees, Splitwise splits, vending payments, elevator dispatch, rate-limit algorithms, logger formatting, hand evaluation in card games, discount/promotion engines.
- **Killer follow-ups:** "isn't this over-engineering for two variants?" (abstract at *probable* change axes; defend with the prompt's own words); "strategy needs per-call context?" (pass a context object, don't fatten the interface); "switch-on-enum vs strategy?" (a sealed switch is fine *inside one module*; strategy wins when variants carry state/dependencies or arrive as plugins).

## L4 — State Machine for Lifecycle *(HLD twin: the order/payment/trip state machines)*

- **Trigger:** an entity with named phases and phase-dependent legal actions: "insert coin → select → dispense", "card inserted → authenticated → transacting", order/trip/document lifecycle.
- **Shape:** each state is an object (or enum-with-behavior) owning its legal transitions; illegal actions are *unrepresentable or rejected by the state itself*, not by `if (status == …)` sprawl across the codebase. The context delegates; transitions return the next state. Persist the state for crash recovery where the machine outlives a process.
- **Recurs in:** vending machine, ATM, elevator (Idle/Moving/DoorsOpen), order lifecycle, game phases (chess check/checkmate), document workflow, call-state machines.
- **Killer follow-ups:** "enum + switch vs State objects?" (sprawl test: if every new action adds a switch in N places, you've lost OCP; State concentrates it); "concurrent events in one state?" (combine with L1 — transitions are CAS); "history/auditing?" (emit transition events — L5/P5).

## L5 — Command as Reified Action

- **Trigger:** undo/redo, replay, audit log, "queue the operation", macros, transactional MULTI/EXEC.
- **Shape:** each action is an object with `execute()` and (for undo) `undo()` capturing *just enough* inverse state (memento for destructive ops); an invoker keeps undo/redo stacks (redo cleared on new edit); composite commands batch atomically. Queueing/replaying commands = the in-process twin of an event log.
- **Recurs in:** text editor undo/redo, KV-store operations (and its WAL), task scheduler jobs, remote-control/IoT actions, transaction scripts, game move history.
- **Killer follow-ups:** "memory of undo for select-all-delete on 100 MB?" (capture deltas/spans, cap the stack, snapshot beyond); "undo across concurrent users?" (per-user selective undo needs operational transforms — name the boundary); "redo after a new edit?" (cleared — and say why: divergent histories).

## L6 — Isolated Observer Fan-Out *(HLD twin: P14/P16 in miniature)*

- **Trigger:** "when X happens, Y and Z must react"; listeners, hooks, event buses.
- **Shape:** subject keeps subscribers (a `CopyOnWriteArrayList` — safe iteration during subscribe/unsubscribe); each notification is **failure-isolated** (try/catch per subscriber — one throwing observer must not starve the rest) and ideally **async per subscriber** (own queue, L9) so a slow observer doesn't block the publisher. Beware the lapsed-listener leak: unsubscribe or hold weak refs.
- **Recurs in:** price tickers, seat-map live updates, logger appenders, cache-invalidation listeners, game events → UI, domain events in DDD.
- **Killer follow-ups:** "observer unsubscribes during notification?" (CoW list = snapshot iteration — show you know *why*); "ordering guarantees across observers?" (none promised; per-observer FIFO via own queue); "observer throws?" (isolate + dead-letter + metric, never propagate to the publisher).

## L7 — HashMap + Doubly-Linked List (and the freq-bucket extension)

- **Trigger:** "O(1) get and put with eviction order" — LRU; "evict least-frequently-used" — LFU; recency/frequency tracking of any kind.
- **Shape:** LRU = map(key→node) + DLL in recency order with sentinel head/tail; get = unlink + move-to-front (O(1) *because* doubly-linked); evict = tail. LFU = map(key→node) + map(freq→DLL bucket) + a `minFreq` pointer; access moves a node one bucket up; evict from `minFreq`'s LRU end — still O(1). Thread-safety via L13 (single lock first; striped/segmented only with evidence).
- **Recurs in:** LRU/LFU cache (the #1 machine-coding question), browser history, connection pools' idle reaping, TinyLFU admission discussions, OS page-replacement conversations.
- **Killer follow-ups:** "why doubly-linked, not singly?" (O(1) arbitrary unlink needs the prev pointer); "LinkedHashMap?" (fine to *mention* accessOrder=true + removeEldestEntry — then hand-roll anyway, that's the test); "make it thread-safe without one global lock?" (segment the LRU or accept approximate recency — say the trade).

## L8 — Token Bucket with Lazy Refill *(HLD twin: the distributed limiter, P11's cousin)*

- **Trigger:** "limit to N per second", bursts allowed, quotas, throttling in any costume.
- **Shape:** per key: `(tokens, lastRefillTs)`; on each request, *lazily* top up `tokens = min(capacity, tokens + elapsed × rate)` then try to spend 1 — **the refill-check-spend must be atomic per key** (lock per bucket or single-threaded). No background refill thread needed. Bound memory by expiring idle buckets (L15). Sliding-window-counter is the alternative when bursts must be smoothed.
- **Recurs in:** API rate limiter (single-node and the Redis+Lua distributed version), login-attempt throttling, per-tenant quotas, notification frequency caps, crawler politeness.
- **Killer follow-ups:** "two threads race the last token?" (atomic section — show the bug without it); "10M client keys?" (lazy buckets + idle expiry; memory math); "burst then sustained?" (capacity vs rate are independent dials — explain each knob's product meaning).

## L9 — Bounded Queue + Drainer Thread *(HLD twin: P4 in one process)*

- **Trigger:** "caller must not block on slow I/O" — async logging, background processing, write-behind, buffering.
- **Shape:** producers `offer()` into a **bounded** `BlockingQueue`; a dedicated drainer thread (or small pool) consumes and does the slow work; **the bound is the design decision** — on full queue choose: block, drop-oldest, drop-newest, or flush-caller-runs, and *say which and why* (logs: drop + count; payments: block). Graceful shutdown: poison pill / drain-then-stop.
- **Recurs in:** async logger, metrics buffering, write-behind cache, notification dispatcher, pub/sub per-subscriber queues, batch uploaders.
- **Killer follow-ups:** "why bounded?" (unbounded = latent OOM and hidden backpressure failure); "what's lost on crash?" (everything in queue — quantify and accept, or fsync/WAL if unacceptable); "drainer dies?" (uncaught-exception handler + restart; health metric on queue depth).

## L10 — Registry + SPI Plugin *(OCP at framework scale)*

- **Trigger:** "design a framework/library others extend", "add new handlers without touching core", pluggable codecs/appenders/commands.
- **Shape:** core defines the extension interface; implementations self-register into a registry (map type→factory) — via static registration, classpath discovery (`ServiceLoader`), or DI container. Core logic iterates/dispatches via the registry only. New capability = new jar/class, zero core edits.
- **Recurs in:** logger appenders, KV-store command tables, payment-method registries, notification channels, serializer registries, webhook handlers, the DI container question itself.
- **Killer follow-ups:** "two plugins claim the same key?" (define the policy: fail-fast at startup beats silent override); "plugin throws at load?" (isolate, disable, report — don't crash the host); "versioning the SPI?" (additive evolution, default methods — the API-design discipline).

## L11 — Information Expert Anchoring *(the responsibility compass — fires on every prompt)*

- **Trigger:** every design moment of "where does this method live?" Violation symptoms: a god `Manager` class, feature-envy chains (`a.getB().getC().do()`).
- **Shape:** assign behavior to the class that *owns the data the behavior needs*: the `Board` answers `isOccupied()`, the `Inventory` answers `canDispense()`, the `SpotType` knows `fits(vehicle)`. Controllers orchestrate; experts compute. Tell-don't-ask replaces getter-chains.
- **Recurs in:** all of them — it's the difference between an anemic transcript and a real object model; explicitly probed via "why is this method here?"
- **Killer follow-ups:** "your service class does everything — defend it" (don't; relocate and show the coupling drop); "where do cross-entity rules live?" (a domain service *named for the rule* — expert when no single owner exists); "anemic vs rich models?" (judgment: logic gravitates to data, orchestration stays out).

## L12 — Immutable Value Object

- **Trigger:** money, time ranges, coordinates, IDs, configs — small concepts defined by their value, shared across threads.
- **Shape:** final fields, no setters, validation in the constructor/factory (**valid-by-construction** — a `Money` that can't be negative-constructed, an `Interval` where `start < end`), value equality, and arithmetic returning new instances. Money is `long` minor units or `BigDecimal` — **never double** (binary fractions can't represent 0.1; rounding compounds).
- **Recurs in:** Splitwise amounts, parking fees, seat coordinates, card ranks, time intervals, API request/config objects — every domain.
- **Killer follow-ups:** "why is immutability a thread-safety strategy?" (no writes → no races → no locks; safe publication via final); "performance of allocation?" (escape analysis; correctness first — measure before mutating); "where do you allow mutability?" (identity-bearing entities with controlled transitions — L4).

## L13 — Lock-Granularity Ladder (narrated escalation)

- **Trigger:** any "make it thread-safe", or explicit contention ("1000 users book the same show").
- **Shape:** narrate the ladder and *stop at the cheapest rung that meets the contention profile*: (0) no shared mutable state — immutability/confinement; (1) one coarse lock — correct, simple, measure first; (2) striped/segmented locks — contention spread across stripes; (3) per-entity lock/CAS — maximal concurrency (L1); (4) lock-free structures — only with evidence. Climbing without measurement is the over-engineering smell; staying at (1) under real contention is the bottleneck smell. Know the deadlock rule at every rung: consistent lock ordering.
- **Recurs in:** every concurrency follow-up: parking lot, LRU cache, KV store, seat booking, logger, pub/sub.
- **Killer follow-ups:** "prove your two-lock design can't deadlock" (global lock order / single lock per op); "synchronized vs ReentrantLock?" (tryLock/timeouts/fairness/conditions — name what you need); "how would you *measure* contention?" (profiler park time, throughput vs thread-count curve).

## L14 — Idempotency Key Dedup *(HLD twin: P12's client side)*

- **Trigger:** retries exist (they always do): "payment may be retried", at-least-once delivery, double-click submit.
- **Shape:** caller supplies a unique operation key; the executor keeps `key → result` (with TTL); replays return the stored result *without re-executing the side effect*. The check-and-record must be atomic with the operation (same transaction / putIfAbsent gate). Key scope = the logical operation, not the HTTP attempt.
- **Recurs in:** payment submission, order placement, booking confirmation, message consumers, webhook receivers, Splitwise settle-up, any LLD with a "what if it's called twice?" probe.
- **Killer follow-ups:** "same key, different payload?" (reject — 409-equivalent; it's a client bug surfaced loudly); "store grows forever?" (TTL ≥ max retry horizon); "idempotent vs deduplicated?" (naturally idempotent ops — set-to-value — need no store; effects-with-side-channels do).

## L15 — Lazy + Active Expiry

- **Trigger:** stored state with deadlines: TTL keys, sessions, holds, cache entries, OTPs.
- **Shape:** **lazy** — on every read, check expiry and treat expired as absent (correctness); **active** — a periodic sweeper samples/scans to reclaim memory of never-read keys (hygiene). Redis does exactly this (sampled active expiry). Order the sweep cheaply (min-heap on expiry / time-wheel) instead of full scans.
- **Recurs in:** KV store TTLs, session managers, hold expiry (L2), rate-limiter idle buckets (L8), token/OTP stores, DNS-style caches.
- **Killer follow-ups:** "why both?" (lazy alone leaks memory for unread keys; active alone races reads — each covers the other); "sweep cost on 10M keys?" (sampling or expiry-ordered structure, never O(N) per tick); "expiry during read?" (the read-side check is the authority — single source of truth on 'now').

## L16 — Composite for Trees

- **Trigger:** part-whole hierarchies treated uniformly: directories/files, org charts, UI components, nested categories, arithmetic expressions.
- **Shape:** one component interface (`size()`, `render()`, `find()`); leaves implement directly; containers hold `List<Component>` and recurse. Path resolution = O(depth) walk. Add Visitor only when *operations* multiply against a stable hierarchy.
- **Recurs in:** in-memory file system, folder sizes, menu/UI trees, expression evaluators, permission trees, BOM/product bundles.
- **Killer follow-ups:** "cycles (links)?" (visited-set / inode indirection — hard links are *the* follow-up); "uniformity vs safety?" (`addChild` on a leaf: throw vs segregate interfaces — take a side); "giant-tree size()?" (cache + invalidate upward, or maintain aggregates on write).

## L17 — Interval Overlap Engine

- **Trigger:** time ranges in the nouns: bookings, meetings, "is the room free", merge busy slots, max concurrent.
- **Shape:** half-open `[start, end)` value objects (L12); overlap iff `a.start < b.end && b.start < a.end` (memorize); conflict check vs a per-resource sorted set = O(log n) neighbor checks; "find common free slot across N calendars" = merge all busy lists then walk gaps; "min rooms / max concurrency" = sweep line (+1 at start, −1 at end, track max). Concurrent booking of the winner = L1.
- **Recurs in:** meeting scheduler, room/resource booking, parking-by-reservation, ad-slot allocation, Meeting Rooms I/II, elevator maintenance windows, shift planning.
- **Killer follow-ups:** "why half-open intervals?" (back-to-back meetings don't conflict; closed intervals double-count boundaries); "recurring events?" (expand within the query window + exception overrides — never materialize infinity); "timezone/DST?" (store UTC + zone id; expand rules in *local* time then convert — the 23/25-hour day).

## L18 — Greedy Heap Settlement

- **Trigger:** "minimize transactions", "simplify debts", "match best/nearest", net-then-settle.
- **Shape:** first **net** each party to a single balance (sum of owed/owing); then two heaps (max-creditor, max-debtor); repeatedly settle `min(|debtor|, creditor)` between the tops. Produces ≤ n−1 transactions. **State the caveat:** true minimum-transaction count is NP-hard (subset-sum structure) — greedy is the practical near-optimal, and *saying so* is the senior signal.
- **Recurs in:** Splitwise simplify-debts, inter-team cost settlements, netting in payments, assignment-style matching (with domain-specific scoring), order-book-style matching in miniature.
- **Killer follow-ups:** "is greedy optimal?" (no — NP-hard; example where subset-matching beats it); "floating-point residue?" (integer minor units — L12); "concurrent expense additions during settle?" (snapshot the balances or lock the group — consistency boundary).

## L19 — Fisher–Yates Correctness Primitive

- **Trigger:** shuffle, deal, "pick k random", random matchmaking, O(1) getRandom — anywhere *uniformity* is implicitly required.
- **Shape:** iterate `i` from n−1 down: swap `a[i]` with `a[rand(0..i)]` — exactly n! equally likely permutations. The naive `swap(a[i], a[rand(0..n-1)])` yields nⁿ paths ≠ n! (not divisible) → biased. Reservoir sampling for streams; `HashMap + ArrayList` swap-delete for O(1) insert/delete/getRandom.
- **Recurs in:** card games, lottery/raffle pickers, randomized load balancing (P2C), A/B assignment, test-data generation, shuffle-play.
- **Killer follow-ups:** "prove the naive shuffle is biased" (counting argument — nⁿ vs n!); "shuffle 10M items lazily?" (Fisher–Yates is already O(n); for lazy: inside-out variant); "secure shuffle?" (CSPRNG for money/games of chance — `Random` is predictable).

## L20 — Builder for Valid-by-Construction Config

- **Trigger:** many optional parameters, cross-field invariants, immutable results: configs, requests, complex entities.
- **Shape:** fluent builder accumulates; **`build()` validates the whole** (cross-field rules live in one place) and returns an immutable object (L12). Required fields go in the builder's constructor — compile-time enforcement beats runtime. Distinguish from Factory (selection among kinds) — Builder is *assembly* of one kind.
- **Recurs in:** RateLimiterConfig, CacheBuilder (Guava/Caffeine), HTTP request builders, test-data builders, Pizza/Burger toy prompts, notification composers.
- **Killer follow-ups:** "Builder vs telescoping constructors vs setters?" (readability + immutability + atomic validation); "enforce required fields at compile time?" (staged/step builders — name the idea, note the ceremony cost); "records?" (Java records + compact constructors cover the simple half; builders remain for many-optional).

---

## Composition recipes (the same algebra as HLD)

- **Parking lot** = L11 (spot fits vehicle) + L1 (atomic assign) + L3 (fee/allocation strategies) + L12 (Money) + L13 (narrate the ladder) + L20 (lot config).
- **BookMyShow** = L1 + L2 (hold→confirm) + L14 (payment idempotency) + L6 (seat-map push) + L17 (show timing) + L13 rung 3 (per-seat).
- **In-memory KV store** = L10 (command registry) + L15 (TTL) + L7 (eviction) + L5 (ops as commands → WAL/transactions) + L13 (striped).
- **Rate limiter** = L8 + L15 (idle buckets) + L3 (algorithm strategies) + L13 (per-key atomicity).
- **Splitwise** = L3 (split strategies) + L12 (Money, integer paise) + L18 (simplify) + L14 (idempotent settle) + L11 (balance sheet owns balances).
- **Text editor** = L5 (undo/redo) + L12 (immutable spans) + L16 (document tree if rich text) + the buffer-structure choice (gap buffer / piece table / rope) as the data-structure headline.
- **Logger** = L9 (async drainer) + L10 (appender registry) + L3 (formatters) + L6 (fan-out with isolation) + L20 (config).
- **Task scheduler** = L5 (jobs as commands) + L17/min-heap on next-run + L2-style leases + L14 (idempotent execution) + L13.
- **Library management** = L11 (Book vs BookCopy — the identity split) + L1 (copy checkout) + L4 (loan lifecycle) + L17 (due dates/holds queue).
- **Chess** = polymorphic pieces (L11 at type level) + L4 (game state) + L5 (moves as commands → undo/replay) + L3 (AI difficulty strategies).

> The interview meta-pattern: **name the pattern out loud as you reach for it, with its trigger** — "two gates race for one spot, so the assignment must be an atomic conditional transition; I'll CAS on the spot itself rather than lock the lot." That single sentence carries more signal than fifty lines of code.
