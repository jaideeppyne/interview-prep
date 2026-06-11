# Mechanism Internals — Realtime Media & Collaboration

## WebRTC Call Setup

WebRTC needs:

- signaling channel,
- ICE candidate exchange,
- STUN for public address discovery,
- TURN relay when direct connectivity fails,
- DTLS/SRTP for secure media.

Signaling is not the media path. It negotiates sessions; media flows through P2P/SFU/TURN.

## SFU Mechanics

Selective Forwarding Unit:

- receives encoded streams,
- forwards selected streams/layers,
- does not fully decode/mix like MCU,
- can switch active speaker and simulcast layers.

Why it scales:
- client upload sends one or few streams,
- server fanout handles subscribers,
- adaptive layer selection reduces bandwidth.

## Live Streaming Segments

HLS/DASH:

```text
encoded stream -> 2-6 second segments -> manifest -> CDN
```

Lower latency requires:
- shorter segments,
- chunked transfer,
- tuned player buffer,
- more origin/CDN pressure.

## Whiteboard Conflict Semantics

Object operations:
- create with unique id,
- update version,
- move/resize conflict via last-writer-wins or merge by field,
- strokes append as immutable objects,
- deletes as tombstones until all clients converge.

Principal signal: not every whiteboard conflict needs text-OT complexity; object-level semantics often suffice.

## Presence TTL

Presence should expire automatically:

```text
presence_key(user_id, device_id) -> status, connection_id, last_seen, TTL
```

If gateway dies, TTL clears stale online state.

## Memorize-Cold Cheat Sheet

- Signaling is control plane; media is data plane.
- SFU forwards streams; MCU mixes streams.
- TURN is fallback relay and can be expensive.
- HLS/DASH scales through CDN but adds latency.
- Whiteboard conflicts are often object-level, not character-level.
- Presence is approximate and TTL-based.
