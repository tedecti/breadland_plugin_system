package me.tedecti.phone;

/**
 * The road from the server to one viewer. Video goes along with the packets of the game, so it must not make a queue
 * there: when answers start to come later than usual, the sender is asked for less, and then slowly for more again.
 */
final class ModViewer {
    /** Pictures on the way that the viewer has not answered yet. */
    static final int WINDOW = 4;
    private static final long LATE_MILLIS = 80;

    private final int[] numbers = new int[WINDOW];
    private final long[] sentAt = new long[WINDOW];
    private int waiting;
    private double usualMillis = -1;
    private int maxKbps = 1;
    private double kbps = 1;
    private long loweredAt;

    void start(int maxKbps) {
        this.maxKbps = maxKbps;
        kbps = maxKbps;
        waiting = 0;
        usualMillis = -1;
        loweredAt = 0;
    }

    int kbps() {
        return (int) kbps;
    }

    /** @return false if the viewer does not keep up and has to miss this picture */
    boolean send(int number, long now) {
        if (waiting == WINDOW) {
            lower(now);
            return false;
        }
        numbers[waiting] = number;
        sentAt[waiting++] = now;
        return true;
    }

    /** An answer covers everything sent before it. */
    void answered(int number, long now) {
        int done = 0;
        while (done < waiting && numbers[done] <= number) done++;
        if (done == 0) return;
        long millis = now - sentAt[done - 1];
        waiting -= done;
        System.arraycopy(numbers, done, numbers, 0, waiting);
        System.arraycopy(sentAt, done, sentAt, 0, waiting);
        // The usual time creeps up in case the road itself has become longer
        usualMillis = usualMillis < 0 ? millis : Math.min(millis, usualMillis + 0.05);
        if (millis > usualMillis + LATE_MILLIS) lower(now);
        else kbps = Math.min(maxKbps, kbps + maxKbps / 200.0);
    }

    private void lower(long now) {
        if (now - loweredAt < 400) return;
        loweredAt = now;
        kbps = Math.max(100, kbps * 0.7);
    }
}
