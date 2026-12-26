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
    private static final List<String> MONTHLY = Arrays.asList(
            "orders_month", "tips", "bonuses", "penalties", "earnings");
    private final Map<String, NavigableMap<LocalDate, Point>> fields = new HashMap<>();

    private static final class Point {
        final long value, at;
        Point(long value, long at) { this.value = value; this.at = at; }
    }

    public static final class Interval {
        public final String field;
        public final LocalDate from, through;
        public final long value, at;
        public final boolean provisional;

        private Interval(String field, LocalDate from, LocalDate through, long value, long at,
                         boolean provisional) {
            this.field = field;
            this.from = from;
            this.through = through;
            this.value = value;
            this.at = at;
            this.provisional = provisional;
        }
    }

    public void add(LocalDate through, Map<String, PortalReview.Reading> readings, boolean moneyConfirmed) {
        for (Map.Entry<String, PortalReview.Reading> entry : readings.entrySet()) {
            String key = entry.getKey();
            boolean orders = "orders_month".equals(key) || "orders_total".equals(key);
            if (!orders && (!moneyConfirmed || !MONTHLY.contains(key))) continue;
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
        return select(from, to, today, zone, java.util.Collections.emptyMap());
    }

    public List<Interval> select(LocalDate from, LocalDate to, LocalDate today, ZoneId zone,
                                 Map<String, LocalDate> openings) {
        List<Interval> result = new ArrayList<>();
        if (to.isAfter(today)) to = today;
        if (from.isAfter(to)) return result;
        boolean monthlyOrders = false;
        for (String key : MONTHLY) {
            NavigableMap<LocalDate, Point> series = fields.get(key);
            if (series == null) continue;
            Map.Entry<LocalDate, Point> last = series.floorEntry(to);
            if (last == null || last.getKey().isBefore(from)
                    || !last.getKey().withDayOfMonth(1).equals(from.withDayOfMonth(1))) continue;
            Point end = last.getValue();
            LocalDate through = last.getKey();
            boolean provisional = incomplete(end, through, today, zone);
            long value = end.value;
            // Do not count activity before local tracking began. The first
            // reading itself remains visible without an invented difference.
            LocalDate start = from;
            LocalDate opening = openings.get(key);
            if (from.getDayOfMonth() == 1 && opening != null
                    && !opening.isBefore(from) && opening.isBefore(through)) {
                start = opening.plusDays(1);
            }
            // Do not align a week or day with the entire month.
            if (start.getDayOfMonth() != 1) {
                LocalDate baseDate = start.minusDays(1);
                Point base = series.get(baseDate);
                if (base == null) continue;
                value -= base.value;
                provisional |= incomplete(base, baseDate, today, zone);
                if ("orders_month".equals(key) && value < 0) continue;
            }
            if ("orders_month".equals(key)) {
                monthlyOrders = true;
                Map.Entry<LocalDate, Point> prior = series.lowerEntry(through);
                if (prior != null && !prior.getKey().isBefore(through.withDayOfMonth(1))
                        && prior.getValue().value > end.value) provisional = true;
            }
            result.add(new Interval(key, start, through, value, end.at, provisional));
        }
        // Never compare a lifetime count with locally tracked orders directly.
        NavigableMap<LocalDate, Point> total = fields.get("orders_total");
        if (!monthlyOrders && total != null) {
            Map.Entry<LocalDate, Point> end = total.floorEntry(to);
            Map.Entry<LocalDate, Point> start = total.ceilingEntry(from.minusDays(1));
            if (end != null && start != null && start.getKey().isBefore(end.getKey())) {
                long difference = end.getValue().value - start.getValue().value;
                long previous = start.getValue().value;
                for (Point point : total.subMap(start.getKey(), false, end.getKey(), true).values()) {
                    if (point.value < previous) return result;
                    previous = point.value;
                }
                if (difference >= 0) {
                    boolean pending = incomplete(start.getValue(), start.getKey(), today, zone)
                            || incomplete(end.getValue(), end.getKey(), today, zone);
                    result.add(0, new Interval("orders_total", start.getKey().plusDays(1), end.getKey(),
                            difference, end.getValue().at, pending));
                }
            }
        }
        return result;
    }
}
