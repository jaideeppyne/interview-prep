# Class 27 — HLD Case Studies VIII: Realtime Media & Collaboration

**Track:** HLD  
**Duration:** ~4 hours  
**Level:** Staff / Principal  

Frequently asked prompts covered:

- Design Zoom / video conferencing.
- Design Twitch / live streaming.
- Design collaborative whiteboard.
- Design comments, likes, reactions at scale.
- Design presence / online status.

## 0. Session Plan

| Block | Time | System |
|-------|------|--------|
| A | 55 min | Video conferencing |
| B | 45 min | Live streaming |
| C | 40 min | Collaborative whiteboard |
| D | 35 min | Comments/reactions |
| E | 30 min | Presence |
| F | 35 min | Cross-cutting latency, fanout, abuse |

## A. Video Conferencing

### Requirements

- Multi-party audio/video.
- Screen share.
- Chat/reactions.
- Join/leave.
- Recording optional.
- Low latency and adaptive quality.

### Architecture

```text
Client -> Signaling Service -> Room/Session Service
       -> Media SFU Cluster
       -> TURN/STUN
       -> Recording Pipeline (optional)
```

Use WebRTC for media. Signaling negotiates session; media flows through peer-to-peer for small calls or SFU for group calls.

### SFU vs MCU

| Approach | Pros | Cons |
|----------|------|------|
| P2P mesh | low infra cost | client uplink explodes |
| SFU | forwards streams, scalable, low latency | clients decode multiple streams |
| MCU | mixes streams server-side | high server CPU, added latency |

Principal answer: SFU is common for group calls.

### Deep Dive — Adaptive Bitrate

Clients publish simulcast layers:

```text
180p / 360p / 720p
```

SFU forwards layer based on subscriber bandwidth, viewport, active speaker, and congestion.

## B. Live Streaming / Twitch

### Requirements

- Streamer uploads live video.
- Viewers watch with seconds-level latency.
- Chat and reactions.
- Transcoding to multiple bitrates.
- CDN distribution.

### Architecture

```text
Streamer -> Ingest Edge -> Transcoder -> Segmenter/Packager -> Origin -> CDN -> Viewers
                                  -> Chat Service
```

Trade-off:
- HLS/DASH gives scale through CDN but higher latency.
- WebRTC gives low latency but harder large-scale fanout.

## C. Collaborative Whiteboard

Whiteboard is Google Docs for shapes/strokes.

Objects:

```text
shape_id, type, geometry, style, z_index, version
```

Operations:

```text
create_shape
move_shape
resize_shape
delete_shape
update_style
draw_stroke
```

Use:
- per-board sequencer for server-mediated collaboration,
- operation log,
- snapshots,
- presence/cursors,
- CRDT/OT-like conflict handling for concurrent object edits.

## D. Comments, Likes, Reactions

### Requirements

- Add comments.
- Like/react.
- Show counts.
- Sort/rank comments.
- Moderate abuse.

### Architecture

```text
Client -> Comment Service -> Comment DB
       -> Reaction Service -> Counter Store
       -> Moderation Pipeline
       -> Notification Fanout
```

Counts can be eventually consistent. Abuse/moderation often gates visibility.

Hot content requires:
- write sharding counters,
- cached comment pages,
- async aggregation,
- rate limits and spam detection.

## E. Presence / Online Status

Presence is ephemeral and approximate.

Architecture:

```text
Client heartbeat/WebSocket -> Presence Gateway -> Presence Store
                                  -> Fanout subscriptions
```

State:

```text
user_id -> status, device_id, last_seen, connection_id, expiry
```

Use TTLs; do not require perfect accuracy. "Online" is a product approximation.

## Cross-Cutting Principal Signals

- Separate signaling/control from media/data plane.
- For media, latency and packet loss matter more than durable consistency.
- For live streaming, CDN compatibility often beats ultra-low latency.
- For collaboration, define convergence semantics.
- For reactions/counts, exactness is usually less important than anti-abuse and hot-key handling.
- Presence is approximate by design.

## Common Pitfalls

- Sending group video peer-to-peer for large rooms.
- Ignoring NAT traversal/TURN.
- Treating live streaming like video upload.
- No abuse story for comments/reactions.
- Exact global counters on hot posts.
- Presence without TTL.

## Practice Exercises

1. Design Zoom for 100-person meetings.
2. Design Twitch live streaming for 1M viewers on a celebrity stream.
3. Design collaborative whiteboard with offline edits.
4. Design Instagram comments/likes for a viral post.
5. Design presence for 500M users.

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
