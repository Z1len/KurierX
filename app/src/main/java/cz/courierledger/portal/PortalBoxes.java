package cz.courierledger.portal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pairs local text boxes, not the OCR engine's global reading order. */
public final class PortalBoxes {
    private PortalBoxes() {}

    public static final class Box {
        final String text;
        final int left, top, right, bottom;
        public Box(String text, int left, int top, int right, int bottom) {
            this.text = text;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
        int height() { return bottom - top; }
        int cx() { return (left + right) / 2; }
        int cy() { return (top + bottom) / 2; }
    }

    private static double distance(Box label, Box value, String key) {
        int h = Math.max(label.height(), value.height());
        int dy = Math.abs(label.cy() - value.cy());
        int dx = Math.abs(label.cx() - value.cx());
        // A right-aligned cell on the same row. Do not look past another label.
        if (dy < 0.55 * h && value.left >= label.right - h / 4) {
            int gap = value.left - label.right;
            if (gap > 28 * h) return Double.POSITIVE_INFINITY;
            return 0.7 + 0.12 * gap / h + (double) dy / h;
        }
        // Summary tiles show a larger number immediately above their caption.
        // Our alignment constraint prevents a missing tile borrowing its neighbour.
        boolean aligned = value.cx() >= label.left - h / 2 && value.cx() <= label.right + h / 2
            || dx <= h || Math.abs(value.left - label.left) < h / 2;
        if (!aligned || dy > h * 2.45 || dy < h * 0.6) return Double.POSITIVE_INFINITY;
        boolean tile = key.startsWith("orders_") || key.equals("rating") || key.equals("karma") || key.equals("delay")
            || key.equals("shifts") || key.equals("blocks");
        boolean above = value.cy() < label.cy();
        // The dashboard tips tile is the one financial caption below its value.
        // Require the larger centered amount so an ordinary row above is ignored.
        if (!tile && above && !(key.equals("tips") && value.height() >= 1.35 * label.height()
                && dx <= h * .5 && dy <= h * 2)) return Double.POSITIVE_INFINITY;
        return (double) dy / h + Math.min(1.0, (double) dx / h) * 0.3 + (tile && !above ? 0.65 : 0);
    }

    // ML Kit may split a sign or currency off the same value. Rejoin only one
    // unambiguous, immediately adjacent neighbour on the same baseline. Never
    // join distinct numbers, and never leave the unsigned amount as a candidate.
    private static void joinTokens(List<Box> boxes, boolean signs) {
        for (Box token : new ArrayList<>(boxes)) {
            if (!(signs ? PortalFields.signOnly(token.text) : PortalFields.currencyOnly(token.text))) continue;
            Box match = null;
            for (Box candidate : boxes) {
                if (candidate == token) continue;
                int gap = signs ? candidate.left - token.right : token.left - candidate.right;
                int h = Math.max(token.height(), candidate.height());
                if (gap < -h / 6 || gap > h * .65 || Math.abs(candidate.cy() - token.cy()) > h * .32) continue;
                if (match != null) { match = null; break; }
                match = candidate;
            }
            if (match == null || !match.text.matches(".*[0-9].*")) continue;
            Box left = signs ? token : match;
            Box right = signs ? match : token;
            boxes.remove(token);
            boxes.remove(match);
            boxes.add(new Box(left.text + " " + right.text, left.left, Math.min(left.top, right.top),
                right.right, Math.max(left.bottom, right.bottom)));
        }
    }

    public static Map<String,String> read(List<Box> input) {
        if (input.size() > 350) return Collections.emptyMap();
        List<Box> boxes = new ArrayList<>();
        Map<String, String> result = new LinkedHashMap<>();
        Set<String> conflicts = new HashSet<>();
        Map<Box, String> labels = new LinkedHashMap<>();
        List<Box> cells = new ArrayList<>();
        for (Box b : input) {
            if (b.text != null && b.text.length() <= 160 && b.height() > 0 && b.left < b.right) cells.add(b);
        }
        joinTokens(cells, true);
        joinTokens(cells, false);
        for (Box b : cells) {
            String key = PortalFields.keyOf(b.text);
            if (key != null) labels.put(b, key);
            else {
                Map<String,String> direct = PortalFields.parse(b.text);
                for (Map.Entry<String,String> row : direct.entrySet()) {
                    add(result, conflicts, row.getKey(), row.getValue());
                }
                if (direct.isEmpty()) boxes.add(b);
            }
        }
        Map<Box, String> used = new HashMap<>();
        for (Map.Entry<Box,String> label : labels.entrySet()) {
            String key = label.getValue();
            Box best = null;
            String number = null;
            double first = Double.POSITIVE_INFINITY;
            double second = Double.POSITIVE_INFINITY;
            for (Box b : boxes) {
                double d = distance(label.getKey(), b, key);
                if (Double.isInfinite(d)) continue;
                String value = PortalFields.valueOf(key, b.text);
                if (value == null) continue;
                if (d < first) {
                    second = first;
                    first = d;
                    number = value;
                    best = b;
                } else second = Math.min(d, second);
            }
            if (best == null || second - first < .28) continue;
            Box a = label.getKey();
            // A second caption between a label and a number means different cells.
            boolean crossed = false;
            for (Box other : labels.keySet()) {
                if (other != a && other.cx() > a.cx() && other.cx() < best.cx()
                    && Math.abs(other.cy() - a.cy()) < a.height() * 0.6) crossed = true;
                if (key.equals("tips") && best.bottom <= a.top && other.right <= best.left
                    && Math.abs(other.cy() - best.cy()) < best.height() * .55) crossed = true;
            }
            if (crossed) continue;
            String previous = used.put(best, key);
            if (previous != null && !key.equals(previous)) {
                conflicts.add(previous);
                conflicts.add(key);
            }
            add(result, conflicts, key, number);
        }
        for (String key : conflicts) result.remove(key);
        return result;
    }

    private static void add(Map<String,String> result, Set<String> conflicts, String key, String value) {
        String previous = result.put(key, value);
        if (previous != null && !previous.equals(value)) conflicts.add(key);
    }
}
