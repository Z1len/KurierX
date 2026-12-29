package cz.courierledger.ocr

import cz.courierledger.trips.FrameReader
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class CardRecoveryTest {
    private val day = LocalDate.of(2026,5,6).atStartOfDay(ZoneId.systemDefault())
    private val start = day.plusHours(8).toInstant().toEpochMilli()
    private val end = day.plusHours(10).toInstant().toEpochMilli()

    private fun order(top: Int, number: Int, time: String, tip: String = "?") = listOf(
        "Doručeno v $time", "08:00 - 10:00", "Eva Vzor", "Pokusná $number, Testov 10110",
        "Cena: 817,25 Kč", "Dýško: $tip", "Tašky: 4", "Typ platby: Placeno kartou"
    ).mapIndexed { i,text ->
        val y = top + 10 + i*30
        OcrLine(text,20,y,380,y+20,.95f)
    }

    private fun frame(lines: List<OcrLine>) = OcrText("",.95,lines.reversed())
    private fun anchors(raw: OcrText) = FrameReader.locate(raw,true,start,end,includeMissingTips = true)

    @Test fun onlyUnreadableCurrentOrderGetsOneRetryAndKeepsItsOwnTime() {
        val raw = frame(order(0,51,"09:07","17,50 Kč") + order(300,52,"08:27") + order(600,53,"07:52"))
        val before = anchors(raw)
        assertEquals(2,before.size)
        assertEquals(1750L,before.first().card.tip)
        assertNull(before.last().card.tip)
        val zone = CardRecovery.regions(raw,before,900,true).single()
        assertEquals(1,zone.index)
        assertTrue(zone.top >= 300 && zone.bottom <= 600)
        // The retry may lose the whole header. The original delivery time
        // and window must survive, and zero must be explicitly visible.
        val crop = frame(order(300,52,"08:27","0,00 Kč").drop(2))
        val read = FrameReader.locate(crop,true,start,end).single()
        assertFalse(read.card.timed)
        val fixed = requireNotNull(CardRecovery.combine(zone,before[zone.index],read,true))
        assertEquals(before.last().copy(card=before.last().card.copy(tip=0L)),fixed)
        assertTrue(fixed.card.timed)
        assertEquals("08:00 – 10:00",fixed.card.window)
        assertTrue(CardRecovery.regions(raw,listOf(before.first(),fixed),900,true).isEmpty())
    }

    @Test fun earlierRunCannotReenterHistoryThroughACropWithoutItsHeader() {
        val raw = frame(order(0,51,"07:42"))
        val before = anchors(raw)
        assertTrue(before.isEmpty())
        assertTrue(CardRecovery.regions(raw,before,300,true).isEmpty())
        val crop = frame(order(0,51,"07:42","19,50 Kč").drop(2))
        val read = FrameReader.locate(crop,true,start,end).single()
        assertNull(CardRecovery.combine(CardRecovery.Region(0,300,-1),null,read,true))
    }

    @Test fun missingWindowSplitsRetriesAtNextCustomerAndRejectsConflicts() {
        val raw = frame(order(0,51,"09:07") + order(300,52,"08:27").drop(2))
        val before = anchors(raw)
        val regions = CardRecovery.regions(raw,before,600,true)
        assertEquals(listOf(0,1),regions.map { it.index })
        assertTrue(regions.first().bottom <= regions.last().top)
        val first = before.first()
        val zone = regions.first()
        val retry = FrameReader.locate(frame(order(0,51,"09:07","12,25 Kč")),true,start,end).single()
        assertEquals(1225L,CardRecovery.combine(zone,first,retry,true)?.card?.tip)
        assertNull(CardRecovery.combine(zone,first,first,true))
        assertNull(CardRecovery.combine(regions.last(),first,retry,true))
        for (conflict in listOf(retry.card.copy(address="Pokusná 52, Testov 10110"),
            retry.card.copy(firstName="Jan"),retry.card.copy(bags=6))) {
            assertNull(CardRecovery.combine(zone,first,retry.copy(card=conflict),true))
        }
        assertNull(CardRecovery.combine(zone,first.copy(card=first.card.copy(tip=0L)),retry,true))
    }

    @Test fun listRetryOnlyProducesAPreview() {
        val raw = frame(order(0,51,"09:07"))
        val before = FrameReader.locate(raw,false,start,end)
        val zone = CardRecovery.regions(raw,before,300,false).single()
        val crop = frame(order(0,51,"09:07","19,50 Kč"))
        val read = FrameReader.locate(crop,false,start,end).single()
        val fixed = requireNotNull(CardRecovery.combine(zone,before.single(),read,false))
        assertEquals(1950L,fixed.card.suggestedTip)
        assertNull(fixed.card.tip)
    }

    @Test fun aSingleSurnameTriggersACropAndCanRecoverItsOwnStreetPrefix() {
        val raw=frame(order(0,51,"09:07","0,00 Kč"))
        val full=anchors(raw).single()
        val partial=full.copy(card=full.card.copy(address="kusná 51, Testov 10110",
            firstName="Vzor",lastName=""))
        val zone=CardRecovery.regions(raw,listOf(partial),300,true).single()
        val fixed=requireNotNull(CardRecovery.combine(zone,partial,full,true))
        assertEquals(full.card,fixed.card)
        for (different in listOf(full.card.copy(address="Pokusná 52, Testov 10110"),
            full.card.copy(address="Pokusná 51, Vzorkov 20220"),full.card.copy(bags=7))) {
            assertNull(CardRecovery.combine(zone,partial,full.copy(card=different),true))
        }
    }

    @Test fun aCropCanRestoreANameWithoutLosingAnAlreadyReadTip() {
        val raw=frame(order(0,51,"09:07","17,50 Kč"))
        val full=anchors(raw).single()
        val partial=full.copy(card=full.card.copy(firstName="Vzoř",lastName=""))
        val crop=full.copy(card=full.card.copy(tip=null))
        val fixed=requireNotNull(CardRecovery.combine(CardRecovery.Region(0,300,0),partial,crop,true))
        assertEquals("Eva Vzor",fixed.card.fullName)
        assertEquals(1750L,fixed.card.tip)
    }

    @Test fun aPrefixCannotComeFromADifferentAmountOrAnotherHouseNumber() {
        val raw=frame(order(0,51,"09:07","19,50 Kč"))
        val full=FrameReader.locate(raw,false,start,end).single()
        val partial=full.copy(card=full.card.copy(address="kusná 51, Testov 10110",
            firstName="Vzor",lastName=""))
        val zone=CardRecovery.Region(0,300,0)
        assertNull(CardRecovery.combine(zone,partial,full.copy(card=full.card.copy(suggestedTip=2000L)),false))
        assertNull(CardRecovery.combine(zone,partial,full.copy(card=full.card.copy(address="Pokusná 151, Testov 10110")),false))
    }

    @Test fun anRnVariantCropFillsOnlyTheMissingPreviewAndKeepsTheOriginalName() {
        val full=FrameReader.locate(frame(order(0,51,"09:07","20,00 Kč")),false,start,end).single()
        val before=full.copy(card=full.card.copy(lastName="Nomová",suggestedTip=null))
        val zone=CardRecovery.Region(0,300,0)
        for (amount in listOf(0L,2000L)) {
            val crop=full.copy(card=full.card.copy(lastName="Nornová",suggestedTip=amount))
            val fixed=requireNotNull(CardRecovery.combine(zone,before,crop,false))
            assertEquals(before.card.copy(suggestedTip=amount),fixed.card)
            assertNull(fixed.card.tip)
        }
    }

    @Test fun anRnVariantCropFillsTheMissingHistoryTipWithoutChangingItsRun() {
        val full=anchors(frame(order(0,51,"09:07","20,00 Kč"))).single()
        val before=full.copy(card=full.card.copy(lastName="Nomová",tip=null))
        val zone=CardRecovery.Region(0,300,0)
        for (amount in listOf(0L,2000L)) {
            val crop=full.copy(card=full.card.copy(lastName="Nornová",tip=amount,
                timed=false,window="",completedMinute=null,deliveryDate=null))
            val fixed=requireNotNull(CardRecovery.combine(zone,before,crop,true))
            assertEquals(before.card.copy(tip=amount),fixed.card)
        }
    }

    @Test fun anRnVariantCropStillNeedsTheSameAddressBagsAndCompatibleAmount() {
        val full=FrameReader.locate(frame(order(0,51,"09:07","20,00 Kč")),false,start,end).single()
        val before=full.copy(card=full.card.copy(lastName="Nomová",suggestedTip=null))
        val crop=full.copy(card=full.card.copy(lastName="Nornová"))
        val zone=CardRecovery.Region(0,300,0)
        for (other in listOf(crop.card.copy(address="Pokusná 52, Testov 10110"),
            crop.card.copy(bags=7),crop.card.copy(bags=-1),crop.card.copy(firstName="Jan"),
            crop.card.copy(lastName="Novotná"),crop.card.copy(suggestedTip=null))) {
            assertNull(CardRecovery.combine(zone,before,crop.copy(card=other),false))
        }
        assertNull(CardRecovery.combine(zone,before.copy(card=before.card.copy(bags=-1)),crop,false))
        assertNull(CardRecovery.combine(zone,before.copy(card=before.card.copy(
            address="kusná 51, Testov 10110")),crop,false))
        assertNull(CardRecovery.combine(zone,before.copy(card=before.card.copy(suggestedTip=1000L)),crop,false))

        val historyBefore=before.copy(card=before.card.copy(tip=1000L))
        val historyCrop=crop.copy(card=crop.card.copy(tip=2000L,suggestedTip=null))
        assertNull(CardRecovery.combine(zone,historyBefore,historyCrop,true))
    }
}
