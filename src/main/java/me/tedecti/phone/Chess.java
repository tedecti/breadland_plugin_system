package me.tedecti.phone;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * The rules of chess and a bot. Squares go from 0 (a8) to 63 (h1), a move is written like "e2e4" or "e7e8q".
 * Knows nothing of the server, so it can be checked by itself.
 */
final class Chess {
    enum Result { PLAYING, WHITE, BLACK, DRAW }

    private static final int[][] DIAGONAL = {{-1, -1}, {-1, 1}, {1, -1}, {1, 1}}, STRAIGHT = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}},
        KNIGHT = {{-2, -1}, {-2, 1}, {-1, -2}, {-1, 2}, {1, -2}, {1, 2}, {2, -1}, {2, 1}};
    private static final int[][] ALL = {DIAGONAL[0], DIAGONAL[1], DIAGONAL[2], DIAGONAL[3], STRAIGHT[0], STRAIGHT[1], STRAIGHT[2], STRAIGHT[3]};
    private static final String START = "rnbqkbnrpppppppp................................PPPPPPPPRNBQKBNR";

    private final char[] board = START.toCharArray();
    private boolean white = true;
    /** Bits: 1 white short, 2 white long, 4 black short, 8 black long. */
    private int castling = 15;
    /** The square a pawn has just jumped over, -1 for none. */
    private int passing = -1;
    /** Since the last capture or move of a pawn. */
    private int quiet;
    /** How many times each position has been on the board. */
    private final Map<String, Integer> seen = new HashMap<>();

    Chess() {
        seen.put(key(), 1);
    }

    /** @param moves separated by spaces. @return the position after them. @throws IllegalArgumentException if one is not allowed */
    static Chess after(String moves) {
        Chess game = new Chess();
        for (String move : moves.split(" ")) {
            if (!move.isEmpty() && !game.play(move)) throw new IllegalArgumentException("Not allowed: " + move);
        }
        return game;
    }

    /** For tests: the usual notation of a position. */
    static Chess of(String fen) {
        Chess game = new Chess();
        String[] parts = fen.split(" ");
        StringBuilder squares = new StringBuilder();
        for (char c : parts[0].toCharArray()) {
            if (Character.isDigit(c)) squares.append(".".repeat(c - '0'));
            else if (c != '/') squares.append(c);
        }
        squares.getChars(0, 64, game.board, 0);
        game.white = parts[1].equals("w");
        game.castling = (parts[2].contains("K") ? 1 : 0) | (parts[2].contains("Q") ? 2 : 0) | (parts[2].contains("k") ? 4 : 0) | (parts[2].contains("q") ? 8 : 0);
        game.passing = parts[3].equals("-") ? -1 : square(parts[3]);
        game.seen.clear();
        game.seen.put(game.key(), 1);
        return game;
    }

    boolean isWhiteTurn() {
        return white;
    }

    String board() {
        return new String(board);
    }

    // --- Moves ---

    private static int move(int from, int to, int promotion) {
        return from | to << 6 | promotion << 12;
    }

    private static int from(int move) {
        return move & 63;
    }

    private static int to(int move) {
        return move >> 6 & 63;
    }

    /** @return q, r, b, n, or 0 */
    private static char promotion(int move) {
        return (char) (move >> 12);
    }

    private static int square(String name) {
        return (8 - (name.charAt(1) - '0')) * 8 + name.charAt(0) - 'a';
    }

    private static String name(int square) {
        return "" + (char) ('a' + square % 8) + (8 - square / 8);
    }

    private static String write(int move) {
        return name(from(move)) + name(to(move)) + (promotion(move) == 0 ? "" : promotion(move));
    }

    List<String> moves() {
        return legal().stream().map(Chess::write).toList();
    }

    /** @return false if this move is not allowed */
    boolean play(String move) {
        for (int each : legal()) {
            if (!write(each).equals(move)) continue;
            boolean counts = board[to(each)] != '.' || Character.toLowerCase(board[from(each)]) == 'p';
            make(each);
            quiet = counts ? 0 : quiet + 1;
            seen.merge(key(), 1, Integer::sum);
            return true;
        }
        return false;
    }

    private String key() {
        return new String(board) + white + castling + (passing >= 0 && canTakePassing() ? passing : -1);
    }

    private boolean canTakePassing() {
        for (int move : legal()) if (to(move) == passing && Character.toLowerCase(board[from(move)]) == 'p') return true;
        return false;
    }

    Result result() {
        if (legal().isEmpty()) return !isCheck() ? Result.DRAW : white ? Result.BLACK : Result.WHITE;
        return quiet >= 100 || seen.getOrDefault(key(), 0) >= 3 || isTooFew() ? Result.DRAW : Result.PLAYING;
    }

    /** Nobody can win with a king alone, or with one knight or bishop. */
    private boolean isTooFew() {
        int small = 0;
        for (char piece : board) {
            switch (Character.toLowerCase(piece)) {
                case 'n', 'b' -> small++;
                case '.', 'k' -> { }
                default -> {
                    return false;
                }
            }
        }
        return small <= 1;
    }

    boolean isCheck() {
        return isAttacked(king(white), !white);
    }

    /** @return the square of the king who is in check, -1 for none */
    int checked() {
        return isCheck() ? king(white) : -1;
    }

    private int king(boolean ofWhite) {
        char wanted = ofWhite ? 'K' : 'k';
        for (int i = 0; i < 64; i++) if (board[i] == wanted) return i;
        return -1;
    }

    private static boolean isWhite(char piece) {
        return piece < 'a' && piece != '.';
    }

    private boolean isEnemy(char piece, boolean ofWhite) {
        return piece != '.' && isWhite(piece) != ofWhite;
    }

    private boolean isAttacked(int square, boolean byWhite) {
        int row = square / 8, column = square % 8;
        for (int[] step : KNIGHT) if (at(row + step[0], column + step[1]) == (byWhite ? 'N' : 'n')) return true;
        for (int[] step : ALL) if (at(row + step[0], column + step[1]) == (byWhite ? 'K' : 'k')) return true;
        int pawn = byWhite ? row + 1 : row - 1;
        if (at(pawn, column - 1) == (byWhite ? 'P' : 'p') || at(pawn, column + 1) == (byWhite ? 'P' : 'p')) return true;
        return isOnLine(row, column, DIAGONAL, byWhite ? 'B' : 'b', byWhite ? 'Q' : 'q') || isOnLine(row, column, STRAIGHT, byWhite ? 'R' : 'r', byWhite ? 'Q' : 'q');
    }

    private boolean isOnLine(int row, int column, int[][] steps, char first, char second) {
        for (int[] step : steps) {
            int r = row + step[0], c = column + step[1];
            while (at(r, c) == '.') {
                r += step[0];
                c += step[1];
            }
            if (at(r, c) == first || at(r, c) == second) return true;
        }
        return false;
    }

    /** @return 0 outside of the board */
    private char at(int row, int column) {
        return row < 0 || row > 7 || column < 0 || column > 7 ? 0 : board[row * 8 + column];
    }

    private record Undo(char moved, char taken, int castling, int passing) {}

    private Undo make(int move) {
        int from = from(move), to = to(move);
        char piece = board[from], kind = Character.toLowerCase(piece);
        Undo undo = new Undo(piece, board[to], castling, passing);
        board[to] = promotion(move) == 0 ? piece : white ? Character.toUpperCase(promotion(move)) : promotion(move);
        board[from] = '.';
        if (kind == 'p' && to == passing) board[to + (white ? 8 : -8)] = '.';
        if (kind == 'k' && Math.abs(from - to) == 2) {
            int corner = to > from ? to + 1 : to - 2, beside = (from + to) / 2;
            board[beside] = board[corner];
            board[corner] = '.';
        }
        passing = kind == 'p' && Math.abs(from - to) == 16 ? (from + to) / 2 : -1;
        castling &= rights(from) & rights(to);
        white = !white;
        return undo;
    }

    /** What is left of the castling after something has left this square or come to it. */
    private static int rights(int square) {
        return switch (square) {
            case 0 -> ~8;
            case 4 -> ~12;
            case 7 -> ~4;
            case 56 -> ~2;
            case 60 -> ~3;
            case 63 -> ~1;
            default -> ~0;
        };
    }

    private void unmake(int move, Undo undo) {
        int from = from(move), to = to(move);
        white = !white;
        castling = undo.castling;
        passing = undo.passing;
        board[from] = undo.moved;
        board[to] = undo.taken;
        char kind = Character.toLowerCase(undo.moved);
        if (kind == 'p' && to == passing) board[to + (white ? 8 : -8)] = white ? 'p' : 'P';
        if (kind == 'k' && Math.abs(from - to) == 2) {
            int corner = to > from ? to + 1 : to - 2, beside = (from + to) / 2;
            board[corner] = board[beside];
            board[beside] = '.';
        }
    }

    private List<Integer> legal() {
        List<Integer> result = new ArrayList<>();
        for (int move : pseudo(false)) {
            Undo undo = make(move);
            if (!isAttacked(king(!white), white)) result.add(move);
            unmake(move, undo);
        }
        return result;
    }

    /** Moves that may leave the king in check. */
    private List<Integer> pseudo(boolean onlyCaptures) {
        List<Integer> moves = new ArrayList<>(48);
        for (int from = 0; from < 64; from++) {
            char piece = board[from];
            if (piece == '.' || isWhite(piece) != white) continue;
            int row = from / 8, column = from % 8;
            switch (Character.toLowerCase(piece)) {
                case 'p' -> {
                    int ahead = white ? -1 : 1;
                    if (!onlyCaptures && at(row + ahead, column) == '.') {
                        pawn(moves, from, from + 8 * ahead);
                        if (row == (white ? 6 : 1) && at(row + 2 * ahead, column) == '.') moves.add(move(from, from + 16 * ahead, 0));
                    } else if (onlyCaptures && row + ahead == (white ? 0 : 7) && at(row + ahead, column) == '.') {
                        moves.add(move(from, from + 8 * ahead, 'q'));
                    }
                    for (int side = -1; side <= 1; side += 2) {
                        char target = at(row + ahead, column + side);
                        int to = from + 8 * ahead + side;
                        if (target != 0 && (isEnemy(target, white) || to == passing)) pawn(moves, from, to);
                    }
                }
                case 'n' -> steps(moves, from, KNIGHT, false, onlyCaptures);
                case 'b' -> steps(moves, from, DIAGONAL, true, onlyCaptures);
                case 'r' -> steps(moves, from, STRAIGHT, true, onlyCaptures);
                case 'q' -> steps(moves, from, ALL, true, onlyCaptures);
                default -> {
                    steps(moves, from, ALL, false, onlyCaptures);
                    if (onlyCaptures) break;
                    int home = white ? 60 : 4, shortSide = white ? 1 : 4, longSide = white ? 2 : 8;
                    if (from != home || (castling & (shortSide | longSide)) == 0 || isAttacked(home, !white)) break;
                    if ((castling & shortSide) != 0 && board[home + 1] == '.' && board[home + 2] == '.' && !isAttacked(home + 1, !white)) moves.add(move(home, home + 2, 0));
                    if ((castling & longSide) != 0 && board[home - 1] == '.' && board[home - 2] == '.' && board[home - 3] == '.' && !isAttacked(home - 1, !white)) moves.add(move(home, home - 2, 0));
                }
            }
        }
        return moves;
    }

    private static void pawn(List<Integer> moves, int from, int to) {
        if (to >= 8 && to < 56) moves.add(move(from, to, 0));
        else for (char kind : "qrbn".toCharArray()) moves.add(move(from, to, kind));
    }

    private void steps(List<Integer> moves, int from, int[][] steps, boolean far, boolean onlyCaptures) {
        for (int[] step : steps) {
            int row = from / 8 + step[0], column = from % 8 + step[1];
            while (at(row, column) != 0) {
                char target = at(row, column);
                if (target == '.' ? !onlyCaptures : isEnemy(target, white)) moves.add(move(from, row * 8 + column, 0));
                if (target != '.' || !far) break;
                row += step[0];
                column += step[1];
            }
        }
    }

    // --- The bot ---

    private static final int MATE = 100_000;
    /** How good a square is, from the side of white. */
    private static final int[] PAWN = {0, 0, 0, 0, 0, 0, 0, 0, 50, 50, 50, 50, 50, 50, 50, 50, 10, 10, 20, 30, 30, 20, 10, 10, 5, 5, 10, 25, 25, 10, 5, 5,
        0, 0, 0, 20, 20, 0, 0, 0, 5, -5, -10, 0, 0, -10, -5, 5, 5, 10, 10, -20, -20, 10, 10, 5, 0, 0, 0, 0, 0, 0, 0, 0};

    private static final class OutOfTime extends RuntimeException {
        OutOfTime() {
            super(null, null, false, false);
        }
    }

    private long deadline;
    private int visited;

    /**
     * The move of the bot. It thinks no longer than a second.
     *
     * @param level 1 to 3
     * @return null if there is nothing to do
     */
    String think(int level, RandomGenerator random) {
        List<Integer> moves = new ArrayList<>(legal());
        if (moves.isEmpty()) return null;
        java.util.Collections.shuffle(moves, new java.util.Random(random.nextLong()));
        deadline = System.nanoTime() + 1_000_000_000L;
        int deepest = level >= 3 ? 6 : level, noise = level == 1 ? 130 : level == 2 ? 30 : 0;
        int best = moves.getFirst();
        for (int depth = 1; depth <= deepest; depth++) {
            // Before going deeper, the best one goes first: then the others are cut off sooner
            moves.remove((Integer) best);
            moves.addFirst(best);
            int found = best, top = -MATE * 2;
            Chess here = copy();
            try {
                for (int move : moves) {
                    Undo undo = here.make(move);
                    // With noise each move needs its true value, not only whether it is worse
                    int score = -here.search(depth - 1, -MATE * 2, noise > 0 ? MATE * 2 : -top, 1) + (noise > 0 ? random.nextInt(noise) : 0);
                    here.unmake(move, undo);
                    if (score > top) {
                        top = score;
                        found = move;
                    }
                }
            } catch (OutOfTime e) {
                break;
            }
            best = found;
        }
        return write(best);
    }

    private Chess copy() {
        Chess copy = new Chess();
        System.arraycopy(board, 0, copy.board, 0, 64);
        copy.white = white;
        copy.castling = castling;
        copy.passing = passing;
        copy.deadline = deadline;
        return copy;
    }

    private int search(int depth, int low, int high, int far) {
        if ((++visited & 255) == 0 && System.nanoTime() > deadline) throw new OutOfTime();
        if (depth <= 0) return captures(low, high);
        boolean any = false;
        for (int move : ordered(pseudo(false))) {
            Undo undo = make(move);
            if (isAttacked(king(!white), white)) {
                unmake(move, undo);
                continue;
            }
            any = true;
            int score = -search(depth - 1, -high, -low, far + 1);
            unmake(move, undo);
            if (score >= high) return score;
            low = Math.max(low, score);
        }
        // A mate that is closer is better
        return any ? low : isCheck() ? far - MATE : 0;
    }

    /** Exchanges are looked through to the end, or the bot would give a queen for a pawn. */
    private int captures(int low, int high) {
        if ((++visited & 255) == 0 && System.nanoTime() > deadline) throw new OutOfTime();
        int score = value();
        if (score >= high) return score;
        low = Math.max(low, score);
        for (int move : ordered(pseudo(true))) {
            Undo undo = make(move);
            if (isAttacked(king(!white), white)) {
                unmake(move, undo);
                continue;
            }
            score = -captures(-high, -low);
            unmake(move, undo);
            if (score >= high) return score;
            low = Math.max(low, score);
        }
        return low;
    }

    /** The most valuable captures first, by the cheapest pieces. */
    private List<Integer> ordered(List<Integer> moves) {
        moves.sort((a, b) -> Integer.compare(promise(b), promise(a)));
        return moves;
    }

    private int promise(int move) {
        char taken = board[to(move)];
        return (taken == '.' ? 0 : 10 * price(taken) - price(board[from(move)])) + (promotion(move) == 'q' ? 9000 : 0);
    }

    private static int price(char piece) {
        return switch (Character.toLowerCase(piece)) {
            case 'p' -> 100;
            case 'n' -> 320;
            case 'b' -> 330;
            case 'r' -> 500;
            case 'q' -> 900;
            default -> 0;
        };
    }

    /** From the side of whoever moves. */
    private int value() {
        int sum = 0, big = 0;
        for (char piece : board) if (piece != '.' && "nbrq".indexOf(Character.toLowerCase(piece)) >= 0) big += price(piece);
        boolean end = big < 2600;
        for (int i = 0; i < 64; i++) {
            char piece = board[i];
            if (piece == '.') continue;
            int row = i / 8, column = i % 8, middle = Math.max(Math.abs(2 * row - 7), Math.abs(2 * column - 7));
            int place = switch (Character.toLowerCase(piece)) {
                case 'p' -> PAWN[isWhite(piece) ? i : (7 - row) * 8 + column] + (end ? (isWhite(piece) ? 6 - row : row - 1) * 10 : 0);
                case 'n' -> 20 - 8 * middle;
                case 'b' -> 12 - 4 * middle;
                case 'r' -> row == (isWhite(piece) ? 1 : 6) ? 15 : 0;
                case 'q' -> 5 - 2 * middle;
                // In the end the king comes out, before that it hides
                default -> end ? 20 - 7 * middle : (row == (isWhite(piece) ? 7 : 0) ? 15 : -30) + (column < 3 || column > 5 ? 15 : -10);
            };
            sum += isWhite(piece) ? price(piece) + place : -price(piece) - place;
        }
        return white ? sum : -sum;
    }

    /** For tests: how many ways there are to make so many moves. */
    long count(int depth) {
        if (depth == 0) return 1;
        long sum = 0;
        for (int move : legal()) {
            Undo undo = make(move);
            sum += count(depth - 1);
            unmake(move, undo);
        }
        return sum;
    }
}
