package me.tedecti.phone;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/** How long the work of the phone takes, for /phone stats. Any thread. */
final class PhoneStats {
    static final String TICK = "тик", SECOND = "раз в секунду", MESSAGE = "сообщения мода", WAITING = "база: ожидание", QUERY = "база: запрос";

    private static final class Line {
        final LongAdder count = new LongAdder(), total = new LongAdder();
        final LongAccumulator longest = new LongAccumulator(Math::max, 0);
    }

    private final Map<String, Line> lines = new ConcurrentSkipListMap<>();
    private volatile long since = System.nanoTime();

    /** @param from System.nanoTime() of the beginning */
    void add(String what, long from) {
        long nanos = System.nanoTime() - from;
        Line line = lines.computeIfAbsent(what, key -> new Line());
        line.count.increment();
        line.total.add(nanos);
        line.longest.accumulate(nanos);
    }

    /** What has gathered since the last time, and begins anew. */
    List<String> report() {
        double seconds = (System.nanoTime() - since) / 1e9;
        List<String> result = new ArrayList<>();
        result.add(String.format(Locale.ROOT, "Телефон за %.0f с", seconds));
        lines.forEach((what, line) -> {
            long count = line.count.sum();
            result.add(String.format(Locale.ROOT, "%s: %.1f/с, в среднем %.4f мс, дольше всего %.2f мс, всего %.3f мс/с", what, count / seconds, line.total.sum() / 1e6 / count,
                line.longest.get() / 1e6, line.total.sum() / 1e6 / seconds));
        });
        lines.clear();
        since = System.nanoTime();
        return result;
    }
}
