package cz.courierledger.portal;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class PortalReviewTest {
    @Test public void rereadingIsNotAddingAndEachFieldHasItsOwnTime() {
        var old = PortalReview.observe(Map.of(),Map.of("bonuses","250 Kč","rating","4.25"),5);
        var draft = PortalReview.observe(Map.of(),Map.of("bonuses","250 Kč"),45);
        var result = PortalReview.merge(old,draft,Set.of("bonuses"));
        assertEquals("250 Kč",result.get("bonuses").value);
        assertEquals(45L,result.get("bonuses").at);
        assertEquals(5L,result.get("rating").at);
        assertEquals(5L,old.get("bonuses").at);
    }

    @Test public void conflictingValuesAndUnrelatedText() {
        var draft = PortalReview.observe(Map.of(),Map.of("penalties","-90 Kč","name","Test"),1);
        draft = PortalReview.observe(draft,Map.of("penalties","-99 Kč"),2);
        draft = PortalReview.observe(draft,Map.of("penalties","-99 Kč"),3);
        assertTrue(draft.get("penalties").changed);
        assertEquals(1,draft.size());
        assertTrue(PortalReview.merge(Map.of(),draft,Set.of()).isEmpty());
    }

    @Test public void impossiblePairRequiresAttention() {
        var draft = PortalReview.observe(Map.of(),Map.of("orders_total","12","orders_month","130"),6);
        assertTrue(draft.get("orders_total").changed);
        assertTrue(draft.get("orders_month").changed);
    }
}
