# Gold-Standard Mock Interview — Design Presence, Comments, Likes & Reactions

> **Level:** Staff / Principal HLD  
> **Duration:** 45 minutes

---

**Interviewer:** Design online presence and reactions for a social app.

**Candidate:** Presence and reaction counts are both high-scale, approximate systems. Presence is ephemeral with TTL. Reactions are durable events with eventually consistent aggregate counters.

Presence architecture:

```text
Client WebSocket/heartbeat -> Presence Gateway -> Presence Store with TTL
                           -> Subscription Fanout
```

Presence model:

```text
user_id + device_id -> status, connection_id, last_seen, ttl
```

If a gateway dies, TTL clears stale state.

Reactions architecture:

```text
Client -> Reaction API -> Event Log -> Counter Aggregator -> Counter Store
                       -> Abuse/Moderation
```

For viral content:
- shard counters by object_id + shard_id,
- aggregate asynchronously,
- cache top comments/reaction counts,
- rate-limit abusive users.

**Interviewer:** Do counts need to be exact?

**Candidate:** Usually not in the hot path. Exact user-level "did I like this?" should be correct. Aggregate count can lag slightly. For monetized/legal counters, use stronger reconciliation.

**Candidate recap:** Presence is TTL-based approximate state. Reactions are durable events with sharded eventually consistent counters, abuse controls, and per-user idempotency.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Presence TTL/heartbeat.
- Reactions as events.
- Sharded counters for hot objects.
- Per-user idempotency.
- Abuse/rate limits.

Strong-hire signals:
- Multi-device presence.
- Subscription fanout control.
- Exact per-user state vs approximate aggregate.
- Moderation pipeline.

### Time-Boxed Versions

30-minute version: presence TTL + reaction counters.  
45-minute version: hot objects, fanout, abuse.  
60-minute version: comments ranking, moderation workflow, privacy controls.
