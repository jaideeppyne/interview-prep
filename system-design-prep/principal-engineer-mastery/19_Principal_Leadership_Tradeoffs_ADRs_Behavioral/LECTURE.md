# Class 19 — Principal Leadership: Trade-offs, ADRs & Behavioral

**Track:** Capstone · **Duration:** ~4 hours · **Level:** Principal / Staff

> Goal: at L6/L7, the design and coding rounds are *necessary but not sufficient*. You're also evaluated on **technical judgment, communication, influence, and scope of impact**. This class covers the parts of the loop that aren't a whiteboard algorithm: articulating trade-offs, writing ADRs, leading migrations, build-vs-buy, technical strategy, and the staff+ behavioral interview. This is what actually gets the principal offer.

---

## 0. Session plan

| Block | Time | Topic |
|------|------|-------|
| A | 30 min | What "principal" means; the staff+ archetypes & scope of impact |
| B | 35 min | Articulating trade-offs (the core skill) |
| C | 35 min | Architecture Decision Records (ADRs) + RFCs |
| D | 35 min | Leading large migrations safely |
| E | 25 min | Build vs buy vs adopt |
| F | 30 min | Technical strategy, tech debt, deprecation |
| G | 40 min | The staff+ behavioral interview (stories, STAR, signals) |
| — | 10 min | Exercises |

---

## A. What "principal" means

A principal/staff engineer's impact is measured in **scope and leverage**, not lines of code. Common archetypes (Will Larson, *Staff Engineer*):
- **Tech Lead** — guides a team's execution on a significant area.
- **Architect** — owns direction and quality for a critical domain across teams.
- **Solver** — parachutes into the gnarliest problems.
- **Right Hand** — extends a senior leader's reach across an org.

Across all: you **set technical direction**, **multiply other engineers**, **navigate ambiguity**, and **own outcomes** beyond your own keyboard. The interview is probing: *can this person be trusted to make org-level technical bets and bring others along?*

**Scope ladder (rough):** L4 owns a task → L5 owns a feature/service → L6 owns a system/domain across teams → L7 owns a strategy/platform across an org. Your interview answers must operate at the level you're targeting — talk about **systems and people**, not just code.

> **Principal-level signal:** frame answers in terms of **impact, leverage, and the engineers/teams affected**, and show you optimize for the *org's* long-term health (maintainability, cost, talent) over local cleverness.

---

## B. Articulating trade-offs (the single most-scored skill)

Every design decision is a trade-off; principal level is **naming the tension explicitly, choosing, and defending under pressure** — then *changing your mind gracefully* when given new constraints.

**A trade-off articulation template:**
1. **Name the axes:** "This is a tension between *consistency* and *availability/latency*."
2. **State the options** and what each optimizes.
3. **Tie to requirements:** "Given our NFR of strong consistency for the ledger, I choose X."
4. **Acknowledge the cost:** "The price is higher write latency and reduced availability under partition — I accept that here because correctness dominates."
5. **Note the reversal condition:** "If this were the like-counter instead, I'd flip to AP."

**Recurring trade-off axes (the principal vocabulary):**
- Consistency ↔ availability/latency (CAP/PACELC, Class 05).
- Latency ↔ throughput; read-optimized ↔ write-optimized (Class 03).
- Strong guarantees ↔ cost & complexity.
- Normalization ↔ denormalization; fewer joins ↔ data duplication.
- Synchronous ↔ asynchronous (coupling vs eventual consistency, Class 06).
- Build ↔ buy; flexibility ↔ time-to-market.
- Simplicity ↔ flexibility (don't over-engineer; YAGNI).
- Short-term velocity ↔ long-term maintainability (tech debt).
- Centralization ↔ team autonomy (platforms vs services).

> **Principal-level signal:** never present a decision as obvious. Say the trade-off out loud, pick with a *reason rooted in requirements*, and state when you'd decide differently. When the interviewer pushes back, either **defend with evidence** or **update** — both are good if reasoned; folding without reason or stubbornly refusing are both bad.

---

## C. Architecture Decision Records (ADRs) & RFCs

Principals make decisions **durable and reviewable** by writing them down. An **ADR** is a short doc capturing one significant decision and its context.

**ADR structure (lightweight, ~1 page):**
```
Title:   ADR-014: Use Kafka for the order-events pipeline
Status:  Proposed | Accepted | Deprecated | Superseded by ADR-021
Context: The forces at play — requirements, constraints, scale, what we know.
Decision: What we're doing and why (the chosen option).
Consequences: Results — positive AND negative; what becomes easier/harder; follow-ups.
Alternatives considered: Options rejected and why (this is the high-signal part).
```

- **Why ADRs matter:** they preserve the *reasoning* (future engineers see *why*, not just *what*), enable async review/influence at scale, and prevent re-litigating settled decisions. Immutable + append-only (supersede, don't edit).
- **RFC / design doc:** a longer proposal for a larger change (problem, goals/non-goals, proposed design, alternatives, risks, rollout, security/privacy, cost, open questions) circulated for **written review** — the primary way principals drive technical direction across teams. The skill is **writing clearly and inviting dissent**.

> **Principal-level signal:** if asked "how do you drive a decision across teams?" → "I write an RFC/ADR with explicit alternatives and consequences, socialize it with stakeholders, run a review, and capture the decision durably so it scales beyond a hallway conversation." Documenting **alternatives considered** signals rigor.

---

## D. Leading large migrations

Migrations (DB engine swap, monolith→services, framework upgrade, region move) are where principals earn their keep — high risk, cross-team, no business feature at the end. **Do them incrementally and reversibly.**

**The safe migration playbook:**
1. **Define success + guardrails** — what "done" means, SLOs to protect, a rollback plan.
2. **Strangler Fig pattern** — incrementally route slices of functionality to the new system behind a facade while the old keeps running; shrink the old until it's gone. Never a big-bang cutover.
3. **Dual-write / shadow / backfill** — for data stores: write to both old and new, **backfill** history, **shadow-read** and **compare** (dark launch) to verify parity before trusting the new path.
4. **Feature flags + percentage rollout** — ramp traffic 1% → 10% → 100%, watch SLOs, auto-rollback on regression (Class 10).
5. **Verify continuously** — reconciliation/diffing between old and new (Class 09 reconciliation mindset).
6. **Decommission deliberately** — only after a soak period; remove the old path and its toil.
7. **Communicate** — migration timeline, what teams must do, deprecation deadlines.

**Risks to call out:** data loss/divergence (dual-write consistency), the "long tail" of stragglers on the old system, hidden coupling, and migration fatigue. Keep it **reversible at every step**.

> **Principal-level signal:** **Strangler Fig + dual-write + shadow-compare + flagged percentage rollout + reversible steps**. The headline is "incremental, verified, reversible — never big-bang," plus the people/comms side (timelines, deprecation, helping teams migrate).

---

## E. Build vs Buy vs Adopt

A recurring principal decision: build in-house, buy a vendor/SaaS, or adopt open-source.

**Decision factors:**
- **Is it core/differentiating?** Build differentiators; buy/adopt commodities. (Don't build your own database to run a to-do app; do build the thing that *is* your product.)
- **TCO, not sticker price** — buying has license cost; building has dev + **ongoing maintenance + on-call + opportunity cost** (the part teams underestimate).
- **Time-to-market** — buy/adopt is faster now; build is slower but tailored.
- **Control & lock-in** — buy = vendor lock-in/roadmap risk; build = full control + full burden; OSS = control without license but you own ops + community risk.
- **Compliance/security/scale fit** — does the vendor meet your bar?
- **Team capacity & expertise** — can you actually maintain what you build?

> **Principal-level signal:** "Build what differentiates us; buy/adopt commodity infrastructure. Compare **total cost of ownership including maintenance and on-call**, not license price, and weigh time-to-market and lock-in. I'd buy the payment-fraud SaaS to launch, and revisit building only if it becomes a core cost/differentiation driver at scale." Avoid both NIH ("build everything") and naive buying (ignoring lock-in/TCO).

---

## F. Technical strategy, tech debt & deprecation

- **Technical strategy:** a coherent multi-quarter direction (platform investments, architectural north star, paying down debt) tied to **business outcomes**. Principals connect tech choices to company goals and sequence them. A good strategy is **a diagnosis + a guiding policy + coherent actions** (Rumelt).
- **Tech debt:** intentional vs accidental; principals make it **visible and prioritized** (a debt register, tied to risk/velocity cost), pay it down **incrementally** alongside features (not a mythical "rewrite quarter"), and **prevent** it via standards/reviews. Use the **error-budget / risk framing** (Class 10) to justify investment. Know when debt is *fine* (a throwaway prototype) vs *dangerous* (a load-bearing hack).
- **Deprecation & sunsetting:** clear timelines, migration guides, dashboards of remaining usage, and **forcing functions** — the operational discipline to actually retire old systems (most orgs accumulate because they never finish deprecations).
- **Standardization vs autonomy:** golden paths/paved roads that make the right thing the easy thing, without crushing team autonomy.

> **Principal-level signal:** treat tech debt as a **managed, quantified risk** paid down incrementally and justified by velocity/reliability cost; tie strategy to **business outcomes**; and show you can **finish deprecations** (the hard, unglamorous part).

---

## G. The staff+ behavioral interview

Behavioral rounds at principal level probe **leadership, influence, judgment, and scope** through past stories. Most companies map to a rubric (Amazon's Leadership Principles are the explicit version; others probe the same signals).

**Signals interviewers look for:**
- **Scope & impact** — org-wide/business-level outcomes, not just personal output.
- **Technical judgment** — hard trade-off calls and their reasoning.
- **Influence without authority** — driving alignment across teams you don't manage (RFCs, relationships, data).
- **Handling disagreement / conflict** — disagree-and-commit, escalation done well, changing your mind with evidence.
- **Dealing with ambiguity & failure** — owning a failure, the postmortem, what changed (blameless, systemic).
- **Mentorship & multiplying others** — growing engineers, raising the bar.
- **Prioritization & pragmatism** — saying no, sequencing, cutting scope.
- **Ownership** — seeing things through, including the unglamorous.

**Use STAR (Situation, Task, Action, Result)** — but at principal level, weight **Action** (*your* specific decisions/influence) and **Result** (quantified impact + what you learned). "We" hides your contribution; be precise about what *you* did.

**Prepare a story matrix** (8–12 stories, each reusable for several prompts):
| Story | Demonstrates |
|-------|-------------|
| Led migration X | ambiguity, technical judgment, cross-team influence, reversible execution |
| Made a hard trade-off call | judgment, defending a decision, results |
| Disagreed with a senior leader | influence, disagree-and-commit, courage |
| A failure/outage you owned | accountability, blameless postmortem, systemic fix |
| Mentored someone to senior | multiplying others |
| Killed/descoped a project | prioritization, pragmatism, saying no |
| Drove an org-wide standard | influence at scale, strategy |

**Common prompts:** "Tell me about a time you made a decision with incomplete information." / "...disagreed with your manager/a peer." / "...a project failed." / "...influenced without authority." / "...a difficult technical trade-off." / "...mentored someone." / "...had to say no." / "...the most complex system you designed."

> **Principal-level signal:** stories with **real stakes, your specific actions, cross-team influence, quantified results, and reflection** ("what I learned / would do differently"). Show you optimize for the org, handle conflict maturely, own failures, and grow others. Avoid hero narratives that erase the team — and avoid "we" that erases *you*.

---

## Common pitfalls

1. Operating at the wrong altitude — giving an L4 (just-the-code) answer to a principal prompt.
2. Presenting decisions as obvious instead of naming the trade-off.
3. Folding instantly under pushback (or refusing to ever update) — both are bad.
4. Big-bang migrations with no incremental/reversible plan.
5. NIH ("build everything") or naive buying (ignoring lock-in/TCO).
6. Treating tech debt as a one-time rewrite instead of managed, incremental risk.
7. Behavioral stories that are vague, all-"we", or lack quantified results/reflection.
8. No mechanism for influence at scale (relying on hallway conversations, not RFCs/ADRs).

---

## Interview drill-down Q&A

1. **"Walk me through a hard technical trade-off you made."**

   **Model answer:** "At [Company], I owned the decision on our order-ledger storage. The **tension was write latency vs. strong consistency and regional survivability** — 40k orders/sec peak, finance needed every cent reconcilable within 5 minutes, and we'd had 3 replication-lag incidents in 6 months.

   **Options:** (a) stay on single-region Postgres with async replicas — fast writes, but RPO of 1–3 seconds; (b) sync cross-region Postgres — stronger, but +80–120ms per write and we'd still own failover; (c) managed multi-region quorum store — RPO zero, automated failover, +35ms p99 and ~$400k/yr infra.

   **Requirement that decided it:** zero acceptable data loss on regional failure for the ledger. That eliminated (a). I **chose (c) for the ledger** and kept async for the catalog — correctness dominates on money, latency dominates on engagement metrics.

   **Cost accepted:** +35ms on checkout writes (still within our 300ms p99 budget). **Result:** reconciliation incidents 3/quarter → 0 over 9 months; regional failover RTO 20 min → under 60 seconds.

   **Reversal condition:** for a like-counter or analytics roll-up, I'd pick async every time — the trade-off isn't universal."

2. **"How do you drive a decision across multiple teams?"**

   **Model answer:** "Hallway consensus doesn't scale past ~20 engineers. My playbook:

   1. **Write an RFC** with explicit alternatives, consequences (positive and negative), TCO including on-call, and a clear ask (accept / reject / defer by date).
   2. **Async review** (typically 2 weeks) — stakeholders comment in-doc; I pre-brief the 2–3 skeptics 1:1 so their concerns are addressed before the group meeting.
   3. **Time-boxed decision meeting** (45 min) only for unresolved conflict — not a read-aloud of the doc.
   4. **Capture the outcome as an ADR** — immutable, append-only; supersede later if needed, never silently edit.

   **Example:** Kafka vs. SQS for order events — 6 consumer teams. I owned the RFC, added a partition-key contract appendix after payments' objection, filed ADR-014. Result: 6 teams onboarded in 8 weeks; zero re-litigation in 18 months because the 'why' was durable.

   Influence levers: **data** (failure-mode matrix, TCO), **relationships** (pre-briefs), and making dissent cheap (comment period, noted objections). Authority gets compliance; a good RFC gets sustained alignment."

3. **"How would you migrate a 500M-row table to a new database with zero downtime?"**

   **Model answer:** "Headline: **incremental, verified, reversible — never big-bang.**

   **Phase 1 — Dual-write:** Application writes new rows to both old and new DB behind a feature flag. Define idempotency keys and write ordering to prevent divergence.

   **Phase 2 — Backfill:** Copy historical rows in bounded batches (e.g., 10M rows/weekend) with checkpointing. Monitor replication lag and table bloat.

   **Phase 3 — Shadow-read-and-compare:** Serve reads from old DB; asynchronously read new DB and diff (checksum or row-level). Alert on >0.01% mismatch. Dark-launch until parity proven.

   **Phase 4 — Percentage cutover:** Route reads 1% → 10% → 50% → 100%, watching SLOs and error-budget burn at each step. Auto-rollback on regression (we rolled back once at 10% due to a hot-partition index issue — fixed in 2 days).

   **Phase 5 — Soak + decommission:** 30-day soak with zero traffic on old path (dashboard proves it). Remove dual-write, drop old table, delete operational toil.

   **Risks I call out:** dual-write consistency, long tail of straggler services, hidden coupling in stored procs. **Comms:** weekly office hours, migration guide, deprecation deadline with forcing function."

4. **"Build vs buy a search system?"**

   **Model answer:** "Unless search *is* the product differentiator, **buy or adopt** — managed Elasticsearch, Algolia, or similar.

   **Decision factors:**
   - **Core vs. commodity:** ranking/relevance as competitive moat → consider build; 'find products by keyword' → commodity.
   - **TCO, not sticker price:** license + integration + **ongoing maintenance + on-call + opportunity cost** of 3–6 engineers for 12+ months.
   - **Time-to-market:** buy to launch; revisit when scale or differentiation shifts.
   - **Lock-in & compliance:** data residency, query patterns the vendor can't support.

   **Typical recommendation:** adopt managed Elasticsearch on day one; invest build effort in **ranking features on top**, not in operating inverted indexes. ADR with revisit triggers: cost exceeds $X/mo, p99 latency breaches Y ms at Z QPS, or search becomes top-3 revenue driver.

   **Red flags:** NIH ('we're engineers, we should build') or naive buying (ignoring egress, lock-in, and the permanent integration tax)."

5. **"How do you handle tech debt?"**

   **Model answer:** "Tech debt is a **managed, quantified risk** — not a mythical rewrite quarter.

   1. **Make it visible:** debt register tied to cost — incident hours, deploy friction, velocity drag ('this ORM bypass: 4 incidents/quarter, ~2 hrs each').
   2. **Prioritize with data:** frame via error-budget / risk — 'this debt consumed 30% of our reliability budget last quarter.'
   3. **Pay down incrementally:** alongside feature work when touching an area; ~15–20% capacity or 'debt-as-a-feature' when the business already needs that surface.
   4. **Prevent:** golden-path service templates, linters, design review, ADRs for intentional shortcuts with revisit triggers.
   5. **Know when debt is fine:** throwaway prototypes, pre-PMF shortcuts with explicit sunset. **Know when it's dangerous:** load-bearing hacks on payments, auth, or data migration paths.

   Principals don't promise a rewrite — they **sequence paydown** and justify it in business terms."

6. **"Tell me about a time a project failed."**

   **Model answer:** "I led a 4-month initiative to unify three legacy auth systems into one identity platform. We killed it at month 4 after a pilot showed **2% login-latency improvement** wasn't worth 3 ongoing engineers — opportunity cost too high.

   **My role:** I recommended the kill — I had sponsored the project and owned the ROI model. I didn't blame the PM or the team.

   **What I did:** ran a blameless retrospective within a week; documented learnings in a short postmortem; **salvaged the session-token module** (reused in the next initiative, saving ~6 weeks).

   **Systemic change:** added a 'kill criteria' section to our RFC template — every major project now defines upfront metrics that would trigger descope or cancel.

   **Result:** freed 3 engineers to work on checkout reliability (error rate dropped 40% that quarter). Interview signal: **accountability + learning + protecting org focus**, not perfection."

7. **"You disagree with a senior leader's technical direction — what do you do?"**

   **Model answer:** "Example: VP Eng wanted **big-bang monolith→microservices** in one quarter. I saw the tension as **demo velocity vs. reliability and reversible execution**.

   **My playbook:**
   1. **Seek to understand their constraint** — he needed a board narrative on modernization by Q3.
   2. **Don't ambush in staff meeting** — request a 30-minute 1:1 with a one-pager: strangler-fig plan, risk comparison, checkout extraction demoable in 6 weeks.
   3. **Bring data, not opinion** — estimated 40% lower Sev-1 risk, 2 weeks longer calendar but rollback at every step.
   4. **Propose an alternative meeting their success metric** — checkout service live by Q3, full strangler over 3 quarters.
   5. **Disagree-and-commit** once decided — dissent recorded in ADR; I owned the migration guardrails.

   **Escalate** only on one-way-door decisions with unmitigated blast radius. **Revisit** with evidence at defined checkpoints — not passive 'I told you so.'"

8. **"What's in an ADR and why write them?"**

   **Model answer:** "An ADR is a ~1-page, immutable record of one significant decision.

   **Sections:** Title · Status (proposed/accepted/deprecated/superseded) · Context (forces, requirements, constraints) · Decision · Consequences (positive **and** negative) · Alternatives considered (rejected + why).

   **Why write them:**
   - Preserves **reasoning** — future engineers see *why*, not just *what*.
   - Enables **async review and influence at scale** — remote teams, new hires, audit.
   - **Prevents re-litigation** — 'see ADR-014 § alternatives' ends a 2-hour debate in 2 minutes.
   - Append-only: **supersede**, don't silently edit — history matters.

   The highest-signal section for interviewers is **alternatives considered** — it proves you didn't default to the first idea. See `examples/ADR-001-kafka-order-events.md` in this module."

9. **"How do you decide what NOT to build?"**

   **Model answer:** "Every yes is a no to something else. Principals protect org focus.

   **Framework:**
   - **YAGNI + requirements discipline:** what NFR forces this? Avoid speculative generality (abstract factories for one implementation).
   - **Descope to simplest viable:** what's the smallest thing meeting stated NFRs? Ship that, measure, iterate.
   - **Prioritize by impact × risk × reversibility:** one-way doors get RFC/ADR; two-way doors get a spike and a time box.
   - **Say no with a written rationale:** 'not now because X; revisit when Y.' Executives respect opportunity-cost framing.

   **Example:** I killed our in-house feature-flag build 6 weeks in — Unleash gave us 80% of value in 2 weeks. The ADR said: revisit build if we exceed 50M evaluations/day or need edge geo-distribution.

   Red flag: building because it's interesting. Green flag: building because it's differentiating and TCO including maintenance favors it."

10. **"How do you grow the engineers around you?"**

    **Model answer:** "Principal impact is **leverage**, not personal output.

    **Concrete mechanisms:**
    - **Sponsor, don't substitute:** let engineers lead RFCs they would've asked me to write; I pre-review structure, not conclusions. Two engineers I sponsored shipped the caching RFC (origin load −34%) and the idempotency standard (8 services adopted).
    - **Design office hours:** 30 min/week, any team, no prep — lowers the bar to ask.
    - **Golden paths:** service template with breaker defaults, ADR templates, CI contract tests — the right thing is the easy thing.
    - **Calibrated review feedback:** in design reviews, I model trade-off articulation ('name the axis, state the cost') and ask others to do the same.
    - **Postmortem facilitation:** teach blameless facilitation; don't dominate the doc.

    **Measure:** fewer decisions blocked on me; design-quality scores improve; sponsored engineers promoted. If the team only grows when I'm in the room, I've failed the principal bar."

11. **"Describe a technical strategy you set."**

    **Model answer:** "Good strategy is **diagnosis + guiding policy + coherent actions** (Rumelt) — not a bullet list of projects.

    **Diagnosis:** 12 product teams each owned data pipelines; 3 incompatible event schemas; analytics latency T+1 day — blocking experimentation.

    **Guiding policy:** one schema-governed event backbone; teams keep domain autonomy on *what* they emit, not *how* they wire Kafka.

    **Coherent sequenced actions:**
    - Q1: RFC + ADR for canonical order/cart/user events.
    - Q2: paved-road producer SDK + CI contract tests.
    - Q3: deprecate 2 legacy buses (usage dashboard, deadlines).
    - Q4: measure analytics latency → target T+15min.

    **Buy-in:** tied to VP OKR on experiment velocity (+20% A/B throughput). Monthly metrics: % events on canonical schema, consumer lag, teams migrated.

    **Result:** 11/12 teams in 10 months; experiment setup 3 days → 4 hours; one exempted team with a documented exception ADR."

12. **"How do you actually finish a deprecation?"**

    **Model answer:** "Most orgs accumulate legacy systems because they **start** deprecations and never **finish**. Finishing is the principal discipline.

    **Playbook:**
    1. **Usage dashboard** — who still calls the old API/path, how often, from which services. Make remaining usage visible and embarrassing.
    2. **Migration guide** — copy-paste examples, not a wiki essay; office hours for stragglers.
    3. **Deadline + forcing function** — hard sunset date; rate-limit → 429 → offline. Executive sponsorship for external consumers.
    4. **Help teams move** — pairing, codemods, temporary dual-support if needed.
    5. **Track to zero** — dashboard shows 0 QPS for 30 days before decommission.
    6. **Remove the old path and its toil** — delete code, tear down infra, remove on-call runbooks. Savings go back to the team.

    **Example:** RabbitMQ order bindings after Kafka migration — 6 weeks dual-publish, ordered consumer cutover, 30-day soak, cluster teardown. Long tail of 3 straggler services took an extra month; I tracked them weekly until zero."

---

## Practice exercises

1. Write a one-page ADR for a real decision (choose a queue, a DB, a consistency model) with context, decision, consequences, and **alternatives considered**.
2. Draft a migration plan to move a monolith's checkout to a service with zero downtime: phases, dual-write/shadow strategy, flags, verification, rollback, and team comms.
3. Do a build-vs-buy analysis (TCO table) for a feature flag system: build vs a SaaS vs OSS — and make a recommendation.
4. Write a story matrix of 10 of your own experiences mapped to staff+ signals; STAR out the three strongest, weighting your specific actions and quantified results.
5. Take a design from Classes 07–09 and write its top 5 trade-offs as explicit "tension → choice → cost → reversal condition" statements.

---

## Further reading

- Will Larson, *Staff Engineer: Leadership Beyond the Management Track* (+ staffeng.com); Tanya Reilly, *The Staff Engineer's Path*.
- Michael Nygard, "Documenting Architecture Decisions" (the ADR origin); adr.github.io.
- Martin Fowler — Strangler Fig pattern, "Who Needs an Architect?", tech-debt quadrant.
- Richard Rumelt, *Good Strategy / Bad Strategy* (diagnosis + guiding policy + coherent action).
- Google *SRE Book* (error budgets, postmortems) — Class 10; Amazon Leadership Principles (behavioral rubric).
- Camille Fournier, *The Manager's Path* (influence, cross-team work) — useful even on the IC track.

---

## Graded Interview Exercise Addendum

Use after the practice exercises. This module is **behavioral + technical judgment**, not a system-design whiteboard.

### Timed exercise (40 min, split)

**Part A — STAR behavioral (20 min):** "Tell me about a time you disagreed with a senior leader on an architecture decision." Deliver a full STAR with your role, the trade-off table you used, and measurable outcome.

**Part B — ADR writing (20 min):** Write ADR-007: "Adopt event-driven sync vs REST polling for cross-team data sharing." Use Nygard's format: Context, Decision, Status, Consequences (positive/negative), Alternatives rejected.

### Expected artifacts

- STAR answer with Situation (2 sentences), Task (your scope), Action (what *you* did — influence without authority), Result (metric or org change).
- ADR with at least two rejected alternatives and explicit reversal criteria.
- One sentence linking the behavioral story to an ADR-style trade-off vocabulary.

### Passing criteria

- STAR uses "I" for your actions, not "we" for everything.
- ADR names who owns the decision and what changes if it fails.
- Trade-off is explicit: not "we chose Kafka because it's modern."

### Strong-hire criteria

- Quantifies impact (latency, cost, incident count, team velocity).
- Shows pushback handled with data + empathy, not winning by rank.
- ADR consequences include operational cost (on-call, replay, schema drift).

### Red flags

- Hero narrative with no reflection or learning.
- ADR that reads like marketing for one technology.
- Cannot articulate what you would do differently.
