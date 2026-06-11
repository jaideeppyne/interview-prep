# Flawed to Strong — Realtime Media & Collaboration

Use these drills after reading the mocks. Recover from plausible-but-wrong answers under interviewer pushback.

## Drill 1: P2P mesh for group calls

**Weak answer:**

> Every participant sends video to every other participant via WebRTC.

**Why it fails:**

Uplink is O(N) per client — 50-person call means 49 outbound streams; mobile uplink collapses; CPU for encode/decode explodes.

**Interviewer pushback:**

> 25-person all-hands — how many upstream streams does each laptop send?

**Strong repair:**

WebRTC with **SFU**: each client publishes one (or simulcast few) streams; SFU forwards selected layers to subscribers; signaling negotiates codecs/ICE; regional SFU placement.

**One-sentence lesson:**

Group calls scale by fan-in to SFU, not mesh fan-out.

## Drill 2: WebRTC for 1M live viewers

**Weak answer:**

> Use WebRTC for all 1M viewers because it's real-time.

**Why it fails:**

WebRTC fanout at millions is operationally expensive — no CDN compatibility, per-connection state, TURN relay costs.

**Interviewer pushback:**

> Celebrity stream, 1M viewers, 3-second delay acceptable — pick the path.

**Strong repair:**

Ingest → transcode → **HLS/DASH segments** → CDN origin → edge cache; chat/reactions on separate path; low-latency HLS or WebRTC only for sub-second interactive tiers.

**One-sentence lesson:**

Live streaming at scale is CDN segment delivery; WebRTC is for interaction latency, not mass fanout.

## Drill 3: Presence as exact boolean

**Weak answer:**

> Set `online=true` on login; `false` on logout.

**Why it fails:**

Clients crash, tabs sleep, gateways die, users have multiple devices — logout never fires; stale online forever.

**Interviewer pushback:**

> User closes laptop lid mid-call — still "online"?

**Strong repair:**

Per-device connection state with **heartbeat TTL**; gateway marks expiry; aggregate presence as "any device alive"; treat as **approximate** product signal, not source of truth.

**One-sentence lesson:**

Presence is ephemeral approximate state — TTL heartbeats, not session cookies.

## Drill 4: No NAT / TURN plan

**Weak answer:**

> WebRTC connects peers directly; STUN is enough.

**Why it fails:**

Symmetric NAT, corporate firewalls, and mobile carriers block direct UDP — significant fraction of calls fail without relay.

**Interviewer pushback:**

> 15% of users can't connect — what's your fallback?

**Strong repair:**

ICE with STUN for reflexive candidates; **TURN** relay as fallback; monitor TURN utilization (expensive); regional TURN pools; degrade to audio-only before hard fail.

**One-sentence lesson:**

Production WebRTC assumes NAT failure — budget TURN as capacity, not an afterthought.

## Drill 5: MCU mixes all streams server-side

**Weak answer:**

> Server composites everyone's video into one stream — simpler for clients.

**Why it fails:**

MCU CPU scales O(N²) for layout; added encode latency; single mixed stream can't adapt per-viewer bandwidth.

**Interviewer pushback:**

> Why do Zoom/Meet use SFU instead?

**Strong repair:**

**SFU** forwards individual streams; client or SFU selects layer via simulcast/SVC; per-subscriber bitrate adaptation; MCU only for recording or legacy endpoints.

**One-sentence lesson:**

SFU trades client decode for server scalability — MCU trades server CPU for client simplicity.

## Drill 6: Exact global like counter

**Weak answer:**

> One Redis `INCR` on `post:123:likes` for a viral post.

**Why it fails:**

Hot-key write storm — millions of likes/sec on one key saturates a single Redis shard; exact count less important than availability.

**Interviewer pushback:**

> K-pop post gets 2M likes in 10 minutes — one key?

**Strong repair:**

Sharded counters (e.g., `likes:post:123:shard{i}`) + periodic aggregation; display approximate count with "~2.1M"; rate limits and bot detection; eventual consistency acceptable for UI.

**One-sentence lesson:**

Viral reactions need sharded approximate counters, not a single global integer.

## Drill 7: HLS for video conferencing

**Weak answer:**

> Deliver conference video as HLS segments — we already have CDN.

**Why it fails:**

Segment buffering adds seconds of latency — destroys conversational turn-taking (<400 ms mouth-to-ear target).

**Interviewer pushback:**

> When is HLS the right call in this module?

**Strong repair:**

HLS/DASH for **live streaming** and playback; WebRTC/SFU for **conferencing**; hybrid: HLS for 1:N broadcast leg inside a webinar, WebRTC for panelists.

**One-sentence lesson:**

Pick transport by latency budget — seconds (HLS) vs sub-second (WebRTC).

## Drill 8: Whiteboard as last-write-wins

**Weak answer:**

> Store latest shape state; last update wins.

**Why it fails:**

Concurrent moves on two offline clients silently drop edits — collaboration needs convergence semantics.

**Interviewer pushback:**

> Two users drag the same rectangle simultaneously — outcome?

**Strong repair:**

Per-board **sequencer** with op log (OT) or CRDT object IDs; version vectors detect conflict; snapshot + replay for joiners; presence/cursors on separate channel.

**One-sentence lesson:**

Realtime collaboration is a convergence problem — LWW is data loss dressed as simplicity.