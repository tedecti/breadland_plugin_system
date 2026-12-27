package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnoTest {
    @Test
    void botsFinishTheirGames() {
        for (int seed = 0; seed < 600; seed++) {
            Uno game = new Uno(2 + seed % 3, new Random(seed));
            int moves = 0;
            while (game.winner() < 0) {
                game.move(game.turn());
                assertEquals(108, game.total());
                assertTrue(moves++ < 5000, "Never ends: " + seed);
            }
            assertTrue(game.hand(game.winner()).isEmpty());
        }
    }

    @Test
    void onlyInTurnAndByTheRules() {
        for (int seed = 0; seed < 100; seed++) {
            Uno game = new Uno(3, new Random(seed));
            int turn = game.turn(), other = (turn + 1) % 3;
            assertFalse(game.draw(other));
            assertFalse(game.pass(turn));
            assertFalse(game.play(other, game.hand(other).getFirst(), 0));
            for (int card : game.hand(turn)) if (!game.canPlay(turn, card)) assertFalse(game.play(turn, card, 0));
            // A card of any color needs a color
            for (int card : game.hand(turn)) if (Uno.color(card) == Uno.ANY) assertFalse(game.play(turn, card, -1));
            assertTrue(game.draw(turn));
            assertFalse(game.draw(turn));
        }
    }

    @Test
    void forgettingToCallCostsTwoCards() {
        int forgot = 0;
        for (int seed = 0; seed < 400; seed++) {
            Uno game = new Uno(2, new Random(seed));
            while (game.winner() < 0) {
                int turn = game.turn();
                if (game.hand(turn).size() == 2) {
                    var fit = game.hand(turn).stream().filter(card -> game.canPlay(turn, card)).findFirst();
                    if (fit.isPresent()) {
                        assertTrue(game.play(turn, fit.get(), 0));
                        assertEquals(3, game.hand(turn).size());
                        assertTrue(game.last().forgot());
                        forgot++;
                        break;
                    }
                }
                game.move(turn);
            }
        }
        assertTrue(forgot > 100);
    }
}
