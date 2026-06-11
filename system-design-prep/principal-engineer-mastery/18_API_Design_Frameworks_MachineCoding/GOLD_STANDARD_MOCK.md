# Gold-Standard Mock Interview — REST API for a Library Loan System

> **Level:** FAANG Principal/Staff (L6/L7)
> **Outcome:** Clear **STRONG HIRE**
> **Format:** Realistic transcript. **Interviewer** probes in bold. **Candidate** responds first-person.
> **Focus:** Versioning, idempotency, pagination, error model.

---

## 0. Framing & Scope

**Interviewer:** Design the REST API for a public library system — catalog search, member accounts, borrowing and returning books, holds, and fines. This will be consumed by a web app and a mobile app. Walk me through the API design.

**Candidate:** I'll start with clarifiers, define resource modeling and versioning, then the core endpoints with idempotency on mutating operations, pagination for list endpoints, and a consistent error model. I'll flag where REST is the right choice vs where I'd reach for something else.

Clarifiers:

1. **Scale?** ~500K members, ~2M catalog items, ~50K loans/day. Modest — no exotic sharding in the API layer.
2. **Auth?** OAuth 2.0 / JWT for members; API keys for partner integrations (inter-library loan).
3. **Multi-library?** Yes — regional branches, unified catalog, per-branch availability.
4. **Offline mobile?** Mobile may retry mutations on flaky networks → **idempotency is mandatory** on borrow/return/hold.
5. **Versioning?** API will live 10+ years; mobile apps can't force-upgrade overnight.

**Interviewer:** REST, OAuth, multi-branch, idempotent mutations. Go.

---

## 1. Resource Model & URL Design

**Candidate:** RESTful nouns, not verbs. Resources I'd expose:

```
/members                          # member accounts
/members/{member_id}
/members/{member_id}/loans        # active loans (collection)
/members/{member_id}/holds        # placed holds
/members/{member_id}/fines        # outstanding fines

/catalog/items                    # search/browse catalog
/catalog/items/{item_id}
/catalog/items/{item_id}/copies   # physical copies per branch

/branches                         # library branches
/branches/{branch_id}/copies/{copy_id}/availability

/loans/{loan_id}                  # individual loan (for return/renew)
/holds/{hold_id}                  # individual hold (for cancel)
```

**Design rules:**
- **Loan is a first-class resource**, not nested only under member — return/renew operate on `/loans/{loan_id}` because the loan ID is what the receipt/QR code carries.
- **Copies vs items:** `item` = bibliographic record (ISBN, title); `copy` = physical book at a branch. Availability is per-copy.
- **No verbs in URLs:** not `/borrowBook` — `POST /members/{id}/loans` creates a loan.

---

## 2. Versioning

**Candidate:** Two layers — **URL major version** + **header minor negotiation**.

**Major version (breaking changes):**
```
https://api.library.example/v1/...
```
- `/v1/` → `/v2/` only on **breaking** changes: removed fields, changed semantics, renamed resources.
- Run **v1 and v2 in parallel** for minimum 18 months. Deprecation header: `Sunset: Sat, 01 Jan 2028 00:00:00 GMT`.

**Minor version (additive changes):**
```
Accept: application/vnd.library.v1+json
```
- Adding optional fields to responses is **non-breaking** — no version bump.
- New endpoints under `/v1/` are fine.

**Why URL for major, not header-only:**
- Header versioning (`Accept: application/vnd...`) is elegant but **harder to debug** (curl, logs, WAF rules). URL `/v1/` is visible in access logs and route configs.
- Mobile apps pin to `/v1/` at build time; server maintains both.

**What triggers v2 (examples I'd document in an ADR):**
- Changing `loan.status` enum values (breaking for clients parsing state machines).
- Moving from offset pagination to cursor-only (breaking for clients caching pages).
- Renaming `member_id` to `patron_id`.

**Interviewer:** Show me the core mutation endpoints with idempotency.

---

## 3. Core Endpoints & Idempotency

**Candidate:**

### Borrow a book
```
POST /v1/members/{member_id}/loans
Headers:
  Authorization: Bearer <jwt>
  Idempotency-Key: <client-uuid>     # REQUIRED
  Content-Type: application/json
Body:
  {
    "copy_id": "copy_abc123",
    "branch_id": "branch_downtown"
  }

Response 201 Created:
  {
    "loan_id": "loan_xyz",
    "member_id": "mem_456",
    "copy_id": "copy_abc123",
    "item": { "title": "...", "isbn": "..." },
    "due_date": "2026-07-09",
    "status": "active"
  }
  Location: /v1/loans/loan_xyz
```

### Return a book
```
POST /v1/loans/{loan_id}/return
Headers:
  Idempotency-Key: <client-uuid>
Body:
  { "branch_id": "branch_downtown", "condition": "good" }

Response 200 OK:
  {
    "loan_id": "loan_xyz",
    "status": "returned",
    "returned_at": "2026-06-09T14:30:00Z",
    "fine": null
  }
```

### Place a hold
```
POST /v1/members/{member_id}/holds
Headers:
  Idempotency-Key: <client-uuid>
Body:
  { "item_id": "item_789", "pickup_branch_id": "branch_downtown" }

Response 201 Created:
  {
    "hold_id": "hold_abc",
    "status": "queued",
    "queue_position": 3,
    "estimated_available_date": "2026-06-15"
  }
```

**Idempotency contract (same as payments, Class 09):**

1. **Client generates UUID before first attempt.** Mobile app mints on button tap.
2. **Server stores key → response** for 24 h in an `idempotency_keys` table.
3. **First request:** `INSERT` key (unique constraint) → process → store response → return.
4. **Retry (same key, same body):** `INSERT` conflicts → replay stored response verbatim. **Zero duplicate loans.**
5. **Same key, different body:** `422 Unprocessable Entity` — key is bound to one intent.
6. **`in_progress` state:** concurrent duplicate → `409 Conflict` with `Retry-After: 1`.

**Why idempotency on borrow but not on search:**
- `GET` is safe and idempotent by HTTP semantics.
- `POST /loans` creates state — retry without idempotency = two copies checked out to one member (if the first actually succeeded but response was lost).

**Interviewer:** Pagination. Catalog has 2M items. How do you page search results?

---

## 4. Pagination

**Candidate:** **Cursor-based pagination** for catalog search and list endpoints. Offset pagination breaks at scale.

```
GET /v1/catalog/items?q=tolkien&limit=20&cursor=eyJpZCI6MTIzfQ

Response 200:
  {
    "data": [ { "item_id": "...", "title": "...", ... }, ... ],
    "pagination": {
      "next_cursor": "eyJpZCI6MTQzfQ",
      "prev_cursor": null,
      "has_more": true,
      "limit": 20
    }
  }
```

**Why cursor, not offset:**

| | Offset (`?page=5000`) | Cursor (`?cursor=xyz`) |
|--|----------------------|------------------------|
| Deep page cost | `OFFSET 100000` scans 100K rows — **O(offset)** | Index seek from cursor — **O(limit)** |
| Consistency under inserts | Page 5 shifts when item inserted on page 1 — **duplicates/omissions** | Stable snapshot per cursor chain |
| Random access to page 5000 | Supported (slow) | Not supported — acceptable for infinite scroll |
| Implementation | Trivial | Cursor = base64(`sort_key + id`) |

**Cursor encoding:**
- Opaque base64 blob: `base64url({"s": "sort_value", "id": "item_123"})`.
- Server decodes, queries `WHERE (sort_col, id) > (cursor.s, cursor.id) ORDER BY sort_col, id LIMIT 21` (21 to detect `has_more`).
- **Never expose raw SQL offsets** in the cursor — clients can't tamper.

**When I'd allow offset:** admin dashboards with `< 100 pages` and no concurrent writes — `?page=2&limit=50` with a `total_count` field. Document as "admin only, not for public catalog."

**Sort stability:** always include `id` as tiebreaker in sort: `ORDER BY relevance DESC, item_id ASC`. Without tiebreaker, cursor drifts.

**Interviewer:** Error model. What does a failed borrow look like?

---

## 5. Error Model

**Candidate:** **RFC 7807 Problem Details** — one consistent envelope for all errors.

```json
HTTP 409 Conflict
Content-Type: application/problem+json

{
  "type": "https://api.library.example/problems/copy-unavailable",
  "title": "Copy is not available for loan",
  "status": 409,
  "detail": "Copy copy_abc123 is currently on loan to member mem_999 until 2026-06-20.",
  "instance": "/v1/members/mem_456/loans",
  "copy_id": "copy_abc123",
  "available_date": "2026-06-20"
}
```

**Error taxonomy:**

| HTTP Status | `type` suffix | When | Client action |
|-------------|---------------|------|---------------|
| 400 | `invalid-request` | Malformed JSON, missing field | Fix request |
| 401 | `unauthorized` | Missing/expired JWT | Re-authenticate |
| 403 | `forbidden` | Member suspended, fine balance too high | Show account status |
| 404 | `not-found` | Unknown `loan_id`, `item_id` | Remove from UI |
| 409 | `copy-unavailable` | Copy already on loan | Offer hold instead |
| 409 | `loan-limit-reached` | Member has 20 active loans (max) | Return books first |
| 422 | `idempotency-mismatch` | Same key, different body | Client bug, log it |
| 429 | `rate-limited` | Too many requests | `Retry-After` header |
| 503 | `service-unavailable` | Downstream outage | Retry with backoff |

**Rules I'd enforce across all endpoints:**
1. **Never return 200 with an error body** — status code matches semantics.
2. **`type` is a stable URI** — clients can switch on it programmatically (not English `title` text).
3. **Extension fields** (`copy_id`, `available_date`) are problem-specific — allowed by RFC 7807.
4. **Validation errors (400)** include an array: `"errors": [{"field": "copy_id", "message": "must not be blank"}]`.
5. **5xx never leak internals** — no stack traces. `detail` is user-safe; full trace in server logs correlated by `X-Request-Id`.

**Request correlation:**
```
X-Request-Id: 550e8400-e29b-41d4-a716-446655440000
```
Generated by client or gateway; echoed in every response and error. Support tickets reference one ID.

**Interviewer:** Pushback. REST is verbose — why not GraphQL for the mobile app?

---

## 6. Pushback Moments

### Pushback 1 — "GraphQL would let mobile fetch member + loans + holds in one round trip."

**Candidate:** Fair for the **mobile read path** — I'd consider a **GraphQL BFF layer** in front of the REST core. But the **authoritative API remains REST** because:

1. **Mutations with idempotency** are cleaner in REST — `POST /loans` with `Idempotency-Key` is industry-standard (Stripe, etc.). GraphQL mutations *can* do it, but tooling/ecosystem is weaker.
2. **Partner integrations** (inter-library systems) expect REST + OpenAPI — GraphQL is a poor contract for third parties.
3. **Caching:** HTTP cache (CDN, browser) works on `GET /catalog/items/{id}` with `ETag`. GraphQL POST queries defeat HTTP caching.
4. **Rate limiting** per endpoint is trivial in REST; per-field cost analysis in GraphQL is harder.

**Architecture:** REST core → GraphQL BFF for mobile reads → REST mutations pass through with idempotency headers intact. Best of both.

### Pushback 2 — "Cursor pagination — how does the client jump to page 5?"

**Candidate:** It doesn't — and for a 2M-item catalog, **nobody should**. Users search and scroll, not jump to page 5000. If admin needs random access, the admin API gets offset pagination on a filtered subset (< 10K results). Different API surface, different pagination strategy. I won't compromise the public catalog's O(1) page cost for an admin edge case.

### Pushback 3 — "201 Created vs 200 OK on idempotent retry — which?"

**Candidate:** **Replay the original status code.** If the first request returned `201 Created`, the retry returns `201` with the same body and `Location` header — not `200`. The client can't distinguish retry from first-success, which is exactly the point. Some teams use `200` on replay to signal "already processed" — I disagree; it breaks clients that branch on `201` to update local state.

---

## 7. Additional Endpoints & HATEOAS (brief)

**Candidate:** Responses include **hypermedia links** for discoverability:

```json
{
  "loan_id": "loan_xyz",
  "status": "active",
  "due_date": "2026-07-09",
  "_links": {
    "self":   { "href": "/v1/loans/loan_xyz" },
    "return": { "href": "/v1/loans/loan_xyz/return", "method": "POST" },
    "renew":  { "href": "/v1/loans/loan_xyz/renew",  "method": "POST" },
    "member": { "href": "/v1/members/mem_456" },
    "item":   { "href": "/v1/catalog/items/item_789" }
  }
}
```

Mobile app can render action buttons from `_links` without hardcoding URL shapes — **survives version migrations** when paths change in v2.

**Conditional GET for catalog (caching):**
```
GET /v1/catalog/items/item_789
If-None-Match: "etag_abc"

→ 304 Not Modified (empty body, saves bandwidth)
```

---

## 8. Wrap-Up

**Interviewer:** 60-second recap.

**Candidate:** Library API is **resource-oriented REST** with `/v1/` major versioning, 18-month deprecation, and `Sunset` headers. **Mutations** (borrow, return, hold) require **`Idempotency-Key`** — atomic insert, replay on retry, 422 on body mismatch — because mobile networks lose responses. **Pagination** is **cursor-based** on catalog (2M items — offset is O(n) and inconsistent under writes); opaque base64 cursors with stable sort tiebreaker. **Errors** follow **RFC 7807** with stable `type` URIs, extension fields for context, `X-Request-Id` correlation, and no stack traces on 5xx. GraphQL BFF for mobile reads if needed; REST core for partners and mutations. HATEOAS `_links` and `ETag`/`304` on catalog for cache efficiency.

**Interviewer:** Strong hire. Clean API.

---

### Why this reads as STRONG HIRE
- **Versioning strategy** with concrete v1→v2 triggers and parallel-run duration.
- **Idempotency** with full retry semantics (201 replay, 422 mismatch, 409 in-progress).
- **Cursor vs offset** with complexity analysis and admin exception.
- **RFC 7807** error taxonomy with client actions — not generic "400 Bad Request."
- GraphQL pushback handled with **BFF pattern**, not religious REST/GraphQL debate.

---

## Machine-Coding Mock — LRU Cache API + 45-Min Implementation

> **Format:** 45-minute live coding (CoderPad / shared editor). **Interviewer** assigns the problem. **Candidate** designs the API first, then implements a vertical slice.

**Interviewer:** Build an in-memory LRU cache: `get(key)`, `put(key, value)`, fixed capacity, O(1) operations, thread-safe enough to explain. You have 45 minutes — API design first, then code.

**Candidate:** I'll spend 5 minutes on the contract and data structures, 25 minutes on a working single-threaded core, 10 minutes on concurrency story, 5 minutes on tests and extensions.

### 1. API Contract (minutes 0–5)

```java
interface LruCache<K, V> {
    /** @return value if present; on hit, mark key as recently used. Optional.empty() on miss. */
    Optional<V> get(K key);

    /** Insert or update. Evict least-recently-used entry when size > capacity. */
    void put(K key, V value);

    int size();
    int capacity();
}
```

**Clarifiers I'd ask:**
- Capacity fixed at construction? **Yes.**
- `get` on miss — return empty, don't auto-load? **Yes** (cache-aside is caller's job).
- Null keys/values? **Reject** — `NullPointerException` or `IllegalArgumentException`.
- Thread-safe required? **Explain approach; synchronized methods acceptable for interview.**

### 2. Data Structures (minutes 5–8)

**Candidate:** Classic **HashMap + doubly-linked list** — O(1) lookup via map, O(1) reorder/evict via DLL with sentinel head/tail.

```
map: HashMap<K, Node<K,V>>     // key → list node
head <-> [nodes] <-> tail     // head = MRU, tail = LRU
```

**Why doubly-linked:** unlinking an arbitrary node on `get`/`put` requires the predecessor pointer — singly-linked is O(n).

### 3. Core Implementation Sketch (minutes 8–30)

```java
class LruCacheImpl<K, V> implements LruCache<K, V> {
    private final int capacity;
    private final Map<K, Node<K, V>> map = new HashMap<>();
    private final Node<K, V> head = new Node<>(null, null);  // sentinel
    private final Node<K, V> tail = new Node<>(null, null);
    private int size;

    LruCacheImpl(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be > 0");
        this.capacity = capacity;
        head.next = tail; tail.prev = head;
    }

    public synchronized Optional<V> get(K key) {
        Node<K, V> node = map.get(key);
        if (node == null) return Optional.empty();
        moveToHead(node);
        return Optional.of(node.value);
    }

    public synchronized void put(K key, V value) {
        Objects.requireNonNull(key); Objects.requireNonNull(value);
        Node<K, V> existing = map.get(key);
        if (existing != null) {
            existing.value = value;
            moveToHead(existing);
            return;
        }
        Node<K, V> node = new Node<>(key, value);
        map.put(key, node);
        addAfterHead(node);
        size++;
        if (size > capacity) evictTail();
    }

    private void moveToHead(Node<K, V> node) {
        unlink(node);
        addAfterHead(node);
    }

    private void evictTail() {
        Node<K, V> lru = tail.prev;
        unlink(lru);
        map.remove(lru.key);
        size--;
    }

    // unlink / addAfterHead: standard DLL pointer surgery O(1)
}
```

**Interviewer:** Thread-safe?

**Candidate:** `synchronized` on `get`/`put` — correct, one lock. For higher throughput I'd use **striped locks or per-stripe LRU lists** (Class 14) — never mutate a shared DLL under per-stripe locks without a global `lruLock`.

### 4. Tests I'd Write Live (minutes 30–38)

```java
// capacity=2: put(1,a) put(2,b) get(1) put(3,c) → key 2 evicted
// update in place: put(1,a) put(1,A) → size still 1, get(1)=A
// capacity 0 → IllegalArgumentException
```

### 5. Extensions & Trade-offs (minutes 38–45)

| Extension | Approach |
|-----------|----------|
| TTL per entry | `Node.expiresAt`; lazy purge on access + periodic sweep |
| `remove(key)` | Unlink + `map.remove` under same lock |
| Metrics | `LongAdder` hits/misses/evictions |
| Distributed | Redis + Lua for cross-node; local lease for throughput (Class 17) |

**Interviewer:** 30-second recap.

**Candidate:** Defined a minimal `get`/`put` API with explicit miss semantics. **HashMap + DLL** for O(1); sentinel nodes avoid edge cases. **Synchronized** for correctness in 45 min; named per-stripe LRU as the scale-up path. Tests cover eviction order and in-place update. Production: Caffeine.

### Why this reads as STRONG HIRE (machine-coding)
- API contract **before** code — null policy, miss semantics, capacity invariant stated.
- Correct O(1) structure with **why doubly-linked**.
- Runnable vertical slice in one class; tests named before time runs out.
- Concurrency and distributed extensions tied to other modules, not hand-waved.

---

## Interview Calibration Addendum

### Scoring Rubric

Must say to pass:
- Start with scope, users, core requirements, and explicit non-goals.
- Quantify the load or object count before committing to architecture.
- Define the core API or operation contract.
- Name the data model, ownership boundary, and consistency expectation.
- Identify the first bottleneck and the first correctness risk.
- Discuss failure modes, observability, and a rollback or mitigation path.

Strong-hire signals:
- Makes a clear trade-off and defends it under pushback.
- Separates load-bearing invariants from nice-to-have optimizations.
- Uses concrete numbers, even if approximate, and sanity-checks them.
- Names operational controls: SLOs, dashboards, alerts, backpressure, replay, audit, or reconciliation as relevant.
- Explains what would change for a smaller, larger, or stricter version of the problem.

Possible over-engineering:
- Introducing consensus, microservices, queues, or patterns without tying them to a specific failure mode or change axis.
- Optimizing before defining product semantics.
- Solving rare edge cases while skipping the main data model or API.
- Treating every component as equally critical instead of prioritizing the invariant.

Common interviewer objections:
- "Why not use a simpler database/cache/queue?"
- "What breaks during a regional failure or dependency outage?"
- "How do you know this meets the SLO?"
- "What if this estimate is 10x off?"
- "What would you cut if you only had 30 minutes?"

### Time-Boxed Versions

30-minute version:
- Scope and assumptions.
- One clean architecture diagram.
- One API/data-model pass.
- One deep dive into the highest-risk component.
- One failure mode and mitigation.

45-minute version:
- Add estimation, bottleneck analysis, trade-off table, and two interviewer pushbacks.
- Include operability: metrics, alerts, backpressure, retry/replay, and rollback.

60-minute version:
- Add migration or rollout plan, cost/security/privacy considerations, and a second deep dive.
- Include explicit alternatives rejected and reversal criteria.

### What To Cut If Time Is Short

- Secondary features that do not affect the core invariant.
- Full implementation details of every component.
- Long lists of technologies without trade-off reasoning.
- Deep internals unless the interviewer probes.

### What To Deepen For Staff / Principal

- The invariant that must never be violated.
- Migration from an existing system.
- Cost and operational ownership.
- Security, privacy, and abuse controls.
- Failure recovery and reconciliation.
- How the design changes when product requirements shift.

### Recovery Drill

If your first answer is too shallow, repair it explicitly:

```text
+ "Let me tighten that. The real invariant is [X]. The simplest design that preserves it is [Y]. The trade-off I accept is [Z], and I would measure it with [metric]."
```
