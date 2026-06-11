# Class 24 — AI / LLM-Era System Design Appendix

**Track:** HLD appendix  
**Duration:** ~4 hours  
**Level:** Staff / Principal  

This appendix covers modern AI platform/product design topics that increasingly appear in staff/principal loops: RAG, vector search, model serving, evaluation, safety, cost, and reliability.

## 0. Session Plan

| Block | Time | Topic |
|-------|------|-------|
| A | 30 min | LLM product architecture and scope |
| B | 45 min | RAG pipeline and vector search |
| C | 45 min | Model serving, latency, batching, caching |
| D | 45 min | Evaluation, safety, guardrails |
| E | 45 min | Cost, reliability, observability |
| F | 30 min | Mock prompts and graded exercise |

## A. LLM Product Architecture

Canonical flow:

```text
User -> API Gateway -> Auth/Quota -> Orchestrator
     -> Retrieval / Tools / Context Builder
     -> Model Gateway -> Model Provider or self-hosted model
     -> Safety / Policy / Citation Checks
     -> Response
```

Core decisions:

- Is the model answering from parametric knowledge, retrieved private data, or tools?
- What is the trust boundary for user data?
- What latency and cost budget is acceptable?
- What failures are tolerable: refusal, stale answer, hallucination, slow answer, or wrong action?

## B. RAG Pipeline

Offline/indexing path:

```text
documents -> chunking -> metadata extraction -> embedding -> vector index -> freshness tracking
```

Online path:

```text
query -> rewrite/classify -> embed -> retrieve top-K -> rerank -> context pack -> generate -> verify/cite
```

Principal decisions:

| Decision | Trade-off |
|----------|-----------|
| Chunk size | smaller improves pinpoint retrieval; larger preserves context |
| Top-K | higher recall vs context/cost/latency |
| Metadata filters | precision and access control vs missed results |
| Reranker | quality vs latency/cost |
| Hybrid search | lexical precision + semantic recall |

## C. Vector Search Internals

Approximate nearest neighbor indexes trade recall for latency.

Common choices:

- HNSW: high recall, memory-heavy, good low-latency serving.
- IVF/PQ: compresses vectors, good for larger indexes, lower memory.
- Hybrid BM25 + vector: often stronger than either alone.

Must cover:

- access control filters,
- document freshness,
- deletion/retention,
- index rebuilds,
- evaluation set,
- recall/precision trade-off.

## D. Model Serving

Serving choices:

| Choice | Pros | Cons |
|--------|------|------|
| External API | fastest to ship, best models | cost, vendor risk, data controls |
| Self-hosted open model | control and predictable unit economics | ops complexity, quality gap |
| Fine-tuned model | task specificity | training/eval burden |
| RAG over base model | freshness and attribution | retrieval complexity |

Latency levers:

- prompt/context caching,
- response streaming,
- batching,
- smaller model routing,
- speculative decoding,
- tool-call limits,
- retrieval parallelism,
- timeout budget per step.

## E. Evaluation

Do not say "we will test prompts manually."

Evaluation layers:

- golden question set,
- retrieval recall@K,
- answer groundedness,
- citation correctness,
- safety/refusal quality,
- tool-call correctness,
- latency/cost by route,
- human review for high-risk cohorts,
- online A/B metrics.

Example metrics:

```text
grounded_answer_rate
unsupported_claim_rate
retrieval_recall_at_10
tool_success_rate
p95_time_to_first_token
cost_per_successful_answer
human_escalation_rate
```

## F. Safety and Governance

Controls:

- prompt injection detection,
- tool permission boundaries,
- data-loss prevention,
- per-tenant retrieval filters,
- output policy checks,
- audit logs for tool actions,
- human approval for irreversible actions,
- red-team test suite,
- model/provider change review.

Principal invariant:

```text
The model may generate text, but deterministic policy controls must govern data access and irreversible actions.
```

## G. Cost Model

```text
cost_per_request =
  input_tokens * input_price
+ output_tokens * output_price
+ retrieval_cost
+ reranker_cost
+ tool_cost
+ storage/index_cost amortized
```

Cost controls:

- route simple tasks to smaller models,
- cap context size,
- cache repeated context/prefixes,
- summarize long histories,
- precompute embeddings,
- sample expensive evals,
- measure cost per successful outcome, not just cost per request.

## H. Reliability

Failure modes:

- provider outage,
- retrieval index stale,
- embedding model version drift,
- vector index rebuild corruption,
- runaway tool loop,
- prompt injection,
- high-latency model route,
- hallucinated answer,
- access-control filter bug.

Mitigations:

- model gateway with provider fallback,
- circuit breakers and budgeted retries,
- deterministic access control before retrieval,
- index versioning and rollback,
- offline eval gate before model/prompt changes,
- rate limits per tenant/user/tool,
- audit and replay for tool actions.

## Practice Exercise

Design an enterprise support assistant that answers from private docs and can file support tickets.

Expected artifacts:

- architecture diagram,
- RAG indexing path,
- online query path,
- access-control model,
- evaluation metrics,
- safety controls,
- cost model,
- failure-mode table.

Passing answer:

- separates retrieval, generation, and tool action,
- enforces tenant/user ACLs before context reaches the model,
- defines evaluation metrics beyond manual prompt review,
- includes provider/model fallback and latency budget.

Strong-hire answer:

- includes prompt-injection defenses,
- supports index version rollback,
- measures groundedness and citation correctness,
- routes low-risk tasks to cheaper models,
- requires human approval for irreversible actions.

Red flags:

- "Put documents in a vector DB and ask GPT."
- No ACLs in retrieval.
- No hallucination/groundedness measurement.
- No cost model.
- Tool actions directly controlled by free-form model output.

---

## Graded Interview Exercise Addendum

Use this after the practice exercises. Treat it as the deliverable for a timed mock, not as extra reading.

### Timed exercise

45 minutes. Produce the smallest complete answer that preserves the core invariant of this module.

### Expected artifacts

- Scope and non-goals.
- Requirements and constraints.
- Back-of-the-envelope estimate or complexity analysis.
- API, class model, or operation contract.
- Data model and ownership boundaries.
- Architecture or object interaction diagram.
- Bottleneck table.
- Failure-mode table.
- Observability, test, or validation plan.
- Trade-off recap with one explicit alternative rejected.

### Passing criteria

- The main invariant is stated explicitly.
- The design handles the happy path and at least two realistic failures.
- The API/data model/class model is concrete enough to implement.
- The answer has one clear trade-off, not a list of technologies.
- The candidate can cut scope if interrupted.

### Strong-hire criteria

- Quantifies the design or complexity before optimizing.
- Defends a decision under pushback.
- Names migration, rollback, cost, security, or operability where relevant.
- Identifies what changes at 10x scale or stricter correctness.
- Includes a recovery plan for a wrong first answer.

### Red flags

- Starts drawing components before clarifying the invariant.
- Uses a tool, pattern, queue, cache, or consensus without explaining why.
- Ignores failure modes, testing, and observability.
- Gives a memorized answer that does not adapt to the prompt.
- Cannot explain what to cut in a shorter interview.

### Model answer outline

1. One-sentence framing.
2. Requirements and non-goals.
3. Estimate or complexity bound.
4. Core design.
5. Deep dive into the hardest mechanism.
6. Failure/operability plan.
7. Trade-off recap and alternative rejected.
