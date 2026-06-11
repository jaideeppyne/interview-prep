# Gold-Standard Mock Interview — Design Twitch / Live Streaming

> **Level:** Staff / Principal HLD  
> **Duration:** 45 minutes

---

**Interviewer:** Design Twitch live streaming for a celebrity with 1M viewers.

**Candidate:** The key trade-off is latency versus scalable fanout. For 1M viewers, CDN-based HLS/DASH is the default. Ultra-low latency requires WebRTC or low-latency HLS with more operational cost.

Architecture:

```text
Streamer -> Ingest Edge -> Transcoder -> Segmenter/Packager
         -> Origin -> CDN -> Viewers
         -> Chat Service -> Moderation
```

Flow:
- streamer uploads RTMP/SRT/WebRTC to ingest,
- transcode into bitrate ladder,
- segment into HLS/DASH chunks,
- CDN serves viewers,
- chat uses separate realtime messaging path.

Hot stream:
- CDN shields origin,
- pre-warm popular stream,
- multi-origin failover,
- chat rate limits and moderation.

Latency:
- normal HLS: higher latency, excellent scale,
- low-latency HLS: lower segment/buffer, more sensitive,
- WebRTC: lowest latency, harder fanout.

**Candidate recap:** For 1M viewers, I choose CDN-segmented streaming, not direct WebRTC to everyone. Chat is separate, moderated, and rate-limited.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Ingest, transcode, package, CDN.
- Latency vs scale trade-off.
- Chat separate from video.
- Origin/CDN failure story.

Strong-hire signals:
- Bitrate ladder.
- Low-latency HLS vs WebRTC decision.
- Moderation/rate limits for chat.
- Prewarming and multi-origin.

### Time-Boxed Versions

30-minute version: ingest/transcode/CDN.  
45-minute version: add chat, latency trade-off, failover.  
60-minute version: add creator analytics, VOD, DRM, regional CDN strategy.
