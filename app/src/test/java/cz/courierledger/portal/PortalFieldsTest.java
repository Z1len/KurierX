package cz.courierledger.portal;

import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class PortalFieldsTest {
    @Test public void dashboardLabelsAndStandaloneValues() {
        assertEquals("orders_month", PortalFields.keyOf("Objednávky tento měsíc"));
        assertEquals("orders_total", PortalFields.keyOf("Objednávky CELKEM:"));
        assertEquals("karma", PortalFields.keyOf("Kurýrní karma"));
        assertEquals("1", PortalFields.valueOf("karma", "+1.0"));
        assertEquals("rating", PortalFields.keyOf("Zákaznické hodnocení"));
        assertEquals("0", PortalFields.valueOf("rating", "0.00"));
        assertEquals("delay", PortalFields.keyOf("Zpoždění"));
        assertEquals("3,6 %", PortalFields.valueOf("delay", "3,6%"));
        assertNull(PortalFields.valueOf("delay", "3"));
        assertNull(PortalFields.keyOf("Můj PIN"));
        assertNull(PortalFields.valueOf("unknown", "44"));
        assertEquals("", PortalFields.label("unknown"));
    }

    @Test public void czechLayoutAndWrappedLabels() {
        Map<String, String> fields = PortalFields.parse(
            "Přehled\nMoje hodnocení: 4,87 / 5\nKARMA\n+83\nPočet doručených objednávek\nza tento měsíc\n802\n"
            + "Objednavky celkem: 12 025\nPočet směn: 14\nDalší blok 7:00 – 15:30\nZpoždění 0.0%");
        assertEquals("4,87/5", fields.get("rating"));
        assertEquals("83", fields.get("karma"));
        assertEquals("802", fields.get("orders_month"));
        assertEquals("12025", fields.get("orders_total"));
        assertEquals("14", fields.get("shifts"));
        assertEquals("07:00–15:30", fields.get("shift_time"));
        assertEquals("0 %", fields.get("delay"));
        assertEquals(7, fields.size());
    }

    @Test public void moneyNeedsExplicitCurrencyIncludingSplitUnits() {
        Map<String, String> fields = PortalFields.parse(
            "Bonusy celkem 250\nKč\nPokuty: − 1 250,50 CZK\nSpropitné 0 Kč\nVýdělek\n32\u00a0000,00 Kč");
        assertEquals("250 Kč", fields.get("bonuses"));
        assertEquals("-1250,5 Kč", fields.get("penalties"));
        assertEquals("0 Kč", fields.get("tips"));
        assertEquals("32000 Kč", fields.get("earnings"));
        assertEquals(4, fields.size());
    }

    @Test public void czechBonusPenaltyTipsAndShiftSummariesStayDistinct() {
        Map<String,String> rows = PortalFields.parse(
            "Bonusy za tento měsíc: + 1.250,50 Kč\nCelková výše pokut: − 300,– Kč\n"
            + "Celkové spropitné: 2\u202f750, 30 Kč\nPočet odjetých směn: 3 směny\n"
            + "Čas bloku: 7:00 – 16:00\nAktuální karma: − 1, 25 bodu");
        assertEquals("1250,5 Kč", rows.get("bonuses"));
        assertEquals("-300 Kč", rows.get("penalties"));
        assertEquals("2750,3 Kč", rows.get("tips"));
        assertEquals("3", rows.get("shifts"));
        assertEquals("07:00–16:00", rows.get("shift_time"));
        assertEquals("-1,25", rows.get("karma"));
        assertEquals(6, rows.size());
    }

    @Test public void acceptsOnlyExplicitUnambiguousFinancialLabelsAndAmounts() {
        assertEquals("bonuses", PortalFields.keyOf("Prémie"));
        assertEquals("penalties", PortalFields.keyOf("Penále"));
        assertEquals("tips", PortalFields.keyOf("Spropitné tento měsíc"));
        assertEquals("shifts", PortalFields.keyOf("Odpracované bloky celkem"));
        assertTrue(PortalFields.parse("Bonusy a sankce 300 Kč\nVýše objednávky 500 Kč\n"
            + "Bonusy minulý měsíc 750 Kč\nPokuta 1.250 Kč\nPrémie 500 EUR\n"
            + "Odpracované směny 35 h\nSpropitné: 15 %\nPokuty 200,-").isEmpty());
    }

    @Test public void dashboardBlockPairHasItsOwnKeyAndCannotBecomeShiftCount() {
        assertEquals("karma", PortalFields.keyOf("Průběžná karma"));
        assertEquals("blocks", PortalFields.keyOf("Zakázkové bloky"));
        assertEquals("15 / 20", PortalFields.valueOf("blocks", "15/20"));
        assertNull(PortalFields.valueOf("blocks", "15"));
        assertNull(PortalFields.valueOf("blocks", "15 / 20 / 25"));
        assertNull(PortalFields.valueOf("shifts", "15 / 20"));
    }

    @Test public void alternateLocales() {
        Map<String, String> fields = PortalFields.parse(
            "Рейтинг: 4.93\nКАРМА -1.5\nЗаказов в этом месяце: 700\nВсего заказов 5000\nБонусы: 100 Kč\n"
            + "Tips\n55 CZK\nShift time: 23:30-01:30\nShifts 4\nDelays: 1.2 %");
        assertEquals("4,93", fields.get("rating"));
        assertEquals("-1,5", fields.get("karma"));
        assertEquals("700", fields.get("orders_month"));
        assertEquals("5000", fields.get("orders_total"));
        assertEquals("100 Kč", fields.get("bonuses"));
        assertEquals("55 Kč", fields.get("tips"));
        assertEquals("23:30–01:30", fields.get("shift_time"));
        assertEquals("4", fields.get("shifts"));
        assertEquals("1,2 %", fields.get("delay"));
    }

    @Test public void rejectAmbiguousNumbersAndUnrelatedData() {
        assertTrue(PortalFields.parse(null).isEmpty());
        assertTrue(PortalFields.parse(
            "Objednávky: 200\nTelefon: +420 777 777 777\nKarma 4 Kč\nPokuty 2\nBonuses 35 EUR\n"
            + "Rating 6/5\nShifts 12.11.2026\nShifts 26:00\nSměna 17:59–24:15\n"
            + "Bonusy a pokuty: 200 Kč\nTips 200 Kč (pending)\nZpoždění 101 %\n"
            + "Výdělek 3,00,00 Kč\nTotal orders: 14.5\nMoje objednávky včera 15\n"
            + "Karma\nPIN 1234\n1234").isEmpty());
    }

    @Test public void conflictingRowsAreNeitherSummedNorOverwritten() {
        Map<String, String> fields = PortalFields.parse(
            "Bonusy 100 Kč\nBonusy 200 Kč\nBonusy 100 Kč\nHodnocení 4.90\nRating 4,9");
        assertEquals(1, fields.size());
        assertEquals("4,9", fields.get("rating"));
    }
}
