package cz.courierledger.portal;

import org.junit.Test;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.Assert.*;

public class PortalScrollTest {
    private static PortalBoxes.Box box(String s, int x, int y, int width) {
        return new PortalBoxes.Box(s, x, y, x + width, y + 32);
    }

    private static Map<String,String> summary(int scroll) {
        return PortalBoxes.read(List.of(box("Pokuty celkem",32,500-scroll,240),
            box("-200 Kč",750,500-scroll,130), box("Bonusy celkem",32,620-scroll,240),
            box("+1 500,00 Kč",640,620-scroll,222)));
    }

    @Test public void menuAndBackAndForthScrollDoNotDoubleCountOrLoseOtherFields() {
        var day = LocalDate.of(2026, 6, 9);
        long now = day.plusDays(1).atTime(12,0).toInstant(ZoneOffset.UTC).toEpochMilli();
        var menu = PortalBoxes.read(List.of(box("Přehled",12,110,140),
            box("Pokuty",12,210,140), box("Bonusy",12,310,140)));
        assertTrue(menu.isEmpty());
        var draft = PortalReview.observe(Map.of(), Map.of("orders_month","130"), now);
        for (int i=1; i<=24; i++) {
            draft = PortalReview.observe(draft, menu, ++now);
            draft = PortalReview.observe(draft, summary((i%6)*72), ++now);
            draft = PortalReview.observe(draft, Map.of("penalties","−200,00 CZK"), ++now);
        }
        assertEquals(3,draft.size());
        assertTrue(draft.values().stream().noneMatch(r -> r.changed));
        assertEquals("130", draft.get("orders_month").value);
        var series = new PortalIntervals();
        var checked = PortalReview.merge(Map.of(),draft,Set.of("penalties","bonuses"));
        series.add(day,checked,true);
        series.add(day,checked,true);
        var lines = series.select(day.withDayOfMonth(1), day, day.plusDays(1), ZoneOffset.UTC);
        assertEquals(2,lines.size());
        assertEquals("bonuses",lines.get(0).field);
        assertEquals(150000L,lines.get(0).value);
        assertEquals("penalties",lines.get(1).field);
        assertEquals(20000L,lines.get(1).value);
    }

    @Test public void individualAmountsDoNotBecomeASumAndConflictsStayUnselected() {
        var rows = PortalBoxes.read(List.of(box("Pokuta -100 Kč",10,70,200),
            box("Pokuta -200 Kč",10,160,200)));
        assertFalse(rows.containsKey("penalties"));
        var draft = PortalReview.observe(Map.of(),summary(0),100);
        draft = PortalReview.observe(draft,Map.of("penalties","-100 Kč"),101);
        draft = PortalReview.observe(draft,summary(50),102);
        assertTrue(draft.get("penalties").changed);
        assertFalse(draft.get("bonuses").changed);
        assertEquals("-200 Kč",draft.get("penalties").value);
        assertEquals(Set.of("bonuses"),PortalReview.merge(Map.of(), draft, Set.of("bonuses")).keySet());
    }
}
