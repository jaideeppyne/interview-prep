# Rapid-Fire Q&A — Realtime Media & Collaboration

## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

## Video Conferencing

**Q [must]:** What is signaling?  
**A:** Control-plane negotiation for room join, session metadata, and WebRTC connection setup; it is not the media stream itself.

**Q [must]:** Why use SFU for group calls?  
**A:** It avoids P2P uplink explosion and avoids MCU server-side mixing cost/latency.

**Q [deep]:** What is simulcast?  
**A:** Client publishes multiple quality layers; SFU forwards the right layer per subscriber bandwidth/viewport.

**Q [curveball]:** What if TURN usage spikes?  
**A:** TURN is expensive relay traffic; monitor rate, optimize ICE, regionalize relays, and treat it as capacity-sensitive.

## Live Streaming

**Q [must]:** Why CDN for Twitch-scale viewing?  
**A:** One stream fans out to huge viewer counts; CDN absorbs read traffic far better than origin or WebRTC mesh.

**Q [deep]:** HLS vs WebRTC for live streams?  
**A:** HLS scales easily but adds seconds of latency; WebRTC is low latency but harder to fan out massively.

## Whiteboard

**Q [must]:** What is the data model?  
**A:** Board objects/strokes with ids, geometry, style, z-index, versions, and an operation log.

**Q [deep]:** Does whiteboard need text OT?  
**A:** Not always. Many conflicts can be object-level merges or LWW by field; text boxes may need deeper text semantics.

## Presence / Reactions

**Q [must]:** Is presence exact?  
**A:** No. It is approximate, heartbeat/connection based, and expires with TTL.

**Q [must]:** Are reaction counts strongly consistent?  
**A:** Usually aggregate counts are eventually consistent; per-user reaction state should be correct/idempotent.

**Q [curveball]:** Viral post reaction hot key?  
**A:** Shard counters, aggregate asynchronously, cache reads, and rate-limit abusive users.
