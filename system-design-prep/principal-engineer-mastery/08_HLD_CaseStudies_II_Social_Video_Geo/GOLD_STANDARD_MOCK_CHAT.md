# Gold-Standard Mock Interview — Design WhatsApp-Scale Real-Time Chat (L6/L7)

> **Level:** FAANG Principal / Staff Engineer
> **Outcome:** STRONG HIRE
> **Format:** Full transcript. Candidate drives, quantifies, names trade-offs, defends under pushback.

---

**Interviewer:** Design a real-time messaging system at WhatsApp scale — one-to-one and group chats, delivery receipts, online/offline, and message ordering within a conversation. Where do you start?

**Candidate:** Great problem — the interesting parts are connection fan-out, per-conversation ordering, and presence at tens of millions of concurrent sockets, not the CRUD of storing a message. Let me scope, size the connection math explicitly, then commit to the signature decisions: WebSocket routing topology, how we guarantee order *per conversation* (not globally), and how presence stays cheap without lying too much.

**Functional scope (in):**
1. **1:1 and group messaging** — text first; media as blob references.
2. **Delivery semantics** — sent → delivered → read receipts (at-least-once on the wire, idempotent on the client).
3. **Ordering** — strict total order *within a conversation*; cross-conversation order irrelevant.
4. **Presence** — online / last-seen / typing indicators (best-effort).
5. **Offline catch-up** — pull history since last sync cursor on reconnect.

**Out of scope:** E2E encryption design, voice/video, search, moderation pipelines — I'll mention seams.

**Assumptions:**
- **2B registered users, ~500M DAU**, ~1.5B messages/day (order of WhatsApp-scale).
- **Peak concurrent connections ~50M** (fraction of DAU with an open session).
- **Average group size ~8**, max group ~256; 1:1 is majority of traffic.
- **Message size** ~200 bytes text + metadata; media offloaded to object store.
- **Latency target:** p50 delivery < 200ms same-region; eventual cross-region OK.

**Interviewer:** Show me the estimation — especially the 50M concurrent connection math.

**Candidate:** Let me build the stack assumptions bottom-up, because "50M connections" only makes sense with explicit per-node budgets.

**Message throughput:**
- 1.5B msgs/day ÷ 86,400 ≈ **~17K msgs/sec average**.
- Peak ~5–10× → **~100K–170K msgs/sec** system-wide.
- Per hot group (256 members): one message → 256 fan-out deliveries. Rare at peak; most traffic is 1:1 (fan-out = 1).

**Storage:**
- 1.5B × ~500 bytes (metadata + text) ≈ **~750 GB/day** raw message rows.
- 5-year retention with 3× replication → low **single-digit PB** — sharded Cassandra/Dynamo trivial at this message size.

**50M concurrent WebSocket math:**

| Layer | Assumption | Fleet size |
|---|---|---|
| **Connections per gateway process** | 50K–80K (Go/Erlang-style, epoll, 8–16 GB RAM, ~1–2 KB/socket kernel + app state) | |
| **Gateway nodes** | 50M ÷ 60K ≈ **~830–1,000 nodes** | Connection termination + TLS |
| **Routing tier** | Stateless; 2× gateway count for HA | |
| **Message ingress** | 170K msgs/sec ÷ 20K per broker partition ≈ **~10 partitions** (we'd provision 50+ for headroom) | Kafka/Pulsar |
| **Per-user inbox / sync store** | Redis or Cassandra: last N message IDs per user, ~50 IDs × 8 bytes × 500M active ≈ **~200 GB** hot metadata | |

**Memory per gateway (sanity check):**
- 60K sockets × ~2 KB ≈ **~120 MB** socket buffers + ~30–50 MB app state per 10K users → **~300–500 MB** user session map per 60K → total **~4–8 GB** working set per node. Fits an 16–32 GB box with headroom.

**The headline:** 50M connections is **~1K gateway nodes**, not magic — it's horizontal connection termination with sticky routing, and the expensive work (fan-out, persistence) is off the socket thread.

**Interviewer:** API and high-level architecture.

**Candidate:**

```
POST   /v1/messages          { conv_id, client_msg_id, body, media_ref? }
GET    /v1/conversations/{id}/messages?since_cursor=&limit=50
GET    /v1/conversations/{id}/members
POST   /v1/presence/heartbeat   (or over WS)

WS:  CONNECT → AUTH → SUBSCRIBE conv_ids[]
     SERVER→CLIENT: MESSAGE, RECEIPT, PRESENCE, TYPING
     CLIENT→SERVER: SEND, ACK, TYPING
```

**Data model:**
```
Conversation     conv_id PK, type (1:1|GROUP), member_ids[]
Message          msg_id (Snowflake/time-UUID), conv_id, sender_id,
                 client_msg_id (idempotency), body, created_at, seq_in_conv
UserInbox        user_id + conv_id → last_read_seq, last_delivered_seq
UserSession      user_id → gateway_node_id, connection_id  (ephemeral, Redis)
```

**`seq_in_conv`** is the per-conversation monotonic sequence — assigned by a single sequencer per `conv_id`. That's the ordering guarantee.

```
Clients ──WS──► Edge Gateways (sticky by user_id, ~60K conn/node)
                    │
                    ├──► Connection Registry (Redis): user_id → gateway_id
                    │
                    ▼
              Message Ingress API
                    │
         write + assign seq ──► Conversation Store (Cassandra, partition by conv_id)
                    │
              emit to log ──► Kafka topic: messages (key = conv_id)
                    │
         ┌──────────┴──────────┐
         ▼                     ▼
   Delivery Service      Push Notification Service (offline users)
   (fan-out to online)   (APNs/FCM)
         │
         └──► lookup UserSession → push to correct gateway → WS to recipient
```

**Write path:** Client sends over WS with `client_msg_id`. Gateway forwards to Message Service. Service validates membership, assigns `seq_in_conv` from a per-conversation counter (Redis INCR or DB row), persists to Cassandra, publishes to Kafka, returns ACK with `(msg_id, seq)`. Delivery Service consumes, looks up each recipient's gateway in Connection Registry, pushes to those gateways, which write to open sockets. Offline recipients: push notification + message waits in inbox.

**Interviewer:** WebSocket routing — user A is on gateway 7, user B on gateway 412. How does a message reach B?

**Candidate:** Three-hop routing, all O(1) lookups:

1. **Sticky ingress:** On CONNECT, gateway registers `user_id → gateway_id` in Redis with TTL refreshed by heartbeat (say 30s, refresh every 10s). Consistent hash on `user_id` picks a *preferred* gateway for new connections, but any gateway can serve — registry is authoritative.

2. **Delivery decision:** Delivery Service gets `(recipient_id, payload)`. One Redis GET → `gateway_id`. If miss → user offline → push path.

3. **Gateway-to-gateway fan-in:** Delivery Service doesn't open 50M sockets. It maintains a **small internal RPC mesh** to ~1K gateways (or publishes to a per-gateway Kafka partition). Message to B goes to gateway 412's inbox queue; gateway 412 has only B's local socket map and delivers.

For **group messages:** one persist, N deliveries. Delivery Service batches recipients, groups by `gateway_id` so one internal RPC carries 50 users on the same gateway. Fan-out is O(members), but **grouped by gateway** so cross-gateway RPC count is O(unique gateways), not O(members).

**Interviewer:** Ordering per conversation — how do you guarantee it, and what happens with two senders in a group at the same instant?

**Candidate:** **Single sequencer per `conv_id`.** All messages for conversation C pass through one logical counter:

```
seq_in_conv = INCR("seq:{conv_id}")   // Redis or DB row, atomic
```

Total order within C is the sequence number. Clients buffer out-of-order arrivals (seq 5 arrives before seq 4) and release in order — standard TCP-style reassembly at app layer.

**Two senders simultaneously:** both hit INCR; Redis/DB serializes → seq 101 and 102. Order is arbitrary but **total** — both clients eventually see 101 then 102. No merge conflict because chat isn't CRDT-editing; it's an append-only log per conversation.

**Cross-region:** if conversation leader region is `us-east`, all seq assignment happens there; other regions forward ingress to leader (adds ~50–100ms) OR we accept **region-local seq with Lamport/sync** — I'd pick **single conv leader** for simplicity. Multi-region active-active for *connections*, single-writer for *seq* per conv.

**Idempotency:** `client_msg_id` dedupes retries. Store `(conv_id, client_msg_id) → msg_id` with TTL; duplicate POST returns original ACK.

**Interviewer:** Presence and last-seen — 500M users. How?

**Candidate:** Presence is **ephemeral, aggregated, and deliberately approximate**.

- **Online:** heartbeat refreshes `user_id → {gateway, last_seen}` in Redis. TTL 30s. "Online" = key exists.
- **Last-seen:** on disconnect or heartbeat expiry, write `last_seen_ts` to a **low-priority async queue** — not on every heartbeat (that'd be 50M writes/10s). Sample: update last-seen on disconnect + at most once per 5 min while online.
- **Typing:** pure pub/sub over WS, no durable store, 3s TTL. Lossy is fine.

**Privacy mode / "last seen hidden":** gate reads at API — don't return timestamp.

**Scale math:** 50M heartbeats/10s = **5M writes/sec** if naive. Mitigation: **gateway-local bloom + batch flush** — gateway aggregates 10K users per 1s tick → 50M/10K = **5K batched Redis writes/sec**. Presence becomes eventually consistent by ~1–2s, which is acceptable.

**Interviewer:** Offline user comes back after a week. Walk through sync.

**Candidate:**
1. Client reconnects WS, sends `SYNC { last_seq_per_conv: { C1: 4521, C2: 890, ... } }`.
2. Gateway forwards to Sync Service.
3. For each conv, fetch messages where `seq > last_seq` from Cassandra (partition `conv_id`, clustered by `seq`). Paginate 50 at a time.
4. Client ACKs highest seq per conv; server updates `UserInbox.last_delivered_seq`.

**Large backlog:** cap initial catch-up to last 7 days / 1000 messages per conv; deeper history via explicit `GET /messages?cursor=`. **Compaction:** per-user inbox index `(user_id, conv_id) → last_seq` avoids scanning conv for every sync.

**Interviewer:** Pushback — one sequencer per conversation becomes hot for a 256-person group with rapid traffic.

**Candidate:** Fair. Mitigations:
1. **Seq assignment is O(1) INCR** — 10K msgs/sec to one conv is extreme (spam); product caps rate per sender.
2. **Partition by conv_id** — hot conv gets dedicated Redis shard; still one writer per conv (correctness requirement).
3. **Read path doesn't touch sequencer** — only writes do.

If we needed beyond single-shard INCR (unlikely): **Paxos per conv** — overkill until proven. I'd monitor `seq:{conv_id}` latency and rate-limit abusive convs.

**Interviewer:** Delivery receipts — how do you avoid doubling them on retry?

**Candidate:** Receipts are separate events keyed by `(conv_id, msg_id, recipient_id, receipt_type)`. **Idempotent UPSERT** into `receipts` table. Client sends `ACK_DELIVERED { msg_id }`; server writes `delivered_at` once. Sender sees state machine: SENT (on persist) → DELIVERED (first recipient ACK) → READ (read cursor advanced).

For groups: DELIVERED = all members? Product choice — WhatsApp uses per-member checkmarks in groups. Store per-recipient receipt; sender UI aggregates.

**Interviewer:** Group chat — 256 members, one message. Fan-out cost?

**Candidate:** **Write once, fan-out 256:**
- Persist: 1 Cassandra write + 1 seq INCR.
- Kafka: 1 message (payload includes `recipient_ids` or Delivery expands from membership cache).
- Delivery: 256 registry lookups — **batched MGET** in Redis pipeline → ~256 gateway RPCs grouped to ~20–40 unique gateways.

**Cost:** O(members), not O(members²). **Membership cache** in Delivery Service (conv_id → member list, TTL 5 min, invalidate on join/leave).

**Large groups (10K+):** **fan-out on read** for inactive members — only push to online; offline fetch on sync. WhatsApp caps group size partly for this reason.

**Interviewer:** Multi-device — same user on phone + laptop.

**Candidate:** **Per-device session** in registry: `user_id:device_id → gateway`. Message fan-out to **all devices** for recipient. **Read receipts:** READ advances only when **all devices** read OR product rule "any device read" — I'd pick **any device** for UX. **Sync cursor per device** — laptop may be 100 messages behind phone.

**Interviewer:** Message edits and deletes in ordered log?

**Candidate:** **Never rewrite history seq.** Emit new event:
- `EDIT { original_msg_id, new_body, edit_seq }` — new row, references original.
- `DELETE { original_msg_id }` — tombstone flag on original; clients filter on render.

Ordering preserved — edit appears at time of edit, not retroactively. **Hydration layer** applies tombstones and edit overlay.

**Interviewer:** End-to-end encryption — where does your design break?

**Candidate:** Server can't read body → **can't fan-out push content** in payload (only ciphertext + sender device keys). **Sequencing still server-side** — metadata (conv_id, seq, timestamp) visible. Delivery becomes **encrypted blob relay**; group key distribution is separate hard problem (Sender Keys). I'd flag this as **architecture fork**, not bolt-on.

**Interviewer:** Regional deployment — users US and EU in same conv.

**Candidate:** **Conversation home region** = creator's region or majority members. Seq assignment in home region; cross-region delivery via **async replication stream** with +50–100ms latency acceptable. **GDPR:** message blobs in EU for EU convs; metadata routing respects data residency.

**Interviewer:** Trade-off recap.

**Candidate:**

1. **WebSocket gateways horizontal (~1K nodes for 50M conn)** — sticky registry, internal RPC fan-out grouped by gateway. *Trade-off:* cross-gateway routing complexity vs single-megabox (impossible at 50M).

2. **Per-conversation seq via single sequencer** — strict in-conv order. *Trade-off:* conv-level hot spot vs global order (unnecessary).

3. **Kafka + Delivery Service** decouples persist from fan-out; backpressure on consumer lag, not socket write path.

4. **Presence batched and lossy** — 5K writes/sec not 5M. *Trade-off:* ~1–2s presence staleness vs exact online bitmap.

5. **Cassandra by `conv_id`** — write-heavy append log per chat. *Trade-off:* cross-conv queries need inbox index.

6. **At-least-once wire + idempotent `client_msg_id`** — mobile networks require it.

**One-liner:** Terminate 50M sockets on a ~1K-node gateway fleet, append each message to a per-conversation ordered log, and fan-out delivery by looking up where each recipient's socket lives — presence is best-effort and batched so it doesn't drown Redis.

**Interviewer:** Strong design. Thanks.

**Candidate:** Thank you — the fun part is that chat is an append-only log per room with a connection directory on top; everything else is optimization.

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
