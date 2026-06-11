# Rapid-Fire Q&A: Principal Leadership, Trade-offs, ADRs & Behavioral
## Tag Guide

- `[must]`: baseline answer you should know cold.
- `[deep]`: internals, mechanism, trade-off, or senior/staff follow-up.
- `[curveball]`: edge case, failure mode, hostile pushback, or uncommon variant.

FAANG Principal/Staff (L6/L7) flashcard bank. Each answer is 1–3 tight sentences. Above standard interview level.

---

## Principal Scope & Archetypes

**Q [curveball]:** How is principal impact measured differently from senior impact?
**A:** By **scope and leverage** — org-wide technical direction, multiplying other engineers, and outcomes beyond your own keyboard. Lines of code and single-team features are necessary but not sufficient at L6/L7.

**Q [curveball]:** Name the four staff-engineer archetypes (Will Larson) and when each shows up.
**A:** **Tech Lead** (guides team execution), **Architect** (domain direction across teams), **Solver** (gnarliest problems), **Right Hand** (extends senior leader's reach). Most principals blend two; know which story fits which prompt.

**Q [curveball]:** What's the scope ladder L4 → L7 in one line each?
**A:** L4: task. L5: feature/service. L6: system/domain across teams. L7: strategy/platform across an org. Interview answers must match the level you're targeting.

**Q [curveball]:** What is the single highest-signal phrase in a principal design answer?
**A:** Explicitly naming the **trade-off axis** and the **cost you accepted** — never presenting a decision as obvious.

**Q [curveball]:** What does "influence without authority" mean in practice?
**A:** Driving alignment across teams you don't manage via RFCs/ADRs, data, relationships, and sponsorship — not org chart power.

---

## Articulating Trade-offs

**Q [deep]:** Give the 5-step trade-off articulation template.
**A:** (1) Name axes. (2) State options. (3) Tie to requirements. (4) Acknowledge cost. (5) State reversal condition. Then give the result.

**Q [deep]:** CAP/PACELC in one principal sentence?
**A:** Under partition, choose consistency or availability; under normal operation (PACELC), choose consistency or latency — pick per data-class, not globally.

**Q [deep]:** When do you choose sync over async integration?
**A:** When you need immediate consistency, simple failure semantics, or the coupling cost is acceptable; async when you need decoupling, load leveling, or can tolerate eventual consistency with idempotent consumers.

**Q [deep]:** Centralization vs team autonomy — how do principals balance it?
**A:** Golden paths / paved roads that make the right thing easy without forbidding escape hatches; standardize commodities, preserve team autonomy on domain logic.

**Q [deep]:** Simplicity vs flexibility — when is abstraction over-engineering?
**A:** When you build for a variation that hasn't occurred and isn't likely (speculative generality); abstract on the second concrete case, not the first.

**Q [deep]:** Short-term velocity vs long-term maintainability — how do you decide?
**A:** Make the debt **explicit and time-bounded** (ADR: "accepted shortcut, revisit trigger: X"); never accidental debt on load-bearing paths like payments or auth.

**Q [deep]:** What's a "reversal condition" and why state it?
**A:** The constraint change that would flip your decision ("if this were the like-counter, I'd choose AP"). Proves you understand the trade-off isn't universal.

**Q [deep]:** How do you handle interviewer pushback on a trade-off?
**A:** Defend with evidence (metrics, requirements) **or** update with reason — both score well; folding without reason or stubborn refusal both fail.

---

## ADRs & RFCs

**Q [must]:** What are the sections of a lightweight ADR?
**A:** Title, status, context, decision, consequences (positive and negative), alternatives considered. Optional: date, deciders, superseded-by link.

**Q [must]:** Why are ADRs immutable / append-only?
**A:** Preserves history of reasoning; you **supersede** with a new ADR instead of editing the old one so future readers see how thinking evolved.

**Q [must]:** What's the highest-signal section of an ADR for interviewers?
**A:** **Alternatives considered** — proves rigor and that you didn't default to the first idea.

**Q [must]:** ADR vs RFC — when use which?
**A:** **RFC** for larger proposed changes needing broad review (design doc: goals, non-goals, rollout, risks). **ADR** for capturing a single significant decision once made. RFC proposes; ADR records.

**Q [must]:** How do you drive a decision across teams with an RFC?
**A:** Write explicit alternatives + consequences, async review period, pre-brief skeptics 1:1, time-boxed decision meeting for unresolved points, capture outcome as ADR.

**Q [must]:** How long should a principal ADR be?
**A:** ~1 page. If it needs 20 pages, the decision is probably an RFC first, ADR after.

**Q [must]:** What ADR statuses matter?
**A:** Proposed → Accepted → (later) Deprecated or **Superseded by ADR-NNN**. Never silently delete.

**Q [must]:** How do ADRs prevent re-litigation?
**A:** Future engineers see the *why* and rejected alternatives; dissent was already heard in review — reopening requires new evidence, not memory.

---

## Migrations

**Q [must]:** What's the Strangler Fig pattern in one sentence?
**A:** Incrementally route slices of functionality to the new system behind a facade while the old keeps running; shrink the old until gone — never big-bang.

**Q [must]:** Dual-write migration — what's the core risk?
**A:** **Write ordering / consistency** between old and new stores; mitigate with idempotent writes, version columns, and reconciliation jobs.

**Q [must]:** What is shadow-read-and-compare?
**A:** Serve production traffic from the old path but asynchronously read the new path and diff results (dark launch) before trusting cutover.

**Q [must]:** Safe percentage rollout sequence?
**A:** 1% → 10% → 50% → 100%, watching SLOs/error-budget burn at each step, with auto-rollback on regression.

**Q [must]:** When is a migration "done"?
**A:** After a soak period, **zero traffic** on the old path (dashboard proves it), old code/data decommissioned, and toil removed — not merely "mostly migrated."

**Q [must]:** What's migration fatigue and how do you combat it?
**A:** Teams lose interest in the long tail; combat with usage dashboards, deadlines, forcing functions, executive sponsorship, and office hours.

**Q [must]:** 500M-row zero-downtime migration — minimum playbook?
**A:** Dual-write + batched backfill + shadow-compare + flagged % cutover + continuous reconciliation + deliberate decommission; reversible at every step.

**Q [must]:** Big-bang vs incremental — defend incremental in one line.
**A:** Big-bang optimizes calendar until it blows up; incremental bounds blast radius so you rollback at 10%, not 100%.

---

## Build vs Buy vs Adopt

**Q [must]:** Build vs buy — the one-question test?
**A:** Is it **core/differentiating** or **commodity**? Build the former; buy/adopt the latter.

**Q [must]:** What belongs in TCO beyond license price?
**A:** Integration cost, **ongoing maintenance**, **on-call burden**, training, vendor lock-in risk, and **opportunity cost** of engineers not building differentiators.

**Q [must]:** When is OSS "adopt" different from SaaS "buy"?
**A:** OSS: no license fee but you own ops, upgrades, security patches, and community longevity risk. SaaS: faster, vendor SLA, but lock-in and per-unit cost at scale.

**Q [must]:** Give a "buy now, revisit later" pattern.
**A:** Buy/adopt to hit time-to-market; ADR documents revisit triggers (scale threshold, differentiation shift, TCO crossover).

**Q [must]:** NIH (Not Invented Here) red flag?
**A:** Building commodity infrastructure (feature flags, email, queues) because "we're engineers" while product differentiation stalls.

**Q [must]:** Naive buying red flag?
**A:** Ignoring lock-in, data egress, roadmap risk, and the 3-engineer permanent tax of integrating a vendor that doesn't fit compliance/scale.

---

## Tech Strategy, Debt & Deprecation

**Q [must]:** Rumelt's definition of good strategy?
**A:** **Diagnosis** (what's the challenge) + **guiding policy** (overall approach) + **coherent actions** (sequenced, mutually reinforcing) — not a goal list or buzzwords.

**Q [must]:** How do principals tie technical strategy to business outcomes?
**A:** Map each platform investment to a measurable business lever (experiment velocity, cost per transaction, time-to-market) and report progress quarterly.

**Q [must]:** Intentional vs accidental tech debt?
**A:** Intentional: documented shortcut with revisit trigger. Accidental: unplanned erosion — more dangerous because it's invisible until it breaks.

**Q [must]:** How do you justify tech debt paydown to a PM?
**A:** Quantify cost (incident hours, deploy time, velocity drag) and frame via **error-budget / risk** — "this consumed 40% of our reliability budget."

**Q [must]:** Tech debt sprint vs incremental paydown?
**A:** Incremental alongside feature work wins at scale; dedicated "rewrite quarters" rarely ship and erode trust.

**Q [must]:** How do you actually finish a deprecation?
**A:** Usage dashboard → migration guide → deadline with forcing function → help teams move → track to zero → delete old path and its operational toil.

**Q [must]:** Golden path / paved road — what is it?
**A:** Opinionated, supported default (template, SDK, CI checks) that makes the right architecture easy; escape hatches exist but are conscious.

**Q [must]:** When is tech debt *fine*?
**A:** Throwaway prototypes, pre-PMF shortcuts with explicit sunset, non-load-bearing code with low change frequency.

---

## Behavioral Interview & STAR

**Q [must]:** What signals do staff+ behavioral rounds probe?
**A:** Scope/impact, technical judgment, influence w/o authority, conflict handling, ambiguity/failure ownership, mentorship/multiplication, prioritization, and finishing unglamorous work.

**Q [must]:** STAR at principal level — what to overweight?
**A:** **Action** (your specific decisions) and **Result** (quantified impact + reflection). Situation/Task are brief context only.

**Q [must]:** "We" problem in behavioral answers?
**A:** "We shipped" hides your contribution; interviewers can't score you. Use "I wrote the RFC / I sponsored / I proposed" while crediting the team.

**Q [must]:** Hero narrative problem?
**A:** Claiming solo credit erases multiplication — principals are evaluated on leverage, not lone heroics.

**Q [must]:** What makes a story reusable across prompts?
**A:** Real stakes, cross-team scope, your specific actions, numbers, and reflection — one migration story can answer ambiguity, influence, and trade-off prompts.

**Q [must]:** Story matrix — how many stories to prepare?
**A:** 8–12 covering migration, trade-off, conflict, failure, mentorship, descope/kill, org-wide standard, strategy.

**Q [must]:** "Tell me about a failure" — what are they testing?
**A:** Accountability, blameless postmortem, **systemic fix** (not "I'll be more careful"), and learning — not whether you've ever failed.

**Q [must]:** "Disagree with senior leader" — ideal outcome?
**A:** Data-driven dissent, understood their constraints, proposed alternative, escalate if needed, **disagree-and-commit**, dissent documented, revisit with evidence.

**Q [must]:** "Influence without authority" — concrete mechanisms?
**A:** RFC/ADR, pre-brief 1:1s, data (TCO, failure matrix), sponsoring others to lead, golden paths, office hours.

**Q [must]:** "Say no" / descope — principal signal?
**A:** Killing low-impact work with written rationale; protecting org focus — every yes is a no to something else.

**Q [must]:** Reflection beat — what to say?
**A:** "What I learned" and "what I'd do differently" — required at L7; shows growth, not perfection theater.

**Q [must]:** Amazon LP mapping without naming LPs?
**A:** Same signals: ownership, dive deep, disagree and commit, earn trust, deliver results, backbone — map stories to rubric silently.

---

## Conflict, Prioritization & Ownership

**Q [must]:** Disagree-and-commit — when is it appropriate?
**A:** After you've voiced data-backed dissent on a reversible or accepted-risk decision; not for unmitigated one-way-door catastrophes without escalation.

**Q [must]:** How do you escalate technically?
**A:** Frame as trade-off + risk + blast radius; offer to own mitigation; bring a one-pager, not a hallway complaint.

**Q [must]:** How do principals say no to executives?
**A:** Yes to the goal, no to the path — reframe with a cheaper/faster/safer alternative that meets their success metric; quantify opportunity cost.

**Q [must]:** Prioritization under ambiguity?
**A:** Sequence by impact × risk × reversibility; ship the smallest thing that validates the hypothesis; cut scope before missing the real deadline.

**Q [must]:** What does "ownership" mean at principal level?
**A:** Seeing things through including deprecations, postmortems, doc updates, and straggler team migrations — the unglamorous finish work.

**Q [must]:** How do you multiply other engineers?
**A:** Sponsor them on visible RFCs, run design office hours, maintain golden-path templates, give calibrated review feedback — measure fewer things blocked on you.

---

## Common Pitfalls (rapid)

**Q [curveball]:** Wrong altitude — example?
**A:** Answering "how do you drive org-wide standards?" with "I use ESLint rules on my team" — that's L5 scope.

**Q [curveball]:** Folding under pushback instantly?
**A:** Signals no conviction or rigor; defend with evidence first, then update if new constraint is valid.

**Q [curveball]:** Never updating under pushback?
**A:** Signals stubbornness; principals change mind gracefully when requirements change.

**Q [curveball]:** Hallway architecture at 50+ engineers?
**A:** Doesn't scale; excludes remote teams; no audit trail — use RFC/ADR.

**Q [curveball]:** Behavioral story without numbers?
**A:** "Improved latency" fails; "p99 180ms → 95ms, incidents 3/mo → 0" passes.
