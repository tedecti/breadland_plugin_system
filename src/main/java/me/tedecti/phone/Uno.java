package me.tedecti.phone;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * The rules of Uno: who holds what and whose turn it is. Knows nothing of the server.
 *
 * <p>A card is a color (0 red, 1 yellow, 2 green, 3 blue, 4 any) times 16 plus a value: 0-9, 10 skip, 11 reverse, 12 take two,
 * 13 any color, 14 any color and take four. After a card is drawn it may be played at once, or the turn is passed. Whoever
 * is about to be left with one card must say "Uno!" first, or takes two.</p>
 */
final class Uno {
    static final int SKIP = 10, REVERSE = 11, TWO = 12, WILD = 13, FOUR = 14, ANY = 4;
    private static final int HAND = 7;

    /** What has just happened, for a line above the table. @param target who takes cards or is skipped, -1 for nobody */
    record Event(int player, int card, int target, int taken, boolean forgot) {}

    private final Random random;
    private final List<List<Integer>> hands = new ArrayList<>();
    private final List<Integer> deck = new ArrayList<>(), pile = new ArrayList<>();
    private int turn, step = 1, color, winner = -1;
    /** The card taken in this turn: only it can be played. */
    private int drawn = -1;
    private boolean called;
    private Event last;

    Uno(int players, Random random) {
        this.random = random;
        for (int color = 0; color < 4; color++) {
            for (int value = 0; value <= TWO; value++) {
                deck.add(color * 16 + value);
                if (value > 0) deck.add(color * 16 + value);
            }
        }
        for (int i = 0; i < 4; i++) {
            deck.add(ANY * 16 + WILD);
            deck.add(ANY * 16 + FOUR);
        }
        Collections.shuffle(deck, random);
        for (int i = 0; i < players; i++) {
            hands.add(new ArrayList<>());
            take(i, HAND);
        }
        // The first card on the table is a number
        int first = 0;
        while (value(deck.get(first)) > 9) first++;
        pile.add(deck.remove(first));
        color = color(top());
        turn = random.nextInt(players);
    }

    static int color(int card) {
        return card / 16;
    }

    static int value(int card) {
        return card % 16;
    }

    int top() {
        return pile.getLast();
    }

    /** That must be followed. */
    int color() {
        return color;
    }

    int turn() {
        return turn;
    }

    boolean isReversed() {
        return step < 0;
    }

    /** @return -1 while the game goes on */
    int winner() {
        return winner;
    }

    Event last() {
        return last;
    }

    boolean hasDrawn() {
        return drawn >= 0;
    }

    boolean hasCalled() {
        return called;
    }

    List<Integer> hand(int player) {
        return hands.get(player);
    }

    boolean canPlay(int player, int card) {
        if (winner >= 0 || player != turn || !hands.get(player).contains(card) || drawn >= 0 && card != drawn) return false;
        return color(card) == ANY || color(card) == color || value(card) == value(top());
    }

    /** @param wanted the color to go on with after a card of any color. @return false if it is not allowed */
    boolean play(int player, int card, int wanted) {
        if (!canPlay(player, card) || color(card) == ANY && (wanted < 0 || wanted > 3)) return false;
        List<Integer> hand = hands.get(player);
        hand.remove((Integer) card);
        pile.add(card);
        color = color(card) == ANY ? wanted : color(card);
        if (hand.isEmpty()) {
            winner = player;
            last = new Event(player, card, -1, 0, false);
            return true;
        }
        boolean forgot = hand.size() == 1 && !called;
        if (forgot) take(player, 2);
        if (value(card) == REVERSE) step = -step;
        int next = next(turn), taken = value(card) == TWO ? 2 : value(card) == FOUR ? 4 : 0;
        // With two players a reverse works like a skip
        boolean skips = taken > 0 || value(card) == SKIP || value(card) == REVERSE && hands.size() == 2;
        if (taken > 0) take(next, taken);
        last = new Event(player, card, skips ? next : -1, taken, forgot);
        endTurn(skips ? next(next) : next);
        return true;
    }

    /** One card from the deck, once in a turn. If it does not fit, the turn is over. */
    boolean draw(int player) {
        if (winner >= 0 || player != turn || drawn >= 0) return false;
        int before = hands.get(player).size();
        take(player, 1);
        last = new Event(player, -1, -1, 1, false);
        if (hands.get(player).size() == before) {
            // There is not a single free card
            endTurn(next(turn));
            return true;
        }
        drawn = hands.get(player).getLast();
        if (!canPlay(player, drawn)) endTurn(next(turn));
        return true;
    }

    boolean pass(int player) {
        if (winner >= 0 || player != turn || drawn < 0) return false;
        endTurn(next(turn));
        return true;
    }

    /** "Uno!": in one's own turn, before the last but one card is put down. */
    boolean call(int player) {
        if (winner >= 0 || player != turn || hands.get(player).size() != 2) return false;
        called = true;
        return true;
    }

    private void endTurn(int next) {
        turn = next;
        drawn = -1;
        called = false;
    }

    private int next(int from) {
        return Math.floorMod(from + step, hands.size());
    }

    private void take(int player, int count) {
        for (int i = 0; i < count; i++) {
            if (deck.isEmpty()) {
                int top = pile.removeLast();
                deck.addAll(pile);
                pile.clear();
                pile.add(top);
                Collections.shuffle(deck, random);
            }
            if (deck.isEmpty()) return;
            hands.get(player).add(deck.removeLast());
        }
    }

    /** One step of a bot: it may take a card and play it the next time. */
    void move(int player) {
        if (winner >= 0 || player != turn) return;
        List<Integer> hand = hands.get(player), fit = new ArrayList<>(hand.stream().filter(card -> canPlay(player, card)).toList());
        if (fit.isEmpty()) {
            if (drawn >= 0) pass(player);
            else draw(player);
            return;
        }
        boolean danger = hands.get(next(turn)).size() <= 2;
        // Strong cards are kept, until someone is about to win
        fit.sort((a, b) -> Integer.compare(weight(a, danger), weight(b, danger)));
        int[] colors = new int[4];
        for (int card : hand) if (color(card) < 4) colors[color(card)]++;
        int best = 0;
        for (int i = 1; i < 4; i++) if (colors[i] > colors[best]) best = i;
        // Bots forget too, but not often
        if (hand.size() == 2 && random.nextInt(8) > 0) call(player);
        play(player, fit.getFirst(), best);
    }

    private static int weight(int card, boolean danger) {
        int value = value(card);
        int weight = value <= 9 ? 9 - value : value <= TWO ? 12 : value == WILD ? 20 : 30;
        return danger && value > 9 ? -weight : weight;
    }

    /** How many cards there are in all, for tests. */
    int total() {
        return deck.size() + pile.size() + hands.stream().mapToInt(List::size).sum();
    }
}
