# Principal / Staff Story Bank Template

Use this before memorizing any behavioral mock. The goal is not to copy a polished fictional story; the goal is to convert your real work into crisp evidence.

## Non-Negotiable Rule

Do not use invented metrics, teams, incidents, or scope. If a mock story says "6 teams", "$420k/year", or "zero incidents in 9 months", replace it with your own evidence or say the real uncertainty honestly.

Interviewers can usually detect rehearsed fictional scope. Principal-level credibility comes from concrete ownership, trade-offs, conflict, and measurable consequence.

## Story Inventory

Create at least one real story in each category:

| Category | Required? | Example prompt |
|----------|-----------|----------------|
| Hard technical trade-off | Yes | "Tell me about a major architecture decision you drove." |
| Large migration / deprecation | Yes | "Tell me about moving a system without breaking customers." |
| Production incident / failure | Yes | "Tell me about an outage or failure you owned." |
| Conflict with senior stakeholder | Yes | "Tell me about disagreeing with a senior engineer, PM, or executive." |
| Technical strategy | Yes | "Tell me about setting direction beyond your own team." |
| Mentoring / multiplying others | Yes | "Tell me about growing engineers or raising engineering quality." |
| Build vs buy | Optional but valuable | "Tell me when you chose vendor/product instead of building." |
| Security/compliance/privacy | Optional but valuable | "Tell me about a risk you found or reduced." |
| Failed bet | Yes for principal loops | "Tell me about a decision you would change." |

## One-Page Story Form

### 1. Story Name

Short memorable label:

### 2. Prompt Coverage

Which prompts can this story answer?

- Technical trade-off:
- Conflict:
- Failure:
- Migration:
- Strategy:
- Mentorship:

### 3. Real Context

- Company/domain:
- Product/system:
- Business stakes:
- Technical stakes:
- Teams involved:
- Your title/role:
- Your actual decision authority:
- What was already broken or risky:

### 4. STAR Backbone

Situation:

Task:

Action:

Result:

### 5. Principal-Level Upgrade

What made this broader than senior-engineer execution?

- Cross-team scope:
- Durable mechanism created:
- Strategy or policy changed:
- Ambiguity you reduced:
- Trade-off you made explicit:
- Decision record/RFC/ADR produced:
- Operating metric improved:

### 6. Trade-Off Table

| Option | Pros | Cons | Why accepted/rejected |
|--------|------|------|-----------------------|
| Option A | | | |
| Option B | | | |
| Option C | | | |

### 7. Metrics and Evidence

Use real numbers. If you only know approximate numbers, say "approximately" and explain the measurement source.

- Latency:
- Availability/reliability:
- Cost:
- Incidents:
- On-call load:
- Team adoption:
- Customer/business metric:
- Time saved:
- Risk reduced:

### 8. Conflict and Influence

- Who disagreed?
- What were they optimizing for?
- What did you change after hearing them?
- What did you refuse to compromise on?
- How was dissent recorded?
- How did you get commitment?

### 9. Failure / Surprise

Every strong principal story has at least one thing that did not go cleanly.

- What went wrong?
- How did you detect it?
- What did you do immediately?
- What did you change systemically?
- What would you do differently?

### 10. Follow-Up Defense

Prepare concise answers:

- Why this option, not the simpler one?
- Why was this worth the cost?
- How did you know it worked?
- What was your personal contribution?
- What did you delegate?
- What did you learn?
- What would you reverse if new evidence appeared?

## Company-Specific Mapping

### Amazon-style

Map each story to 2-4 leadership principles. Prefer evidence over labels.

| Principle | Evidence from story |
|-----------|---------------------|
| Ownership | |
| Dive Deep | |
| Have Backbone; Disagree and Commit | |
| Deliver Results | |
| Insist on the Highest Standards | |
| Think Big | |
| Are Right, A Lot | |
| Earn Trust | |
| Bias for Action | |
| Frugality | |

### Google / Meta-style

| Dimension | Evidence from story |
|-----------|---------------------|
| Technical judgment | |
| Cross-functional collaboration | |
| Leadership without authority | |
| Impact/scope | |
| Execution under ambiguity | |
| Communication clarity | |

## Story Cannot Be Used If

- You cannot explain your personal role.
- You cannot name a trade-off.
- You cannot describe disagreement or risk.
- You cannot provide any result, even approximate.
- You only wrote code and did not influence a decision, mechanism, or standard.
- You would be uncomfortable if the interviewer asked for implementation detail.

## 60-Second Version

Use this when the interviewer asks broadly and you need to frame fast:

```text
I will use a story about [system/project]. The core trade-off was [A vs B], with stakes around [business/technical risk]. My role was [specific ownership]. I evaluated [options], recommended [decision], and drove alignment through [RFC/ADR/reviews]. Execution had one major surprise: [failure]. We handled it by [action], and the final result was [metric/outcome]. The lesson I carry forward is [principle].
```

## 5-Minute Version

Use this structure:

1. Context and stakes: 45 seconds.
2. Options and trade-off: 75 seconds.
3. Your actions: 90 seconds.
4. Conflict/failure: 75 seconds.
5. Results and reflection: 60 seconds.

## Review Checklist

Before using a story in a loop, verify:

- The first 30 seconds contain stakes and your role.
- At least two alternatives are compared.
- Metrics are real or explicitly approximate.
- Your personal contribution is distinguishable from the team.
- There is a conflict, failure, or surprise.
- The result is measurable.
- The lesson is not generic.
