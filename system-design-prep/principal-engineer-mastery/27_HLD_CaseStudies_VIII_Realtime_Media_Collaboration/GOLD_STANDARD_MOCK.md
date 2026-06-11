# Gold-Standard Mock Interview — Design Zoom / Video Conferencing

> **Level:** Staff / Principal HLD  
> **Duration:** 45-60 minutes

---

**Interviewer:** Design Zoom for 100-person meetings.

**Candidate:** I will separate signaling from media. Signaling handles meeting join, room state, and negotiation. Media uses WebRTC through SFU clusters for group calls.

Requirements:
- audio/video/screen share,
- 100 participants,
- active speaker,
- chat optional,
- low latency,
- adaptive quality.

Architecture:

```text
Client -> Signaling Service -> Room Service
       -> ICE/STUN/TURN
       -> SFU Cluster
       -> Recording Pipeline (optional)
```

Why SFU:
- P2P mesh requires each client to upload to every participant.
- MCU adds server CPU and latency.
- SFU forwards selected encoded streams and supports simulcast.

Media:
- client publishes multiple quality layers,
- SFU forwards layer based on bandwidth/viewport/active speaker,
- packet loss handled by WebRTC congestion control and retransmission/FEC where appropriate.

Scaling:
- assign meeting to SFU region close to participants,
- large meetings may use cascading SFUs,
- TURN used as fallback but expensive.

Failure:
- if SFU fails, clients reconnect to replacement and renegotiate,
- degrade video before audio,
- turn off thumbnails or lower quality under pressure.

**Candidate recap:** The core is WebRTC signaling plus SFU media forwarding, simulcast/adaptive bitrate, NAT traversal, regional placement, and degraded quality rather than dropping calls.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Signaling vs media split.
- WebRTC, STUN/TURN/ICE.
- SFU for group calls.
- Adaptive bitrate/simulcast.
- Failure/degraded-mode behavior.

Strong-hire signals:
- Cascading SFUs.
- Active speaker optimization.
- Audio prioritized over video.
- TURN cost awareness.

### Time-Boxed Versions

30-minute version: signaling, WebRTC, SFU.  
45-minute version: add adaptation and failure.  
60-minute version: add recording, regional routing, cascading SFU, abuse/security.
