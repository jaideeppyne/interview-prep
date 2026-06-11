# Interview Prep — Tools & Rituals

Cross-cutting resources that apply to **every** mock — HLD, LLD, and behavioral.

---

## Tools

| File | Use when |
|------|----------|
| [`tools/INTERVIEW_SCORECARD.md`](tools/INTERVIEW_SCORECARD.md) | After **every** timed mock — score harshly across 12 dimensions |
| [`tools/COST_SECURITY_MIGRATION_CHECKLIST.md`](tools/COST_SECURITY_MIGRATION_CHECKLIST.md) | Before closing any HLD answer touching money, PII, or persistence |

---

## Mock ritual (45 minutes)

1. **0–3 min** — Clarify scope; state assumptions out loud
2. **3–10 min** — Napkin math (QPS, storage, bandwidth)
3. **10–25 min** — Core design (API → data model → architecture)
4. **25–35 min** — Deep dive on highest-risk component
5. **35–42 min** — Failure modes + operability
6. **42–45 min** — Trade-off recap

Then score with the scorecard and write the five reflection lines at the bottom.

---

## Recovery sentence

When your first answer is shallow:

> *"Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."*

---

## Where the course lives

Full curriculum → [`../system-design-prep/`](../system-design-prep/)