# Principal Deep-Dive VIII — Realtime Media & Collaboration

## The 60-Second Whiteboard Script

Realtime systems must separate control plane from data plane. Signaling, room membership, and metadata are control. Media streams, chat fanout, reactions, and presence are data. I will define latency and loss tolerance first because these systems often prefer degraded quality over durable correctness.

## Killer Follow-Up Questions

**Q: Why SFU for group calls?**  
A: P2P mesh makes client uplink scale with participants. SFU lets clients upload once while the server forwards selected streams/layers.

**Q: Why not use HLS for video conferencing?**  
A: HLS segment buffering adds seconds of latency. Conferencing needs sub-second interactive latency, so WebRTC/SFU is a better fit.

**Q: Are reaction counts strongly consistent?**  
A: Usually no. Use sharded counters and eventual aggregation; exactness is less important than hot-key protection and abuse control.

**Q: Is presence exact?**  
A: No. Presence is approximate and TTL-based. Product should treat "online" as best-effort.

## L5 vs L7 Deltas

| Area | L5 | L7 |
|------|----|----|
| Video calls | WebRTC | signaling, ICE/STUN/TURN, SFU, simulcast |
| Live streaming | upload video | ingest, transcode, segment, CDN, latency trade-off |
| Whiteboard | store shapes | operation log, snapshots, conflict semantics |
| Reactions | increment counter | sharded counters, abuse, eventual aggregation |
| Presence | online flag | heartbeat, TTL, multi-device, fanout subscriptions |

## Instant Red Flags

- P2P mesh for 100-person call.
- No TURN/NAT story.
- Strong counters for viral reactions.
- No moderation for comments.
- Presence without expiry.
- No degraded mode for media quality.

## Memorize-Cold Cheat Sheet

- Media values low latency over perfect reliability.
- Live streaming values CDN scale over interactivity unless ultra-low-latency is required.
- Collaboration needs convergence semantics.
- Presence is approximate.
- Viral comments/reactions need sharded counters and moderation.
