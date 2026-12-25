package cz.courierledger.trips

import cz.courierledger.ocr.OcrText
import cz.courierledger.ocr.OcrLine
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

internal data class LocatedCard(val card: Card, val box: OcrLine)

object FrameReader {
    private val address = Regex("""(?iu)^[\p{L}\d][\p{L}\d .’'/-]{0,70}\s+\d{1,5}[a-z]?(?:/\d{1,5}[a-z]?)?(?:\s*,.*|\s+\p{L}.*\d{3}\s?\d{2})?$""")
    private val exclude = Regex("""(?iu)^(?:praha\s*\d|zak[aá]zk|odjet|odchylka|teplota|zb[yýj]v|sklad|pl[aá]nov|navigovat|liboc\b|objedn|doru|ta[sš]k|patro|cena|d[yý][sš]ko|rampa|cargo|platba|poschod|zb[yý]v|vchod|zvonek|id\b|telefon|v[aá]ha|[cč][ií]slo|bal[ií][ck]|kur[yý]r|sou[cč]et|typ platby|placeno|historie|seznam|vyzved|trasa\b|pozn[aá]m|nakl[aá]d|celkem|z[aá]kazn[ií]k)""")
    private val bagLabel = Regex("""(?iu)\bta[sšd][kķ][yauei]?\s*[:.]?\s*""")
    private val category = Regex("""(?iu)\b[ACF]\s*\(\s*(\d{1,3})\s*\)""")
    private val total = Regex("""(?:=\s*\(?|[-–—]\s*\(\s*)(\d{1,3})\s*\)?""")
    private val floor = Regex("""(?iu)\bpatro\s*[:.]?\s*([^,;]{1,60})""")
    private val money = Regex("""(?iu)\bd[yý][sš8][kķ][o0]\s*[:.]?\s*(\d{1,5}(?:[.,]\d{1,2})?)\s*(?:K[cčeé]|CZK)(?![\p{L}\d])""")
    private val postal = Regex("""\s+\d{3}\s?\d{2}$""")
    private val continuation = Regex("""^\d{1,5}[a-zA-Z]?(?:/\d{1,5}[a-zA-Z]?)?\s*,.*""")
    private val clock = Regex("""\b\d\d?:\d\d\b""")
    private val deliveryTime = Regex("""(?iu)doru[cč]eno\s*(?:v\s*)?:?\s*([01]?\d|2[0-3]):([0-5]\d)""")
    private val window = Regex("""\b((?:[01]?\d|2[0-3]):[0-5]\d)\s*[-–—]\s*((?:[01]?\d|2[0-3]):[0-5]\d)\b""")
    private val noise = Regex("""^[^0-9\p{L}]+|[>›»•|]+$""")
    private val spaces = Regex("""\s+""")
    private val rowNumber = Regex("""^(?:#?\d{1,3}[.)]?\s+|[AΔ]\s+(?=\p{L}+\s+\p{L}+))""")
    private val spacedSlash = Regex("""(\d)\s*/\s*(\d)""")
    private val grid = Regex("""(?iu)zb[yýij]v.*zak[aáeé]zek|odjet[yý]ch\s*kol|odchylka od""")
    private val visualHistory = Regex("""(?iu)doru[cč]eno\s*v\b.{0,30}?(?:\d{1,2}[. ]+\d{1,2}[. ]+\d{4}\s+)(\d{1,2}:\d{2})""")
    private val trailingControl = Regex("""\s+[>›»•|}\]]+.*$""")
    private val customer = Regex("""[\p{L}][\p{L}.'’\-]*(?:\s+[\p{L}][\p{L}.'’\-]*){0,5}""")

    // Use only explicitly labelled completion times. Objednáno is the time of ordering.
    private fun outsideRun(header: String, startedAt: Long, now: Long): Boolean {
        if (startedAt <= 0L) return false
        val time = deliveryTime.findAll(header).lastOrNull() ?: return false
        val minute = time.groupValues[1].toInt() * 60 + time.groupValues[2].toInt()
        val zone = ZoneId.systemDefault()
        val start = Instant.ofEpochMilli(startedAt).atZone(zone)
        val end = Instant.ofEpochMilli(now).atZone(zone)
        val first = start.hour * 60 + start.minute
        val last = end.hour * 60 + end.minute
        return if (start.toLocalDate() == end.toLocalDate()) minute !in first..last
            else minute < first && minute > last
    }

    private fun span(lines: List<OcrLine>, text: String) = OcrLine(text, lines.minOf { it.left },lines.minOf { it.top },
        lines.maxOf { it.right },lines.maxOf { it.bottom },lines.mapNotNull { it.confidence }.minOrNull())

    // ML Kit often reports amounts and formulae as independent blocks in column order.
    private fun layout(frame: OcrText): List<OcrLine> {
        val lines = frame.lines.ifEmpty { frame.text.lines().mapIndexed { i,s -> OcrLine(s,0,i*20,300,i*20+16,null) } }
        // Use the repeated Tašky/formula pair to compensate a small tilt. We
        // keep the original boxes for drawing on the unmodified camera view.
        val formulas = lines.filter { category.containsMatchIn(it.text) }
        val slopes = lines.filter { bagLabel.containsMatchIn(it.text) }.mapNotNull { label ->
            val formula = formulas.filter { it.left > label.right }
                .minByOrNull { abs(it.centerY-label.centerY) } ?: return@mapNotNull null
            val dx = formula.centerX - label.centerX
            if (dx <= label.height * 3) return@mapNotNull null
            ((formula.centerY-label.centerY).toDouble()/dx).takeIf { abs(it) < .20 }
        }.sorted()
        val tilt = slopes.getOrNull(slopes.size/2) ?: 0.0
        fun level(b: OcrLine) = b.centerY - b.centerX * tilt
        val blocks = mutableListOf<MutableList<OcrLine>>()
        for (line in lines.sortedBy { level(it) }) {
            val row = blocks.lastOrNull()
            if (row != null && abs(level(row.first()) - level(line)) <= maxOf(row.first().height,line.height)*.56)
                row.add(line)
            else blocks.add(mutableListOf(line))
        }
        return blocks.map { row ->
            val text = row.sortedBy { it.left }.joinToString(" ") { it.text }.replace(spaces," ")
                .replace(spacedSlash,"$1/$2").replace(trailingControl,"").replace(noise, "").trim()
            span(row,text)
        }.filter { it.text.isNotBlank() }
    }

    private fun name(text: String): String {
        val s = text.replace(rowNumber, "").trim()
        return s.takeIf { it.length in 2..70 && !exclude.containsMatchIn(it) && customer.matches(it) &&
            it.count(Char::isLetter) >= 2 && !it.equals("Praha",true) } ?: ""
    }

    private fun bags(block: String): Int {
        val anchor = bagLabel.find(block)?.range?.last?.plus(1) ?: category.find(block)?.range?.first ?: return 0
        val value = block.substring(anchor).take(90)
        val direct = Regex("""^\(?\s*(\d{1,3})\)?\b""").find(value)?.groupValues?.get(1)?.toIntOrNull()
        val sum = category.findAll(value).sumOf { it.groupValues[1].toInt() }
        val final = total.find(value)?.groupValues?.get(1)?.toIntOrNull()
        return (final ?: direct ?: sum).takeIf { it in 0..999 } ?: 0
    }

    private data class Anchor(val start: Int, val end: Int, val address: String)

    fun cards(frame: OcrText, history: Boolean, startedAt: Long = 0L, now: Long = System.currentTimeMillis()): List<Card> =
        locate(frame, history, startedAt, now).map { it.card }

    internal fun locate(frame: OcrText, history: Boolean, startedAt: Long, now: Long = System.currentTimeMillis()): List<LocatedCard> {
        val rows = layout(frame)
        val clean = rows.map { it.text }
        val anchors = mutableListOf<Anchor>()
        val headerEnd = clean.indexOfLast { grid.containsMatchIn(it) }
        for ((i, t) in clean.withIndex()) {
            if (i <= headerEnd || i <= (anchors.lastOrNull()?.end ?: -1)) continue
            val previous = clean.getOrNull(i - 1).orEmpty()
            val next = clean.getOrNull(i + 1).orEmpty()
            val prefix = continuation.matches(t) && name(previous).isNotBlank() && previous.none(Char::isDigit)
            var full = if (prefix) "$previous $t" else t
            var end = i
            if (full.endsWith('/') && next.firstOrNull()?.isDigit() == true) { full += next; end++ }
            if (exclude.containsMatchIn(full) || clock.containsMatchIn(full) || !address.matches(full)) continue
            if (!full.substringBefore(',').any(Char::isLetter)) continue
            // A standalone city + postal code is not an order.
            if (postal.containsMatchIn(full) && !full.replace(postal,"").any(Char::isDigit)) continue
            if (end == i && !postal.containsMatchIn(full) && postal.containsMatchIn(next) &&
                    !next.replace(postal,"").any(Char::isDigit) && !clock.containsMatchIn(next)) {
                full = full.trimEnd(',') + ", " + next
                end++
            }
            anchors.add(Anchor(if (prefix) i-1 else i, end, full))
        }
        return anchors.mapIndexedNotNull { pos, a ->
            val end = anchors.getOrNull(pos + 1)?.start ?: clean.size
            val start = maxOf((anchors.getOrNull(pos - 1)?.end ?: -1) + 1,a.start - 5)
            val rawHeader = clean.subList(start,a.start).joinToString(" ")
            val header = visualHistory.replace(rawHeader, "Doručeno v $1")
            if (history && outsideRun(header,startedAt,now)) return@mapIndexedNotNull null
            val person = if (start < a.start) name(clean[a.start - 1]) else ""
            val first = person.substringBefore(' ')
            val last = person.substringAfter(' ', "")
            val whenDue = window.findAll(header).lastOrNull()?.let { it.groupValues[1] + " – " + it.groupValues[2] }.orEmpty()
            val details = clean.subList(a.end+1, end).take(14).takeWhile {
                !it.startsWith("Doručeno v",true) && !window.containsMatchIn(it)
            }
            val block = details.joinToString(" ").replace("K č", "Kč").replace("K c","Kc")
            val count = bags(block)
            val tip = money.find(block)?.groupValues?.get(1)?.let {
                BigDecimal(it.replace(',', '.')).movePointRight(2).longValueExact()
            }
            if (history && tip == null) return@mapIndexedNotNull null
            val level = details.firstNotNullOfOrNull { floor.find(it)?.groupValues?.get(1) }.orEmpty().trim()
            val boxStart = a.start - if (person.isNotEmpty()) 1 else 0
            val bagsIndex = details.indexOfFirst { bagLabel.containsMatchIn(it) || category.containsMatchIn(it) }
            val boxEnd = a.end + if (bagsIndex >= 0) bagsIndex + 1 else 0
            // A lone weak, unlabelled glyph near a screen edge should not become an order.
            if (rows[a.end].confidence?.let { it > 0f && it < .38f } == true && count == 0 && person.isEmpty()) return@mapIndexedNotNull null
            LocatedCard(Card(a.address, count, if (history) tip else null, history && deliveryTime.containsMatchIn(header),
                first, last, whenDue, level, if (!history && (person.isNotBlank() || whenDue.isNotBlank())) tip else null),
                span(rows.subList(boxStart,boxEnd+1),a.address))
        }
    }
}


/** One vote per visible card and frame, not equality of two entire screens.
 * Conflicting or partial fields can be completed while the user scrolls. */
internal class ScanVotes {
    private val recent = ArrayDeque<List<Card>>()
    private val counts = ArrayDeque<Int?>()

    fun counter(n: Int?): Int? {
        counts.addLast(n)
        if (counts.size > 4) counts.removeFirst()
        return n?.takeIf { value -> counts.count { it == value } >= 2 && counts.none { it != null && it != value } }
    }

    fun cards(frame: List<Card>, history: Boolean): List<Card> {
        val accepted = mutableListOf<Card>()
        for ((i,c) in frame.withIndex()) {
            val position = frame.take(i).count { it.key == c.key }
            val peers = recent.mapNotNull { sample -> sample.filter { it.key == c.key }.getOrNull(position) }
                .filter { if (history) it.tip == c.tip && it.timed == c.timed else true }
            val prior = peers.lastOrNull() ?: continue
            val name = if (c.fullName.isNotBlank()) c else prior
            val packages = if (c.bags > 0) c.bags else prior.bags
            // A partial address alone can be a clipped adjacent card; wait for another field.
            if (!history && packages == 0 && name.fullName.isBlank() && peers.size < 2) continue
            accepted.add(c.copy(firstName = name.firstName, lastName = name.lastName, bags = packages,
                window = c.window.ifEmpty { prior.window }, floor = c.floor.ifEmpty { prior.floor },
                suggestedTip = c.suggestedTip ?: prior.suggestedTip))
        }
        recent.addLast(frame)
        if (recent.size > 4) recent.removeFirst()
        return accepted
    }
}
