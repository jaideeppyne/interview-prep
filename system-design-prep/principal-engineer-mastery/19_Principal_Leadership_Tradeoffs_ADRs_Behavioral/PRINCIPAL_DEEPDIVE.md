# Principal Leadership: Trade-offs, ADRs & Behavioral — Principal/Staff Deep Dive (L6/L7)

> One level above standard. Assumes you know what an ADR is and can tell a STAR story. This is about **the altitude, vocabulary, and decision mechanics** interviewers probe at the Principal bar — technical judgment, influence without authority, and the behavioral signals that close the offer.

---

## The 60-Second Behavioral Scripts

Weave these in *unprompted* when the prompt matches. Each is ~60 seconds spoken. The meta-move: state the **trade-off axis**, your **specific action**, and a **quantified result** — not a hero narrative, not an all-"we" answer.

### Script 1 — Hard Technical Trade-off

> "I'll give you a concrete one. At [Company], we had a tension between **write latency** and **strong consistency** on the order-ledger path — 40k orders/sec at peak, and finance needed every cent reconcilable within 5 minutes.
>
> The options were: (a) stay on single-region Postgres with sync replication — simple, but p99 write latency was 180ms and we couldn't survive an AZ loss without a manual failover; (b) move to a multi-region quorum store — RPO zero, but +35ms RTT on every write; (c) async replication with a reconciliation job — fast writes, but RPO of ~2 seconds we'd have to disclose.
>
> I wrote an RFC with a TCO table and failure-mode matrix, socialized it with payments, infra, and finance, and **chose (b) for the ledger** and (c) for the read-heavy catalog. The cost I accepted: +35ms p99 on checkout writes. The result: we survived a full-region drill with zero data loss, checkout p99 stayed under 250ms, and reconciliation incidents dropped from 3/month to zero over 9 months.
>
> I'd flip to (c) for a like-counter or analytics path — correctness dominates on money, availability/latency dominates on engagement metrics."

### Script 2 — Driving a Decision Across Teams (RFC/ADR)

> "When a decision spans more than one team, hallway consensus doesn't scale. My playbook: **write an RFC with explicit alternatives and consequences**, circulate for async review, run a 45-minute decision meeting only on unresolved points, then **capture the outcome as an ADR** so we don't re-litigate in six months.
>
> Example: choosing Kafka over SQS for order events — 6 consuming teams, 3 producing teams. I ran a 2-week RFC cycle: alternatives (SQS, RabbitMQ, Kafka, in-house queue), a cost model including **ops/on-call burden** not just license, and a rollout plan. I pre-briefed the two skeptics 1:1 — the data-platform lead worried about ops burden, the payments lead worried about ordering guarantees.
>
> **My specific actions:** I owned the RFC, added a partition-key contract appendix, ran the review, and filed ADR-014. Result: unanimous accept after one revision; 6 teams onboarded in 8 weeks; no re-litigation in 18 months because the 'why' was durable.
>
> The L7 signal: I didn't win by authority — I won by making the trade-off legible and giving people a structured way to disagree."

### Script 3 — Leading a Large Migration

> "I'll talk about migrating 500M rows from MySQL to Postgres with zero downtime — the headline is **incremental, verified, reversible, never big-bang**.
>
> Phases: (1) dual-write behind a feature flag — new rows to both, old rows backfilled in 10M-row batches over 3 weekends; (2) shadow-read-and-compare — 5% of reads hit Postgres, diff job compared checksums, alert on >0.01% mismatch; (3) percentage rollout 1→10→50→100 with auto-rollback on SLO burn; (4) 30-day soak, then decommission.
>
> **What I personally did:** defined success metrics (p99 read < 15ms, zero reconciliation gaps), built the reconciliation dashboard, ran weekly office hours for 4 consuming teams, and held a kill-switch tested every sprint.
>
> Result: 6-week migration, zero customer-facing downtime, one rollback at 10% when we found an index hot-spot — fixed in 2 days, resumed. The long tail of 3 straggler services took another month; I tracked them on a deprecation dashboard until zero."

### Script 4 — Build vs Buy

> "Build-vs-buy is a TCO and strategy question, not a sticker-price question. Framework: **build what differentiates; buy/adopt what commoditizes**. Compare license + integration + **ongoing maintenance + on-call + opportunity cost**.
>
> Example: feature flags. Build = 2 engineers × 6 months + permanent on-call. LaunchDarkly = $180k/yr at our scale. Unleash OSS = $0 license + ~0.3 FTE ops. We were pre-PMF and needed speed — I recommended **Unleash on day one**, with an ADR saying we'd revisit at 50M flag evaluations/day or if we needed edge geo-distribution.
>
> Counter-example: fraud scoring — **bought Sift** to launch in 6 weeks. At 2M transactions/month the SaaS fee was noise vs. 4 engineers for 9 months. Revisit trigger: if fraud becomes a core margin lever above $50M/yr chargeback exposure.
>
> Result: shipped flags in 3 weeks; fraud false-positive rate 40% lower than the in-house prototype we'd started and killed."

### Script 5 — Conflict / Disagree with a Senior Leader

> "I disagreed with our VP Eng who wanted a **big-bang monolith→microservices cutover** in one quarter to 'move faster.' I saw the tension as **short-term demo velocity vs. long-term reliability and team cognitive load**.
>
> I didn't argue in the staff meeting. I **requested a 30-minute 1:1**, brought a one-pager: strangler-fig plan, estimated 40% less risk, 2-week longer calendar but reversible at every step. I also named what I thought *he* was optimizing for — board narrative on modernization — and proposed a **phase-1 extraction of checkout** that would be demoable in 6 weeks without betting the company.
>
> He pushed back on timeline. I asked what constraint I was missing; he needed a public case study by Q3. We agreed: checkout extraction by Q3, full strangler over 3 quarters. I **disagreed-and-committed** to his visibility requirement while keeping the incremental execution model.
>
> Result: checkout service live in 7 weeks, zero Sev-1 during migration, VP cited it in the board deck. What I learned: align on *their* success metric first, then reframe the technical path."

### Script 6 — Failure / Outage You Owned

> "I owned a 47-minute checkout outage — my change removed a circuit breaker during a refactor, and when the inventory service browned out, checkout exhausted its thread pool.
>
> **Accountability:** I declared myself incident commander in the first 5 minutes, didn't blame inventory. **Blameless postmortem within 48 hours:** 5 whys surfaced that breakers were optional in our template — a systemic gap, not a personal slip.
>
> **My actions:** wrote the postmortem, proposed breaker-as-default in the service scaffold, added an integration test that fails CI if a sync dependency has no timeout/breaker, and presented the systemic fix to the eng org.
>
> Result: MTTR on dependency cascades dropped from 47 min → 4 min over the next year; zero repeat of that failure mode. I'd rather show I **fixed the system** than claim I never err."

### Script 7 — Technical Strategy

> "Good strategy is **diagnosis + guiding policy + coherent actions** — Rumelt, not a bullet list of projects.
>
> **Diagnosis:** our 12 product teams each owned their own data pipelines; duplicate tooling, 3 incompatible event schemas, and analytics latency of T+1 day — blocking experimentation.
>
> **Guiding policy:** one event backbone, schema-governed, with a golden path for producers; teams keep domain autonomy on *what* they emit, not *how* they wire Kafka.
>
> **Coherent actions (sequenced):** Q1 — ADR + RFC for canonical order/cart/user events; Q2 — paved-road producer SDK + CI contract tests; Q3 — deprecate 2 legacy buses; Q4 — measure analytics latency → target T+15min.
>
> **Buy-in:** tied to a VP OKR on experiment velocity (+20% A/B throughput). I measured progress monthly: % events on canonical schema, consumer lag, teams migrated.
>
> Result: 11/12 teams in 10 months; experiment setup time 3 days → 4 hours; one team exempted with a documented exception ADR."

### Script 8 — Growing Engineers / Multiplying Others

> "Principal impact is leverage. I don't measure myself by my own PR count.
>
> Concrete: I sponsored **two engineers to lead RFCs** they previously would've asked me to write. I did pre-review on structure, not conclusions; joined their review meetings as backup, not lead. One engineer shipped the caching RFC that cut origin load 34%; the other led the idempotency standard adopted by 8 services.
>
> I also run a weekly **design office hour** — 30 min, any team, no prep required — and maintain a **golden-path repo** (service template, ADR templates, breaker defaults) so the right thing is the easy thing.
>
> Result: both engineers promoted to senior within 18 months; my direct design-review load dropped ~40% while design quality scores (post-incident design-factor tags) improved."

---

## Killer Follow-Up Questions & Model Answers

**1. "Walk me through a hard technical trade-off — how do you structure the answer?"**
Five beats, always: (1) **Name the axes** — "consistency vs. availability," "build vs. buy," "velocity vs. maintainability." (2) **State 2–3 real options** and what each optimizes. (3) **Tie the choice to a requirement** — a number, an SLA, a business constraint. (4) **Acknowledge the cost** you accepted. (5) **Reversal condition** — when you'd flip. Then result with metrics. Never present the decision as obvious; the trade-off *is* the answer.

**2. "How do you drive a decision across 5+ teams without authority?"**
RFC with **alternatives considered** (the highest-signal section), consequences positive and negative, and a clear ask ("accept / reject / defer by date"). Socialize async first; pre-brief skeptics 1:1 with their concerns addressed in the doc. Run a time-boxed review meeting only for unresolved conflict. Capture outcome in an **ADR** (immutable, append-only). Influence levers: data (TCO, failure-mode matrix), relationships (pre-briefs), and **making dissent cheap** (comment period, explicit objection section). Authority gets you compliance; a good RFC gets you **sustained alignment** because people see their concern was heard.

**3. "500M-row zero-downtime migration — what's the minimum viable safe plan?"**
Strangler at the application layer, not a one-shot `pg_dump`. Sequence: **dual-write** (new writes to both; flag-gated) → **backfill** history in bounded batches with checkpointing → **shadow-read + compare** (diff job, alert on mismatch rate) → **percentage rollout** with SLO-gated auto-rollback → **soak** → **decommission** old path. Every phase reversible. Call out risks: dual-write ordering, long tail of stragglers, hidden coupling in stored procs. Communicate timeline + deprecation deadlines; run office hours. The principal headline: **incremental, verified, reversible**.

**4. "Build vs buy a search system — defend a recommendation."**
Unless search *is* the product, **buy/adopt** (Elasticsearch managed, Algolia, etc.). Compare **TCO**: license + integration + **FTE maintenance/on-call** + opportunity cost of 3–6 engineers for 12+ months. Build when: (a) search ranking is core differentiation, (b) you have unique constraints (sub-10ms at 1B docs with custom freshness), (c) vendor can't meet compliance. Typical path: **buy to launch**, ADR with revisit triggers (scale, cost, differentiation shift). Red flag: NIH because "we're engineers." Green flag: "we'll buy Elasticsearch, invest build effort in ranking features on top."

**5. "How do you handle tech debt — not the generic 'we have a backlog' answer?"**
Make debt **visible and quantified**: a register tied to risk/velocity cost ("this ORM bypass costs ~2 hrs/incident, 4 incidents/quarter"). Pay down **incrementally** alongside features — 15–20% capacity or debt-as-a-feature when touching an area. Justify with **error-budget / risk framing**: "this debt consumed 30% of our budget last quarter." Prevent via standards, templates, linters, design review. Know when debt is *fine* (throwaway prototype) vs. *dangerous* (load-bearing hack on the payment path). Never promise a mythical "rewrite quarter."

**6. "Tell me about a project that failed — what are they really testing?"**
Accountability without blame-shifting; **systemic learning**. Structure: what happened (facts, timeline) → your role (own your part) → blameless postmortem → **what changed in the system** (not "I'll be more careful") → result. Good: "I underestimated cross-team dependency; we added a migration readiness checklist now required in every RFC." Bad: "the PM changed requirements" / "the team didn't execute." Quantify if possible: "the project was killed after 4 months and $2M; we salvaged the auth module, reused in the next initiative."

**7. "You disagree with your director's technical direction — walk the playbook."**
(1) **Seek to understand their constraints** — what are they optimizing for (board, headcount, timeline)? (2) **Bring data**, not opinion — RFC one-pager, trade-off table, risk matrix. (3) **Articulate the trade-off** explicitly; propose an alternative that meets *their* success metric differently. (4) **Escalate respectfully** if it's a one-way-door with high blast radius — offer to own the mitigation. (5) If they still decide: **disagree-and-commit**, document the dissent in the ADR ("noted objection: X; accepted risk: Y"), revisit with evidence at a defined checkpoint. Courage + maturity, not stubbornness or folding.

**8. "What's in an ADR and why bother?"**
Title, status (proposed/accepted/deprecated/superseded), date, **context** (forces, requirements, constraints), **decision**, **consequences** (positive AND negative), **alternatives considered** (rejected + why). Immutable, append-only — supersede, don't silently edit. Why: preserves *reasoning* for future engineers, enables async review at scale, prevents re-litigation. The alternatives section is the rigor signal — it proves you didn't default to the first idea.

**9. "How do you decide what NOT to build?"**
YAGNI + requirements discipline. Ask: "what NFR forces this?" Avoid speculative generality (abstract factories for one implementation). **Descope** to the simplest thing meeting stated NFRs. Prioritize by impact × risk; **say no** with a written rationale ("not now because X; revisit when Y"). Principals protect org focus — every yes is a no to something else. Good signal: "I killed my own project when the experiment showed 2% lift wasn't worth 3 engineers."

**10. "How do you grow engineers around you — beyond 'I mentor'?"**
Specific mechanisms: **sponsor** (give visible ownership — let them lead the RFC, you pre-review), **design office hours**, **golden paths** that encode your standards, **postmortem facilitation** (teach blameless, don't dominate), **calibrated feedback** on trade-off articulation in reviews. Measure leverage: are fewer things blocked on you? Are others' decisions getting better? Promotions of people you sponsored are the lagging indicator.

---

## Interviewer Pushback → Your Defense

**1. "ADRs and RFCs are bureaucracy — we just talk in Slack."**
Slack decisions are **lost, unsearchable, and unreviewable** — they don't scale past ~20 engineers. ADRs aren't ceremony for ceremony's sake; they're how you include the team in Tokyo who wasn't in the hallway. I'd keep the ADR to one page and the RFC review to a 2-week async window. The cost of one re-litigated architecture debate (3 teams × 2 weeks) exceeds the doc cost every time.

**2. "Strangler migrations are slower — why not big-bang and be done?"**
Big-bang is faster on the calendar right up until it isn't. One cutover weekend with 500M rows and 12 consumers is how you get a **47-minute outage** and a quarter of reconciliation firefighting. Strangler is slower in wall-clock but **bounded in blast radius** — you rollback at 10%, not at 100%. I've lived both; incremental wins on expected value, not best-case timeline.

**3. "You should always build core systems — that's our engineering culture."**
"Core" is often a post-hoc label. The test: **is this a differentiator or a commodity?** Payment fraud rules at a fintech — core. Feature flags at a pre-PMF startup — commodity. Building everything is NIH; it hides opportunity cost. I'll build when TCO including maintenance favors it *and* we have capacity; otherwise adopt and invest engineers in what only we can build.

**4. "Your behavioral story sounds like you did everything — were you the hero?"**
Fair push — let me be precise about **my** actions vs. the team's. I wrote the RFC; **J** owned the dual-write library; **K** ran the reconciliation job. My contribution was framing the trade-off, aligning stakeholders, and holding the rollback criteria. Result was a team outcome; my leverage was **multiplication and direction**, not solo execution. That's the principal scope.

**5. "You folded on the VP's microservices plan — that's not principled."**
I didn't fold on the **execution model** — I held strangler and incremental. I aligned on his **visibility constraint** (board case study by Q3) and showed checkout extraction met it without big-bang risk. Disagree-and-commit on timeline framing, not on safety. The dissent is in ADR-009: "noted: full cutover deferred; risk accepted: 0." Principled != obstinate.

**6. "Tech debt register is just a backlog with a fancy name."**
A backlog is unordered wishes. A debt register ties each item to **quantified cost** (incident hours, deploy friction, velocity drag) and **risk** (blast radius if it fails). It feeds prioritization with error-budget framing — "this item consumed 40% of our budget." Without quantification, debt loses every prioritization meeting to features.

**7. "STAR is basic — why are you still using it?"**
STAR isn't the goal; **signal density** is. At principal level, weight **Action** (your specific decisions) and **Result** (metrics + systemic learning). STAR is scaffolding so you don't ramble. The failure mode is 8 minutes of Situation and 30 seconds of "we shipped it." I use STAR to enforce the ratio: 15% situation, 15% task, 50% action, 20% result/reflection.

**8. "How do you know your technical strategy was right?"**
Tie actions to **measurable outcomes** tied to business goals — not "we adopted Kafka." Metrics: experiment velocity, deploy frequency, incident rate, cost per transaction, teams on golden path. Review quarterly; **kill or pivot** actions that didn't move the needle. Strategy isn't a slide; it's a hypothesis you're willing to falsify.

---

## L5 vs L7 Answer Deltas

**1. Trade-off articulation.** L5: "We chose Kafka because it's scalable." L7: "Tension was ordering + replay vs. ops complexity; given 6 independent consumers and finance's replay requirement, Kafka; cost is ops burden — mitigated with managed MSK and a paved-road SDK; I'd pick SQS for a simple task queue."

**2. Cross-team decisions.** L5: "We had meetings and aligned." L7: "RFC with alternatives + TCO, 2-week async review, pre-briefed skeptics, ADR-014 filed; dissent from payments noted and addressed with partition-key contract."

**3. Migrations.** L5: "We migrated with minimal downtime." L7: "Dual-write → backfill → shadow-compare at 0.01% mismatch threshold → 1/10/50/100 rollout with SLO auto-rollback; one rollback at 10%, 6 weeks, zero customer-facing minutes."

**4. Build vs buy.** L5: "We bought it to save time." L7: "Compared TCO incl. 0.3 FTE ops; bought Unleash at pre-PMF; ADR revisit trigger at 50M evals/day; killed in-house prototype that was 3 months behind."

**5. Tech debt.** L5: "We have a tech debt sprint each quarter." L7: "Debt register with quantified incident cost; pay incrementally; justified 3-week investment via error-budget burn data; prevented recurrence via scaffold defaults."

**6. Behavioral scope.** L5: "I fixed the bug and we recovered." L7: "I owned the 47-min outage; blameless postmortem; systemic fix — breakers mandatory in scaffold; MTTR on cascades 47m → 4m over 12 months."

**7. Influence.** L5: "I convinced the team." L7: "I had no direct reports across 4 teams; influenced via RFC, data, 1:1 pre-briefs, and sponsoring two engineers to lead the follow-on standards."

**8. Strategy.** L5: "We standardized on event-driven." L7: "Diagnosis: 12 duplicate pipelines, T+1 analytics. Guiding policy: one schema-governed backbone, team autonomy on domain events. Sequenced 4-quarter actions tied to VP OKR on experiment velocity; 11/12 teams in 10 months."

**9. Conflict.** L5: "I disagreed but we moved on." L7: "Understood VP's board constraint; proposed checkout extraction meeting his Q3 demo without big-bang; disagree-and-commit with dissent recorded in ADR; zero Sev-1."

**10. ADRs.** L5: "We document decisions." L7: "One-page ADR, immutable, alternatives considered section is mandatory; ADR-014 superseded hallway debate and onboarded 6 teams without re-litigation in 18 months."

---

## Instant Red Flags (and the fix)

- **Decisions presented as obvious** ("we just used Kafka"). → Name the trade-off axis, the cost, the reversal condition.
- **All-"we" behavioral answers** (interviewer can't score your contribution). → "I wrote… I proposed… I sponsored…" with team credit, not team erasure.
- **Hero narrative** (you alone saved the company). → Show multiplication, sponsorship, systemic fixes.
- **Big-bang migration** with no rollback story. → Strangler + dual-write + shadow-compare + percentage rollout.
- **Build everything / buy everything** (ideology, not analysis). → Differentiator vs. commodity + TCO incl. maintenance/on-call.
- **Tech debt = rewrite quarter** (never happens). → Visible register, quantified risk, incremental paydown, error-budget framing.
- **Hallway decisions at org scale** ("we aligned in Slack"). → RFC/ADR for cross-team; durable reasoning.
- **Folding instantly under pushback** (no defense) **or** never updating (stubborn). → Defend with evidence *or* update with reason — both are good.
- **Failure story with blame** (PM, another team). → Own your part; systemic postmortem fix.
- **Vague results** ("it went well," "improved performance"). → Numbers: latency, incidents, cost, time, teams, budget.
- **No reflection** (story ends at ship). → "What I learned / would do differently" — required at L7.
- **Operating at wrong altitude** (L4 code answer to L7 scope prompt). → Systems, teams, org outcomes.

---

## Memorize-Cold Cheat Sheet

**Trade-off template:** Name axes → state options → tie to requirement → acknowledge cost → reversal condition → quantified result.

**ADR skeleton:** Title · Status · Context · Decision · Consequences (+/−) · Alternatives considered · (Superseded by ADR-NNN).

**RFC flow:** Write (alternatives + consequences) → async review (2 wk) → pre-brief skeptics → time-boxed decision meeting → ADR capture.

**Safe migration sequence:** Dual-write → backfill (batched) → shadow-read + compare → % rollout (SLO-gated) → soak → decommission. Reversible every step.

**Build vs buy:** Differentiator → build. Commodity → buy/adopt. TCO = license + integration + **maintenance + on-call + opportunity cost**. Revisit triggers in ADR.

**Tech debt:** Register · quantify (incident hrs, velocity) · pay incrementally · justify via error-budget · prevent via standards/templates.

**Strategy (Rumelt):** Diagnosis → guiding policy → coherent sequenced actions → tie to business outcomes → measure quarterly.

**STAR at L7:** 15% S/T · 50% **your** Action · 20% Result (metrics) · 15% Reflection. "We" hides you; hero hides the team.

**Influence w/o authority:** RFC + data + relationships (pre-brief) + sponsor others to lead + golden paths.

**Conflict:** Understand their constraint → data/trade-off table → alternative meeting their metric → escalate if one-way-door → disagree-and-commit → dissent in ADR.

**Deprecation finish:** Usage dashboard → migration guide → deadline + forcing function → office hours → track to zero → remove toil.

**Staff+ signals:** Scope · judgment · influence · conflict maturity · failure ownership · multiplication · prioritization · finish (incl. unglamorous).

**The L7 mantra:** Make the trade-off legible. Write it down. Ship incrementally. Measure. Grow others. Finish deprecations.