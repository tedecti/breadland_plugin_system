package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChessTest {
    /** The numbers are known: every rule of moving takes part in them. */
    @Test
    void allMovesAreFound() {
        assertEquals(197_281, new Chess().count(4));
        assertEquals(97_862, Chess.of("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq -").count(3));
        assertEquals(43_238, Chess.of("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - -").count(4));
        assertEquals(62_379, Chess.of("rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ -").count(3));
    }

    @Test
    void games() {
        Chess mate = Chess.after("f2f3 e7e5 g2g4 d8h4");
        assertEquals(Chess.Result.BLACK, mate.result());
        assertEquals(60, mate.checked());
        assertEquals(Chess.Result.DRAW, Chess.after("g1f3 g8f6 f3g1 f6g8 g1f3 g8f6 f3g1 f6g8").result());
        assertEquals(Chess.Result.DRAW, Chess.of("k7/8/1Q6/8/8/8/8/7K b - -").result());
        assertEquals(Chess.Result.DRAW, Chess.of("k7/8/8/8/8/8/6N1/7K b - -").result());
        assertFalse(new Chess().play("e2e5"));
        assertFalse(new Chess().play("nonsense"));
        Chess castled = Chess.after("e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 e1g1");
        assertTrue(castled.board().endsWith("RNBQ.RK."));
        assertTrue(Chess.of("8/P6k/8/8/8/8/8/K7 w - -").moves().contains("a7a8n"));
    }

    @Test
    void botSeesMate() {
        for (int level = 2; level <= 3; level++) {
            assertEquals("d1d8", Chess.of("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - -").think(level, new Random(level)));
        }
        Chess game = new Chess();
        Random random = new Random(1);
        for (int i = 0; i < 30 && game.result() == Chess.Result.PLAYING; i++) assertTrue(game.play(game.think(1 + i % 2, random)));
    }
}
