package cz.courierledger.trips

import cz.courierledger.db.Warehouse
import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import org.junit.Assert.*
import org.junit.Test

class LiveReaderTest {
    private fun line(s: String, x: Int, y: Int, w: Int) = OcrLine(s,x,y,x+w,y+20,.92f)

    @Test fun labelBindsToItsOwnDashboardCell() {
        val lines = listOf(
            line("Odjetých kol",270,337,120),line("3",315,370,15),
            line("Zbýv. zakázek",110,335,130),line("00:22",435,381,60),
            line("I8",162,370,26),line("44 km",446,265,80),line("Zbývající",430,200,100),
            line("trasa",442,227,75),line("Sklad",120,199,60),line("Liboc",110,265,65)
        )
        val frame = OcrText(lines.joinToString("\n") { it.text },.87,lines)
        assertEquals(18,RouteCheck.expected(frame))
        assertEquals(Warehouse.LIBOC,RouteCheck.warehouse(frame.text))
        assertEquals(44.0,RouteCheck.remainingKm(frame.text)!!,0.0)
        assertEquals(44.0,RouteCheck.remainingKm(frame)!!,0.0)
        assertNull(RouteCheck.expected(frame.copy(lines = lines.filterNot { it.text == "I8" })))
        val votes = ScanVotes()
        assertNull(votes.counter(18))
        assertNull(votes.counter(null))
        assertEquals(18,votes.counter(18))
    }

    @Test fun mileageSupportsCzechDecimalsAndRejectsOtherDashboardFields() {
        for (text in listOf(
            "Zbývající trasa: 44,5 km", "Zbyv. trasa\n44.5km", "Zbýv. vzdál. 44, 5\u00a0KM",
            "Zbýv. zakázek 18 · 44,5 km", "Zbýv. zakázek\n18\n44,5 km",
            "K další 2 km\nZbývající\ntrasa\n44,5 km\nNa sklad 18 km"
        )) assertEquals(text,44.5,RouteCheck.remainingKm(text)!!,0.0)
        assertEquals(18,RouteCheck.expected("Zbýv. zakázek 18 · 44,5 km"))
        for (text in listOf(
            "Zbývající čas 00:28\n3 km", "Zbýv. zakázek 18\nK další 2 km",
            "Zbýv. trasa 32 km/h", "Zbýv. trasa 44,5", "Zbýv. trasa -5 km",
            "Zbýv. trasa 44 km\nZbýv. trasa 45 km", "Zbýv. trasa 5500 km",
            "Trasa 8\n44 km", "Zbýv. trasa\nNa sklad 18 km"
        )) assertNull(text,RouteCheck.remainingKm(text))
    }

    @Test fun mileageBindsToItsOwnCellEvenWithSplitWordsAndOtherKilometres() {
        fun read(lines: List<OcrLine>) = RouteCheck.remainingKm(OcrText("",.9,lines.reversed()))
        val dashboard = listOf(line("Zbýv.",420,210,50),line("trasa",478,211,55),
            line("K další",600,212,90),line("3 km",603,248,69),line("209 km",425,810,82))
        val distance = listOf(line("44,5",436,246,39),line("km",478,247,30))
        assertEquals(44.5,read(dashboard + distance)!!,0.0)
        assertNull(read(dashboard))
        assertNull(read(dashboard + line("Na sklad 18 km",395,247,134)))
        assertNull(read(dashboard + distance + line("27 km",431,255,75)))
        val count = listOf(line("Zbýv. zakázek",65,300,160),line("18",125,335,24))
        assertEquals(44.5,read(count + line("44.5km",158,335,72))!!,0.0)
        assertNull(read(count + line("44.5km",160,615,72)))
        assertNull(read(count + line("44.5km",513,337,72)))
        val words = count + line("44",158,335,20) + line("km",181,336,29)
        assertEquals(18,RouteCheck.expected(OcrText("",.9,words)))
        assertEquals(44.0,read(words)!!,0.0)
        // The text recognizer can emit the unit, count and distance in any order.
        assertEquals(44.0, read(words.reversed())!!, 0.0)
        assertEquals(44.0, read(words.take(1) + words.drop(2) + words[1])!!, 0.0)
        assertNull(RouteCheck.expected(OcrText("",.9,words.filterNot { it.text == "18" })))
    }

    @Test fun countAndKilometresMayBeConfirmedInEitherOrder() {
        val scan = RouteCheck.DashboardScan()
        scan.observe(18,null,0L)
        scan.observe(18,null,200L)
        assertEquals(18,scan.orders)
        assertFalse(scan.ready(200L))
        scan.observe(null,44.5,400L)
        assertFalse(scan.ready(400L))
        scan.observe(null,44.5,600L)
        assertTrue(scan.ready(600L))
        assertEquals(44.5,scan.distance!!,0.0)
        val reverse = RouteCheck.DashboardScan()
        reverse.observe(null,44.5,0L)
        reverse.observe(18,44.5,200L)
        assertFalse(reverse.ready(200L))
        reverse.observe(18,null,400L)
        assertTrue(reverse.ready(400L))
        assertEquals(44.5,reverse.distance!!,0.0)
    }

    @Test fun conflictingMileageDoesNotBlockCountOrSupplyAGuess() {
        val scan = RouteCheck.DashboardScan()
        scan.observe(18,4.5,100L)
        scan.observe(18,44.5,200L)
        scan.observe(null,44.5,300L)
        assertFalse(scan.ready(300L))
        assertTrue(scan.ready(2700L))
        assertEquals(18,scan.orders)
        assertNull(scan.distance)
    }

    @Test fun noisyMergedGridStillUsesFirstCell() {
        val lines = listOf(line("Zbjv. zakézek | Odjetych kol | anu zakézce",109,335,568),
            line("18 3 00:22 00:27",163,369,510))
        val words = listOf(line("Zbjv.",109,335,49),line("zakézek",165,335,77),
            line("Odjetych",268,336,85),line("kol",359,335,28),
            line("18",163,369,27),line("3",320,370,14),
            line("00:22",443,372,71),line("00:27",599,378,72))
        val frame = OcrText("",.8,lines,words)
        assertEquals(18,RouteCheck.expected(frame))
        assertNull(RouteCheck.expected(frame.copy(elements = words.filterNot { it.text == "18" })))
    }

    @Test fun tiltedCameraKeepsAmountOnTipRow() {
        val rows = listOf(
            line("Eva Zkušební",120,270,180),line("Zkušební 25, Praha 10000",120,308,300),
            line("Cena:",120,340,65),line("Dýško:",120,370,65),line("Tašky:",120,400,65),
            line("820,00 Kč",466,363,100),line("45,00 Kč",467,393,100),
            line("A(2) - C(1) - F(1) - (4)",395,421,205))
        val card = FrameReader.cards(OcrText("",.88,rows),true).single()
        assertEquals(4500L,card.tip)
        assertEquals(4,card.bags)
    }

    @Test fun tiltedTwoColumnCardsPreserveNamesPatroAndTipsWithoutBookingIncome() {
        val rows = listOf(
            line("Plánovaný příjezd",180,418,210),line("Objednáno na",500,419,137),
            line("01. 01. 2026 07:10",200,450,178),line("07:00 - 08:00",495,452,140),
            line("▲ Jana Ukázková ›",118,490,196),
            line("Fiktivní 145 / 12, Praha 10000",115,520,320),line("Patro: 2, Zvonek: ABC",116,548,240),
            line("Cena:",120,583,70),line("Dýško:",120,610,68),line("Tašky:",120,640,68),
            line("Typ platby:",120,669,130),line("1 245,00 Kč",477,587,118),
            line("30,00 Kč",512,617,88),line("A(1) - C(0) - F(0) - (1)",380,646,217),
            line("Zaplatit hotově",437,674,156),
            line("Petr Testovací",120,820,170),line("Zahradní 17, Praha 10000",115,851,300),
            line("Dýško: 0,00 Kč",120,912,330),line("Tašky: A(2)-C(1)-F(1)-(4)",120,950,330)
        ).reversed()
        val frame = OcrText(rows.joinToString("\n") { it.text },.84,rows)
        val cards = FrameReader.cards(frame,false)
        assertEquals(2,cards.size)
        assertEquals("Jana Ukázková", cards[0].fullName)
        assertEquals("Fiktivní 145/12, Praha 10000",cards[0].address)
        assertEquals("07:00 – 08:00",cards[0].window)
        assertEquals("2",cards[0].floor)
        assertEquals(3000L,cards[0].suggestedTip)
        assertEquals(listOf(1,4),cards.map { it.bags })
        assertNull(cards[0].tip)
        val stops = RouteCheck.extend(emptyList(),cards,2)
        assertEquals("Testovací",stops[1].lastName)
        assertTrue(stops.all { it.tip == null })
        val checked = RouteCheck.reconcile(stops,FrameReader.cards(frame,true))
        assertEquals(listOf(3000L,0L),checked.map { it.tip })
    }

    @Test fun scrollFiftyCustomersWithChangingEdgesAndRepeatVisits() {
        val all = (1..50).map { Card("Testovací $it",it%5+1,firstName="Jana",lastName="Testovací") }
        val votes = ScanVotes()
        var stops = emptyList<Stop>()
        // No two consecutive frames are equal.
        val frames = (0..50).map { i -> all.subList(maxOf(i-1,0),minOf(i+1,50)) }
        for (frame in frames + frames.reversed())
            stops = RouteCheck.extend(stops,votes.cards(frame,false),60)
        assertEquals(all.map { it.key },stops.map { it.key })
        assertEquals(all.map { it.bags },stops.map { it.bags })
    }

    @Test fun revisitingMiddleOfListFillsGapsAndMissingFields() {
        // The clipped row did not include a count. An explicit zero would be final.
        val a = Card("Dubová 8",UNKNOWN_BAGS)
        val b = Card("Polní 20",3)
        val c = Card("Lesní 14",2)
        val first = RouteCheck.extend(emptyList(),listOf(a,c),3)
        val revised = RouteCheck.extend(first,listOf(a.copy(bags=4,firstName="Eva"),b,c),3)
        assertEquals(listOf(a.key,b.key,c.key),revised.map { it.key })
        assertEquals(4,revised.first().bags)
        assertEquals("Eva",revised.first().firstName)
    }
}
