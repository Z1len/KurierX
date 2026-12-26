package cz.courierledger.portal;

import cz.courierledger.portal.PortalBoxes.Box;
import cz.courierledger.portal.PortalPlan.Block;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class PortalPlanTest {
    private static Box box(String text, int x, int y) {
        return new Box(text, x - 10, y - 10, x + 10, y + 10);
    }

    private static List<Box> grid(String title, YearMonth month) {
        List<Box> boxes = new ArrayList<>();
        boxes.add(box(title, 400, 50));
        String[] headers = {"PON", "ÚTE", "STŘ", "ČTV", "PÁT", "SOB", "NED"};
        for (int i = 0; i < 7; i++) boxes.add(box(headers[i], 100 + i * 100, 120));
        for (int day = 1; day <= month.lengthOfMonth(); day++) {
            int index = month.atDay(1).getDayOfWeek().getValue() + day - 2;
            boxes.add(box(String.valueOf(day), 100 + index % 7 * 100, 180 + index / 7 * 110));
        }
        return boxes;
    }

    @Test public void splitTitleTokensAndWrapsAcrossSixRows() {
        YearMonth june = YearMonth.of(2025, 6);
        List<Box> boxes = grid("Červen", june);
        boxes.add(box("2025", 430, 50));
        boxes.add(box("▪ CH9:15-", 700, 218));
        boxes.add(box("4k", 700, 246));
        boxes.add(box("HP", 72, 333));
        boxes.add(box("14:45–", 114, 331));
        boxes.add(box("2 K", 100, 355));
        boxes.add(box("■ L11:20-6k", 100, 780));
        Collections.reverse(boxes);
        assertEquals(Arrays.asList(new Block(june.atDay(1), 555, 4, "CH"),
            new Block(june.atDay(2), 885, 2, "HP"), new Block(june.atDay(30), 680, 6, "L")),
            PortalPlan.read(boxes));
    }

    @Test public void julyTitleAndGroupedOcrRows() {
        List<Box> boxes = Arrays.asList(box("« Červenec 2025 »", 400, 50),
            new Box("PON UTE STR CTV PAT SOB NED", 80, 110, 720, 130),
            new Box("1 2 3 4 5 6", 193, 170, 707, 190),
            new Box("7 8 9 10 11 12 13", 93, 280, 713, 300),
            box("L 12:00-", 200, 220), box("4k", 200, 245),
            box("HP 5:45 – 1k", 600, 330));
        assertEquals(Arrays.asList(new Block(LocalDate.of(2025, 7, 1), 720, 4, "L"),
            new Block(LocalDate.of(2025, 7, 12), 345, 1, "HP")), PortalPlan.read(boxes));
    }

    @Test public void requiresVerifiedDateAndCompleteAssignmentInSameCell() {
        List<Box> boxes = grid("Září 2025", YearMonth.of(2025, 9));
        boxes.removeIf(b -> b.text.equals("2") || b.text.equals("3"));
        boxes.add(box("3", 200, 180)); // wrong weekday
        boxes.add(box("HP9:10-4k", 200, 220));
        boxes.add(box("L9:10-4k", 300, 220)); // missing date
        boxes.add(box("XL9:10-4k", 400, 220));
        boxes.add(box("9:10-4k", 500, 220));
        boxes.add(box("CH9:10-", 600, 220));
        boxes.add(box("4k", 700, 245)); // next cell must not supply a ring count
        boxes.add(box("L24:00-1k", 100, 330));
        boxes.add(box("HP2:60-1k", 200, 330));
        boxes.add(box("CH2:05-0k", 300, 330));
        boxes.add(box("L2:05-21k", 400, 330));
        boxes.add(box("HP9:20-1k CH9:20-1k", 500, 330));
        assertTrue(PortalPlan.read(boxes).isEmpty());
    }

    @Test public void requiresUnambiguousMonthYearAndWeekdays() {
        List<Box> boxes = grid("Září", YearMonth.of(2025, 9));
        boxes.add(box("L9:10-4k", 100, 220));
        assertTrue(PortalPlan.read(boxes).isEmpty());
        boxes.add(box("2025", 430, 50));
        assertEquals(1, PortalPlan.read(boxes).size());
        boxes.add(box("Únor 2028", 430, 850));
        assertTrue(PortalPlan.read(boxes).isEmpty());
        boxes.removeIf(b -> b.cy() == 850 || b.cy() == 120);
        assertTrue(PortalPlan.read(boxes).isEmpty());
    }

    @Test public void distinctStartsSurviveAndExactCopiesAreIgnored() {
        List<Box> boxes = grid("Září 2025", YearMonth.of(2025, 9));
        boxes.add(box("L9:10-4k", 100, 215));
        boxes.add(box("L9:10-4k", 100, 235));
        boxes.add(box("HP17:15-1K", 100, 260));
        LocalDate date = LocalDate.of(2025, 9, 1);
        assertEquals(Arrays.asList(new Block(date, 550, 4, "L"), new Block(date, 1035, 1, "HP")),
            PortalPlan.read(boxes));
    }
}
