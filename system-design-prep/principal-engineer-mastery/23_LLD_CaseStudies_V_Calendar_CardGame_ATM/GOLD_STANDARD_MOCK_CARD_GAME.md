# Gold-Standard LLD Mock — Design a Card Game Engine (Poker) (L6/L7)

> **Focus:** Poker hand eval, Fisher-Yates shuffle, Strategy/Template Method.

---

**Interviewer:** Design a card game framework — we'll stress Texas Hold'em. Deck, shuffle, deal, evaluate hands, determine winner. Extensible to other games. Go.

**Candidate:** I'll build a **Template Method** for game flow (`init → shuffle → deal → betting rounds → showdown`), **Strategy** for hand evaluation and betting rules, and **Fisher-Yates** for fair shuffle. Poker hand evaluator ranks 7 choose 5 best — classic algorithm interview depth.

**Assumptions:**
- Standard 52-card deck, 2–9 players Hold'em.
- **Hand ranks:** high card → royal flush (standard poker).
- Out of scope: network multiplayer, side pots (mention), AI bots.

**Interviewer:** Core class model.

**Candidate:**

```
+-------------+     +-------------+
|   Card      |     |   Deck      |
| rank, suit  |     | cards[]     |
+-------------+     | shuffle()   |
                    | deal()      |
                    +------+------+
                           │
+-------------+            │
|  Game       |<<abstract Template Method>>
|-------------|
| playRound() |──► init(), shuffle(), deal(), play(), score()
+------+------+
       │
       v
+-------------+     +------------------+
| TexasHoldem |────►| HandEvaluator    | <<Strategy>>
+-------------+     | evaluate(cards)  |
                    +------------------+
                           ^
                    +------+------+
                    | PokerEvaluator|
                    +-------------+
```

```java
enum Suit { CLUBS, DIAMONDS, HEARTS, SPADES }
enum Rank { TWO(2), THREE(3), /*...*/ ACE(14) }

record Card(Rank rank, Suit suit) {}

final class Deck {
    private final List<Card> cards;

    Deck() {
        cards = new ArrayList<>(52);
        for (Suit s : Suit.values())
            for (Rank r : Rank.values())
                cards.add(new Card(r, s));
    }

    /** Fisher-Yates shuffle — O(n), uniform each permutation */
    void shuffle(Random rng) {
        for (int i = cards.size() - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            Collections.swap(cards, i, j);
        }
    }

    Card deal() {
        if (cards.isEmpty()) throw new IllegalStateException("deck empty");
        return cards.remove(cards.size() - 1);
    }
}
```

**Interviewer:** Fisher-Yates — why not `Collections.shuffle` or sort-by-random?

**Candidate:** **Fisher-Yates (Knuth)** is the gold standard: **exactly one permutation uniformly**, O(n), in-place. `sort-by-random-key` has bias (birthday collisions on compare). `Collections.shuffle` uses Fisher-Yates internally — I'd implement explicitly in interview to show understanding.

**Seeded `Random` for tests** — reproducible deals.

**Interviewer:** Poker hand evaluation — player has 7 cards, best 5.

**Candidate:**

**Strategy interface:**

```java
interface HandEvaluator {
    HandRank evaluate(List<Card> cards);  // expects 5–7 cards
}

record HandRank(HandCategory category, List<Integer> tiebreakers)
    implements Comparable<HandRank> {}

enum HandCategory {
    HIGH_CARD(1), PAIR(2), TWO_PAIR(3), THREE_KIND(4),
    STRAIGHT(5), FLUSH(6), FULL_HOUSE(7), FOUR_KIND(8),
    STRAIGHT_FLUSH(9), ROYAL_FLUSH(10);
}
```

**Algorithm:** generate all C(7,5)=21 five-card subsets OR **direct 7-card eval** (faster):

```java
final class PokerHandEvaluator implements HandEvaluator {

    public HandRank evaluate(List<Card> cards) {
        if (cards.size() < 5 || cards.size() > 7)
            throw new IllegalArgumentException("need 5-7 cards");

        return bestOf(cards);
    }

    private HandRank bestOf(List<Card> cards) {
        HandRank best = null;
        // 21 combinations for 7 cards
        int n = cards.size();
        for (int a = 0; a < n - 4; a++)
        for (int b = a + 1; b < n - 3; b++)
        for (int c = b + 1; c < n - 2; c++)
        for (int d = c + 1; d < n - 1; d++)
        for (int e = d + 1; e < n; e++) {
            HandRank r = evaluateFive(
                cards.get(a), cards.get(b), cards.get(c),
                cards.get(d), cards.get(e));
            if (best == null || r.compareTo(best) > 0) best = r;
        }
        return best;
    }

    private HandRank evaluateFive(Card... five) {
        int[] rankCounts = new int[15];
        int[] suitCounts = new int[4];
        for (Card c : five) {
            rankCounts[c.rank().value()]++;
            suitCounts[c.suit().ordinal()]++;
        }

        boolean flush = /* any suitCounts[i] == 5 */;
        List<Integer> ranksByFreq = sortedByFrequencyThenRank(rankCounts);

        // Straight detection: handle wheel A-2-3-4-5
        int straightHigh = detectStraight(rankCounts);

        if (flush && straightHigh == 14) return new HandRank(ROYAL_FLUSH, List.of());
        if (flush && straightHigh > 0)
            return new HandRank(STRAIGHT_FLUSH, List.of(straightHigh));
        if (rankCounts contains 4) return fourOfKind(ranksByFreq);
        if (rankCounts contains 3 && pair) return fullHouse(ranksByFreq);
        if (flush) return flush(ranksByFreq);
        if (straightHigh > 0) return straight(straightHigh);
        // ... pair, two pair, high card
        return highCard(ranksByFreq);
    }
}
```

**Tiebreakers:** `HandRank` carries ordered kickers — `compareTo` lexicographic on `(category, kicker1, kicker2, ...)`.

**Interviewer:** Template Method — game flow.

**Candidate:**

```java
abstract class CardGame {
    protected Deck deck;
    protected final List<Player> players;
    protected final Random rng;

    /** Template Method — subclasses override steps, not flow */
    public final void playRound() {
        init();
        shuffleDeck();
        dealInitial();
        playBettingRounds();
        showdown();
    }

    protected void init() {
        deck = new Deck();
        for (Player p : players) p.clearHand();
    }

    protected void shuffleDeck() { deck.shuffle(rng); }

    protected abstract void dealInitial();
    protected abstract void playBettingRounds();
    protected abstract void showdown();
}

final class TexasHoldemGame extends CardGame {
    private final HandEvaluator evaluator = new PokerHandEvaluator();
    private List<Card> community = new ArrayList<>();

    protected void dealInitial() {
        for (int round = 0; round < 2; round++)
            for (Player p : players) p.addHoleCard(deck.deal());
    }

    protected void playBettingRounds() {
        dealFlop();  bet();
        dealTurn();  bet();
        dealRiver(); bet();
    }

    private void dealFlop() {
        deck.deal(); // burn
        for (int i = 0; i < 3; i++) community.add(deck.deal());
    }

    protected void showdown() {
        Player winner = null;
        HandRank best = null;
        for (Player p : players) {
            if (p.hasFolded()) continue;
            List<Card> seven = concat(p.holeCards(), community);
            HandRank rank = evaluator.evaluate(seven);
            if (best == null || rank.compareTo(best) > 0) {
                best = rank;
                winner = p;
            }
        }
        winner.awardPot(pot);
    }
}
```

**Extension:** `BlackjackGame extends CardGame` — override `dealInitial` (2 cards each), `playBettingRounds` (hit/stand loop), `showdown` (vs dealer). **Flow skeleton fixed; steps vary.**

**Interviewer:** Strategy for betting — different limit structures.

**Candidate:**

```java
interface BettingStrategy {
    int minimumRaise(GameState state);
    boolean isValidBet(Player p, int amount);
}

final class NoLimitHoldem implements BettingStrategy { /* min raise = big blind */ }
final class PotLimitOmaha implements BettingStrategy { /* max raise = pot size */ }
```

`TexasHoldemGame` composes `BettingStrategy` — **Strategy pattern** orthogonal to `HandEvaluator`.

**Interviewer:** Split pot — two players same hand rank.

**Candidate:**

```java
protected void showdown() {
    Map<HandRank, List<Player>> byRank = new TreeMap<>();
    for (Player p : activePlayers()) {
        HandRank r = evaluator.evaluate(p.allCards(community));
        byRank.computeIfAbsent(r, k -> new ArrayList<>()).add(p);
    }
    HandRank best = byRank.lastKey();
    List<Player> winners = byRank.get(best);
    int share = pot / winners.size();
    winners.forEach(w -> w.award(share));
}
```

**Interviewer:** Trade-off recap.

**Candidate:**

1. **Fisher-Yates shuffle** — uniform, O(n). *Trade-off:* needs mutable deck.

2. **Strategy for HandEvaluator** — swap Omaha evaluator without changing game. *Trade-off:* 21-combo brute force fine at 7 cards; optimize with histogram for production.

3. **Template Method for game flow** — DRY across Hold'em/Blackjack. *Trade-off:* inheritance coupling; composition alternative for `playRound` steps as `List<Phase>`.

4. **HandRank Comparable** — clean showdown ordering. *Trade-off:* wheel straight special case.

5. **Seeded Random** — testability.

**One-liner:** Fisher-Yates deals fair hands, Strategy swaps evaluators and betting rules, Template Method keeps the deal-bet-showdown skeleton stable while Hold'em and Blackjack override the steps.

**Interviewer:** Thanks.

**Candidate:** Thank you — poker eval is nested loops with careful tiebreakers; the patterns keep the next game from rewriting the engine.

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
