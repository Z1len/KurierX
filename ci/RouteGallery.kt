package cz.courierledger.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.addresses.*
import cz.courierledger.db.Warehouse
import cz.courierledger.fuel.Geo
import cz.courierledger.fuel.Warehouses
import cz.courierledger.ocr.OcrEngine
import cz.courierledger.ocr.ScreenReader
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import cz.courierledger.trips.*
import java.io.File
import androidx.room.Room
import androidx.lifecycle.viewmodel.compose.viewModel
import cz.courierledger.db.AppDatabase
import cz.courierledger.db.AdvanceEntity
import cz.courierledger.db.DataSource
import cz.courierledger.db.FinancialEntryEntity
import cz.courierledger.db.FinancialType
import cz.courierledger.db.RouteEntity
import cz.courierledger.db.RouteTotals
import cz.courierledger.db.RouteType
import cz.courierledger.db.ShiftEntity
import cz.courierledger.db.ShiftStatus
import cz.courierledger.db.TripDraft
import cz.courierledger.domain.KurierXFeatureStore
import cz.courierledger.domain.ReportSnapshot
import cz.courierledger.domain.buildHistory
import cz.courierledger.portal.PortalPlan
import cz.courierledger.portal.PortalRecord
import cz.courierledger.portal.PortalReview
import cz.courierledger.portal.PortalSession
import cz.courierledger.portal.PortalScreen
import cz.courierledger.security.PinManager
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * CI only. No Firebase credentials, no account, no customer database.
 * This activity is copied into the debug source set only in the isolated gallery job.
 */
class RouteGallery : ComponentActivity() {
    // Reproduce the comparison mock-up through the shipping rate calculator.
    // The last four November days should not count toward December's 26-day comparison.
    private fun reportFixture(): ReportSnapshot {
        val shifts = mutableListOf<ShiftEntity>()
        val rows = mutableListOf<RouteTotals>()
        fun month(month: Int, counts: List<Int>, tips: List<Int>, regions: Set<Int>, hours: List<Int>) {
            counts.forEachIndexed { index, count ->
                if (count == 0) return@forEachIndexed
                val date = LocalDate.of(2026, month, index + 1)
                val id = date.toEpochDay()
                val start = date.atTime(7, 0).atZone(ZoneId.of("Europe/Prague")).toInstant().toEpochMilli()
                val end = start + hours[index] * 3_600_000L
                val region = index + 1 in regions
                shifts += ShiftEntity(id, date.toString(), if (region) 2 else 1, start, end, ShiftStatus.COMPLETE)
                val route = RouteEntity(id, id, date.toString(), if (region) RouteType.REGION else RouteType.OT,
                    Warehouse.LIBOC, startedAt = start, finishedAt = end, confirmed = true)
                rows += RouteTotals(route, count, count, 0, tips[index] * 100L)
            }
        }
        val orders = listOf(32,29,0,33,38,34,27,36,0,32,29,35,39,31,34,0,36,33,42,37,29,33,0,0,38,40)
        val tips = listOf(324,278,0,441,537,320,201,382,0,302,215,412,607,370,454,0,279,397,640,302,218,347,0,0,568,480)
        val regions = setOf(1,5,6,8,12,13,14,17,19,22,25,26)
        val hours = listOf(11,10,0,11,12,11,9,12,0,10,10,11,13,11,12,0,11,11,13,12,10,11,0,0,12,12)
        month(12, orders, tips, regions, hours)
        month(11, listOf(30,0,27,23,29,30,35,0,27,25,0,26,29,34,31,0,25,31,31,0,35,31,23,31,0,31,21,26,0,24),
            listOf(300,0,310,320,280,320,320,0,300,300,0,300,280,270,320,0,300,300,280,0,410,410,300,310,0,280,320,280,0,390),
            setOf(1,4,5,10,12,17,19,23,26), (1..30).map { if (it in setOf(7,14,15,18,21,22,26)) 11 else 10 })
        month(10, orders.map { it * 3 / 4 }, tips, regions, hours)
        val money = listOf(
            FinancialEntryEntity(1L, FinancialType.BONUS, 150_000L, "2026-12-10", "", DataSource.MANUAL),
            FinancialEntryEntity(2L, FinancialType.PENALTY, 35_000L, "2026-12-15", "", DataSource.MANUAL)
        )
        return ReportSnapshot(buildHistory(shifts.sortedByDescending { it.date }, rows, emptyList()),
            emptyList(), emptyList(), money, listOf(AdvanceEntity(1L, 500_000L, "2026-12-05")), emptyList())
    }

    // Synthetic two-line clusters exercise real ML Kit and the shipping reader.
    // No camera permission, customer records or external storage required.
    private val badgeNames = listOf("Eva Testova", "Roman Model", "Jana Vzorova", "Pavel Test")
    private val badgeStreets = listOf("Lipova", "Zahradni", "Polni", "Nova")
    private val badgeTips = listOf(30,0,20,50)
    private fun badgeBitmap(): Bitmap {
        val b = Bitmap.createBitmap(980,1920,Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xff141922.toInt())
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(x: Int, y: Int, s: String, size: Float = 32f, color: Long = 0xffe7efff, bold: Boolean = false) {
            pen.style=Paint.Style.FILL
            pen.color=color.toInt()
            pen.textSize=size
            pen.isFakeBoldText=bold
            c.drawText(s,x.toFloat(),y.toFloat(),pen)
        }
        text(45,55,"Historie zakázek",38f,0xffdcecff,true)
        for (i in 0..3) {
            val y=105+i*452
            text(72,y,"Doručeno v",27f)
            text(610,y,"Objednáno na",27f)
            text(72,y+43,"14. 05. 2026 10:4${8-i}")
            text(610,y+43,"10:00 - 11:00")
            val nameColor=if (i%2==0) 0xfffc8eaa else 0xfff2f7ff
            text(35,y+103,badgeNames[i],37f,nameColor,true)
            text(35,y+152,"${badgeStreets[i]} ${41+i}/2, Testov 10000")
            text(35,y+197,"Patro: 2",28f)
            text(35,y+256,"Cena:")
            text(35,y+299,"Dýško:")
            text(35,y+342,"Tašky:")
            text(35,y+390,"Typ platby:")
            pen.textAlign=Paint.Align.RIGHT
            text(653,y+256,if (i%2==0) "1 585,00 Kč" else "0,00 Kč")
            text(653,y+299,"${badgeTips[i]},00 Kč")
            text(653,y+342,"A(3) - C(2) - F(1) - (6)")
            text(653,y+390,if (i%2==0) "Zaplatit hotově" else "Placeno kartou")
            pen.textAlign=Paint.Align.LEFT
            pen.strokeWidth=5f
            pen.style=Paint.Style.STROKE
            val colors=listOf(0xff74eacc,0xfff5aa2c,0xff0db7ff,0xffff86bf)
            for (n in 0 until 8-i) {
                pen.color=colors[n%4].toInt()
                val x=699f+(n%4)*69f
                val cy=y+252f+(n/4)*63f
                if (n%2==0) {
                    c.drawCircle(x,cy,22f,pen)
                    c.drawLine(x-13,cy,x+13,cy,pen)
                    c.drawLine(x,cy-13,x,cy+13,pen)
                } else {
                    c.drawRoundRect(x-23,cy-19,x+23,cy+19,5f,5f,pen)
                    c.drawLine(x-23,cy-5,x+23,cy-5,pen)
                }
            }
            pen.color=0xff435163.toInt()
            pen.strokeWidth=2f
            c.drawLine(18f,y+416f,961f,y+416f,pen)
        }
        return b
    }

    private suspend fun badgeFixture(): String = withContext(Dispatchers.IO) {
        val image=badgeBitmap()
        val client=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val reader=ScreenReader(client)
            val plan=reader.read(image,wantList=true).cards.map { it.card }
            val checked=reader.read(image,wantList=true,history=true).cards.map { it.card }
            for (cards in listOf(plan,checked)) {
                check(cards.size==4 && cards.indices.all { i ->
                    "${41+i}/2" in cards[i].address && cards[i].fullName==badgeNames[i] && cards[i].bags==6
                }) { "Badge fixture could not read four separate orders: $cards" }
            }
            check(plan.all { it.tip==null })
            check(checked.map { it.tip }==badgeTips.map { it*100L }) { "Badge tips $checked" }
            "KX badge ML Kit passed list and history, 4 names, addresses, bags and tips ${checked.map { it.tip }}"
        } finally {
            client.close()
            image.recycle()
        }
    }

    private fun scannerPreview() {
        val image=badgeBitmap()
        val recent=badgeNames.mapIndexed { i,name ->
            IndexedValue(9-i,Stop("${badgeStreets[i]} ${41+i}/2, Testov 10000",6,badgeTips[i]*100L,
                firstName=name.substringBefore(' '),lastName=name.substringAfter(' ')))
        }
        setContent {
            MaterialTheme(colorScheme=darkColorScheme()) {
                Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xff0c0e12)).safeDrawingPadding()) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement=Arrangement.SpaceBetween) {
                        Text("История заказов",fontSize=18.sp, color=androidx.compose.ui.graphics.Color.White)
                        Text("4 / 10",fontSize=17.sp,color=androidx.compose.ui.graphics.Color(0xffff622c))
                    }
                    LinearProgressIndicator(progress={ .4f },color=androidx.compose.ui.graphics.Color(0xffff622c),modifier=Modifier.fillMaxWidth())
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        androidx.compose.foundation.Image(image.asImageBitmap(),null,modifier=Modifier.matchParentSize())
                        ScannerBoxes(List(4) { i -> ScanBox(28f,160f+i*452,940f,465f+i*452,true) },
                            image.width,image.height,Modifier.matchParentSize())
                        RecentOrdersPanel(recent,true,Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                            .padding(horizontal=10.dp,vertical=6.dp))
                    }
                    Text("✓ Уже учтён №7",color=androidx.compose.ui.graphics.Color(0xff58e3b0), modifier=Modifier.padding(16.dp,6.dp))
                    Text("Веди от новых к старым. Покажи адрес и Dýško вместе.",color=androidx.compose.ui.graphics.Color.White,
                        fontSize=14.sp,modifier=Modifier.padding(16.dp,6.dp))
                    Row(Modifier.padding(16.dp,8.dp), horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Button({},Modifier.weight(1f),colors=ButtonDefaults.buttonColors(containerColor=androidx.compose.ui.graphics.Color(0xff21252b))) { Text("Пауза",color=androidx.compose.ui.graphics.Color.White) }
                        Button({},Modifier.weight(1.25f),colors=ButtonDefaults.buttonColors(containerColor=androidx.compose.ui.graphics.Color(0xffff622c))) { Text("Проверить",color=androidx.compose.ui.graphics.Color.Black) }
                    }
                }
            }
        }
    }

    private suspend fun cameraFixture(): String {
        val b = Bitmap.createBitmap(950,1420,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        canvas.drawColor(0xff141922.toInt())
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {color = android.graphics.Color.WHITE; textSize=31f }
        fun line(x:Int,y:Int,s:String) = canvas.drawText(s,x.toFloat(),y.toFloat(),pen)
        line(60,80,"Zakázky")
        line(47,165,"Sklad"); line(310,165,"Teplota"); line(530,165,"Zbývající trasa")
        line(45,220,"Liboc"); line(310,220,"0,00 °C"); line(570,220,"44 km")
        line(30,310,"Zbýv. zakázek");line(285,310,"Odjetých kol");line(520,310,"Odchylka");line(730,310,"K další")
        line(98,366,"18");line(350,366,"3");line(534,366,"00:22");line(740,366,"00:27")
        for(i in 0..1) {
            val y=460+460*i
            line(60,y,"Plánovaný příjezd"); line(548,y,"Objednáno na")
            line(60,y+48,"01. 01. 2026 21:00");line(548,y+48,"21:00 - 22:00")
            line(60,y+120,if(i==0) "Eva Testova" else "Jan Model")
            line(60,y+165,"Zahradni ${35+i}/2, Praha 10000")
            line(60,y+211,"Patro: 2")
            line(60,y+269,"Cena:");line(625,y+269,"500,00 Kč")
            line(60,y+313,"Dýško:");line(625,y+313,"30,00 Kč")
            line(60,y+357,"Tašky:");line(484,y+357,"A(2) - C(1) - F(1) - (4)")
        }
        val test = File(cacheDir,"generated.png")
        test.outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
        val ocr = OcrEngine(this).recognize(Uri.fromFile(test))
        test.delete()
        val cards = FrameReader.cards(ocr,false)
        val jitter = try { jitterFixture(b) } finally { b.recycle() }
        return buildString {
            appendLine(jitter)
            appendLine(badgeFixture())
            appendLine("KX ML Kit dashboard distance=${RouteCheck.remainingKm(ocr)} km")
            appendLine("KX mileage preserved through draft, start, edit, review and finish, manual correction retained")
            appendLine("KX checked rescan, manual priority and portable mileage snapshot restore")
            appendLine(reacquireFixture())
            appendLine("KX synthetic dashboard counter=${RouteCheck.expected(ocr)} cards=${cards.size} named=${cards.count{it.fullName.isNotBlank()}} bags=${cards.map{it.bags}}")
            appendLine("Names: ${cards.map { it.fullName }}")
            appendLine("Addresses: ${cards.map { it.address }}")
            appendLine("Times: ${cards.map { it.window }}")
            appendLine("Raw fixture: " + ocr.text.replace("\n", " | "))
        }
    }

    // Put the same noisy detections through the old frame-only path and the
    // current live reader. Keep ample spare slots to expose any false additions.
    private fun reacquireFixture(): String {
        val votes = ScanVotes()
        val names = RouteCheck.NameEvidence()
        val live = ListCapture()
        val original = Card("Smyšlená 123/4, Testov 10000", 3, firstName="Eva", lastName="Vzorová")
        val versions = listOf(original, original.copy(address="Smyštená 123/4, Testov 10000"),
            original.copy(address="Smyšlená 123/4, Testov 10008"),
            original.copy(address="Smyšlená 128/4, Testov 10000"))
        var old = emptyList<Stop>()
        var current = emptyList<Stop>()
        fun observe(c: Card?, x: Int) {
            val cards = listOfNotNull(c)
            names.observe(cards)
            old = RouteCheck.extend(old, votes.cards(cards,false), 18, names)
            val located = cards.map { LocatedCard(it, cz.courierledger.ocr.OcrLine(it.address,
                100+x, 600, 800+x, 858, .93f)) }
            current = live.read(current, located, 18, 1080, 1920).rows
        }
        repeat(3) { observe(original,0) }
        repeat(24) { n ->
            repeat(6) { observe(null,0) }
            for (dx in listOf(-55,70,-35,12)) observe(versions[n % versions.size],dx)
            check(current == listOf(original.stop())) { "False addition at cycle $n" }
        }
        check(old.size == 4)
        return "KX dedup replay: 24 reacquisitions of one customer, old=${old.size}, new=${current.size}"
    }

    // Sample the real camera OCR at three horizontal offsets without scrolling.
    // Replay the detections through the same list session, including losses longer
    // than the four-frame voting window. The route has room for 16 false positives.
    private suspend fun jitterFixture(screen: Bitmap): String = withContext(Dispatchers.IO) {
        val width = screen.width
        val height = screen.height
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val reader = ScreenReader(client)
        val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val session = ListCapture()
        var rows = emptyList<Stop>()
        val counts = mutableListOf<Int>()
        fun feed(cards: List<LocatedCard>, times: Int) {
            repeat(times) {
                rows = session.read(rows, cards, 18, width, height).rows
                check(rows.size <= 2) { "Duplicate after ${counts.size} sightings: ${rows.size} rows" }
            }
        }
        try {
            frame.eraseColor(0xff141922.toInt())
            val lost = reader.read(frame, wantList = true).cards
            check(lost.isEmpty())
            val samples = listOf(0, -24, 24).map { dx ->
                frame.eraseColor(0xff141922.toInt())
                canvas.drawBitmap(screen, dx.toFloat(), 0f, null)
                reader.read(frame, wantList = true).cards
            }
            check(samples.all { it.size == 2 }) { "Expected two detections per offset: ${samples.map { it.size }}" }
            for ((i, cards) in listOf(0, 1, 2, 1, 0).map { samples[it] }.withIndex()) {
                if (i > 0) feed(lost, 6)
                feed(cards, 4)
                counts += rows.size
                check(rows.size == 2) { "Lost a customer at sighting ${i+1}: $counts" }
                check("35/2" in rows[0].address && "36/2" in rows[1].address) {
                    "Unexpected saved customers: ${rows.map { it.address }}"
                }
            }
            "KX jitter ML Kit: offsets=0,-24,+24px, 4 gaps x 6 blank frames, saved=$counts, expected=18"
        } finally {
            frame.recycle()
            client.close()
        }
    }

    private suspend fun draftFixture(stops: List<Stop>) = withContext(Dispatchers.IO) {
        val db = Room.inMemoryDatabaseBuilder(applicationContext, AppDatabase::class.java).build()
        try {
            val dao = db.courierDao()
            val store = TripStore(db, KurierXFeatureStore(applicationContext))
            val date = "2026-01-08"
            val shift = dao.insertShift(ShiftEntity(date=date, plannedRings=3, status=ShiftStatus.ACTIVE))
            val km = KurierXFeatureStore(applicationContext)
            km.developerRemoveRouteKm(1L)
            TripInput(Warehouse.LIBOC, null).apply {
                applyDashboard(18, 44.0)
                applyDashboard(18, null)
                check(remainingKm == 44.0)
                applyDashboard(12, null)
                check(count == "12" && remainingKm == null)
                applyDashboard(12, 27.5)
                check(remainingKm == 27.5)
                mileageEdited = true
                remainingKm = 28.0
                applyDashboard(13, 30.0)
                check(count == "13" && remainingKm == 28.0)
            }
            val fresh = TripInput(Warehouse.LIBOC,null).apply {
                count = stops.size.toString()
                rows = stops.take(3)
                remainingKm = 44.5
            }
            fresh.persist(store, fresh.snapshot(shift))
            val saved = checkNotNull(dao.draft(shift))
            check(saved.preparing && saved.expected == stops.size)
            val resumed = TripInput(Warehouse.CHRASTANY,saved)
            check(resumed.rows == stops.take(3) && resumed.remainingKm == 44.5 && resumed.warehouse == Warehouse.LIBOC)
            check(dao.dayOrders(date).isEmpty())
            val repo = cz.courierledger.domain.CourierRepository(db,applicationContext)
            check(runCatching { repo.deleteShift(shift) }.isFailure)
            resumed.count = ""
            resumed.persist(store,resumed.snapshot(shift))
            val noCount = TripInput(Warehouse.LIBOC, checkNotNull(dao.draft(shift)))
            check(!noCount.inList && noCount.count.isEmpty() && noCount.rows == stops.take(3))
            resumed.count = stops.size.toString()
            resumed.rows = stops
            resumed.moveStop(0,1)
            val plan = resumed.snapshot(shift)
            resumed.persist(store,plan)
            val all = TripStore.decode(checkNotNull(dao.draft(shift)))
            check(all[1] == stops[0] && all[0] == stops[1] && all.drop(2) == stops.drop(2))
            resumed.discardPlan(store, shift)
            resumed.persist(store,plan)
            check(dao.draft(shift) == null)
            val replacement = fresh.snapshot(shift).copy(rows=stops)
            fresh.persist(store,replacement)
            store.start(shift, fresh.type, fresh.warehouse, stops.size, stops, fresh.planToken)
            fresh.persist(store,replacement)
            val active = checkNotNull(dao.draft(shift))
            check(!active.preparing && TripStore.decode(active) == stops && TripStore.remainingKm(active) == 44.5)
            check(dao.dayOrders(date).isEmpty())
            check(runCatching { store.rememberReview(active,stops.reversed(),0,false) }.isFailure)
            check(TripStore.decode(checkNotNull(dao.draft(shift))) == stops)
            store.rememberPoints(shift,active.token,mapOf(stops.first().address to Geo(50.01,14.01)))
            store.rememberPoints(shift,"wrong-token",mapOf(stops.first().address to Geo(0.0,0.0)))
            // Exercise a live edit, including stale writes, an encrypted note and a transfer failure.
            val vault = AddressStore.get(applicationContext, null)
            val typo = stops[1].address
            val corrected = stops[1].copy(address = "Testovací 123/2")
            val target = corrected.address
            val pin = AddressPin(PinKind.ENTRANCE, Geo(50.02,14.05))
            vault.change(typo) { Mark(typo, setOf(Flag.WALK), "Gate", listOf(pin)) }
            vault.change(target) { Mark(target, setOf(Flag.PARKING), "Parking") }
            store.rememberPoints(shift, active.token, mapOf(typo to Geo(50.03,14.02)))
            check(runCatching {
                store.correctStop(active, stops, 1, corrected, 0, false) { error("Offline fixture") }
            }.isFailure)
            check(TripStore.decode(checkNotNull(dao.draft(shift))) == stops)
            val updated = store.correctStop(active, stops, 1, corrected, 0, false) {
                vault.correctAddress(typo, target)
            }
            check(updated == TripStore.decode(checkNotNull(dao.draft(shift))) && updated[1].addressEdited)
            check(vault.one(AddressHints.id(typo)) == null)
            val reread = checkNotNull(vault.one(AddressHints.id("Testovaci 123/2")))
            check(reread.pins == listOf(pin) && reread.note == "Parking\nGate")
            check(reread.tags == setOf(Flag.PARKING, Flag.WALK))
            check(runCatching { store.rememberReview(active, stops, 0, true) }.isFailure)
            check(runCatching { store.finish(active, stops.map { it.copy(tip = 2000L) }) }.isFailure)
            store.rememberReview(active,updated,0,true)
            check(TripStore.remainingKm(checkNotNull(dao.draft(shift))) == 44.5)
            val checked = updated.map { it.copy(tip = 2000L) }
            val savedId = TripStore(db, KurierXFeatureStore(applicationContext)).finish(active,checked)
            check(km.routeKm(savedId) == 44.5)
            check(runCatching { store.finish(active,checked) }.isFailure)
            km.setRouteKm(savedId, 45.25)
            dao.audit(cz.courierledger.db.AuditLogEntity(action="ROUTE_KM_PENDING", entityType="Route",
                entityId=savedId.toString(), oldValue=null, newValue="44.5", source=DataSource.OCR))
            store.syncMileage()
            check(km.routeKm(savedId) == 45.25)
            val portable = km.portableMileage()
            km.setRouteKm(savedId, 20.0)
            km.setRouteKm(999L, 15.0)
            km.restoreMileage(portable)
            check(km.routeKm(savedId) == 45.25 && km.routeKm(999L) == null)
            check(runCatching { km.restoreMileage("""{"1":-7}""") }.isFailure)
            check(km.routeKm(savedId) == 45.25)
            km.developerRemoveRouteKm(savedId)
            val delivery = dao.ordersForRoute(savedId).first { it.rawAddress == stops.first().address }
            check(delivery.latitude == 50.01 && delivery.longitude == 14.01)
            val changed = dao.ordersForRoute(savedId).single { it.rawAddress == target }
            check(changed.latitude != 50.03 && changed.longitude != 14.02)
            val correctedAgain = "Testovací 123/3"
            repo.updateCustomerOrder(changed.id, "Test", "Example", correctedAgain, changed.packages,
                changed.tipHellers, target, null, true)
            check(dao.order(changed.id)?.rawAddress == correctedAgain)
            check(dao.customer(changed.customerId)?.displayAddress == correctedAgain)
            check(vault.one(AddressHints.id(target)) == null)
            check(vault.one(AddressHints.id(correctedAgain))?.note == reread.note)
            check(dao.draft(shift) == null)
            // Use an isolated preferences namespace for an activated courier.
            val addressStore = AddressStore.get(applicationContext,"gallery-user")
            check(addressStore.mapsAllowed.value && addressStore.enabled.value)
            addressStore.allowReads(false)
            addressStore.allowMaps(false)
            AddressStore.get(applicationContext,null)
            val reopened = AddressStore.get(applicationContext,"gallery-user")
            check(!reopened.mapsAllowed.value && !reopened.enabled.value)
        } finally { db.close() }
    }

    // Exercise the file-backed, encrypted Room path, including cold subscriptions after
    // reopening. A unique name and transient key keep this separate from the app database.
    private suspend fun coldDraftFixture(stops: List<Stop>): String = withContext(Dispatchers.IO) {
        System.loadLibrary("sqlcipher")
        val name = "gallery-${java.util.UUID.randomUUID()}.db"
        val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        suspend fun <T> opened(test: suspend (AppDatabase, TripStore) -> T): T {
            val db = Room.databaseBuilder(applicationContext, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_4_5)
                .openHelperFactory(SupportOpenHelperFactory(key.copyOf())).build()
            return try { test(db, TripStore(db, KurierXFeatureStore(applicationContext))) } finally { db.close() }
        }
        val date = "2026-01-08"
        try {
            val (shift, prior, original) = opened { db, store ->
                val dao = db.courierDao()
                val id = dao.insertShift(ShiftEntity(date=date, plannedRings=3, status=ShiftStatus.ACTIVE))
                val first = listOf(Stop("Test 1", bags=2, firstName="Test"))
                store.start(id, RouteType.OT, Warehouse.LIBOC, first.size, first)
                val route = store.finish(checkNotNull(dao.draft(id)), listOf(first.single().copy(tip=1200L)))
                // This is the 2.5.3 on-disk contract, independent of the current writer.
                val legacy = TripDraft(id, java.util.UUID.randomUUID().toString(), RouteType.REGION,
                    Warehouse.LIBOC, 8, 0L,
                    """[{"address":"Test 2","bags":3,"firstName":"Test","remainingKm":44,"selected":0,"review":false}]""")
                dao.insertDraft(legacy)
                dao.insertCalendar(cz.courierledger.db.CalendarEntryEntity(date=date,plannedStartMinutes=420,plannedRings=3))
                // Simulate the populated schema from 2.5.5 in this disposable database only.
                val old=db.openHelper.writableDatabase
                for ((table,columns) in mapOf("calendar_entries" to listOf("accountUid","importRequestId"),
                    "routes" to listOf("accountUid"),"orders" to listOf("deliveryFloor","deliveryWindow","latitude","longitude")))
                    for(column in columns) old.execSQL("ALTER TABLE $table DROP COLUMN $column")
                old.execSQL("PRAGMA user_version=4")
                Triple(id, route, legacy)
            }
            suspend fun restored(store: TripStore): TripDraft =
                checkNotNull(withTimeout(10_000L) { store.observe(shift).first() })
            val second = opened { db, store ->
                val saved = restored(store)
                check(db.openHelper.readableDatabase.version == 5)
                check(db.courierDao().calendarForDate(date).single().accountUid==null)
                check(db.courierDao().route(prior)?.accountUid==null)
                check(db.courierDao().ordersForRoute(prior).single().tipHellers==1200L)
                check(db.courierDao().sharedRoutes("unrelated-user").first().isEmpty())
                check(saved == original && saved.preparing)
                val resumed = TripInput(Warehouse.CHRASTANY, saved)
                check(resumed.count == "8" && resumed.remainingKm == 44.0 && resumed.planToken == saved.token)
                check(resumed.rows == listOf(Stop("Test 2", bags=3, firstName="Test")))
                val queued = resumed.snapshot(shift)
                resumed.discardPlan(store, shift)
                resumed.persist(store, queued)
                check(resumed.rows.isEmpty() && db.courierDao().draft(shift) == null)
                resumed.count = stops.size.toString()
                resumed.rows = stops
                resumed.persist(store, resumed.snapshot(shift))
                check(resumed.planToken != original.token)
                resumed.planToken
            }
            val live = opened { db, store ->
                val saved = restored(store)
                val resumed = TripInput(Warehouse.CHRASTANY, saved)
                check(saved.preparing && resumed.planToken == second && resumed.rows == stops)
                // A stale screen still holds the old token and an unrelated list.
                // Neither attempted action may remove or start the current scan.
                val stale = TripInput(Warehouse.LIBOC, original)
                val different = stops.map { it.copy(address = "Test 90") }
                stale.rows = different
                // An in-memory scan with a stale ID cannot hide or overwrite a different saved trip.
                val resolver = TripInputs()
                val visibleScan = resolver.bind(shift, Warehouse.LIBOC, original).input
                visibleScan.rows = different
                check(resolver.bind(shift, Warehouse.LIBOC, saved).input.rows == stops)
                check(resolver.interrupted === visibleScan)
                resolver.resolveInterruption(true)
                check(resolver.interrupted === visibleScan)
                check(!stale.persist(store, stale.snapshot(shift)))
                check(runCatching { store.start(shift, stale.type, stale.warehouse, different.size,
                    different, stale.planToken) }.exceptionOrNull() is DraftChanged)
                check(db.courierDao().draft(shift) == saved)
                check(runCatching { stale.discardPlan(store, shift) }.exceptionOrNull() is DraftChanged)
                check(db.courierDao().draft(shift) == saved)
                val inputs = TripInputs()
                val visible = inputs.bind(shift, Warehouse.CHRASTANY, saved)
                check(visible.active == null)
                visible.input.depart(store, shift)
                val started = restored(store)
                check(!started.preparing && TripStore.decode(started) == stops)
                // Keep the 2.5.3 screen at its prior snapshot after the SQL transaction.
                val startError = runCatching { store.start(shift, resumed.type, resumed.warehouse,
                    stops.size, stops, resumed.planToken) }.exceptionOrNull()
                val deleteError = runCatching { resumed.discardPlan(store, shift) }.exceptionOrNull()
                check(startError == null && started.token == saved.token)
                check(deleteError is DraftChanged)
                check(runCatching { store.discard(saved) }.exceptionOrNull() is DraftChanged)
                val bound = inputs.bind(shift, Warehouse.CHRASTANY, restored(store))
                check(bound.active == started && bound.input !== visible.input)
                check(bound.input.rows == stops && inputs.interrupted == null)
                check(inputs.bind(shift, Warehouse.CHRASTANY, started).input === bound.input)
                check(db.courierDao().draft(shift) == started)
                started
            }
            opened { db, store ->
                val active = restored(store)
                check(active == live)
                val resolver = TripInputs()
                val old = resolver.bind(shift, Warehouse.LIBOC, original)
                check(resolver.bind(shift, Warehouse.LIBOC, active).active == active)
                check(resolver.interrupted === old.input)
                store.discard(active)
                check(db.courierDao().draft(shift) == null)
                val empty = resolver.bind(shift, Warehouse.LIBOC, null)
                check(empty.active == null && empty.input.rows.isEmpty())
                resolver.resolveInterruption(true)
                check(empty.input.rows == old.input.rows && resolver.interrupted == null)
                check(empty.input.planToken != original.token)
            }
            opened { db, store ->
                val dao = db.courierDao()
                check(withTimeout(10_000L) { store.observe(shift).first() } == null)
                check(dao.activeShift()?.id == shift && dao.routesForShift(shift).single().id == prior)
                val order = dao.dayOrders(date).single()
                check(order.routeId == prior && order.tipHellers == 1200L && order.packages == 2)
            }
            "KX SQLCipher: migrated 4 to 5, retained calendar and 1200 minor units, old data unassigned, restored v2.5.3 draft, resumed repeated start without timer reset, deleted, rejected stale actions, departed, discarded active trip, preserved shift and prior delivery"
        } finally {
            key.fill(0)
            applicationContext.deleteDatabase(name)
        }
    }

    // Measure the local step separately from GPS, rendering and the routing service.
    private suspend fun previewFixture(): String = withContext(Dispatchers.IO) {
        val finder = cz.courierledger.fuel.Finder(applicationContext)
        val times = mutableListOf<Long>()
        repeat(5) {
            val started = android.os.SystemClock.elapsedRealtimeNanos()
            try {
                finder.search(Geo(50.06,14.35),listOf("50.07,14.40"),setOf("EuroOil","RobinOil")) { r ->
                    check(r.items.isNotEmpty() && r.items.all { it.addedSeconds == null })
                    times += (android.os.SystemClock.elapsedRealtimeNanos() - started)/1000L
                    throw kotlinx.coroutines.CancellationException("Local preview received")
                }
            } catch (_: kotlinx.coroutines.CancellationException) { }
        }
        check(times.size == 5)
        "KX FuelFinder local preview only (microseconds) " + times.joinToString()
    }

    // Drive the shipping composables, not a local Boolean standing in for departure.
    private fun draftScreen(mode: String) {
        AddressStore.get(applicationContext,null).allowMaps(false)
        val local = Room.inMemoryDatabaseBuilder(applicationContext, AppDatabase::class.java).build()
        val repo = cz.courierledger.domain.CourierRepository(local,applicationContext)
        setContent {
            val model: MainViewModel = viewModel(factory = MainViewModel.Factory(repo))
            var shift by remember { mutableStateOf<ShiftEntity?>(null) }
            var home by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                val id = repo.startShift(java.time.LocalDate.now())
                val row = TripDraft(id, java.util.UUID.randomUUID().toString(), RouteType.OT,
                    Warehouse.LIBOC, if (mode == "partial") 8 else 1, 0L,
                    """[{"address":"Test 20","bags":3,"firstName":"Test","remainingKm":44,"selected":0,"review":false}]""")
                if (mode == "correct") {
                    AddressStore.get(applicationContext, null).change("estovací 20") {
                        Mark("estovací 20", setOf(Flag.WALK), "Entrance")
                    }
                    repo.dao.insertDraft(row.copy(stopsJson = row.stopsJson.replace("Test 20", "estovací 20")
                        .replace("\"firstName\":\"Test\"", "\"firstName\":\"Eva\",\"lastName\":\"Vzorová\"")))
                } else repo.dao.insertDraft(row)
                shift = repo.dao.activeShift()
            }
            MaterialTheme(colorScheme=AppDarkColors) {
                val current = shift ?: return@MaterialTheme
                val bound = rememberTripBinding(repo.trips, model.tripInputs, current.id, Warehouse.LIBOC)
                    ?: return@MaterialTheme
                val input = bound.input
                LaunchedEffect(bound.active, input.rows) {
                    if (mode == "correct" && input.rows.singleOrNull()?.address == "Testovací 20") {
                        val draft = checkNotNull(repo.dao.draft(current.id))
                        check(TripStore.decode(draft).single().address == "Testovací 20")
                        val store = AddressStore.get(applicationContext, null)
                        check(store.one(AddressHints.id("estovací 20")) == null)
                        check(store.one(AddressHints.id("Testovaci 20"))?.note == "Entrance")
                        File(filesDir, "kx-address").writeText("corrected")
                    }
                    if (bound.active != null) {
                        check(repo.dao.draft(current.id)?.startedAt == bound.active.startedAt)
                        File(filesDir,"kx-started").writeText("in-route")
                    } else if (input.rows.isEmpty()) {
                        kotlinx.coroutines.delay(750L)
                        check(repo.dao.draft(current.id) == null)
                        check(repo.dao.activeShift()?.id == current.id)
                        check(repo.dao.routesForShift(current.id).isEmpty())
                        File(filesDir,"kx-removed-" + mode).writeText("cleared")
                    }
                }
                Scaffold { pad ->
                    Box(Modifier.fillMaxSize().padding(pad)) {
                        if (home) HomeScreen(repo,MainUiState(activeShift=current,displayShift=current),model,
                            developerUnlocked=false, onBook={}, onOpenScanner={home=false}, onDeveloperUnlocked={},
                            onCalendar={},onFuel={},input=input,activeTrip=bound.active)
                        else TripScreen(repo,current,bound.active,input,{}, {home=true},1)
                    }
                }
            }
        }
    }

    // The production UI, repository and trip lifecycle with an isolated set of demo deliveries.
    private fun closedRoutesScreen() {
        val db = Room.inMemoryDatabaseBuilder(applicationContext, AppDatabase::class.java).build()
        val repo = cz.courierledger.domain.CourierRepository(db, applicationContext)
        val manager = cz.courierledger.security.LicenseManager(applicationContext)
        val distances = KurierXFeatureStore(applicationContext)
        setContent {
            val model: MainViewModel = viewModel(factory = MainViewModel.Factory(repo))
            val state by model.state.collectAsState()
            var tab by remember { mutableStateOf(Tab.HOME) }
            val menu = androidx.compose.foundation.lazy.rememberLazyListState()
            val empty = remember { TripInput(Warehouse.LIBOC, null) }
            val scanned = remember {
                TripInput(Warehouse.LIBOC, null).apply {
                    count = "18"
                    type = RouteType.REGION
                    remainingKm = 44.5
                }
            }
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) {
                    val today = LocalDate.now()
                    val yesterday = today.minusDays(1).toString()
                    val dao = repo.dao
                    val now = System.currentTimeMillis()
                    val previous = dao.insertShift(ShiftEntity(date = yesterday, plannedRings = 1,
                        startedAt = now - 86_400_000, endedAt = now - 82_800_000, status = ShiftStatus.COMPLETE))
                    val oldId = dao.insertRoute(RouteEntity(shiftId = previous, routeDate = yesterday,
                        routeType = RouteType.EXPRESS, warehouse = Warehouse.LIBOC, confirmed = true, finishedAt = now - 82_800_000))
                    distances.setRouteKm(oldId, 17.0)
                    val shift = dao.insertShift(ShiftEntity(date = today.toString(), plannedRings = 4,
                        startedAt = today.atTime(7, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                        status = ShiftStatus.ACTIVE))
                    val deleted = dao.insertRoute(RouteEntity(shiftId = shift, routeDate = today.toString(),
                        routeType = RouteType.OT, warehouse = Warehouse.LIBOC, confirmed = true, finishedAt = now, deletedAt = now))
                    distances.setRouteKm(deleted, 87.0)
                    suspend fun close(type: RouteType, size: Int, km: Double) {
                        val input = TripInput(Warehouse.LIBOC, null)
                        input.count = size.toString()
                        input.type = type
                        input.remainingKm = km
                        check(input.persist(repo.trips, input.snapshot(shift)))
                        val afterScan = TripInput(Warehouse.LIBOC, checkNotNull(dao.draft(shift)))
                        check(afterScan.remainingKm == km && afterScan.rows.isEmpty())
                        afterScan.rows = List(size) { i -> Stop("Testovací ${i+1}", 3, firstName = "Eva", lastName = "Vzorová") }
                        afterScan.depart(repo.trips, shift)
                        val draft = checkNotNull(dao.draft(shift))
                        check(TripStore.remainingKm(draft) == km)
                        val id = repo.trips.finish(draft, afterScan.rows.map { it.copy(tip = 2000L) })
                        check(distances.routeKm(id) == km)
                    }
                    close(RouteType.OT, 7, 22.0)
                    close(RouteType.REGION, 12, 44.5)
                }
            }
            MaterialTheme(colorScheme = AppDarkColors) {
                Scaffold(bottomBar = { KurierNavigation(tab) { tab = it } }) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        when (tab) {
                            Tab.MORE -> MoreScreen(repo, 0, false, manager, cz.courierledger.security.LicenseState.Loading,
                                onDeveloperUnlocked = {}, onStartTutorial = {}, menuList = menu)
                            Tab.TRIP -> TripScreen(repo, state.activeShift, null, scanned, {}, { tab = Tab.HOME }, 3)
                            else -> HomeScreen(repo, state, model, false, {}, { tab = Tab.TRIP }, {}, {}, {}, empty, null)
                        }
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val updatePage = intent.getStringExtra("update260")
        if (updatePage != null) {
            val db = Room.inMemoryDatabaseBuilder(applicationContext, AppDatabase::class.java).build()
            val repo = cz.courierledger.domain.CourierRepository(db,applicationContext)
            val clock = ShiftClock(applicationContext)
            val sid = 920600L
            val origin = 1_800_000_000_000L
            clock.nextSimple = false
            clock.begin(sid,origin)
            check(clock.ramp(sid,origin+18*60_000L) == null)
            val draft = TripDraft(sid,"update-260",RouteType.OT,Warehouse.LIBOC,1,
                origin+40*60_000L,"[]")
            clock.arrive(draft,origin+190*60_000L)
            clock.arrive(draft,origin+208*60_000L)
            check(ShiftClock(applicationContext).live(sid,draft).arrival == origin+190*60_000L)
            clock.finish(draft,920601L)
            clock.queue(sid,origin+220*60_000L)
            val saved = ShiftClock(applicationContext).read(sid,920601L)
            check(listOf(saved.waiting,saved.loading,saved.outside,saved.between(clock.live(sid).queue))
                .map { requireNotNull(it)/60_000L } == listOf(18L,22L,150L,30L))
            clock.nextSimple = true
            check(!clock.simple(sid))
            clock.begin(sid+1,origin)
            check(ShiftClock(applicationContext).simple(sid+1))
            check(clock.live(sid+1).values.all { it == null })
            clock.nextSimple = false
            profilePrefs(applicationContext,"update-260").edit().clear().commit()
            val reactions = CourierReactions(applicationContext,"update-260")
            reactions.chooseHumor(true)
            check(reactions.enabled)
            reactions.queue(sid,origin)
            val count = reactions.history.size
            reactions.dismiss()
            CourierReactions(applicationContext,"update-260").queue(sid,origin)
            check(CourierReactions(applicationContext,"update-260").history.size == count)
            reactions.chooseHumor(false)
            reactions.queue(sid+1,origin)
            check(reactions.pending == null)
            check(reactions.history.size == count+1)
            File(filesDir,"update260.txt").writeText("KX 2.6.0 stage restore, 220 minute timeline, mode isolation, persistent reaction deduplication passed")
            setContent {
                MaterialTheme(colorScheme = AppDarkColors) {
                    Surface(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalReactions provides reactions) {
                            when(updatePage) {
                                "profile" -> ProfileScreen(repo,{}) { ReactionHistory() }
                                "months" -> MyMonthsScreen(repo) {}
                                "settings" -> Column(Modifier.padding(16.dp)) { ShiftModeSettings();ReactionSettings() }
                                else -> Text("KurierX 2.6.0 checks passed")
                            }
                        }
                    }
                }
            }
            return
        }
        if (intent.getBooleanExtra("scannerPreview",false)) {
            scannerPreview()
            return
        }
        if (intent.getBooleanExtra("closedRoutes", false)) {
            closedRoutesScreen()
            return
        }
        val lesson = intent.getStringExtra("portalLesson")
        if (lesson != null) {
            // Only synthetic records on the disposable emulator, rendered by production composables.
            val owner = "guide-preview"
            val day = LocalDate.of(2025, 11, 13)
            fun noon(d: LocalDate) = d.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val time = noon(day)
            val start = PortalRecord(day.minusDays(1), mapOf("orders_month" to PortalReview.Reading("180", time, false)), false)
            val end = PortalRecord(day, mapOf("orders_month" to PortalReview.Reading("212", noon(day.plusDays(1)), false)), false)
            val shift = ShiftEntity(1L, day.toString(), 1, time - 1000, time, ShiftStatus.COMPLETE)
            val route = RouteEntity(1L, 1L, day.toString(), RouteType.OT, Warehouse.LIBOC,
                startedAt = time - 1000, finishedAt = time, confirmed = true, accountUid = owner)
            val report = ReportSnapshot(buildHistory(listOf(shift), listOf(RouteTotals(route, 29, 29, 0, 0L)), emptyList()),
                emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
            val data = PortalData(owner, ReportsState(report), if (lesson == "opening") listOf(start) else listOf(end, start), false)
            PortalSession.bind(this, owner)
            if (lesson in setOf("review", "plan", "running")) {
                val id = checkNotNull(PortalSession.starting(owner))
                PortalSession.started(id)
                if (lesson == "plan") {
                    PortalSession.observed(id, emptyMap(), time, listOf(
                        PortalPlan.Block(day, 390, 3, "L"), PortalPlan.Block(day.plusDays(2), 480, 4, "CH"),
                        PortalPlan.Block(day.plusDays(3), 420, 2, "HP")))
                } else {
                    PortalSession.observed(id, mapOf("orders_month" to "180", "karma" to "+3.0", "rating" to "4.85",
                        "blocks" to "8 / 20", "tips" to "2430 Kč", "bonuses" to "800 Kč",
                        "penalties" to "-100 Kč"), time)
                }
                if (lesson != "running") PortalSession.ended(id, "Распознавание остановлено.")
            }
            setContent {
                MaterialTheme(colorScheme = AppDarkColors) {
                    Scaffold(bottomBar = { KurierNavigation(Tab.MORE) {} }) { pad ->
                        CompositionLocalProvider(LocalPortal provides data) {
                            Box(Modifier.fillMaxSize().padding(pad)) {
                                var guide by remember { mutableStateOf(false) }
                                if (lesson == "result" || lesson == "opening")
                                    PortalComparison(cz.courierledger.domain.ReportWindow(day.withDayOfMonth(1), day))
                                else PortalScreen(owner, {}, onGuide = { guide = true }, savePlan = { 0 }) {}
                                if (guide) CourierGuide({ guide = false }, { guide = false }, openPortal = true)
                            }
                        }
                    }
                }
            }
            return
        }
        if (intent.getBooleanExtra("portalReport", false)) {
            val report = reportFixture()
            val until = LocalDate.of(2026, 11, 26)
            val at = until.plusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val row = cz.courierledger.portal.PortalReview.Reading("581", at, false)
            val record = cz.courierledger.portal.PortalRecord(until, mapOf("orders_month" to row), false)
            val first = until.withDayOfMonth(1)
            val firstAt = first.plusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val opening = PortalRecord(first, mapOf("orders_month" to PortalReview.Reading("30", firstAt, false)), false)
            val data = PortalData("fixture", ReportsState(report), listOf(record, opening), false)
            setContent {
                val open by cz.courierledger.portal.PortalSession.navigation.collectAsState()
                MaterialTheme(colorScheme = AppDarkColors) {
                    Scaffold(bottomBar = { KurierNavigation(Tab.STATS) {} }) { pad ->
                        CompositionLocalProvider(LocalPortal provides data) {
                            Box(Modifier.fillMaxSize().padding(pad)) {
                                if (open) cz.courierledger.portal.PortalScreen("fixture", {
                                    cz.courierledger.portal.PortalSession.routed()
                                }) else PortalComparison(cz.courierledger.domain.ReportWindow(until.withDayOfMonth(1), until))
                            }
                        }
                    }
                }
            }
            return
        }
        if (intent.getBooleanExtra("reports", false)) {
            val report = reportFixture()
            val today = LocalDate.of(2026, 12, 26)
            setContent {
                MaterialTheme(colorScheme = AppDarkColors) {
                    Scaffold(bottomBar = { KurierNavigation(Tab.STATS) {} }) { pad ->
                        Box(Modifier.fillMaxSize().padding(pad)) {
                            ReportsDashboard(report, today)
                        }
                    }
                }
            }
            return
        }
        if (intent.getBooleanExtra("moreScroll",false)) {
            val asOwner = intent.getBooleanExtra("previewOwner", false)
            val db = Room.inMemoryDatabaseBuilder(applicationContext, AppDatabase::class.java).build()
            val repo = cz.courierledger.domain.CourierRepository(db,applicationContext)
            val manager = cz.courierledger.security.LicenseManager(applicationContext)
            setContent {
                val position = androidx.compose.foundation.lazy.rememberLazyListState()
                var guide by remember { mutableStateOf(false) }
                MaterialTheme(colorScheme = AppDarkColors) {
                    Scaffold(bottomBar = { KurierNavigation(Tab.MORE) {} }) { pad ->
                        Box(Modifier.fillMaxSize().padding(pad)) {
                            MoreScreen(repo, 0, false, manager, if(asOwner) cz.courierledger.security.LicenseState.Owner else cz.courierledger.security.LicenseState.Loading,
                                onDeveloperUnlocked = {}, onStartTutorial = {guide=true}, menuList = position)
                            if(guide) CourierGuide({guide=false},{guide=false})
                        }
                    }
                }
            }
            return
        }
        val testDraft = intent.getStringExtra("draftLifecycle")
        if (testDraft == "partial" || testDraft == "depart" || testDraft == "correct") {
            draftScreen(testDraft)
            return
        }
        val fixturePin = intent.getStringExtra("fixturePin")
        if (fixturePin != null) {
            // Only available on a fresh synthetic debug emulator.
            val pin = PinManager(applicationContext)
            check(!pin.hasPin())
            pin.setPin(fixturePin)
            setContent {
                MaterialTheme(colorScheme=AppDarkColors) {
                    var unlocked by remember { mutableStateOf(false) }
                    var confirmed by remember { mutableStateOf(false) }
                    val authorize = rememberDeveloperAccess(unlocked, { unlocked = true })
                    Text(if (confirmed) "Synthetic confirmation" else "Synthetic shift")
                    LaunchedEffect(Unit) { authorize("Удаление смены") { confirmed = true } }
                    LaunchedEffect(confirmed,unlocked) {
                        if (confirmed && unlocked) File(filesDir,"pin-fixture").writeText("same-screen")
                    }
                }
            }
            return
        }
        val stops = listOf("K metru 2","Hábova 7","Sluneční náměstí 12","Petržílkova 18",
            "K Hájům 4","K Hájům 4","Plzeňská 26","Radlická 3").mapIndexed { i,name ->
            Stop(name, listOf(3,6,5,9,7,4,6,3)[i], firstName="Test", lastName="№ ${i+1}",
                window=if(i<4) "07:00 – 08:00" else "08:00 – 09:00",floor=if(i==3)"4" else "")
        }
        val coords=listOf(Geo(50.0462,14.2898),Geo(50.0486,14.3079),Geo(50.0501,14.3429),
            Geo(50.0521,14.3496),Geo(50.0534,14.3581),Geo(50.0534,14.3581),Geo(50.0707,14.3742),Geo(50.0687,14.4022))
        val flags = listOf(setOf(Flag.HOUSE),setOf(Flag.FLATS,Flag.LIFT),emptySet(),
            setOf(Flag.FLATS,Flag.NO_LIFT,Flag.WALK),setOf(Flag.PARKING),setOf(Flag.PARKING),setOf(Flag.LIFT),setOf(Flag.FLATS))
        val detail=listOf(AddressPin(PinKind.ENTRANCE,Geo(50.05216,14.34956)),AddressPin(PinKind.PARKING,Geo(50.05165,14.34853)))
        val hints=stops.indices.associate { i -> stops[i].address to RouteHint(coords[i],flags[i],
            pins=if(i==3)detail else emptyList(),mapsAllowed=true,source="Пример") } +
            (Warehouses.addresses.getValue(Warehouse.CHRASTANY) to RouteHint(point=Geo(50.0501,14.2635),mapsAllowed=true))
        val input = TripInput(Warehouse.CHRASTANY,null).apply { rows=stops;count=rows.size.toString();selected=3 }
        setContent {
            LaunchedEffect(Unit) {
                val report = runCatching {
                    draftFixture(stops)
                    coldDraftFixture(stops) + "\n" + previewFixture() + "\n" + cameraFixture()
                }.getOrElse { it.stackTraceToString() }
                val tmp = File(filesDir, "fixture.tmp")
                tmp.writeText(report)
                check(tmp.renameTo(File(filesDir, "fixture.txt")))
            }
            var active by remember { mutableStateOf(false) }
            var home by remember { mutableStateOf(true) }
            val repo = remember {
                val local = Room.inMemoryDatabaseBuilder(applicationContext,AppDatabase::class.java).build()
                cz.courierledger.domain.CourierRepository(local,applicationContext)
            }
            val model: MainViewModel = viewModel(factory = MainViewModel.Factory(repo))
            val shift = remember { ShiftEntity(id=1L, date=java.time.LocalDate.now().toString(),
                plannedRings=4, status=ShiftStatus.ACTIVE, startedAt=System.currentTimeMillis()-5_400_000L) }
            MaterialTheme(colorScheme=AppDarkColors) {
                Scaffold(bottomBar={KurierNavigation(if (home) Tab.HOME else Tab.TRIP){}}) { pad ->
                    Box(Modifier.fillMaxSize().padding(pad)) {
                        if (home) HomeScreen(repo,MainUiState(activeShift=shift,displayShift=shift),model,
                            developerUnlocked=false, onBook={}, onOpenScanner={home=false}, onDeveloperUnlocked={},
                            onCalendar={},onFuel={},input=input,activeTrip=null)
                        else RouteBoard(input,active,1,null,false,{},{home=true},{},{},{active=true},{},hints)
                    }
                }
            }
        }
    }
}
