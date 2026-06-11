# Gold-Standard LLD Mock Interview — Design a Calendar / Meeting Scheduler

**Target level:** FAANG Principal / Staff (L6/L7) — Outcome: **STRONG HIRE**

**Problem:** Design a Calendar / Meeting Scheduler supporting recurring events, conflict detection, free-slot finding across N attendees, and room booking with no double-booking. Time-zone and DST correctness required.

---

**Interviewer:** Let's do a low-level design. Design a calendar / meeting-scheduler system. Think Google Calendar or Outlook. I care about the object model and the core algorithms, not the REST surface. Where do you want to start?

**Candidate:** Great problem — it's deceptively rich. Before I draw anything I want to scope it, because "calendar" can mean a dozen things. Let me state what I think the core is, list clarifying questions, lock assumptions, then design the entity model, then go deep on the four hard algorithms: interval-overlap conflict detection, common-free-slot across N calendars, RRULE recurrence expansion with per-instance overrides, and atomic room booking under concurrency. I'll treat time-zone/DST correctness as a cross-cutting concern, not an afterthought, because it's where most of these designs quietly break.

Let me start with clarifying questions.

**Interviewer:** Go ahead.

**Candidate:** Five buckets:

1. **Scope of "conflict."** Is a conflict a hard block (you literally cannot be in two places) or advisory (we warn but allow)? In real calendars overlapping personal events are allowed; only *rooms* and *resources* are exclusive. I'll assume: attendee overlaps are advisory (we surface them), room/resource bookings are hard-exclusive.

2. **Recurrence.** Do we need full RFC-5545 RRULE (FREQ/INTERVAL/BYDAY/COUNT/UNTIL) or just "every weekday"? I'll assume RFC-5545 subset: FREQ in {DAILY, WEEKLY, MONTHLY}, INTERVAL, BYDAY, COUNT/UNTIL — plus the killer requirement: **single-instance edits and cancellations** ("move just next Tuesday's standup").

3. **Scale & read/write mix.** I'll assume read-heavy: rendering a week view is the hot path, and we may expand recurrences for millions of users. So I will *not* materialize every instance into rows; I'll store the rule and expand on read within a bounded window.

4. **Time zones.** Are events floating, fixed-UTC, or tied to a named zone? This matters enormously for recurrence. I'll assume events carry an IANA zone ID (e.g. `America/New_York`) and recurrence recurs in *local wall-clock time* — that's what users expect ("9am standup stays 9am even across DST").

5. **Concurrency model.** Single datastore with transactions, or distributed? I'll design the booking transition to be correct under a relational DB with row locking *and* describe the optimistic/conditional-write variant so it ports to a NoSQL store.

**Interviewer:** Good. Assume RFC-5545 subset with single-instance overrides, named-zone recurrence, advisory attendee conflicts, hard-exclusive rooms, read-heavy. Relational store is fine. Show me the model.

**Candidate:** Let me name entities and their responsibilities first, then the diagram.

- **User** — identity + home time zone. Owns calendars, is invited to events as an attendee.
- **Calendar** — a named container of events owned by a user (e.g. "Work", "Personal"). The unit of sharing/permission.
- **Event** — the *definition*. Either a one-off or a recurring "series master." Holds title, organizer, attendee list, the start/end as a *local* `LocalDateTime` + zone, and an optional `RecurrenceRule`.
- **RecurrenceRule (RRULE)** — frequency, interval, by-day, count/until. Pure value object; knows how to enumerate occurrence *start times* within a window.
- **EventInstance** — a single concrete occurrence of a series at a specific UTC instant. Mostly virtual (computed), but can be *materialized* when it is overridden or cancelled. This is the trick that makes "move one instance" work.
- **EventOverride / Exception** — attached to a master, keyed by the *original* occurrence start; says "this occurrence is cancelled" or "this occurrence is replaced by these modified fields."
- **Room (Resource)** — an exclusive bookable resource with a capacity. Has a `version` for optimistic concurrency.
- **Booking** — an exclusive reservation of a Room for an interval, linked to an event instance. The thing that must never double-book.
- **Attendee** — association of User↔Event with an RSVP status.

I deliberately separate **Event (definition)** from **EventInstance (materialized occurrence)** and from **Booking (resource reservation)**. Conflating them is the classic mistake — you end up unable to move a single standup without forking the whole series, or unable to lock a room without locking the event.

Here's the class diagram:

```
                         +------------------+
                         |       User       |
                         |------------------|
                         | id               |
                         | homeZone: ZoneId |
                         +--------+---------+
                                  | owns 1..*
                                  v
                         +------------------+
                         |     Calendar     |
                         |------------------|
                         | id, ownerId      |
                         | name             |
                         +--------+---------+
                                  | contains 0..*
                                  v
   +-------------------+   +------------------+   0..*  +------------------+
   |  RecurrenceRule   |<>-|      Event       |------->|     Attendee     |
   |-------------------|1  |------------------|        |------------------|
   | freq: Freq        | 0 | id, calendarId   |        | userId           |
   | interval: int     | . | title            |        | rsvp: Rsvp       |
   | byDay: Set<DOW>   | 1 | organizerId      |        +------------------+
   | count, until      |   | startLocal: LDT  |
   | + expand(window)  |   | endLocal: LDT    |
   +-------------------+   | zone: ZoneId     |
                           | rrule?: RecRule  |
                           +----+--------+----+
                                |        | 0..*
              0..* overrides    |        v
              (keyed by         |   +---------------------+
               originalStart)   |   |  EventInstance      |  (virtual or materialized)
                                v   |---------------------|
                        +---------------+ | seriesId          |
                        | EventOverride | | startUtc, endUtc  |
                        |---------------| | status: CONFIRMED |
                        | originalStart | |        /CANCELLED |
                        | status        | | overrideId?       |
                        | newStartLocal?| +----------+--------+
                        | newEndLocal?  |            | books 0..1
                        | newTitle?     |            v
                        +---------------+   +------------------+      +-----------+
                                            |     Booking      |----->|   Room    |
                                            |------------------|  *  1|-----------|
                                            | id, roomId       |      | id        |
                                            | startUtc,endUtc  |      | capacity  |
                                            | instanceRef      |      | version   |
                                            | status           |      +-----------+
                                            +------------------+
```

The key relationships: an `Event` *aggregates* a `RecurrenceRule` (composition — the rule lives and dies with the event) and *has many* `EventOverride`s keyed by original occurrence start. `EventInstance`s are produced by expanding the rule against overrides. A `Booking` references a `Room` and an instance, and is the unit of exclusivity.

**Interviewer:** Let's get concrete. First deep dive: conflict detection. Two events on my calendar — how do you decide they overlap?

**Candidate:** Conflict detection reduces to **interval overlap on a common axis**, and the only correct common axis is **UTC instants**, never local wall-clock. Two events that look like 9–10 and 10–11 in local time can actually overlap if one crosses a DST boundary or they're in different zones, so I normalize to `Instant` first.

The overlap predicate is the standard half-open-interval test. I use half-open `[start, end)` so that an event ending exactly when another starts is *not* a conflict — back-to-back meetings are legal.

```java
/** An interval on the absolute (UTC) time axis. Half-open: [start, end). */
public record TimeInterval(Instant start, Instant end) {
    public TimeInterval {
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("start must be < end: " + start + ".." + end);
        }
    }

    /** Two intervals overlap iff each starts strictly before the other ends. */
    public boolean overlaps(TimeInterval other) {
        return this.start.isBefore(other.end) && other.start.isBefore(this.end);
    }

    public Duration duration() {
        return Duration.between(start, end);
    }
}
```

The `start.isBefore(other.end) && other.start.isBefore(this.end)` form is the one to memorize — it's symmetric and handles every case (containment, partial overlap, touching) correctly with two comparisons.

Now, detecting conflicts *for a calendar over a window* is not naive O(n²). I expand all events (including recurrences) into instances within the query window, sort by start, and sweep:

```java
/** Returns clusters of mutually-overlapping instances via a sweep line. O(n log n). */
public List<List<EventInstance>> findConflictClusters(List<EventInstance> instances) {
    List<EventInstance> sorted = instances.stream()
        .sorted(Comparator.comparing(i -> i.interval().start()))
        .toList();

    List<List<EventInstance>> clusters = new ArrayList<>();
    List<EventInstance> current = new ArrayList<>();
    Instant clusterEnd = null;

    for (EventInstance e : sorted) {
        Instant s = e.interval().start();
        if (clusterEnd == null || s.isBefore(clusterEnd)) {
            // overlaps the running cluster window
            current.add(e);
            clusterEnd = (clusterEnd == null) ? e.interval().end()
                                              : maxInstant(clusterEnd, e.interval().end());
        } else {
            if (current.size() > 1) clusters.add(current);
            current = new ArrayList<>(List.of(e));
            clusterEnd = e.interval().end();
        }
    }
    if (current.size() > 1) clusters.add(current);
    return clusters;
}

private static Instant maxInstant(Instant a, Instant b) {
    return a.isAfter(b) ? a : b;
}
```

This is the classic merge-intervals sweep. Sorting dominates at O(n log n); the sweep is O(n). For a week view with a few hundred instances that's instant. If I needed point queries ("is this slot free?") at high QPS I'd back it with an interval tree or, in the DB, a range index — but the sweep is the right primitive for "show me all conflicts."

**Interviewer:** Now the one everyone asks: find a 30-minute slot where all 5 people are free between 9am and 5pm tomorrow. Walk me through it.

**Candidate:** This is the **free/busy intersection** problem. The clean way is to flip it: instead of intersecting *free* intervals, I **union all busy intervals** across the N calendars, then walk the *gaps* inside the search window and return gaps ≥ the requested duration. Unioning is easier and more robust than pairwise free-interval intersection.

Algorithm:
1. Gather every busy `TimeInterval` from all N attendees within the search window (expanding recurrences). Working zone is irrelevant here — everything is UTC `Instant`.
2. Sort the busy intervals by start.
3. Merge overlapping/adjacent busy intervals into a minimal disjoint set.
4. Sweep across the search window; the gaps between merged-busy blocks are the common-free windows.
5. Emit slots of the requested length (respecting working hours, which I pre-intersect into the search window per attendee's local zone).

```java
public final class FreeSlotFinder {

    /**
     * Find candidate start times where ALL calendars are free for `slot`
     * within [windowStart, windowEnd).
     *
     * @param busyByCalendar busy intervals per attendee (already expanded & in UTC)
     */
    public List<TimeInterval> findCommonFreeSlots(
            List<List<TimeInterval>> busyByCalendar,
            TimeInterval window,
            Duration slot) {

        // 1. flatten all busy intervals, clipped to the window
        List<TimeInterval> busy = new ArrayList<>();
        for (List<TimeInterval> cal : busyByCalendar) {
            for (TimeInterval b : cal) {
                Instant s = max(b.start(), window.start());
                Instant e = min(b.end(),   window.end());
                if (s.isBefore(e)) busy.add(new TimeInterval(s, e));
            }
        }

        // 2. sort by start
        busy.sort(Comparator.comparing(TimeInterval::start));

        // 3. merge overlapping busy intervals -> minimal disjoint cover
        List<TimeInterval> merged = new ArrayList<>();
        for (TimeInterval b : busy) {
            if (merged.isEmpty()) { merged.add(b); continue; }
            TimeInterval last = merged.get(merged.size() - 1);
            if (!b.start().isAfter(last.end())) {           // overlap or touch -> extend
                merged.set(merged.size() - 1,
                    new TimeInterval(last.start(), max(last.end(), b.end())));
            } else {
                merged.add(b);
            }
        }

        // 4. walk the gaps between busy blocks
        List<TimeInterval> freeSlots = new ArrayList<>();
        Instant cursor = window.start();
        for (TimeInterval b : merged) {
            if (cursor.isBefore(b.start())) {
                addIfLongEnough(freeSlots, cursor, b.start(), slot);
            }
            cursor = max(cursor, b.end());
        }
        // tail gap after the last busy block
        if (cursor.isBefore(window.end())) {
            addIfLongEnough(freeSlots, cursor, window.end(), slot);
        }
        return freeSlots;
    }

    /** Emit the earliest slot in [gapStart, gapEnd) that fits `slot` (greedy). */
    private void addIfLongEnough(List<TimeInterval> out, Instant gapStart,
                                 Instant gapEnd, Duration slot) {
        if (!Duration.between(gapStart, gapEnd).minus(slot).isNegative()) {
            out.add(new TimeInterval(gapStart, gapStart.plus(slot)));
        }
    }

    private static Instant max(Instant a, Instant b) { return a.isAfter(b) ? a : b; }
    private static Instant min(Instant a, Instant b) { return a.isBefore(b) ? a : b; }
}
```

Complexity: O(M log M) where M is the total number of busy intervals across all attendees — sorting dominates. With K attendees and roughly b busy blocks each, M = K·b. That's the optimal bound; you have to look at every busy interval at least once.

Two design points I'd defend. First, I return the *earliest fitting slot per gap* rather than enumerating every minute, because callers almost always want "the soonest option" or a short ranked list, not a brute-force grid. If they want all start times at 15-minute granularity I'd add a stride parameter. Second, **working hours** are applied by treating each attendee's out-of-hours time as *busy* — that way "9–5 in the attendee's own zone" composes naturally into the same union, and I never special-case it in the sweep.

**Interviewer:** Suppose one attendee is in New York and another in Tokyo. Does this still work?

**Candidate:** Yes, and that's exactly why I insist everything in the algorithm is `Instant`. The intersection happens on the absolute axis, so zones are irrelevant *inside* the finder. Zones only matter at the boundaries: (a) computing each person's working-hours-as-busy in *their* local zone, and (b) rendering the resulting slot back into each viewer's local zone for display. The slot `2026-06-10T13:00Z` is simultaneously 9am in New York and 10pm in Tokyo — the math doesn't care; the UI does the projection. If I'd done the intersection in wall-clock time I'd have produced garbage the moment two zones disagreed.

**Interviewer:** Now recurrence. I have a weekly standup every Tuesday 9am. I move *just next Tuesday* to 10am, and I cancel the one after that. How is this stored, and how do you render the week?

**Candidate:** This is the heart of the design and where naive implementations fall over. The rule: **store the series master + rule once; never materialize the whole series; represent edits to single instances as overrides keyed by the *original* occurrence start.**

Storage:
- The `Event` master holds `startLocal = Tue 09:00`, `zone = America/New_York`, and an `rrule = FREQ=WEEKLY;BYDAY=TU`.
- Moving next Tuesday → an `EventOverride{ originalStart = <that Tuesday 09:00 local>, status = MODIFIED, newStartLocal = 10:00 }`.
- Cancelling the following Tuesday → an `EventOverride{ originalStart = <next Tuesday 09:00 local>, status = CANCELLED }`.

Critically, the override is keyed by the occurrence's **original** start, not its new start. That's how, on expansion, I know which generated occurrence to replace or suppress even after I've moved it.

Rendering a week = **expand the rule within the window, then apply overrides**:

```java
public final class RecurrenceExpander {

    /**
     * Expand a recurring event into concrete instances overlapping [from, to),
     * applying cancellations and single-instance modifications.
     *
     * Recurrence recurs in the event's LOCAL wall-clock time, then each
     * occurrence is converted to a UTC interval — this is what makes
     * "9am stays 9am across DST" correct.
     */
    public List<EventInstance> expand(Event ev, Instant from, Instant to) {
        if (ev.rrule() == null) {                       // one-off
            return List.of(toInstance(ev, ev.startLocal(), ev.endLocal()));
        }

        ZoneId zone = ev.zone();
        Duration dur = Duration.between(ev.startLocal(), ev.endLocal());
        Map<LocalDateTime, EventOverride> overrides = ev.overridesByOriginalStart();

        List<EventInstance> out = new ArrayList<>();
        // Generate occurrence START times in LOCAL time from the rule.
        for (LocalDateTime occStartLocal : ev.rrule().occurrences(ev.startLocal(), from, to, zone)) {

            EventOverride ovr = overrides.get(occStartLocal);
            if (ovr != null && ovr.status() == Status.CANCELLED) {
                continue;                                // suppress this occurrence
            }

            LocalDateTime startLocal = (ovr != null && ovr.newStartLocal() != null)
                    ? ovr.newStartLocal() : occStartLocal;
            LocalDateTime endLocal   = (ovr != null && ovr.newEndLocal() != null)
                    ? ovr.newEndLocal()   : startLocal.plus(dur);

            // Convert local -> UTC THROUGH the zone (handles DST, see below).
            Instant startUtc = resolveToInstant(startLocal, zone);
            Instant endUtc   = resolveToInstant(endLocal,   zone);

            // The moved instance might now fall outside the window; clip-check.
            if (startUtc.isBefore(to) && endUtc.isAfter(from)) {
                out.add(new EventInstance(ev.id(), occStartLocal,
                        new TimeInterval(startUtc, endUtc),
                        ovr != null ? ovr.id() : null,
                        EventInstance.Status.CONFIRMED));
            }
        }
        return out;
    }

    /**
     * Convert a local wall-clock time to an Instant, resolving DST anomalies:
     *  - "spring forward" gap (e.g. 02:30 that never existed): shift forward
     *    by the gap (java.time's default), so the meeting lands at the post-jump time.
     *  - "fall back" overlap (e.g. 01:30 occurs twice): pick the EARLIER offset
     *    deterministically so the choice is stable and documented.
     */
    private Instant resolveToInstant(LocalDateTime local, ZoneId zone) {
        ZoneRules rules = zone.getRules();
        var overlaps = rules.getValidOffsets(local);
        if (overlaps.size() == 1) {
            return local.atZone(zone).toInstant();                  // normal case
        } else if (overlaps.isEmpty()) {
            // gap: local time doesn't exist; ZonedDateTime shifts it forward by the gap
            return local.atZone(zone).toInstant();
        } else {
            // overlap: two valid offsets; choose the earlier (pre-transition) one
            return local.atZone(zone).withEarlierOffsetAtOverlap().toInstant();
        }
    }

    private EventInstance toInstance(Event ev, LocalDateTime s, LocalDateTime e) {
        return new EventInstance(ev.id(), s,
            new TimeInterval(resolveToInstant(s, ev.zone()), resolveToInstant(e, ev.zone())),
            null, EventInstance.Status.CONFIRMED);
    }
}
```

And the rule enumeration itself — generating local start times for an RRULE subset:

```java
public record RecurrenceRule(Freq freq, int interval,
                             Set<DayOfWeek> byDay,
                             Integer count, LocalDate until) {

    public enum Freq { DAILY, WEEKLY, MONTHLY }

    /**
     * Enumerate occurrence start times (LOCAL) of this rule that fall in
     * [from, to), bounded by COUNT/UNTIL. We iterate from the series anchor
     * so COUNT is honored even when the window starts mid-series.
     */
    public List<LocalDateTime> occurrences(LocalDateTime anchor,
                                           Instant from, Instant to, ZoneId zone) {
        List<LocalDateTime> result = new ArrayList<>();
        LocalTime tod = anchor.toLocalTime();
        LocalDate cursor = anchor.toLocalDate();
        int emitted = 0;

        // Hard cap to avoid unbounded loops on misconfigured rules.
        for (int guard = 0; guard < 100_000; guard++) {
            if (count != null && emitted >= count) break;
            if (until != null && cursor.isAfter(until)) break;

            for (LocalDateTime occ : occurrencesOnDate(cursor, tod)) {
                if (count != null && emitted >= count) break;
                emitted++;
                Instant occUtc = occ.atZone(zone).toInstant();
                if (!occUtc.isBefore(to)) return result;     // past window end -> done
                if (!occUtc.isBefore(from)) result.add(occ);  // within window -> keep
            }
            cursor = advance(cursor);
        }
        return result;
    }

    private List<LocalDateTime> occurrencesOnDate(LocalDate date, LocalTime tod) {
        boolean match = switch (freq) {
            case DAILY   -> true;
            case WEEKLY  -> byDay == null || byDay.isEmpty() || byDay.contains(date.getDayOfWeek());
            case MONTHLY -> true; // simplified; real impl handles BYMONTHDAY/BYSETPOS
        };
        return match ? List.of(date.atTime(tod)) : List.of();
    }

    private LocalDate advance(LocalDate cursor) {
        return switch (freq) {
            case DAILY   -> cursor.plusDays(interval);
            case WEEKLY  -> cursor.plusDays(1);          // step daily, filter by BYDAY
            case MONTHLY -> cursor.plusMonths(interval);
        };
    }
}
```

So for the scenario: rendering that week, the expander generates Tue 9am occurrences, looks up overrides by original start, replaces next Tuesday's with the 10am version, drops the following Tuesday entirely, and emits the rest unchanged. The series master is never mutated — which means "edit all future occurrences" can be implemented as *splitting the series* (set `UNTIL` on the old master, create a new master from the split point), and the single-instance edits I already made stay attached to whichever master owns their date.

**Interviewer:** Push back — why not just materialize every occurrence as its own row? It's simpler to query, and "move one instance" is just updating one row.

**Candidate:** It's tempting and it's wrong at scale, for three reasons.

First, **unboundedness**. "Every weekday forever" has no end. You either invent an arbitrary horizon and silently drop occurrences past it, or you generate infinite rows. Storing the rule is O(1); materializing is unbounded.

Second, **write amplification on series edits**. "Change the standup to 9:30 going forward" touches one row in my model (edit the master, or split). In the materialized model it's a bulk update across thousands of rows — and now you have a consistency window where some occurrences moved and some didn't.

Third, **storage and cache cost**. Read-heavy systems cache the master + rule cheaply. Millions of users × multi-year daily series is billions of rows you'd be paying to store, index, and invalidate, when 99% are never viewed.

That said, I'm not a purist — I *do* materialize selectively: an instance becomes a real row precisely when it's overridden, cancelled, or has a room booking attached, because those *are* per-instance facts. So it's a hybrid: rules for the common case, materialized rows for the exceptions. That gives me cheap storage *and* O(1) single-instance edits. The materialized-everything approach only wins if series are short and bounded, which isn't the general case.

**Interviewer:** Fair. Now the concurrency one. There's one room left. Two people hit "book" at the same instant for overlapping times. Neither should silently lose; we must not double-book. Show me the transition.

**Candidate:** This is a **mutual-exclusion-over-an-interval** problem, and the cardinal rule is: **the no-overlap invariant must be enforced atomically at the point of commit, not checked-then-written in app code.** A check-then-act ("query for conflicts, then insert") is a textbook race — both transactions read "free," both insert, both win, room double-booked.

There are two correct implementations depending on the store. Let me give both.

**Approach A — relational, pessimistic, authoritative.** Serialize bookings *per room* by acquiring a row lock on the room, then validate-and-insert in the same transaction:

```java
public final class RoomBookingService {

    private final BookingRepository bookings;
    private final RoomRepository rooms;
    private final TransactionTemplate tx;   // wraps a SERIALIZABLE-capable connection

    public Booking book(long roomId, TimeInterval interval, String instanceRef) {
        return tx.execute(status -> {
            // 1. Acquire an exclusive lock on the ROOM row: SELECT ... FOR UPDATE.
            //    This serializes all concurrent bookers for THIS room only.
            Room room = rooms.findByIdForUpdate(roomId)
                    .orElseThrow(() -> new NoSuchRoomException(roomId));

            // 2. Under the lock, check for any overlapping confirmed booking.
            //    Half-open overlap predicate, pushed into SQL for efficiency.
            boolean conflict = bookings.existsOverlap(
                    roomId, interval.start(), interval.end());   // start < :end AND end > :start
            if (conflict) {
                throw new RoomUnavailableException(roomId, interval);
            }

            // 3. Insert the booking. Still under the lock -> atomic w.r.t. step 2.
            Booking b = new Booking(roomId, interval, instanceRef, BookingStatus.CONFIRMED);
            bookings.insert(b);
            return b;
        });
        // lock released on commit; the loser's tx sees the winner's row in step 2.
    }
}
```

The `existsOverlap` query is the SQL form of my half-open predicate:

```sql
SELECT 1 FROM booking
 WHERE room_id = :roomId
   AND status = 'CONFIRMED'
   AND start_utc < :end          -- existing starts before my end
   AND end_utc   > :start        -- and ends after my start
 LIMIT 1;
```

Because both transactions contend on the same `room` row in step 1, they're serialized: the winner commits its booking; the loser, now holding the lock, re-runs step 2, *sees* the winner's row, and fails cleanly with `RoomUnavailableException`. No double-book, no silent loss — the loser gets a real error to act on (suggest another room).

**Approach B — optimistic / NoSQL-friendly, conditional write.** If I don't have row locks (e.g. a key-value or document store), I make the booking insert *conditional* on the room's version and on no-overlap, using compare-and-set:

```java
public Booking bookOptimistic(long roomId, TimeInterval interval, String instanceRef) {
    for (int attempt = 0; attempt < MAX_RETRIES; attempt++) {
        Room room = rooms.findById(roomId).orElseThrow();
        long seenVersion = room.version();

        if (bookings.existsOverlap(roomId, interval.start(), interval.end())) {
            throw new RoomUnavailableException(roomId, interval);
        }

        // Atomic CAS: insert booking AND bump room.version, but ONLY if the
        // room version is still `seenVersion`. If another booker committed in
        // between, the version moved and this write is rejected -> retry.
        boolean applied = bookings.insertIfRoomVersionMatches(
                new Booking(roomId, interval, instanceRef, BookingStatus.CONFIRMED),
                roomId, seenVersion);

        if (applied) return /* the booking */ rooms.findById(roomId).map(r -> /*...*/);
        // else: lost the race, version changed -> loop and re-validate
    }
    throw new ConcurrencyRetryExhaustedException(roomId);
}
```

The conditional `insertIfRoomVersionMatches` is the atomic primitive — it's a single CAS at the storage layer (a conditional `UpdateItem` in DynamoDB, a `WHERE version = ?` update in SQL, a Lua script in Redis). Either it applies as a unit or it doesn't apply at all. The retry loop handles the loser re-checking against the now-updated state.

I'd default to **Approach A** when a relational store is available — it's simpler to reason about and gives the loser a definitive answer in one round trip. I reach for **B** under high contention or a NoSQL store, accepting retries. Both share the same invariant: *the overlap check and the write are one atomic step.* The thing I will never ship is check-in-app-then-insert.

One more safety net regardless of approach: a **database-level exclusion constraint** as the last line of defense. In Postgres:

```sql
ALTER TABLE booking ADD CONSTRAINT no_double_book
  EXCLUDE USING gist (
    room_id WITH =,
    tsrange(start_utc, end_utc) WITH &&     -- '&&' = ranges overlap
  ) WHERE (status = 'CONFIRMED');
```

This makes the DB itself reject any overlapping confirmed booking for the same room — so even if application logic has a bug, the invariant holds. I treat the exclusion constraint as the source of truth and the app-level check as the fast, friendly path.

**Interviewer:** Push back — your `FOR UPDATE` locks the whole room row. Isn't that a scalability bottleneck? Popular rooms get hammered.

**Candidate:** It's a per-room serialization point, and that's the *correct* granularity — bookings for the same room genuinely conflict, so they *must* serialize; you can't make a hot room infinitely concurrent without breaking the invariant. The lock is held only for the few milliseconds of one validate-and-insert, and it's scoped to a single room row, so bookings for *different* rooms run fully in parallel. Contention is bounded by per-room booking rate, which even for a popular conference room is tiny in absolute terms.

If a single room truly became a hotspot — say a shared resource booked thousands of times a second, which is unusual for calendars — I'd move to the optimistic CAS path (Approach B) so readers never block, accepting retry cost under contention, and rely on the exclusion constraint for correctness. And if even that contended, the real fix is product-level: partition the resource (treat "10 identical phone booths" as a pool and assign *any* free one, which turns the hot single-row contention into a pick-from-pool that scales horizontally). So my answer is: the lock is correct and cheap at realistic calendar scale; I have a documented escalation path; and I won't trade away the no-double-book invariant for throughput.

**Interviewer:** Let's stress the time-zone story. The standup is 9am New York, recurring weekly. The US springs forward on the second Sunday of March — 2am jumps to 3am. What happens to the meetings around that boundary, and is your code correct?

**Candidate:** Two distinct cases, and my model handles both because I recur in **local wall-clock** and convert through the zone per occurrence.

**Case 1 — the meeting time itself is unaffected (9am, well clear of the 2am transition).** The standup stays "9am local" every week — that's the whole point of recurring in local time. But its *UTC offset* changes across the DST boundary: before spring-forward, NY is UTC-5, so 9am = 14:00Z; after, NY is UTC-4, so 9am = 13:00Z. My expander recomputes `occ.atZone(zone).toInstant()` for *each* occurrence, so the UTC instant correctly shifts by an hour while the wall-clock stays 9am. A naive implementation that computed one UTC offset and added 7×24h repeatedly would have every post-DST standup an hour off — that's the most common calendar bug in the wild. I avoid it by never doing UTC arithmetic across a recurrence; I always go local → zone → instant per occurrence.

**Case 2 — the meeting lands *in* the anomaly.** Two sub-cases, handled by `resolveToInstant`:

- **Spring-forward gap:** a meeting at 2:30am on transition day refers to a wall-clock time that *never occurs* (clocks jump 2:00→3:00). `zone.getRules().getValidOffsets(local)` returns empty. `java.time`'s `atZone` resolves a gap by shifting forward by the gap length, so 2:30 becomes effectively 3:30 — a sane, documented choice. I surface this to the organizer as a warning rather than silently moving it, because product-wise they should know.

- **Fall-back overlap:** in November, 1:30am occurs *twice* (clocks fall 2:00→1:00). `getValidOffsets` returns two offsets. I deterministically pick `withEarlierOffsetAtOverlap()` — the first 1:30 — so the choice is stable across re-expansions and across servers. The alternative (later offset) is equally defensible; what matters is that it's *deterministic and documented*, never "whatever the default happened to be."

The deeper principle: **store `LocalDateTime + ZoneId`, not a bare UTC timestamp, for anything recurring or future-dated.** A bare UTC instant is fine for a logged past event, but a future "9am NY" stored as UTC would become wrong the day the government changes DST rules (which happens — zones get redefined). By storing local-time + IANA zone and resolving at read time against the current tz database, my events stay correct even when DST rules change under me. That's why the field is `zone: ZoneId` on the Event and conversion is deferred to expansion.

And all-day events are a third category: they're *floating* (no zone, no instant) — "June 9th" is June 9th everywhere — so I model those as a `LocalDate` range with a `floating` flag and explicitly skip zone conversion. Mixing those into instant math is another classic bug.

**Interviewer:** Suppose the meeting moves an attendee across a date line — organizer in Tokyo schedules for an attendee in LA. Anything break in your free-slot finder?

**Candidate:** No, and for the same reason as before: the finder operates purely on `Instant`s, so the date line and zone offsets are already baked into the absolute times before the algorithm ever runs. The only place the date line shows up is presentation and working-hours: when I compute the LA attendee's "9–5" as busy-outside-hours, I do it in `America/Los_Angeles`, and when I render the proposed slot I project the same instant into each viewer's zone. That's correct behavior, not a bug: **10pm Tuesday in Tokyo is 5am/6am Tuesday morning in LA** (same calendar date — Tokyo is ahead, not behind), and the UI must show each person their own local date/time. The math is invariant; only the labels differ.

**Interviewer:** Good. Let me hear a closing recap — what you built and the load-bearing decisions.

**Candidate:** Sure. I designed a calendar / meeting scheduler around a few deliberate separations and four core algorithms.

**Model.** I separated three concepts that naive designs conflate: the **Event** (a definition, possibly recurring), the **EventInstance** (a concrete occurrence, mostly *virtual* and computed on read), and the **Booking** (an exclusive room reservation). `RecurrenceRule` is a value object that enumerates occurrences; `EventOverride` keyed by *original* occurrence start expresses single-instance moves and cancellations.

**Conflict detection** reduces to half-open interval overlap on the **UTC axis** (`start < other.end && other.start < end`), with an O(n log n) sweep-line to cluster conflicts.

**Common free-slot finding** flips the problem: union all attendees' busy intervals (merge after sort), then walk the gaps — O(M log M), zone-agnostic because it's all `Instant`s, with working hours folded in as synthetic busy time.

**Recurrence** is stored as rule-plus-overrides, never fully materialized — bounded storage, O(1) single-instance edits — with selective materialization only for overridden/booked instances. Expansion recurs in **local wall-clock** and converts to UTC *per occurrence*, which is what keeps "9am stays 9am across DST" correct.

**Room booking** enforces no-double-book by making the overlap-check and the insert a **single atomic step** — `SELECT ... FOR UPDATE` per room in the relational case, conditional CAS in the NoSQL case — backstopped by a Postgres `EXCLUDE` exclusion constraint so the invariant holds even against application bugs.

**Time/DST** correctness is cross-cutting: store `LocalDateTime + ZoneId` (not bare UTC) for anything future or recurring, resolve gaps/overlaps deterministically in `resolveToInstant`, and model all-day events as floating `LocalDate`s.

The three decisions I'd flag as most load-bearing: (1) rules-not-rows for recurrence, (2) atomic-commit-not-check-then-act for booking, and (3) local-time-plus-zone-not-UTC for storage. Each is the exact place where the "obvious" simpler choice produces a subtle, expensive bug at scale.

If I had more time I'd extend RRULE to full BYSETPOS/BYMONTHDAY, add a notification/reminder service driven off a time-bucketed queue, and design the free/busy *sharing* permission model — but those build cleanly on this core.

**Interviewer:** That's a strong design. Thanks.

**Candidate:** Thank you — enjoyed it.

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
