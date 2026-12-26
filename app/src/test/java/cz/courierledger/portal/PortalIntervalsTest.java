package cz.courierledger.portal;

import org.junit.Test;
import java.time.*;
import java.util.*;
import static org.junit.Assert.*;

public class PortalIntervalsTest {
    private final PortalIntervals ledger = new PortalIntervals();
    private final ZoneId zone = ZoneId.of("Europe/Prague");
    private final LocalDate today = LocalDate.of(2026, 12, 26);

    private void read(int day, int seen, String key, String value) {
        long time = today.withDayOfMonth(seen).atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        ledger.add(today.withDayOfMonth(day), Map.of(key, new PortalReview.Reading(value,time,false)), true);
    }
    private List<PortalIntervals.Interval> select(int first, int last) {
        return ledger.select(today.withDayOfMonth(first), today.withDayOfMonth(last), today, zone);
    }
    @Test public void eachCounterUsesItsOwnLatestTwoConfirmedDays() {
        read(23,24,"orders_month","314");
        read(23,24,"tips","100 Kč");
        read(25,26,"orders_month","330");
        read(25,26,"tips","150 Kč");
        var rows = select(1,26);
        assertEquals(2, rows.size());
        assertEquals(16L, rows.get(0).value);
        assertEquals(24, rows.get(0).from.getDayOfMonth());
        assertFalse(rows.get(0).provisional);
        assertEquals(5000L, rows.get(1).value);
        assertEquals(24, rows.get(1).from.getDayOfMonth());
    }

    @Test public void currentDayOpeningStaysProvisionalAndResetNeverBecomesNegativeGrowth() {
        read(23,23,"orders_month","314");
        read(25,26,"orders_month","330");
        var rows = select(1,26);
        assertTrue(rows.get(0).provisional);
        read(26,26,"orders_month","5");
        var reset = select(1,26).get(0);
        assertTrue(reset.opening);
        assertTrue(reset.provisional);
        assertEquals(5L, reset.value);
    }

    @Test public void confirmedTipsHaveIndependentOpeningDay() {
        read(22,23,"orders_month","314");
        read(23,24,"tips","2 120 Kč");
        read(25,26,"orders_month","330");
        read(25,26,"tips","2 157,50 Kč");
        var rows = select(1,26);
        assertEquals(16L, rows.get(0).value);
        assertEquals(23, rows.get(0).from.getDayOfMonth());
        assertEquals(3750L, rows.get(1).value);
        assertEquals(24, rows.get(1).from.getDayOfMonth());
    }

    @Test public void previousBoundaryAdvancesEvenWhenAnotherFieldIsMissing() {
        read(19,20,"orders_month","125");
        read(19,20,"tips","50 Kč");
        read(21,22,"orders_month","140");
        read(24,25,"orders_month","148");
        read(24,25,"tips","52 Kč");
        var rows = select(1,26);
        assertEquals(8L, rows.get(0).value);
        assertEquals(22, rows.get(0).from.getDayOfMonth());
        assertFalse(rows.get(0).opening);
        assertEquals(200L, rows.get(1).value);
        assertEquals(20, rows.get(1).from.getDayOfMonth());
    }

    @Test public void homeRetainsTheLastClosedIntervalWhileTodayIsProvisional() {
        read(23,24,"orders_month","125");
        read(24,25,"orders_month","140");
        read(26,26,"orders_month","148");
        var home = ledger.select(today.withDayOfMonth(1), today, today, zone, true).get(0);
        assertEquals(15L, home.value);
        assertEquals(24, home.through.getDayOfMonth());
        assertFalse(home.provisional);
        assertEquals(8L, select(1,26).get(0).value);
        assertTrue(select(1,26).get(0).provisional);
    }

    @Test public void lifetimeGrowthUsesMostRecentCutoffsAcrossMonthEnd() {
        long captured = today.atStartOfDay(zone).toInstant().toEpochMilli();
        ledger.add(today.withDayOfMonth(1).minusDays(1),
                Map.of("orders_total",new PortalReview.Reading("495",captured,false)),true);
        read(1,2,"orders_total","500");
        assertEquals(5L, select(1,26).get(0).value);
        read(2,3,"orders_total","508");
        assertEquals(8L, select(1,26).get(0).value);
    }

    @Test public void newerTotalOnlyScanSupersedesStaleMonthlyReadingWithoutMixingCounters() {
        read(23,24,"orders_month","314");
        read(23,24,"orders_total","2100");
        read(23,24,"tips","100 Kč");
        read(24,25,"orders_total","2116");
        read(24,25,"tips","105 Kč");
        for (boolean home : new boolean[]{true, false}) {
            var rows = ledger.select(today.withDayOfMonth(1), today, today, zone, home);
            assertEquals(2, rows.size());
            assertEquals("orders_total", rows.get(0).field);
            assertEquals(16L, rows.get(0).value);
            assertEquals(today.withDayOfMonth(24), rows.get(0).from);
            assertEquals(rows.get(0).from, rows.get(0).through);
            assertFalse(rows.get(0).opening);
            assertEquals(500L, rows.get(1).value);
        }
        read(24,25,"orders_month","330");
        assertEquals("orders_month", select(1,26).get(0).field);
        read(26,26,"orders_total","2120");
        assertTrue(select(1,26).get(0).provisional);
        assertEquals("orders_month", ledger.select(today.withDayOfMonth(1), today, today, zone, true).get(0).field);
    }

    @Test public void capturesAreReplacedPerFieldNotAdded() {
        read(23,24,"orders_month","420");
        read(23,26,"orders_month","421");
        read(23,25,"orders_month","420");
        read(25,26,"tips","5 432,05 Kč");
        var rows = select(1,26);
        assertEquals(2, rows.size());
        assertEquals(421L, rows.get(0).value);
        assertEquals(23, rows.get(0).through.getDayOfMonth());
        assertEquals(543205L, rows.get(1).value);
        assertEquals(25, rows.get(1).through.getDayOfMonth());
        assertFalse(rows.get(0).provisional);
    }
    @Test public void moneyRequiresConfirmedScopeAndNormalizesFines() {
        ledger.add(today,Map.of("tips",new PortalReview.Reading("50 Kč",1,false)),false);
        read(23,25,"penalties","-25,5 Kč");
        read(25,26,"bonus","100 Kč");
        read(24,25,"bonuses","50 EUR");
        read(25,26,"rating","4,9");
        var rows = select(1,26);
        assertEquals(1, rows.size());
        assertEquals(2550L, rows.get(0).value);
    }
    @Test public void partialPeriodsNeedOpeningCounter() {
        read(24,25,"orders_month","513");
        assertTrue(select(24,24).isEmpty());
        read(23,24,"orders_month","490");
        assertEquals(23L, select(24,24).get(0).value);
        assertTrue(select(25,26).isEmpty());
    }
    @Test public void firstDayDoesNotUseLastMonth() {
        ledger.add(today.withDayOfMonth(1).minusDays(1),
                Map.of("orders_month",new PortalReview.Reading("275",1,false)),true);
        assertTrue(select(1,26).isEmpty());
        read(1,2,"orders_month","14");
        var r = select(1,1).get(0);
        assertEquals(14L,r.value);
        assertTrue(r.opening);
        assertFalse(r.provisional);
    }
    @Test public void currentDayStaysPendingUntilNewReading() {
        read(25,25,"orders_month","517");
        assertTrue(select(1,26).get(0).provisional);
        read(25,26,"orders_month","517");
        assertFalse(select(1,26).get(0).provisional);
        read(26,26,"orders_month","519");
        assertTrue(select(1,26).get(0).provisional);
    }
    @Test public void lifetimeNeedsTwoCutoffsAndCannotGoBackwards() {
        read(21,22,"orders_total","5000");
        assertTrue(select(1,26).get(0).opening);
        read(23,24,"orders_total","4999");
        assertTrue(select(1,26).isEmpty());
        read(23,25,"orders_total","5017");
        var r = select(1,26).get(0);
        assertEquals(22, r.from.getDayOfMonth());
        assertEquals(23, r.through.getDayOfMonth());
        assertEquals(17L, r.value);
    }
    @Test public void intermediateResetInvalidatesAnApparentlyPositiveLifetimeDelta() {
        read(3,4,"orders_total","500");
        read(10,11,"orders_total","2");
        read(23,24,"orders_total","510");
        assertTrue(select(1,26).isEmpty());
    }
    @Test public void anUnreviewedConflictNeverPropagates() {
        ledger.add(today,Map.of("orders_month",new PortalReview.Reading("82",1,true)),true);
        assertTrue(select(1,26).isEmpty());
    }
    @Test public void monthTakesPriorityAndCannotBeDecreasedSilently() {
        read(5,6,"orders_total","1000");
        read(22,23,"orders_total","1400");
        read(20,21,"orders_month","330");
        read(22,23,"orders_month","316");
        var rows = select(1,26);
        assertEquals(1,rows.size());
        assertEquals("orders_month",rows.get(0).field);
        assertTrue(rows.get(0).provisional);
    }
    @Test public void selectedDayDoesNotSeeFutureData() {
        read(21,22,"orders_month","125");
        read(25,26,"orders_month","205");
        assertEquals(125L, select(1,23).get(0).value);
        assertTrue(select(1,18).isEmpty());
    }
}
