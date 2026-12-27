package cz.courierledger.ui

import org.junit.Test
import org.junit.Assert.*

class ReactionTest {
    @Test fun tipBoundariesInHellers() {
        assertNull(tipEvent(9999,4))
        assertEquals(Reaction.HUNDRED,tipEvent(10000,0))
        assertEquals(Reaction.HUNDRED,tipEvent(19999,0))
        assertEquals(Reaction.TOTEM,tipEvent(20000,0))
        assertEquals(Reaction.TOTEM,tipEvent(50000,0))
        assertNull(tipEvent(0,3))
        assertEquals(Reaction.COFFEE,tipEvent(0,4))
        assertNull(tipEvent(0,5))
        assertNull(tipEvent(1,4))
    }
    @Test fun oneCrossingAndArbitraryRecords() {
        assertTrue(hitFifty(38,14))
        assertFalse(hitFifty(52,14))
        assertTrue(hitFifty(49,1))
        assertFalse(hitFifty(30,19))
        assertTrue(dayRecord(4,5))
        assertTrue(dayRecord(100,101))
        assertFalse(dayRecord(5,5))
        assertFalse(dayRecord(50,49))
    }
}
