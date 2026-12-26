package cz.courierledger.portal;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Dates here are inclusive portal coverage, not the timestamp of an OCR run.
 * Values are factual order counts or integer hellers, never decimal floats.
 */
public final class PortalIntervals {
    private static final List<String> AMOUNTS = Arrays.asList(
            "tips", "bonuses", "penalties", "earnings");
    private final Map<String, NavigableMap<LocalDate, Point>> fields = new HashMap<>();

    private static final class Point {
        final long value, at;
        Point(long value, long at) { this.value = value; this.at = at; }
    }

    public static final class Interval {
        public final String field;
        public final LocalDate from, through;
        public final long value, at;
        public final boolean provisional, opening;

        private Interval(String field, LocalDate from, LocalDate through, long value, long at,
                         boolean provisional, boolean opening) {
            this.field = field;
            this.from = from;
            this.through = through;
            this.value = value;
            this.at = at;
            this.provisional = provisional;
            this.opening = opening;
        }
    }

    public void add(LocalDate through, Map<String, PortalReview.Reading> readings, boolean moneyConfirmed) {
        for (Map.Entry<String, PortalReview.Reading> entry : readings.entrySet()) {
            String key = entry.getKey();
            boolean orders = "orders_month".equals(key) || "orders_total".equals(key);
            if (!orders && (!moneyConfirmed || !AMOUNTS.contains(key))) continue;
            PortalReview.Reading reading = entry.getValue();
            if (reading.changed) continue;
            String value = PortalFields.valueOf(key, reading.value);
            if (value == null) continue;
            long number = orders ? Long.parseLong(value)
                    : new BigDecimal(value.replace(" Kč", "").replace(',', '.')).movePointRight(2).longValueExact();
            if ("penalties".equals(key)) number = Math.abs(number);
            NavigableMap<LocalDate, Point> series = fields.computeIfAbsent(key, k -> new TreeMap<>());
            Point old = series.get(through);
            if (old == null || old.at < reading.at) series.put(through, new Point(number, reading.at));
        }
    }

    // A snapshot taken while the report day is still in progress never becomes
    // conclusive just because midnight passed. A refreshed reading is needed.
    private static boolean incomplete(Point point, LocalDate day, LocalDate today, ZoneId zone) {
        return !day.isBefore(today) ||
                !Instant.ofEpochMilli(point.at).atZone(zone).toLocalDate().isAfter(day);
    }

    public List<Interval> select(LocalDate from, LocalDate to, LocalDate today, ZoneId zone) {
        return select(from, to, today, zone, false);
    }

    public List<Interval> select(LocalDate from, LocalDate to, LocalDate today, ZoneId zone,
                                 boolean closedOnly) {
        List<Interval> result = new ArrayList<>();
        if (to.isAfter(today)) to = today;
        if (from.isAfter(to)) return result;
        // A partial scan may only show the lifetime count. Select the most recent
        // eligible cutoff, preferring monthly orders on ties (including resets).
        Interval orders = interval("orders_month", from, to, today, zone, closedOnly);
        Interval total = interval("orders_total", from, to, today, zone, closedOnly);
        if (total != null && (orders == null || total.through.isAfter(orders.through))) orders = total;
        if (orders != null) result.add(orders);
        for (String key : AMOUNTS) {
            Interval interval = interval(key, from, to, today, zone, closedOnly);
            if (interval != null) result.add(interval);
        }
        return result;
    }

    private Interval interval(String key, LocalDate from, LocalDate to, LocalDate today,
                              ZoneId zone, boolean closedOnly) {
        NavigableMap<LocalDate, Point> series = fields.get(key);
        if (series == null) return null;
        Map.Entry<LocalDate, Point> last = series.floorEntry(to);
        // Home may keep an earlier closed result. Never skip a provisional
        // opening between two readings and compare non-adjacent cutoffs.
        while (closedOnly && last != null && incomplete(last.getValue(), last.getKey(), today, zone)) {
            last = series.lowerEntry(last.getKey());
        }
        if (last == null || last.getKey().isBefore(from)) return null;
        Point end = last.getValue();
        LocalDate through = last.getKey();
        LocalDate month = through.withDayOfMonth(1);
        boolean lifetime = "orders_total".equals(key);
        boolean provisional = incomplete(end, through, today, zone);
        Map.Entry<LocalDate, Point> previous = series.lowerEntry(through);
        // A monthly reset opens a new series. Even with older local shifts,
        // never infer that a counter started at zero on the first of a month.
        if (previous == null || (!lifetime && previous.getKey().isBefore(month))) {
            if (from.isAfter(month)) return null;
            return new Interval(key, through, through, end.value, end.at, provisional, true);
        }
        LocalDate start = previous.getKey().plusDays(1);
        if (start.isBefore(from)) return null; // No prorating a counter over a shorter selection.
        if (lifetime) {
            // A reset within the report window breaks continuity of the lifetime counter.
            long prior = -1;
            for (Point point : series.subMap(from.minusDays(1), true, through, true).values()) {
                if (point.value < prior) return null;
                prior = point.value;
            }
        }
        long growth = end.value - previous.getValue().value;
        // Never imply negative deliveries or silently substitute another counter on a reset.
        if ("orders_month".equals(key) && growth < 0) {
            return new Interval(key, through, through, end.value, end.at, true, true);
        }
        provisional |= incomplete(previous.getValue(), previous.getKey(), today, zone);
        return new Interval(key, start, through, growth, end.at, provisional, false);
    }
}
