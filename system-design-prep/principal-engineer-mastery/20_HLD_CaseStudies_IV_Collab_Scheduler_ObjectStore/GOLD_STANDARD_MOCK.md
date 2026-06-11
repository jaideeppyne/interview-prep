# GOLD STANDARD MOCK INTERVIEW

## Design Google Docs / Real-Time Collaborative Editing

**Level:** FAANG Principal / Staff Engineer (L6/L7)
**Outcome:** STRONG HIRE
**Format:** Full interview transcript — interviewer prompts and probes in bold, ideal candidate responses in first person.

---

**Interviewer:** Let's design a real-time collaborative document editor — think Google Docs. Multiple people editing the same document at the same time, seeing each other's changes live. Where do you want to start?

**Candidate:** Great problem — this is one of my favorite designs because the interesting part isn't the CRUD plumbing, it's the consistency model under concurrent editing. Before I draw anything, let me scope it with you so we build the right system, then I'll size it, then I'll commit to the signature decision early — which here is the concurrency-control algorithm, OT versus CRDT — because almost every other choice flows downstream from it.

Let me start with clarifying questions in four buckets: functional scope, scale, consistency expectations, and what's explicitly out of scope.

On functional scope:
- We want rich-text documents — text with bold/italic, headings, lists — not just plain text? I'll assume yes, but I'll model plain text first and note where rich formatting changes things.
- Real-time multi-user editing with live cursors and presence ("Jane is editing")?
- Offline editing that syncs back when you reconnect?
- Comments, suggestions/track-changes, version history?

**Interviewer:** Yes to live editing, presence, cursors, offline sync, and version history. Comments and suggestion mode you can mention but don't need to design in depth. Assume rich text.

**Candidate:** Perfect. On scale and the non-functional targets:
- How many concurrent editors on a *single* document? This is the number that actually stresses the design. Google Docs historically capped real-time editors around 50–100 per doc; beyond that you go read-only. I'll design for up to ~100 concurrent editors per document, with the common case being 2–10.
- Total documents and DAU across the system — to size storage and fanout fleet.
- Latency target: what's "real-time"? I'll aim for local echo that's instant (optimistic apply on the client, 0 ms perceived) and remote changes visible to collaborators in under ~100 ms p50, ~200–250 ms p99 within a region.

**Interviewer:** Design for 100 concurrent editors per doc max. Assume 100M DAU, a few billion documents total. Your latency targets are good.

**Candidate:** And on consistency — this is the one I want to nail explicitly because it defines correctness:

The hard requirement is **convergence**: every client that has seen the same set of operations must end up with byte-identical document state, regardless of the order operations arrived in or network delays. A secondary requirement is **intention preservation**: when I type "X" between characters A and B, after everyone else's concurrent edits are applied, "X" should still sit between the content that *was* A and B — not teleport somewhere semantically wrong. These two — convergence and intention preservation — are the bar. We do *not* need linearizability across the whole system; we need eventual convergence with a well-defined merge.

**Interviewer:** That's the right framing. Go ahead with assumptions and sizing.

**Candidate:** Let me lock in assumptions:

**Assumptions**
- Up to 100 concurrent editors/doc; typical 2–10.
- Plain-text core model, extended to rich text via formatting operations.
- Optimistic local apply; server is the source of truth for global ordering.
- Single logical owner (sequencer) per active document at any time — I'll defend this.
- Offline edits buffered on-device and reconciled on reconnect.
- 100M DAU, ~few billion docs, average doc ~50 KB of text + history.

Now estimation. Let me reason about the load that matters.

**Estimation**

*Edit rate per user.* A fast typist does ~100 words/min ≈ ~8–9 chars/sec while actively typing. But people don't type continuously, and clients **batch keystrokes** — we don't ship one op per character; we coalesce into one operation every ~50–100 ms. So per actively-typing user it's roughly ~10–20 ops/sec at the wire if we don't batch, but with batching it's closer to ~10 ops/sec, and realistically only a fraction of editors type simultaneously.

*Per-document op throughput.* Worst case: 100 editors, say 20 actively typing at once × ~10 ops/sec ≈ **~200 ops/sec on a single hot document**. The server must transform and broadcast each op to ~100 recipients → ~200 × 100 = **~20,000 outbound messages/sec for one hot doc**. That's the fanout pressure, and it tells me the per-doc sequencer must be cheap per op and the fanout layer must be efficient — small binary deltas, not full-doc resends.

*System-wide concurrency.* 100M DAU; suppose 5% are in an editing session at peak → 5M concurrent WebSocket connections. At ~10–50K connections per gateway node, that's ~100–500 gateway nodes for connection termination. Manageable.

*Write volume to durable storage.* We do NOT persist every keystroke op to the primary datastore synchronously — we'd melt the DB. We append ops to a fast op-log (think a per-doc append-only log / Kafka-like partition or a log-structured store) and periodically **snapshot**. If 1M docs are actively edited per second-ish window at ~tens of ops each, we're appending on the order of low-millions of small records/sec to the log fleet — fine for an append-only, partitioned log.

*Storage.* Few billion docs × ~50 KB ≈ low hundreds of TB for current content, plus history. History dominates if we keep every op forever, so I'll compact: keep recent fine-grained ops, snapshot, and prune old ops behind named versions. Object storage (S3-class) for snapshots + blobs, with metadata in a sharded DB.

The headline: **fanout and per-op transform cost dominate the hot path; durable write volume is tamed by op-log + snapshots.**

**Interviewer:** Good. Show me the API and the architecture.

**Candidate:** Here's the API. I'll split it into a thin REST surface for lifecycle and the WebSocket protocol for the live edit channel, which is where the real action is.

**REST (lifecycle, infrequent):**
```
POST   /v1/docs                         -> create doc, returns docId
GET    /v1/docs/{docId}                 -> metadata + current snapshot pointer
GET    /v1/docs/{docId}/snapshot        -> latest snapshot (state + revision)
GET    /v1/docs/{docId}/history?from&to -> version history / named revisions
POST   /v1/docs/{docId}/share           -> ACL changes
```

**WebSocket / edit channel (the hot path):**
```
// Client -> Server
JOIN     { docId, sinceRevision }         // open session, resume from a known rev
OP       { docId, clientId, baseRevision, ops:[...], opSeq }  // an edit
CURSOR   { docId, clientId, range:{anchor,head} }            // selection/cursor
PING     { }                              // liveness

// Server -> Client
ACK      { clientId, opSeq, serverRevision }   // your op was sequenced
OP       { fromClientId, serverRevision, ops:[...] }  // someone else's edit (already transformed)
PRESENCE { docId, peers:[{clientId,name,color,cursor}] }
SYNC     { snapshot, serverRevision }     // server-driven catch-up / reset
```

The two fields that carry the whole design are **`baseRevision`** (the server revision the client's op was generated against) and the server-assigned **`serverRevision`** (the global total order). Those let the server know exactly which concurrent ops it must transform a new op against.

Now the architecture:

```
   ┌──────────┐   ┌──────────┐   ┌──────────┐        Clients (browser/app)
   │ Client A │   │ Client B │   │ Client C │  - local doc replica + pending op queue
   └────┬─────┘   └────┬─────┘   └────┬─────┘  - optimistic apply, then reconcile on ACK
        │ WS           │ WS          │ WS
        ▼              ▼             ▼
   ┌─────────────────────────────────────────┐
   │        Edge / WebSocket Gateway          │  - TLS, auth, connection mgmt
   │   (sticky-ish; ~10-50K conns per node)   │  - routes by docId to the doc's owner
   └───────────────────┬─────────────────────┘
                       │  route by docId (consistent hashing / placement service)
                       ▼
   ┌─────────────────────────────────────────┐
   │   Collaboration / Sequencer Server       │  <== ONE active owner per docId
   │   (per-doc actor, single-threaded loop)  │
   │   - assigns global serverRevision order  │
   │   - OT: transform incoming op vs the     │
   │     concurrent ops it missed             │
   │   - broadcasts transformed ops (fanout)  │
   │   - tracks presence/cursors              │
   │   - holds in-memory doc + recent op tail │
   └───────┬──────────────────────┬───────────┘
           │ append (durable)     │ snapshot (periodic)
           ▼                      ▼
   ┌────────────────┐     ┌────────────────────┐
   │  Op Log Store  │     │  Snapshot / Blob   │
   │ (append-only,  │     │  Store (S3-class)  │
   │  per-doc       │     │  + Metadata DB     │
   │  partitioned)  │     │  (sharded, ACLs,   │
   │                │     │   version index)   │
   └────────────────┘     └────────────────────┘

   Supporting: Placement/Ownership service (which node owns docId) backed by
   a lease/lock (e.g. ZooKeeper/etcd/consistent-hash + leases).
   Presence is ephemeral; cursors ride the same WS channel.
```

The critical structural decision: **each active document is served by exactly one collaboration-server "owner" at a time** — a single-threaded per-document actor. That gives me a serialization point so I can assign a clean total order (the global revision number) without distributed consensus on every keystroke. The placement service maps `docId -> owner node` and hands out a lease so two nodes never own the same doc simultaneously.

**Interviewer:** Why a single owner per document? Isn't that a scalability and availability problem?

**Candidate:** It's a deliberate trade, and I want to defend it because it's load-bearing.

Scalability: it's *per-document*, not global. A single doc maxes at ~100 editors and ~200 ops/sec — trivial for one core. We scale *across* documents by sharding millions of docs over the fleet via consistent hashing. So there's no global bottleneck; the bottleneck is per-doc, and per-doc load is bounded by the product constraint.

Why single-owner at all: assigning a **total order** to operations is the cleanest way to get convergence with OT. If I let two servers both sequence ops for the same doc, I'm back to distributed consensus (Raft/Paxos) on the hot keystroke path — that adds a round-trip and complexity for a problem the single-owner model solves for free. The serialization point is the whole point.

Availability: yes, single-owner means we must handle owner failure. I handle it with leases + a durable op-log. If the owner dies, its lease expires, the placement service elects a new owner, and the new owner **rebuilds in-memory state by loading the latest snapshot and replaying the op-log tail**. Clients reconnect (they were going to reconnect through the gateway anyway) and resume with `JOIN { sinceRevision }`. Recovery is seconds, and because clients hold optimistic local state and a pending-op queue, the user keeps typing through a brief blip and re-syncs after. So durability lives in the log, not in the owner; the owner is a fast cache + sequencer.

If I needed even higher availability I could run the owner as a small Raft group (primary + replicas committing the op-log), trading a bit of latency for instant failover. I'd reach for that only if measured failover gaps hurt SLO.

**Interviewer:** Let me get into the heart of it. Two users have the document "AC". User 1 inserts "B" at position 1 to make "ABC". At the *exact same time*, User 2 inserts "X" at position 1. Neither has seen the other's edit. Walk me through what happens.

**Candidate:** This is the canonical concurrent-edit conflict, and it's exactly where naive systems break. Let me show why it breaks, then how I fix it.

Naive (broken) approach — just relay raw ops:
- Both ops are "insert at index 1." Doc starts "AC" (A=index0, C=index1).
- User 1 applies its own: insert "B" @1 → "ABC". Then receives User 2's raw op "insert X @1" and applies it @1 → "AXBC".
- User 2 applies its own: insert "X" @1 → "AXC". Then receives User 1's raw op "insert B @1" and applies it @1 → "ABXC".
- Now User 1 has "AXBC" and User 2 has "ABXC". **Divergence.** The system is broken — same ops, different results. Unacceptable.

The root cause: an operation's index is only meaningful relative to the document state it was created against. User 2's "@1" meant "before C," but once "B" is inserted, raw index 1 no longer points where User 2 intended.

**The fix is Operational Transformation (OT).** The server is *not* a dumb relay — it's a transformer. Here's the flow:

1. Server has the doc at revision R = "AC". It picks a total order. Say User 1's op arrives first and gets sequenced as revision R+1: `ins("B", 1)`. Doc on server → "ABC".
2. User 2's op arrives stamped `baseRevision = R` — meaning "I generated this against 'AC', I have NOT seen revision R+1." The server detects User 2 is behind by one op (User 1's insert).
3. The server **transforms** User 2's op against User 1's op. Transform function `T(op_a, op_b)` answers: "given that op_b was applied first, how must I adjust op_a so it preserves its original intention?"
   - User 1 inserted 1 char at index 1, which is ≤ User 2's index. So User 2's insert index must shift right by 1: `ins("X", 1)` becomes `ins("X", 2)`.
4. Server applies the transformed op at revision R+2: `ins("X", 2)` to "ABC" → "ABXC".
5. Server broadcasts to User 1 the *transformed* op `ins("X", 2)`. User 1 (currently at "ABC") applies it → "ABXC".
6. User 2 receives the ACK plus User 1's op `ins("B", 1)`, transforms *its own* pending state symmetrically, and converges to "ABXC".

Both land on **"ABXC"**. Convergence achieved, and both inserts survived (intention preserved).

Now — notice I had to break a tie: both wanted index 1. The transform needs a deterministic tie-break rule (e.g., "lower clientId / earlier in total order wins the left position"). As long as *every* replica applies the *same* tie-break, they converge. Without a consistent tie-break you can get "ABXC" vs "AXBC" — so the tie-break rule is part of correctness, not cosmetics.

**Interviewer:** So to be explicit — what does the server actually do: relay or transform?

**Candidate:** It transforms. This is the single most important "no" in the design: **the server is not a relay.** If it just rebroadcasts raw ops, clients diverge, as I just showed.

Concretely the per-doc owner runs a single-threaded loop:
1. Receive an op with its `baseRevision`.
2. Compute the set of ops it has sequenced since `baseRevision` — the ops this client hadn't seen.
3. Transform the incoming op against each of those, in order, to "fast-forward" it to head revision.
4. Apply the transformed op to the authoritative in-memory doc, assign the next `serverRevision`.
5. Append to the op-log (durable).
6. ACK the sender; broadcast the transformed op to all other peers.

Because there's a single owner with a single total order, step 2 is just "the contiguous tail of the log after `baseRevision`" — no ambiguity. The client does the mirror-image transform locally so its optimistic state reconciles with what the server decided. This is the classic client/server OT model (Jupiter algorithm), which is what Google Docs / Wave used. The reason the *client* also transforms: the client optimistically applied its own op already; when the server's authoritative ordering comes back, the client must transform any in-flight pending ops against the server's stream so local and server states meet.

**Interviewer:** You keep mentioning CRDTs. OT versus CRDT — which would you pick here, and why? I want a real opinion, not "it depends."

**Candidate:** I'll give you the opinion and the reasoning, because this is *the* signature decision.

**For this system — a server-mediated, Google-Docs-style editor — I choose OT (client/server Jupiter-style).** And I'll tell you exactly when I'd flip to CRDT.

First, what each is:

**OT (Operational Transformation):** Operations are expressed as positional intents (`insert@i`, `delete@i`). Concurrency is resolved by *transforming* ops against each other so they can be applied in different orders and still converge. It needs a transformation function for every pair of op types and — critically — usually a **central server to bound and order the concurrent set**, because writing correct transforms for arbitrary peer-to-peer topologies (the general N-way case) is notoriously hard to get right. The client/server restriction makes the transform space tractable and proven.

**CRDT (Conflict-free Replicated Data Type):** Instead of transforming, give every character a **globally unique, immutable identifier** and a position derived from a dense ordering (e.g., fractional indices, or identifiers in a tree as in RGA/Logoot/LSEQ/Yjs). Concurrent inserts don't collide because each character has its own stable ID and a deterministic order relation; you never reinterpret an index. Deletes become **tombstones** — you can't truly remove a char (its ID anchors others' positions), so you mark it deleted and garbage-collect later. CRDTs converge by *construction* and don't require a central sequencer — any peer can merge any other peer's ops, in any order, commutatively.

Concretely, my "insert at position 1" example under a CRDT: User 1's "B" gets an ID like `(siteId=1, counter=5)` placed between the IDs of A and C; User 2's "X" gets `(siteId=2, counter=3)` placed between the same two. When they merge, both characters exist with stable IDs, and the order between B and X is decided by comparing their IDs deterministically — no index arithmetic, no transform, same result on every replica. That's the elegance: ordering is intrinsic to the data, not recomputed.

Now the decision:

| Dimension | OT | CRDT |
|---|---|---|
| Topology | Shines with central server | Shines P2P / multi-master / offline-first |
| Algorithmic complexity | Transform functions, hard for rich ops | Convergence "for free," but data model is heavier |
| Metadata overhead | Op is small (index + char) | Per-char IDs + tombstones → memory/space overhead |
| Maturity for rich text | Battle-tested (Google Docs) | Newer, now strong (Yjs, Automerge) |
| Garbage collection | Not needed (no tombstones) | Tombstone GC is a real problem to solve |

**Why I pick OT here:** we already committed to a **single-owner sequencer per doc** for ordering, presence, and fanout. Given a central authority, OT's hardest case (arbitrary P2P transforms) disappears — we're in the well-understood client/server regime that powers Google Docs at scale. OT keeps ops tiny (great for our 20K msg/sec fanout), needs no tombstone GC, and the server's total order makes "which ops to transform against" unambiguous. The cost is implementation rigor: the transform functions, especially across rich-text operations and tie-breaks, are subtle and must be exhaustively tested.

**Why Google Docs uses OT:** it was built server-centric from day one (Wave/Jupiter lineage), pre-dating mature text CRDTs, and the central-server model makes OT both correct and efficient. There was no need to pay CRDT's per-character metadata tax.

**Why many newer apps (Figma-ish collab, Yjs/Automerge-based tools, local-first apps) use CRDTs:** they want **offline-first, peer-to-peer, or multi-master** behavior where there *is no* single authoritative server to sequence ops — or they want each client to merge independently. CRDTs converge without a central transformer, which is exactly what you need when edits can flow over a mesh or sit on a device for a week. The metadata/tombstone cost has been driven way down by modern libraries (Yjs's structure is remarkably compact), so the historical "too heavy" objection is weaker today.

**My bottom line:** for a Google-Docs clone with a central collaboration tier and ≤100 editors/doc, **OT** is the right call — it's proven, lean on the wire, and aligns with the sequencer we already need. If the requirement were *local-first, P2P, or weeks-long offline with no trusted central authority*, I'd switch to a **CRDT** without hesitation. I'd never run general N-way OT peer-to-peer — that's the worst of both worlds.

**Interviewer:** Pushback — you're hand-waving the transform functions. Rich text isn't just insert and delete. Bold, headings, a delete that spans a region someone else is editing. Doesn't OT's complexity explode and become a correctness liability?

**Candidate:** Fair hit, and it's the strongest argument *against* OT. Let me not hand-wave it.

You're right that the transform matrix grows with op types: `insert`, `delete`, and `applyStyle/retain` (formatting) each need transforms against each other — and the rich-text ones are where bugs hide (e.g., two users bolding overlapping ranges, or a delete that straddles another user's insert). The number of transform pairs grows roughly quadratically with op types, and each must satisfy the **transform properties (TP1, and for some topologies TP2)** that guarantee convergence. Getting TP2 right historically is where OT implementations have shipped subtle bugs.

Here's how I contain it rather than pretend it's free:

1. **Model the document as a sequence of operations over a flat character buffer with formatting as separate "annotation" ops** — the proven approach is an OT-friendly model like shipping deltas (à la Quill's Delta / `retain/insert/delete` with attributes). Formatting becomes a `retain(n, {bold:true})` op, which transforms against inserts/deletes by the same index-shift logic — it does *not* multiply complexity the way a bespoke per-feature op would. This collapses "rich text" into a small, closed set of op primitives. That's the key engineering move: **a minimal op algebra, not one op per UI feature.**

2. **Restrict to client/server (TP1-only regime).** Because the server defines the total order, I only ever need transforms that satisfy TP1 — I never need the hairy TP2 property that general P2P OT requires. That removes the single biggest class of OT correctness bugs. This is *exactly why the single-owner decision pays off twice.*

3. **Test the transform functions adversarially**: property-based/fuzz testing that generates random concurrent op sequences, applies them in all valid orders, and asserts identical convergence — plus a canonical replay corpus. The transform layer is small and pure (no I/O), so it's cheap to fuzz millions of cases in CI.

So I accept the complexity is real and concentrated in a small, well-isolated, heavily-tested pure module — rather than letting it sprawl. If after all that the rich-text transform burden still felt unsafe for the team, that's the moment I'd seriously re-evaluate a CRDT, since CRDTs get convergence by construction. I'm choosing OT with eyes open, not because I think it's trivial.

**Interviewer:** Now offline. I edit on a plane for two hours, making 500 edits. Three other people edited the doc meanwhile. I land and reconnect. How do my edits converge — and how is that experience not terrible?

**Candidate:** Offline is where the optimistic-client design earns its keep. Walk-through:

While offline, the client is fully functional because it holds a **local replica + a pending-op queue**. Every edit is applied optimistically to local state and appended to the queue, each tagged with the `baseRevision` it was generated against (the last server revision the client saw before going offline — call it R_offline). The user sees zero latency; they don't even know they're offline for editing purposes.

On reconnect, the client does `JOIN { docId, sinceRevision: R_offline }`. The server replies (or streams) the ops the client missed — the three other people's edits, revisions R_offline+1 … R_now. Now we reconcile, and the direction of transform matters:

1. The client first **transforms its 500 pending ops against the server's missed ops** to fast-forward them onto current head — same OT transform, just a longer batch. Equivalently, it can transform incrementally.
2. The client then sends its pending ops (batched) to the server with the appropriate base. The server transforms them against anything that landed in the meantime (handling the race where new ops arrive during reconnect), sequences them, and broadcasts.
3. The server ACKs; client's pending queue drains; everyone converges.

The reason this is *safe*: OT transforms are associative/composable enough that "500 ops vs M ops" is just the pairwise transform applied across the batch. It's the same machinery as the single-op case — offline is "concurrent editing with a very long delay," nothing categorically new. That's a nice property of getting the concurrency model right: offline falls out almost for free.

Why the experience isn't terrible:
- **No data loss**, no "your changes conflict, pick one" modal. Both sides' intentions are preserved by the transform.
- For very long offline windows where the op-log tail has been compacted past R_offline, the server can't replay op-by-op. Fallback: server sends a **fresh snapshot at R_now**, and the client transforms its pending ops against the *diff* between R_offline's snapshot and R_now — or, worst case, does a three-way merge. I'd keep enough op-log retention (say, days) that op-replay is the normal path and snapshot-diff is the rare path.
- One honest caveat: with extreme divergence, intention preservation can still produce a result a human finds surprising (e.g., your edited sentence and theirs interleave oddly). That's inherent to *any* automatic merge — OT or CRDT. For that, **version history + "suggesting mode"** is the human-level escape hatch, not the algorithm. I'd surface a non-blocking "this doc changed a lot while you were away — review changes?" affordance rather than block the merge.

**Interviewer:** Let's talk presence and cursors. How do other people's cursors move correctly while text is being inserted and deleted around them?

**Candidate:** Cursors are subtle precisely because a cursor is a *position*, and positions shift when text changes — so a cursor is essentially an op that must be transformed too.

Design:
- **Presence** (who's here, name, color, online/idle) is **ephemeral** state held by the per-doc owner and broadcast via `PRESENCE`. It's not durable — if the owner restarts, presence is rebuilt as clients re-announce on `JOIN`. I keep presence out of the durable store entirely; it's high-churn, low-value-if-lost.
- **Cursor/selection** is sent as a range `{anchor, head}` on the WS channel. Here's the key: when User A's cursor is at index 10 and User B inserts 3 chars at index 5, A's cursor must move to index 13 on everyone's screen. So I **transform remote cursors through the same OT pipeline**: a cursor position transforms against an insert/delete exactly like an op index does. The owner can transform-and-rebroadcast cursors, or clients transform received cursors against ops they apply locally. I prefer clients transforming locally — it's cheaper on the server and naturally consistent because clients already apply the ops in order.
- Cursors are **throttled** (e.g., max ~10–20 updates/sec/user) and are **lossy/best-effort** — dropping a cursor frame is fine, dropping an edit op is not. Different reliability tiers on the same channel.

So presence/cursor reuses the OT transform machinery for positions, which is another payoff of having one coherent positional model.

**Interviewer:** Persistence and history. You said you don't write every keystroke to the primary DB. Make that concrete — durability, snapshots, and version history.

**Candidate:** Right. Three layers, each with a different durability/cost profile:

1. **Op-log (durable, hot path).** Every sequenced op is appended to a per-doc, append-only log — partitioned by `docId` (Kafka-style log or a log-structured store on fast disk/SSD, replicated). This is the **source of truth for durability**. Append is cheap and sequential. The owner ACKs a client only after the op is durably appended (or appended to a replicated quorum) — that's the durability guarantee. This is what lets a crashed owner be rebuilt: snapshot + replay log tail.

2. **Snapshots (periodic).** The op-log grows unbounded, and replaying millions of ops on recovery is slow. So the owner periodically (every N ops or T seconds, e.g., every ~1000 ops / few minutes) materializes the full document state and writes a **snapshot** `{state, serverRevision}` to blob/object storage (S3-class), with a pointer in the metadata DB. Recovery = load latest snapshot + replay only the ops after it → fast (seconds). Snapshots also serve `GET /snapshot` for new joiners so they don't replay history from zero.

3. **Version history (product feature).** History reuses the op-log: a "version" is just a named/auto-checkpointed `serverRevision`. To show a doc at any point, load nearest snapshot ≤ that revision and replay forward. To bound storage, I **compact**: keep fine-grained ops for recent edits, coalesce older ops into coarser checkpoints (hourly/daily named versions), and prune the redundant fine-grained ops behind them — keeping history navigable without storing every keystroke forever.

Metadata (ACLs, title, owner, current revision, snapshot pointer, share links) lives in a **sharded relational/NoSQL store keyed by docId**, separate from content. ACL check happens at `JOIN`/REST, cached at the gateway/owner for the session.

Storage math recap: content is hundreds of TB on object storage (cheap); op-logs are bounded by retention window; snapshots are periodic so not per-op. The expensive thing (per-op durable writes) is an *append*, which is the cheapest possible durable write. That's the whole reason this scales economically.

**Interviewer:** One more pushback. You've put a lot on the single-owner per-doc actor — sequencing, transforming, fanout, presence, durability ACKs. That node is a hot spot and a SPOF for that doc. Convince me this doesn't fall over under your worst-case 100-editor doc.

**Candidate:** Good — let me quantify rather than assert.

Worst case I sized: ~200 ops/sec inbound, ~20K outbound messages/sec for one hot doc. Let me check each responsibility:

- **Transform cost:** each op transforms against the small set of ops since its `baseRevision`. Clients are near head, so that set is typically 0–5 ops; an insert/delete transform is a handful of integer comparisons and index shifts — sub-microsecond. 200 ops/sec × a few transforms = negligible CPU. Even pathological backlogs (offline client with 500 ops) are a one-time batch, not steady-state.
- **Fanout:** 20K small messages/sec is the real cost. Each message is a tiny binary delta (op type + index + few bytes), not the full doc. 20K × ~50 bytes ≈ 1 MB/sec egress for the hottest doc — trivial. The owner hands messages to the gateway layer, which does the actual socket writes; I can even offload pure fanout to the gateway fleet so the owner just publishes once and gateways replicate to their local connections. That keeps the owner's per-op work O(1)-ish regardless of editor count.
- **Durability ACK:** an append to a replicated log; sub-millisecond to low-ms. It's in the latency path but well within the ~100 ms p50 budget.
- **Presence:** throttled, lossy, cheap.

So a single core comfortably serves the worst-case doc with headroom. The "hot spot" is bounded by the product cap (100 editors), which is exactly why per-doc single-ownership is safe — *the per-doc load can't grow unboundedly*. We scale the *number* of docs across the fleet, not the load per doc.

On **SPOF**: it's a SPOF only for *that one doc*, and only for a few seconds. Mitigations, in order of cost:
1. Durable op-log means **no data loss** ever on owner death — worst case is a brief availability blip.
2. Lease-based failover: lease expiry (~few sec) → placement service re-homes the doc → new owner loads snapshot + log tail → clients auto-reconnect and resume from `sinceRevision`. Clients keep editing locally throughout (optimistic + pending queue), so users may not even notice.
3. If a few-second blip violates SLO for premium/large docs, **run the owner as a small Raft group** (primary + 2 followers replicating the op-log) for sub-second failover — at the cost of a consensus round per op. I'd enable that selectively, driven by measured SLO, not by default — most docs don't need it.

So: bounded load, no data loss, seconds-level failover by default, sub-second available as a paid upgrade. I'm comfortable that the single-owner model holds.

**Interviewer:** We're near time. Give me the trade-off recap and where you'd invest next.

**Candidate:** Recap of the decisions and their trade-offs:

1. **Single-owner per-doc sequencer (the structural keystone).** Gives a clean total order → makes OT correct and cheap, simplifies presence and fanout. Trade-off: per-doc SPOF, handled by durable op-log + lease failover (+ optional Raft). Justified because per-doc load is product-capped at ~100 editors.

2. **OT over CRDT (the signature algorithm choice).** With a central server, OT is proven (Google Docs lineage), lean on the wire, no tombstone GC, and the server's total order keeps us in the easy TP1-only regime. Trade-off: rich-text transform functions are subtle — I contain that with a minimal op algebra (retain/insert/delete + attributes) and adversarial fuzz testing. I'd switch to a **CRDT** the moment the requirement became local-first / P2P / no-central-authority — and I'd never run general N-way OT peer-to-peer.

3. **Optimistic client + pending-op queue.** Zero perceived latency, and offline sync becomes "concurrent editing with long delay" — it reuses the exact same transform pipeline. Trade-off: clients are more complex (they transform too), and extreme divergence can surprise humans — mitigated by version history and suggesting mode.

4. **Op-log (durable append) + periodic snapshots + compaction.** Tames the write-volume problem: the per-op durable write is just an append; full materialization is periodic. Trade-off: recovery requires snapshot+replay, bounded by snapshot frequency.

5. **Cursors/presence reuse the positional OT model;** ephemeral, throttled, best-effort — separate reliability tier from edits.

Where I'd invest next, given more time:
- **Rich-text transform completeness** — the formatting transform matrix and its TP1 proofs/fuzzing; this is the highest-risk correctness area.
- **Large-doc scaling beyond a single op stream** — sectioning very large documents so editing different parts doesn't serialize on one log (sub-document ownership).
- **Access control & sharing semantics** at the op level (suggesting mode, comments anchored to ranges that survive edits — again a transform problem).
- **Observability**: per-doc convergence assertions in production (sample replicas, hash their state, alert on divergence) — because the one bug you must never ship in this system is silent divergence.

The throughline: get the concurrency model right (total order + OT transforms), and everything else — offline, cursors, history, recovery — becomes a reuse of that one well-tested core. That's the design I'd build.

**Interviewer:** That's a strong design. Thanks.

**Candidate:** Thank you — I enjoyed it. Happy to go deeper on the rich-text transform matrix or the CRDT alternative if useful.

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
