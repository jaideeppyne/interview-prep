# Gold Standard Mock Interview — Design a Stock Exchange / Matching Engine

> **Level:** FAANG Principal / Staff (L6/L7)
> **Verdict target:** Clear STRONG HIRE
> **Format:** Live transcript. **Interviewer** drives and probes; **Candidate** answers in first person with latency reasoning, correctness focus, and explicit trade-offs.

---

**Interviewer:** Today I'd like you to design a stock exchange — specifically the matching engine at the core of it. Where do you want to start?

**Candidate:** Great problem — this is one of the few systems where correctness and latency are both non-negotiable, and where the "obvious" web-scale answer (shard everything, go horizontal, add caches) is actively wrong. So before I draw anything, I want to nail down what we're actually building, because "stock exchange" can mean three very different systems. Let me ask a handful of clarifying questions, state my assumptions, do a quick sizing pass, then I'll commit to an architecture and we can go deep wherever you want.

**Interviewer:** Go ahead.

**Candidate:** Let me group my questions.

1. **Scope.** Are we designing just the *matching engine* — the component that takes orders and produces trades against a limit order book — or the whole exchange including clearing, settlement, custody, and regulatory reporting? My instinct is to treat the matching engine as the heart and keep clearing/settlement as downstream consumers of the trade stream.

2. **Latency target.** Is this a low-latency electronic exchange where we care about *microseconds* of wire-to-wire latency (like NASDAQ, CME, or a crypto exchange competing for HFT flow), or is double-digit milliseconds acceptable? This single answer changes the entire design.

3. **Throughput.** Peak orders per second per symbol and across the whole exchange? Order bursts at market open/close are much higher than steady state.

4. **Fairness.** Do we owe strict **price-time priority** (first-come-first-served at a price level)? Regulated equities exchanges legally do. Some venues use pro-rata. I'll assume strict price-time unless told otherwise.

5. **Durability.** What's the recovery guarantee? My assumption is the hard one: **zero acknowledged-order loss**, and on a crash we must recover to the *exact* book state — no phantom or dropped trades. An exchange that loses an accepted order or double-executes one is a business-ending event.

6. **Asset class & order types.** Equities? Futures? Crypto? And which order types — market, limit, IOC, FOK, stop, iceberg? This affects matching complexity but not the core architecture.

**Interviewer:** Good list. Assume: matching engine plus the immediately surrounding gateways and market-data fan-out — clearing is downstream. Latency target is **~20 µs wire-to-wire** inside the engine (matching step **~0.5–1 µs**), sustained. Throughput: a few hundred thousand orders/sec per busy symbol at peak, low millions exchange-wide. Strict price-time priority, legally required. Durability: **zero loss of acknowledged orders, deterministic recovery**. Equities, with market / limit / IOC / FOK to start.

**Candidate:** Perfect — that's the demanding version, and it's the right one to design for. Let me lock in assumptions explicitly:

- **Latency:** wire-to-wire (gateway-in to gateway-out) target **~20 µs** for the matching core (LECTURE §2.2 budget); the matching *decision* itself is **~0.5–1 µs** (sub-microsecond). Network and serialization dominate beyond the engine boundary.
- **Determinism:** Given the same ordered sequence of input events, the engine MUST produce byte-identical output. This is the property that makes everything else — replay, recovery, testing, audit — tractable. I'll come back to this repeatedly; it's the spine of the whole design.
- **Throughput:** ~300K orders/sec on a hot symbol, low millions aggregate. Important: a *single symbol's* order book is processed by *one* logical engine, so per-symbol throughput is what stresses the matching core.
- **Fairness:** strict price-time priority, and it must be observably fair and auditable.
- **Durability:** every acknowledged order is on durable, replicated storage *before* we ack, and we can rebuild the exact book deterministically.

One framing statement up front, because it's the thesis of my whole answer: **a matching engine is a deterministic state machine, not a distributed database.** The winning design is *less* distribution at the core, not more. I'll build the scalability and durability *around* a single-threaded deterministic core rather than inside it.

**Interviewer:** That's a bold claim. Let's see you back it up. First, give me the back-of-envelope.

**Candidate:** Sure.

**Estimation.**

- **Order rate:** 300K orders/sec on a hot symbol. At sub-microsecond per match, one core can in principle handle ~1M+ simple operations/sec, so a single thread per symbol is comfortably within budget — the constraint is *tail latency and jitter*, not raw throughput.
- **Symbols:** Say ~10,000 tradable symbols. They're independent — AAPL never matches against MSFT — so symbol is a natural, embarrassingly-clean partition key. Low-millions aggregate / 300K per hot symbol ⇒ we cluster symbols across a few dozen engine instances, each owning a disjoint set of symbols, each running a single-threaded matcher per symbol.
- **Order book memory:** A deep book might have ~10K price levels with, say, tens of orders each — call it low hundreds of thousands of resting orders per symbol. At ~100 bytes per order entry that's tens of MB per symbol — trivially RAM-resident. **The entire active book lives in memory.** No disk in the hot path, ever.
- **Market data fan-out:** Every match emits an execution + a book-delta. At 300K orders/sec with fan-out to thousands of subscribers, the *market-data* side is the real bandwidth hog — multi-GB/sec aggregate — which is exactly why I separate it from matching and use multicast.
- **Durability write rate:** We must persist the inbound sequenced event stream at order rate. 300K events/sec × ~100 bytes = ~30 MB/sec per hot engine to the journal — easily handled by sequential appends to NVMe / a replicated log, *if* we keep it sequential and never seek.

The numbers confirm the thesis: nothing here *needs* horizontal scaling of a single symbol. It needs a brutally efficient single core, a fast sequential journal, and clean partitioning by symbol.

**Interviewer:** Okay, show me the API.

**Candidate:** I'll keep the order-entry API minimal and binary in practice (FIX or a custom binary protocol over the wire for latency), but logically:

```
SubmitOrder {
  client_order_id   // idempotency key, client-assigned
  symbol
  side              // BUY | SELL
  type              // MARKET | LIMIT | IOC | FOK
  price             // integer ticks, omitted for MARKET
  quantity          // integer
  tif               // DAY | IOC | FOK
  account_id
}  -> Ack { exchange_order_id, seq_no, ts_in }   // ack is "accepted & sequenced", not "filled"

CancelOrder  { client_order_id | exchange_order_id, symbol } -> Ack | Reject
ReplaceOrder { exchange_order_id, new_price?, new_qty?, symbol } -> Ack | Reject
```

Two design points in the API itself:

1. **Prices and quantities are integers** (ticks and lots), never floats. Floating point is non-deterministic across compilers/hardware in edge cases and a correctness hazard in money math. Integer arithmetic is exact and deterministic.
2. **The `Ack` means "accepted and assigned a sequence number,"** not "executed." Acceptance is durable; execution is a *later* event the client learns about via an execution report on their session and on the market-data feed. Separating "accepted" from "filled" is what lets me make the durability guarantee crisp.

Outbound, clients get **ExecutionReports** (fill / partial-fill / cancel-ack / reject) on their private session, and the world gets **MarketData** (trade prints + book deltas) on the public feed.

**Interviewer:** Now draw me the architecture.

**Candidate:** Here's the end-to-end picture.

```
                         CLIENTS (members / brokers / HFT)
                                     │  FIX / binary over TCP/kernel-bypass
                                     ▼
        ┌──────────────────────────────────────────────────────────┐
        │                        GATEWAYS                           │
        │  - session auth, protocol decode                          │
        │  - PRE-TRADE RISK CHECKS (fat-finger, credit, self-trade) │
        │  - rate limiting / throttles per member                   │
        │  - normalize to internal binary order message             │
        └───────────────────────────┬──────────────────────────────┘
                                     │  validated orders
                                     ▼
        ┌──────────────────────────────────────────────────────────┐
        │                       SEQUENCER                           │
        │  - assigns a single global, monotonic SEQ # per symbol-   │
        │    partition (the ONE point of total ordering)            │
        │  - writes each event to the JOURNAL (durable, replicated) │
        │  - this ordered, persisted log IS the source of truth     │
        └───────────────────────────┬──────────────────────────────┘
                                     │  sequenced, journaled event stream
            ┌────────────────────────┼────────────────────────┐
            ▼                        ▼                        ▼
   ┌─────────────────┐     ┌─────────────────┐     ┌─────────────────┐
   │  MATCHING       │     │  MATCHING       │     │  MATCHING       │   (partitioned
   │  ENGINE  (P0)   │     │  ENGINE  (P1)   │     │  ENGINE  (Pn)   │    by symbol)
   │                 │     │                 │     │                 │
   │ single-threaded │     │ single-threaded │     │ single-threaded │
   │ per-symbol book │     │ per-symbol book │     │ per-symbol book │
   │ in-memory, det. │     │ in-memory, det. │     │ in-memory, det. │
   └────────┬────────┘     └────────┬────────┘     └────────┬────────┘
            │ trades + book deltas (deterministic output stream)
            ▼                        ▼                        ▼
        ┌──────────────────────────────────────────────────────────┐
        │                  OUTPUT / PUBLICATION BUS                 │
        │   - execution reports → back to client gateways          │
        │   - market data → MARKET-DATA FAN-OUT                     │
        │   - trade stream → CLEARING / SETTLEMENT (downstream)     │
        └───────────────────────────┬──────────────────────────────┘
                                     ▼
        ┌──────────────────────────────────────────────────────────┐
        │            MARKET-DATA FAN-OUT (UDP multicast)            │
        │   - L1 (top of book) / L2 (depth) / trade prints feeds    │
        │   - thousands of subscribers, fan-out off hot path        │
        └──────────────────────────────────────────────────────────┘

   ── all stages connected by lock-free ring buffers (Disruptor pattern),
      not queues with locks ──

   ── REPLICAS of each matching engine consume the SAME journal and stay
      hot-warm in lock-step for failover (state-machine replication) ──
```

Let me walk the flow once: an order hits a **gateway**, which authenticates the session, runs **pre-trade risk** (this is critical and I'll detail it), and normalizes it. It goes to the **sequencer**, which is the single point that assigns a total order and **durably journals** the event before anyone acts on it. The matching engine for that symbol consumes the sequenced stream, updates its in-memory book, and emits trades and book deltas. Those go to the publication bus: execution reports back to clients, trades to clearing, and market data to a multicast fan-out tier. Replicas of each engine consume the identical journal so they hold identical state and can take over deterministically.

**Interviewer:** Before the deep dives — the matching itself. What's the data structure for the order book?

**Candidate:** The limit order book is the crux of correctness. Requirements: find the best bid / best ask in O(1), insert/cancel at a price level in O(1) amortized, and preserve **price-time priority** exactly.

My structure:

- **Two sides**, bids and asks. Each side is an ordered collection of **price levels**.
- For equities with a bounded, integer tick range, I use a **flat array indexed by price tick** for price levels — direct O(1) access to any level, and best bid/ask tracked by a moving pointer. (For sparse or unbounded price ranges I'd fall back to a tree/skip-list of price levels, O(log P), but for liquid equities the array is faster and cache-friendlier.)
- **Within a price level**, orders sit in a **FIFO queue** (intrusive doubly-linked list). New resting orders append to the tail; matching consumes from the head. **Head-of-line = oldest = highest time priority.** That FIFO *is* the price-time guarantee, structurally.
- A **hash map from order_id → node** for O(1) cancel/replace, since cancels reference an order by id and we must splice it out of its level's list in O(1).

```
        BIDS (buyers, descending price)        ASKS (sellers, ascending price)
   price                                     price
   100.02 [o12]->[o19]->[o27]   <-best bid   100.03 [o15]->[o22]   <-best ask
   100.01 [o03]->[o31]                        100.04 [o08]->[o41]->[o44]
   100.00 [o07]                               100.05 [o55]
            ^ FIFO within level                        ^ FIFO within level
              (time priority)                            (time priority)
```

**Matching loop** for an incoming aggressive order: while the incoming buy's limit price ≥ best ask (or it's a market order) and quantity remains, take the head order of the best ask level, fill `min(incoming_qty, resting_qty)` at the **resting order's price** (the maker's price — standard rule), emit a trade, decrement both, pop the resting order if fully filled, and advance. If the incoming order has remaining quantity and is a LIMIT with DAY tif, it rests at its price (appended to the tail of its level — joining the *back* of the time queue, which is correct: it's the newest). IOC cancels the remainder; FOK is checked for full fillability *before* any execution and rejected wholesale if it can't fully fill.

Every operation here is O(1) on the hot path. No allocation in steady state — orders come from a pre-allocated object pool, so we never hit the allocator or trigger GC pauses on the matching thread.

**Interviewer:** Now the headline. You said single-threaded. **Why single-threaded — isn't that slower? You've got a multi-core machine and you're using one core.** Defend it.

**Candidate:** This is the most counter-intuitive and most important decision, so let me make the full case. This is the **LMAX Disruptor / mechanical-sympathy** argument.

**First, what "single-threaded" buys us — correctness for free:**

A matching engine's correctness *is* its ordering. Price-time priority means the order that arrived first must be treated first, deterministically. The moment you make matching multi-threaded, you introduce locks or lock-free CAS contention on the shared book, and — worse — you make execution order depend on thread scheduling, which is non-deterministic. Two runs of the same input could produce different trades. That destroys the property I called the spine: **deterministic replay**. With a single thread consuming a totally-ordered input stream, the output is a pure function of the input. No locks, no race conditions, no memory barriers in the matching logic, no ABA problems, no "is this fill before or after that cancel" ambiguity. Correctness becomes *testable* and *auditable* — I can replay yesterday's exact session and get yesterday's exact trades.

**Second, why it's not actually slower — mechanical sympathy:**

The naive intuition "more threads = more speed" is wrong for this workload. The matching operation is tiny — a handful of pointer manipulations and comparisons. The bottleneck is **not** CPU cycles; it's **memory access, cache coherency traffic, and synchronization overhead**.

- A single thread pinned to one core, with the order book hot in **L1/L2 cache**, never pays the cost of cache-line bouncing between cores. In a multi-threaded design, every lock acquisition and every shared-cache-line write triggers cache-coherency traffic (MESI protocol) across cores — that's tens to hundreds of nanoseconds *per contended access*, and it's exactly on your hot path.
- An uncontended single thread does zero atomic CAS, zero memory fences on the book, zero context switches. A lock under contention can cost microseconds; we're trying to keep the *whole* match under a microsecond. The synchronization overhead alone would blow our budget.
- We **pin the thread to an isolated core** (CPU isolation, IRQ affinity moved elsewhere, hyperthreading disabled on that core) so the OS scheduler never preempts it and no other work pollutes its caches. That kills scheduling jitter — the enemy of tail latency.

So the single thread is faster *in the dimension that matters* — p99/p99.9 latency and jitter — precisely because it eliminates coordination. LMAX demonstrated a single thread handling 6M+ orders/sec this way years ago on commodity hardware.

**Third — but I'm not wasting the machine.** I'm using one core *per symbol-partition's matching thread*, and a single box runs *many* partitions, plus separate cores for the journal writer, the inbound networking, the outbound publisher, and the replicas. The parallelism is **across symbols** (embarrassingly parallel — they never interact), not *within* a symbol's book (where it would only buy contention and non-determinism). That's the right axis to parallelize on.

So my answer is: single-threaded *per book* isn't a performance compromise, it's a performance *and* correctness *choice*. I'd rather have a deterministic engine doing 6M/sec on one core than a racy multi-threaded one that's both slower at the tail and impossible to prove correct.

**Interviewer:** Pushback. If a single symbol genuinely needs more than one core's worth of throughput — say it's the most traded instrument in the world during a flash event — your single thread is now the hard ceiling. What then?

**Candidate:** Fair, and I want to answer it honestly rather than hand-wave. A few layers:

1. **Headroom first.** A well-tuned single-threaded matcher does millions of orders/sec. Our hot-symbol peak was 300K/sec — we have more than 10x headroom on one core. The "single core can't keep up" scenario is largely theoretical for equities; it's a real concern only at extreme tails. So the first answer is: measure, don't pre-optimize against a problem we don't have.

2. **If we truly hit the ceiling, I do NOT add threads to the book** — that reintroduces the contention and non-determinism I just argued against, and it wouldn't even help, because matching is inherently sequential (you can't match the 5th order before the 4th without breaking time priority). Splitting *one* book across cores means coordinating on shared best-bid/best-ask state, which serializes anyway.

3. **Instead I scale by making the single thread do less.** Move *everything that isn't matching* off the matching thread: risk is already upstream in the gateway; journaling is a parallel consumer of the same ring buffer (the matcher doesn't wait for it); market-data publication is a downstream stage. The matching thread does *only* the match. I also optimize the inner loop — batch deserialization, branch-predictor-friendly code, avoid pointer chasing with the flat price array. Each of these widens the ceiling without breaking determinism.

4. **Only as a last resort** would I consider book-level parallelism, and I'd architect it as *deterministic* sharding (e.g., a strict, reproducible partitioning of the price space with a single arbiter for the crossing region) — but I'd push back hard on accepting that complexity, because it trades away the property that makes the whole system trustworthy. For real exchanges, the single-thread ceiling has not been the binding constraint — networking and the journal have been. I'd attack those first.

**Interviewer:** Let's hit durability. **The matching engine crashes mid-trade — power yanked on the box. How do you recover with zero lost orders and the exact book state?**

**Candidate:** This is where the **event-sourced sequenced log** earns its keep, and it's why I made the sequencer durable *before* matching. The principle: **the engine's in-memory book is derived state; the journal is the source of truth.**

**The mechanism — state-machine replication via an event-sourced log:**

1. When an order arrives, the **sequencer** assigns it a monotonic sequence number for its symbol-partition and **appends it to the journal** — a durable, sequentially-written, *replicated* log. We do **not** acknowledge the order to the client, and the matching engine does **not** act on it, until that journal write is durably committed and replicated to a quorum of replicas. So "acked" ⟺ "durably in the ordered log." There is no window where we've promised the client we accepted an order that isn't on durable storage.

2. The matching engine is a **deterministic function of the journal**: `book_state(N) = fold(apply, empty_book, events[0..N])`. Because matching is single-threaded and deterministic, replaying the same sequenced events always reproduces the *exact* same book and the *exact* same trades.

3. **Recovery after a crash:** Spin up a fresh engine process. Load the most recent **snapshot** of the book (periodic, e.g. every N million events or every few seconds, taken from a replica so it never stalls the primary) which is tagged with the sequence number it represents. Then **replay the journal forward from that snapshot's sequence number to the tail.** Because replay is deterministic, you arrive at the *precise* pre-crash state — same resting orders, same priorities, same partial fills. Then resume consuming live. **Zero acknowledged orders lost** (they're all in the replicated log), and **no double-execution**, because...

4. **Idempotency / exactly-once *effect*.** The output side is keyed by sequence number too. On recovery, the publisher knows the last sequence number it actually published downstream (clearing, market data). Replayed events that were *already published* are suppressed; only events past that high-water mark are re-emitted. So even if the crash happened *after* a trade was matched but *before* it was published — or after publish but before the ack came back — we reconcile against the durable high-water marks and never emit a trade twice or drop one. The mid-trade case is handled because a "trade" isn't a fuzzy in-flight thing; it's a deterministic *output event of a specific input sequence number*. Replaying that input regenerates that exact output, and the high-water mark tells us whether it already escaped.

**Why this beats the database approach:** I never try to make the matching engine itself transactional/ACID per order — that would put disk I/O and lock overhead on the hot path and blow the latency budget. Instead, durability is a *parallel concern*: the journal write happens off the matching thread (the matcher reads from the ring buffer; a separate journaller consumer writes the same events durably). The ordering guarantee comes from the sequencer; the durability from the replicated log; the correctness from determinism. Each concern is isolated and individually fast.

**Failover, concretely:** I run **hot replicas** that consume the identical journal and apply the identical deterministic logic, so they hold an identical live book. On primary failure, a replica is *already* at (or microseconds behind) the primary's state — promote it, and it resumes from the last sequence number. No cold rebuild on the critical path; the cold replay is only the disaster-recovery fallback. This is classic **state-machine replication**: identical deterministic state machines + identical ordered input ⇒ identical state, which is *only possible because the engine is deterministic and single-threaded.* The determinism I argued for earlier is what makes HA cheap here.

**Interviewer:** You keep leaning on "the sequencer journals before we ack." Isn't the sequencer now a single point of failure and a latency tax on every single order?

**Candidate:** Both are real concerns and I've designed for them — but I'll also defend that *some* central sequencing is fundamental, not incidental.

**On "it's fundamental":** total ordering is the *product*, not an implementation detail. A fair exchange must have one authoritative answer to "which order came first." That requires a single logical point of sequencing *per symbol-partition*. You cannot have fairness and price-time priority without an agreed total order, and an agreed total order requires a single sequencing authority. So I'm not going to apologize for the sequencer existing — it's the thing that makes the exchange an exchange.

**On the SPOF:** "single logical" ≠ "single physical." The sequencer is replicated. The journal append is to a **quorum** (e.g., a Raft/Paxos-style replicated log, or a primary-with-synchronous-replicas design like an aggregating disruptor with backup sequencers). If the active sequencer dies, a replica that has the identical log tail takes over — and because the log is the source of truth, the handover is clean: the new sequencer continues numbering from the last committed sequence. There's no split-brain risk on numbering because sequence-number assignment is itself a committed log entry.

**On the latency tax:** yes, durability costs latency — there's no free lunch; an unacknowledged-but-lost order is a catastrophe, so we *must* pay something. The trick is to make that something tiny:
- Replication is over a **low-latency internal fabric** (kernel-bypass / RDMA, same rack), so a quorum ack is sub-microsecond to low-microseconds.
- We **batch** journal/replication: at 300K/sec, events arrive ~3µs apart; we amortize the durable write across a small batch (the Disruptor *naturally* batches — a consumer that falls slightly behind catches up by processing a batch, with no added wait). This raises throughput dramatically while adding only bounded latency.
- The matching thread reads from the same ring buffer **in parallel** with the journaller; it doesn't *block* on the durable write to compute the match. We just don't *release the outbound ack/publication* until the journal write for that sequence number is confirmed. So the engine does useful work concurrently with the durability write — the durable write is on the *ack* critical path, not the *matching* critical path.

Net: the sequencer is highly available, and its latency cost is bounded to a small, batched, same-rack quorum write — the price of never losing an acknowledged order, which is a price the business absolutely wants to pay.

**Interviewer:** Good. **How exactly do you guarantee fairness — strict price-time priority — end to end? Not just in the book, but across the whole path.** Two HFTs send orders "at the same time."

**Candidate:** Fairness has to be defended at every hop, because the book's FIFO is only as fair as the *order in which events reach it*. Let me trace it:

1. **At the book (already covered):** within a price level, FIFO queue = time priority; across levels, best-price-first = price priority. Aggressive orders sweep best-price-first; resting orders join the tail of their level. This is structurally correct *given* a fixed input order.

2. **The single point of truth for time is the sequencer**, not the gateways and not wall-clock timestamps. Two orders are ordered by the **sequence number the sequencer assigns**, full stop. We do *not* rely on clocks across machines (clock skew would make "who was first" ambiguous and gameable). The sequence number *is* the official time priority. This is exactly why I centralized sequencing.

3. **Fairness at ingress — the genuinely hard part.** If HFT-A and HFT-B truly send simultaneously, "who gets sequenced first" depends on the path from wire to sequencer. To make that fair and non-gameable:
   - **Symmetric gateways:** every member connects through equivalent gateway hardware with **equalized path lengths** — physical exchanges famously use *identical-length cables* to every co-located rack so no one is closer to the matching engine by a few meters of fiber. We replicate that principle: deterministic, equalized ingress.
   - **Timestamp at the earliest fair point** (gateway ingress, with hardware timestamping / PTP-synced NICs) so that the *arrival* order is captured before any internal queuing variance, and the sequencer orders by that hardware-captured arrival when merging multiple gateways — rather than by which gateway happened to forward first.
   - **No queue-jumping internally:** the path gateway→sequencer is a single lock-free FIFO ring buffer; nothing reorders within it.

4. **Auditability:** because every input event has a sequence number and the engine is deterministic, I can *prove* fairness after the fact — replay the journal and show that trades respect price-time on the recorded sequence. Regulators can be handed the journal and reproduce every trade. Fairness isn't just implemented; it's *provable*, which for a regulated exchange is the actual requirement.

So the honest answer to "two HFTs at the same time" is: we make "the same time" as meaningless as possible by equalizing physical paths and timestamping at a fair ingress point, then we impose one authoritative total order via the sequencer, and the book mechanically honors it. Perfect simultaneity is physically impossible to fully eliminate, but we make the residual unfairness symmetric and un-gameable, which is the real standard.

**Interviewer:** Let's drill the latency budget. **~20 µs wire-to-wire, matching step ~0.5–1 µs. Walk me through where the nanoseconds go and how you actually hit it.**

**Candidate:** Happy to — this is a systems-engineering problem as much as an architecture one. Wire-to-wire = NIC-in to NIC-out. The budget:

- **Network stack: kernel bypass.** The Linux kernel network stack alone is microseconds of overhead and huge jitter. We use **kernel-bypass networking** — DPDK or a vendor stack like Solarflare/Onload, or RDMA — so packets go from NIC to user-space ring buffer without syscalls, context switches, or interrupts. This is non-negotiable for single-digit µs.
- **No syscalls, no allocation, no GC on the hot path.** The matching thread runs a **busy-spin** loop polling the ring buffer — never blocks, never sleeps, never makes a syscall. All memory is **pre-allocated object pools**; zero allocation in steady state means zero GC and zero allocator latency. (If implemented in a managed language like Java — as LMAX did — you use off-heap structures and the GC-free patterns; many shops use C++ or Rust to sidestep GC entirely.)
- **Mechanical sympathy / cache:** the order book is laid out for **cache locality** — flat arrays over pointer-chasing where possible, struct-of-arrays, padding to avoid **false sharing** on the ring buffer cursors. The hot working set stays in L1/L2. A single L3 miss to DRAM is ~60-100ns; we design to avoid them on the match path.
- **Core pinning & isolation:** matching thread pinned to an **isolated CPU core** (`isolcpus`, no scheduler interference), IRQs steered to other cores, hyperthread sibling parked, NUMA-local memory. This crushes **jitter**, which at the p99.9 tail is the real enemy — a single scheduler preemption or page fault is a multi-microsecond spike.
- **Lock-free inter-stage handoff:** stages (gateway-decode → sequencer → matcher → publisher) communicate via the **Disruptor ring buffer** — a pre-allocated array with sequence-counter coordination, no locks, single-writer principle. Handoff between stages is a few nanoseconds, not a queue-with-mutex.
- **Branch-predictable, tight inner loop:** the match loop is small and predictable so the CPU pipeline stays full; we avoid virtual dispatch on the hot path.
- **What's NOT on the hot path:** risk checks (done upstream at the gateway, before sequencing), journaling (parallel consumer), market-data fan-out (downstream stage). The matching thread does *only* match. That's how the *match decision* stays **~0.5–1 µs** and wire-to-wire stays **~20 µs**.

The headline: we hit microseconds not by one clever trick but by **removing everything between the order and the decision** — no kernel, no locks, no allocation, no scheduler, no disk — and by making the one remaining thing (the match) fit in cache and run deterministically.

**Interviewer:** Pre-trade risk. You keep saying it's upstream. **A bad actor sends a fat-finger order to buy a billion shares, or an account with no buying power floods orders. Where and how do you stop it without adding latency to the match?**

**Candidate:** Risk is upstream *by design*, at the **gateway**, before the order is sequenced — for exactly the reason you're hinting at: the matching engine must stay a pure, fast, deterministic matcher and must never be the place we do credit lookups or policy. The risk checks:

- **Fat-finger / sanity limits:** max order size, max notional, price collars (reject or clamp orders priced absurdly far from the last/reference price), max orders/sec per session. These are simple, local, sub-microsecond checks against per-member configured limits held in memory at the gateway.
- **Buying-power / credit:** each account has a pre-computed available-credit figure cached at the gateway. An order is checked and the credit is decremented *optimistically* at ingress; replenished on cancel/reject/settlement. This keeps the check local and fast — we are NOT doing a synchronous call to a remote ledger per order. Credit state is updated asynchronously from the trade stream.
- **Self-trade prevention** (wash-trade compliance): if a member would trade against their own resting order, we cancel/decrement per policy — this can be enforced at the gateway or as a flagged rule the engine honors deterministically.
- **Throttles & kill switches:** per-member rate limits, and an exchange-wide **kill switch / circuit breaker** that can halt a symbol (e.g., on a volatility trip) — halts are themselves *sequenced events* in the journal so they're deterministic and ordered relative to orders.

Crucially, all of this is **horizontally scalable** — gateways are stateless-ish (member-affinity, not symbol-affinity) and we add more of them under load. The expensive, policy-heavy, occasionally-remote work lives where we *can* scale out and *can* tolerate a few extra microseconds, and the matching core stays pristine. If a check needs data the gateway doesn't have locally, we pre-load/replicate that data to the gateway rather than calling out on the hot path. The principle throughout: **push complexity to the edges, keep the center simple, deterministic, and fast.**

**Interviewer:** Market data fan-out — thousands of subscribers want top-of-book and depth in real time, fairly. How?

**Candidate:** Market data is the high-fan-out, high-bandwidth side, and it must *not* touch the matching thread. The matcher emits a compact stream of **trade prints + book deltas** to the publication bus; a separate **market-data tier** consumes that and fans out.

- **UDP multicast** for the public feeds: the matcher publishes once; the network replicates to all subscribers. This is the only way to fan out to thousands of consumers without the publisher doing O(subscribers) work — and it's *fair*, because every subscriber receives the same multicast packet at (network-)equal time, rather than us serially unicasting (which would advantage whoever we send to first).
- **Multiple feed levels:** L1 (top-of-book) is a thin, cheap feed; L2/L3 (full depth) is heavier; trade prints separate. Subscribers pick what they can consume.
- **Sequence numbers on every market-data message** so subscribers detect gaps; a separate **recovery/replay service** (off the hot path) serves retransmits, so a slow consumer's request never stalls the live feed.
- **Conflation** for slow or non-latency-sensitive consumers (e.g. a retail UI): a separate conflating publisher that periodically snapshots the book is fine for them — but the HFT feed is never conflated; it's every tick.
- **Fairness in publication:** all subscribers of a given feed get the data via the same multicast, and the *internal* delay from match to publish is constant and minimal. We don't give any subscriber an internal head start.

Again the pattern: the matching engine emits a single deterministic output stream; fan-out, recovery, conflation, and per-client concerns all live downstream where they can scale independently.

**Interviewer:** We're near time. Give me the trade-off recap — what you chose, what you gave up, and where this design would *not* be the right call.

**Candidate:** Let me consolidate.

**The signature decisions and what each buys / costs:**

1. **Single-threaded, in-memory, deterministic matching engine per symbol (LMAX/mechanical-sympathy).**
   - *Buys:* correctness for free (no locks, no races), provable price-time fairness, the lowest tail latency, and — via determinism — cheap replay, recovery, testing, and audit.
   - *Costs:* a per-symbol throughput ceiling at one core's capacity (which we showed has ~10x headroom for our load), and the discipline required (no allocation, core pinning, kernel bypass — it's hard engineering).
   - *Why it's right here:* the workload is sequential by nature (you can't honor time priority out of order), tiny per operation, and correctness-critical. Coordination would cost more than it saves.

2. **Event-sourced, sequenced, replicated journal as the source of truth; book is derived state.**
   - *Buys:* zero acknowledged-order loss, deterministic recovery to exact state, clean failover via state-machine replication, and a perfect regulatory audit trail.
   - *Costs:* a bounded durability latency tax on the ack path (mitigated by batching + same-rack quorum + parallel journaller), and the operational machinery of snapshots + replay.

3. **Partition by symbol; parallelize across symbols, never within a book.**
   - *Buys:* clean horizontal scale of the *exchange* with zero cross-partition coordination (symbols never interact), while each book stays simple.
   - *Costs:* load imbalance if one symbol is vastly hotter than others — handled by placing hot symbols on dedicated engines and migrating partitions (a sequenced, deterministic cutover).

4. **Push complexity to the edges:** risk at the gateways (scale-out, can tolerate µs), fan-out via multicast downstream (high bandwidth, off hot path), keep the center pristine.
   - *Buys:* the matching core stays minimal and fast; the scalable/messy parts live where scaling and slack are acceptable.

**Where this design is NOT the right call:** if the requirement were *not* microsecond latency and *not* strict ordering — say a high-throughput, eventually-consistent order-matching for a casual marketplace — I'd absolutely reach for a partitioned, multi-threaded, database-backed design and accept some non-determinism for developer velocity and elastic scale. The single-threaded deterministic core is the right answer *specifically because* the requirements were microsecond latency, legal price-time fairness, and zero-loss durability. Match the architecture to the constraints — and here, the constraints demand discipline over distribution.

**One-line thesis to close:** a matching engine is a deterministic state machine, so I made the *core* as small, single-threaded, and deterministic as possible, and built durability, fairness, and scale *around* it via a sequenced replicated log and symbol partitioning — getting microsecond latency and provable correctness at the same time.

**Interviewer:** That's a strong design and a clear point of view. Thanks — that's a hire.

**Candidate:** Thank you — I enjoyed it. If we had more time, the next things I'd go deep on are the partition-migration cutover protocol for rebalancing hot symbols, the exact snapshot-coordination with replicas, and the auction/opening-cross matching algorithm, which has its own fairness rules distinct from continuous trading.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
