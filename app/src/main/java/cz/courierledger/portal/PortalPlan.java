package cz.courierledger.portal;

import cz.courierledger.portal.PortalBoxes.Box;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a single Czech Monday-first month grid. Never infer a missing day or warehouse. */
public final class PortalPlan {
    private PortalPlan() {}

    public static final class Block {
        public final LocalDate date;
        public final int startMinutes, rings;
        public final String warehouse;

        public Block(LocalDate date, int startMinutes, int rings, String warehouse) {
            this.date = date;
            this.startMinutes = startMinutes;
            this.rings = rings;
            this.warehouse = warehouse;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Block)) return false;
            Block b = (Block) other;
            return date.equals(b.date) && startMinutes == b.startMinutes &&
                rings == b.rings && warehouse.equals(b.warehouse);
        }

        @Override public int hashCode() {
            return Objects.hash(date, startMinutes, rings, warehouse);
        }
    }

    private static final List<String> MONTHS = Arrays.asList("LEDEN", "UNOR", "BREZEN", "DUBEN",
        "KVETEN", "CERVEN", "CERVENEC", "SRPEN", "ZARI", "RIJEN", "LISTOPAD", "PROSINEC");
    private static final List<String> DAYS = Arrays.asList("PON", "UTE", "STR", "CTV", "PAT", "SOB", "NED");
    private static final Pattern TITLE = Pattern.compile("([A-Z]+) *(20[0-9]{2})");
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,2}");
    private static final Pattern SHIFT = Pattern.compile("(CH|HP|L)([0-9]{1,2})[:.]([0-9]{2})[-–—−]?([0-9]{1,2})K");

    private static String normalize(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
            .toUpperCase(Locale.ROOT).replaceAll("[«»<>]", " ").replaceAll("[\\s\\p{Z}]+", " ").trim();
    }

    static YearMonth monthTitle(String text) {
        Matcher m = TITLE.matcher(normalize(text));
        if (!m.matches() || !MONTHS.contains(m.group(1))) return null;
        return YearMonth.of(Integer.parseInt(m.group(2)), MONTHS.indexOf(m.group(1)) + 1);
    }

    public static List<Block> read(List<Box> cells) {
        if (cells.size() > 350) return Collections.emptyList();
        List<Box> boxes = new ArrayList<>();
        for (Box b : cells) {
            if (b.text == null || b.text.length() > 160 || b.height() <= 0 || b.left >= b.right) continue;
            String text = normalize(b.text);
            if (!text.isEmpty()) boxes.add(new Box(text, b.left, b.top, b.right, b.bottom));
        }
        YearMonth month = null;
        int titleY = 0;
        for (Box b : boxes) {
            String title = b.text;
            if (MONTHS.contains(title)) {
                for (Box year : boxes) {
                    if (Math.abs(year.cy() - b.cy()) < b.height() * .5 && year.left >= b.right - 2
                            && year.left - b.right < b.height() * 2 && year.text.matches("20[0-9]{2}")) {
                        title += " " + year.text;
                    }
                }
            }
            YearMonth parsed = monthTitle(title);
            if (parsed == null) continue;
            if (month != null) return Collections.emptyList();
            month = parsed;
            titleY = b.cy();
        }
        if (month == null) return Collections.emptyList();

        List<Box> headers = new ArrayList<>(), numbers = new ArrayList<>();
        for (Box b : boxes) {
            if (b.cy() <= titleY) continue;
            String first = b.text.split(" ", 2)[0];
            if (DAYS.contains(first)) splitRow(b, headers, true);
            else if (NUMBER.matcher(first).matches()) splitRow(b, numbers, false);
        }
        // Calibrate the columns from weekday names, independently of the OCR's digit guesses.
        Map<Integer, Double> columns = new TreeMap<>();
        List<Double> headerYs = new ArrayList<>();
        for (Box h : headers) {
            columns.put(DAYS.indexOf(h.text), (double) h.cx());
            headerYs.add((double) h.cy());
        }
        if (columns.size() < 3) return Collections.emptyList();
        double width = spacing(columns);
        if (width < 10) return Collections.emptyList();
        double mondayX = origin(columns, width), headerY = median(headerYs);
        int offset = month.atDay(1).getDayOfWeek().getValue() - 1;
        Map<Integer, List<Double>> rows = new TreeMap<>();
        Map<Integer, List<Box>> dates = new TreeMap<>();
        for (Box b : numbers) {
            int day = Integer.parseInt(b.text);
            if (!month.isValidDay(day) || b.cy() <= headerY) continue;
            int index = offset + day - 1;
            if (Math.abs(b.cx() - (mondayX + index % 7 * width)) > width * .26) continue;
            dates.computeIfAbsent(day, k -> new ArrayList<>()).add(b);
            rows.computeIfAbsent(index / 7, k -> new ArrayList<>()).add((double) b.cy());
        }
        if (rows.isEmpty()) return Collections.emptyList();
        Map<Integer, Double> baselines = new TreeMap<>();
        rows.forEach((week, ys) -> baselines.put(week, median(ys)));
        double height = rows.size() > 1 ? spacing(baselines) : width;
        if (height < .5 * width || height > 2.5 * width) return Collections.emptyList();
        double firstY = origin(baselines, height);
        if (firstY < headerY + .15 * height || firstY > headerY + height) return Collections.emptyList();

        List<Block> result = new ArrayList<>();
        for (Map.Entry<Integer, List<Box>> entry : dates.entrySet()) {
            int day = entry.getKey(), index = offset + day - 1;
            double x = mondayX + index % 7 * width, y = firstY + index / 7 * height;
            Box date = null;
            for (Box candidate : entry.getValue()) {
                if (Math.abs(candidate.cy() - y) > height * .18) continue;
                if (date != null) { date = null; break; }
                date = candidate;
            }
            if (date == null) continue;
            List<Box> parts = new ArrayList<>();
            for (Box b : boxes) {
                if (Math.abs(b.cx() - x) >= width * .5 || b.cy() <= date.bottom
                        || b.cy() >= y + height * .84) continue;
                parts.add(b);
            }
            result.addAll(parseCell(month.atDay(day), parts));
        }
        return result;
    }

    // Some OCR engines return a whole weekday or day-number row as one box.
    private static void splitRow(Box box, List<Box> out, boolean names) {
        String[] words = box.text.split(" ");
        if (words.length > 7) return;
        for (String word : words) {
            if (names ? !DAYS.contains(word) : !NUMBER.matcher(word).matches()) return;
        }
        if (words.length == 1) { out.add(box); return; }
        double left = box.left + box.height() * .31 * words[0].length();
        double right = box.right - box.height() * .31 * words[words.length - 1].length();
        for (int i = 0; i < words.length; i++) {
            int center = (int) Math.round(left + (right - left) * i / (words.length - 1));
            out.add(new Box(words[i], center - 1, box.top, center + 1, box.bottom));
        }
    }

    private static double median(List<Double> values) {
        Collections.sort(values);
        return (values.get((values.size() - 1) / 2) + values.get(values.size() / 2)) / 2;
    }

    // Estimate pitch over all observed pairs so missing columns/weeks don't shift a date.
    private static double spacing(Map<Integer, Double> centers) {
        List<Double> values = new ArrayList<>();
        for (int a : centers.keySet()) for (int b : centers.keySet()) {
            if (a < b) values.add((centers.get(b) - centers.get(a)) / (b - a));
        }
        return median(values);
    }

    private static double origin(Map<Integer, Double> centers, double spacing) {
        List<Double> values = new ArrayList<>();
        centers.forEach((index, pos) -> values.add(pos - spacing * index));
        return median(values);
    }

    private static List<Block> parseCell(LocalDate date, List<Box> parts) {
        if (parts.isEmpty()) return Collections.emptyList();
        parts.sort(Comparator.comparingInt(Box::cy));
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < parts.size();) {
            Box first = parts.get(i);
            int end = i + 1;
            while (end < parts.size() && parts.get(end).cy() - first.cy() < first.height() * .6) end++;
            parts.subList(i, end).sort(Comparator.comparingInt(b -> b.left));
            for (; i < end; i++) text.append(parts.get(i).text);
        }
        String compact = text.toString().replaceAll("[ ■▪□▫●•]", "");
        Map<Integer, Block> byStart = new TreeMap<>();
        Matcher m = SHIFT.matcher(compact);
        int at = 0;
        while (m.find()) {
            if (m.start() != at) return Collections.emptyList();
            int hour = Integer.parseInt(m.group(2)), minute = Integer.parseInt(m.group(3));
            int rings = Integer.parseInt(m.group(4));
            if (hour >= 24 || minute >= 60 || rings < 1 || rings > 20) return Collections.emptyList();
            Block block = new Block(date, hour * 60 + minute, rings, m.group(1));
            Block previous = byStart.put(block.startMinutes, block);
            if (previous != null && !previous.equals(block)) return Collections.emptyList();
            at = m.end();
        }
        return at == compact.length() ? new ArrayList<>(byStart.values()) : Collections.emptyList();
    }
}
