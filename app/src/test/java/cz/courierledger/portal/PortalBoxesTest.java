package cz.courierledger.portal;

import org.junit.Test;
import java.util.Arrays;
import java.util.Map;
import static org.junit.Assert.*;

public class PortalBoxesTest {
    private PortalBoxes.Box b(String s, int x, int y, int width, int height) {
        return new PortalBoxes.Box(s,x,y,x+width,y+height);
    }
    @Test public void tileValuesAboveCaptionsInShuffledOrder() {
        Map<String,String> m = PortalBoxes.read(Arrays.asList(
            b("Objednávky tento měsíc", 22,155,190,17), b("4216",288,109,88,30),
            b("Zákaznické hodnocení",252,271,166,18), b("+1.0",42,211,57,38),
            b("Objednávky celkem",256,155,149,17), b("Karma",39,270,72,17),
            b("4.85",266,220,72,31), b("328",90,109,54,30)
        ));
        assertEquals("328",m.get("orders_month"));
        assertEquals("4216",m.get("orders_total"));
        assertEquals("1",m.get("karma"));
        assertEquals("4,85",m.get("rating"));
    }
    @Test public void doesNotBorrowAdjacentTile() {
        Map<String,String> m = PortalBoxes.read(Arrays.asList(
            b("Objednávky tento měsíc",10,72,160,20), b("Objednávky celkem",230,72,146,20),
            b("35",275,28,40,32)
        ));
        assertEquals("35",m.get("orders_total"));
        assertFalse(m.containsKey("orders_month"));
    }
    @Test public void rejectsConflictsAndMissingCurrency() {
        Map<String,String> m = PortalBoxes.read(Arrays.asList(
            b("Pokuty",10,5,72,22), b("150",219,6,56,22),
            b("Bonusy: 45 Kč",10,58,139,22), b("Bonusy: 60 Kč",10,109,139,22)
        ));
        assertTrue(m.isEmpty());
    }
    @Test public void acceptsFinancialRowsWithoutMixing() {
        Map<String,String> m = PortalBoxes.read(Arrays.asList(
            b("Pokuty",20,160,69,20), b("-200 Kč",248,162,94,20),
            b("Bonusy",20,122,66,21), b("1 500 Kč",220,122,117,21)
        ));
        assertEquals("1500 Kč",m.get("bonuses"));
        assertEquals("-200 Kč",m.get("penalties"));
    }
    @Test public void rejectsAmbiguousNearMatchesAndIrrelevantData() {
        Map<String,String> m = PortalBoxes.read(Arrays.asList(
            b("Karma",15,50,88,18), b("3",38,22,18,20), b("4",62,22,18,20),
            b("Vaše číslo 23456",0,200,312,34)
        ));
        assertTrue(m.isEmpty());
    }

    @Test public void wideRightAlignedValuesAndUncertainCurrency() {
        Map<String,String> m = PortalBoxes.read(Arrays.asList(
            b("Bonusy",81,600,124,33), b("1 500 CZK",807,600,177,27),
            b("Pokuty",81,698,113,34), b("-200 KE",814,699,155,27),
            b("Počet směn",81,788,197,30), b("12",919,791,37,26)
        ));
        assertEquals("1500 Kč",m.get("bonuses"));
        assertEquals("12",m.get("shifts"));
        assertFalse(m.containsKey("penalties"));
    }
    @Test public void noLeapingOverAdjacentColumns() {
        var m = PortalBoxes.read(Arrays.asList(
            b("Pokuty",20,260,83,27), b("Bonusy",360,260,110,28), b("250 Kč",522,260,106,28)
        ));
        assertFalse(m.containsKey("penalties"));
        assertEquals("250 Kč",m.get("bonuses"));
    }
}
