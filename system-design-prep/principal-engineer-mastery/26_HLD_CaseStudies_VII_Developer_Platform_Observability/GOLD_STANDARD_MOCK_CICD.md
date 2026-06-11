# Gold-Standard Mock Interview — Design CI/CD Build Pipeline

> **Level:** Staff / Principal HLD  
> **Duration:** 45 minutes

---

**Interviewer:** Design a CI/CD system for a company with thousands of engineers.

**Candidate:** I will separate source triggers, scheduling, isolated execution, artifact storage, and deployment orchestration. The core invariant is that untrusted build code cannot steal secrets or corrupt artifacts, and deployed artifacts are traceable to source.

Architecture:

```text
Git Webhook -> Pipeline Service -> Build Queue -> Worker Pool
                                 -> Artifact Store
                                 -> Test Result Store
                                 -> Deploy Orchestrator
```

Build workers:
- run in containers/VMs,
- have scoped credentials,
- no shared writable workspace,
- network egress policy,
- upload signed artifacts.

Scheduling:
- priority queues,
- cache-aware placement,
- concurrency limits by repo/team,
- retries for infra failures, not test failures.

Deployment:
- canary,
- health checks,
- automated rollback,
- approval gates for prod/high-risk services,
- artifact provenance.

**Interviewer:** What about flaky tests?

**Candidate:** Track flake rate by test, quarantine only with owner/SLO, and avoid hiding signal. Retries can classify flake vs deterministic failure but should not make red builds green silently.

**Candidate recap:** The design scales builds through queues and isolated workers, protects secrets/artifacts, stores provenance, and deploys through canary/rollback with health gates.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Queue + worker architecture.
- Build isolation.
- Artifact store.
- Test result tracking.
- Deployment rollback.

Strong-hire signals:
- Secret scoping and provenance.
- Cache correctness.
- Flaky test policy.
- Multi-tenant fairness and quotas.

### Time-Boxed Versions

30-minute version: trigger, queue, worker, artifact.  
45-minute version: isolation, tests, deploy rollback.  
60-minute version: cache strategy, provenance, secrets, flaky tests, monorepo scaling.
