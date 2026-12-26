package cz.courierledger.portal;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Geometry of the two-column overview. Use synthetic values in the repository. */
public class PortalDashboardTest {
    private static PortalBoxes.Box box(String s, int x, int y, int w, int h) {
        return new PortalBoxes.Box(s,x,y,x+w,y+h);
    }

    @Test public void fullOverviewWithAdjacentTilesAndWideTipsFooter() {
        var result = PortalBoxes.read(List.of(
            box("312",143,515,87,41), box("5042",448,515,118,41),
            box("Objednávky tento měsíc",88,581,194,18), box("Objednávky celkem",428,581,156,18),
            box("+3.0",81,682,103,40), box("4.85",402,682,104,40),
            box("Průběžná karma",67,747,132,17), box("Zákaznické hodnocení",363,747,183,17),
            box("1.2 %",73,848,123,41), box("0.91 %",378,848,154,41),
            box("Nekompletní obj.",65,914,136,18), box("Poškozené obj.",392,914,124,18),
            box("0.0 %",71,1015,124,40), box("15 / 20",424,1015,164,43),
            box("Zpoždění",95,1080,76,18), box("Zakázkové bloky",438,1080,135,18),
            box("00:19:40",242,1181,207,41), box("Průměrný čas nakládky",252,1247,188,18),
            box("7 625 Kč",242,1347,207,41), box("Spropitné",307,1413,77,18),
            box("Aktualizace dat: 04.04.2026 12:05",194,1493,302,16)
        ));
        assertEquals(Map.of("orders_month","312", "orders_total","5042", "karma","3",
            "rating","4,85", "delay","0 %", "blocks","15 / 20", "tips","7625 Kč"), result);
    }
}
