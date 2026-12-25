package cz.courierledger.trips

import cz.courierledger.addresses.AddressHints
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
    private val category = Regex("""(?iu)\b([ACF])\s*\(\s*([0-9oO]{1,3})\s*\)""")
    private val total = Regex("""(?:=\s*\(?|[-–—]\s*\(\s*)(\d{1,3})\s*\)?""")
    private val floor = Regex("""(?iu)^patro\b\s*[:.]?\s*([^,;]*)""")
    private val floorValue = Regex("""^(-?\d{1,3})[.]?(?:\s+.*)?$""")
    private val money = Regex("""(?iu)\bd[yý][sš8][kķ][o0]\s*[:.]?\s*(\d{1,5}(?:[.,]\d{1,2})?)\s*(?:K[cčeé]|CZK)(?![\p{L}\d])""")
    // Android's navigation buttons can appear as isolated OCR glyphs between
    // the tip label and its value. This relaxed rule is for previews only.
    private val suggestedMoney = Regex("""(?iu)\bd[yý][sš8][kķ][o0]\s*[:.]?\s+[|¦IJОO]{1,3}\s+(\d{1,5}[.,]\d{2})\s*(?:K[cčeé]|CZK)(?![\p{L}\d])""")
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

    private val dateAndTime = Regex("""\d{1,2}[.,]\s*\d{1,2}[.,]\s*\d{4}\s+\d{1,2}:\d{2}""")
    private val section = Regex("""(?iu)^(?:pl[aá]nov|objedn|doru[cč]eno|navigovat)""")
    private val price = Regex("""(?iu)\d+\s*(?:[.,]\d\d)?\s*(?:K\s*[cčeé]|CZK)\b""")
    private val embeddedField = Regex("""(?iu)\s+(?=(?:patro|cena|ta[sš]ky|d[yý][sš8]ko|typ platby)\s*[:.])""")
    private val endOfAddress = Regex("""(?iu)\s+(?=(?:patro\b|pl[aá]nov|objedn|\d{1,2}:\d{2}\b))|(?<=\d{5})\s+(?=\p{L})""")
    private val directBags = Regex("""^\(?\s*(\d{1,3})\s*\)?(?:$|\s)""")

    // A rotated line's axis-aligned box includes the tilt across its entire width.
    // In particular, stacked name, street and Patro boxes often overlap vertically.
    // Use known left/right pairs to estimate the local baseline, never box height alone.
    private data class Baseline(val y: Double, val slope: Double)

    private fun layout(frame: OcrText): List<OcrLine> {
        val lines = frame.lines.ifEmpty {
            frame.text.lines().mapIndexed { i,s -> OcrLine(s,0,i*20,300,i*20+16,null) }
        }.filter { it.text.isNotBlank() }.distinct()
        if (lines.isEmpty()) return emptyList()
        val h = lines.map { it.height }.sorted()[lines.size / 3].coerceAtLeast(1)
        val axis = lines.minOf { it.left }
        val samples = mutableListOf<Baseline>()
        fun pair(left: List<OcrLine>, right: List<OcrLine>) {
            for (l in left) {
                val r = right.filter { it.left >= l.right - h/3 && it.centerX - l.centerX > h*3 }
                    .minByOrNull { abs(it.centerY-l.centerY) } ?: continue
                val slope = (r.centerY-l.centerY).toDouble() / (r.centerX-l.centerX)
                if (abs(slope) <= .32) samples += Baseline(l.centerY - (l.centerX-axis)*slope, slope)
            }
        }
        pair(lines.filter { bagLabel.containsMatchIn(it.text) && !category.containsMatchIn(it.text) },
            lines.filter { category.containsMatchIn(it.text) })
        pair(lines.filter { dateAndTime.containsMatchIn(it.text) && !window.containsMatchIn(it.text) },
            lines.filter { window.containsMatchIn(it.text) })
        samples.sortBy { it.y }
        // Opposite edges of a perspective-distorted screen may slope in opposite
        // directions. Interpolate the angle at the line's height, not across cards.
        fun level(b: OcrLine): Double {
            val x = b.centerX - axis
            val y = b.centerY.toDouble()
            if (samples.isEmpty()) return y
            val next = samples.indexOfFirst { it.y + x*it.slope >= y }
            if (next < 0) return y - x*samples.last().slope
            val high = samples[next]
            if (next == 0) return y - x*high.slope
            val low = samples[next-1]
            val dy = y - low.y - x*low.slope
            val distance = high.y - low.y + x*(high.slope-low.slope)
            val fraction = (dy / distance.coerceAtLeast(1.0)).coerceIn(0.0,1.0)
            return y - x*(low.slope + fraction*(high.slope-low.slope))
        }
        val blocks = mutableListOf<MutableList<OcrLine>>()
        for ((line,y) in lines.map { it to level(it) }.sortedBy { it.second }) {
            val row = blocks.lastOrNull()
            // Only disjoint horizontal fragments can belong to the same text row.
            // Avoid binding a price on the right to a street or a floor on the left.
            if (row != null && abs(level(row.first()) - y) <= minOf(h,row.first().height,line.height)*.68 &&
                row.all { other ->
                    minOf(other.right,line.right) - maxOf(other.left,line.left) <= h*.14 &&
                        !((price.containsMatchIn(line.text) && (postal.containsMatchIn(other.text) || floor.containsMatchIn(other.text))) ||
                          (price.containsMatchIn(other.text) && (postal.containsMatchIn(line.text) || floor.containsMatchIn(line.text))))
                }) row.add(line)
            else blocks.add(mutableListOf(line))
        }
        return blocks.flatMap { row ->
            val text = row.sortedBy { it.left }.joinToString(" ") { it.text }.replace(spaces," ")
                .replace(spacedSlash,"$1/$2")
                .let { if (price.containsMatchIn(it)) it else it.replace(trailingControl,"") }
                .replace(noise, "").trim()
            embeddedField.split(text).filter { it.isNotBlank() }.map { span(row,it) }
        }
    }

    private fun name(text: String): String {
        val s = text.replace(rowNumber, "").trim()
        return s.takeIf { it.length in 2..70 && !exclude.containsMatchIn(it) && customer.matches(it) &&
            it.count(Char::isLetter) >= 2 && !it.equals("Praha",true) } ?: ""
    }

    private fun bags(lines: List<String>): Int {
        val index = lines.indexOfFirst { bagLabel.containsMatchIn(it) || category.containsMatchIn(it) }
        if (index < 0) return UNKNOWN_BAGS
        val row = lines[index]
        val next = lines.getOrNull(index+1).orEmpty().trim()
        val value = row.substring(bagLabel.find(row)?.range?.last?.plus(1) ?: 0).trim() +
            if (category.containsMatchIn(next) || total.matches(next) || next.toIntOrNull() != null) " $next" else ""
        val explicit = total.find(value)?.groupValues?.get(1)?.toIntOrNull()
        val direct = directBags.find(value.trim())?.groupValues?.get(1)?.toIntOrNull()
        // A cropped formula such as A(2)-C(0) is not evidence that there were two
        // bags in total. Require a printed total, plain count or all three categories.
        val parts = category.findAll(value).associate {
            it.groupValues[1].uppercase() to it.groupValues[2].uppercase().replace('O','0').toInt()
        }
        val sum = if (parts.size == 3 && (parts.values.any { it > 0 } ||
            category.findAll(value).all { it.groupValues[2].all(Char::isDigit) })) parts.values.sum() else null
        return (explicit ?: direct ?: sum)?.takeIf { it in 0..999 } ?: UNKNOWN_BAGS
    }

    private fun readFloor(details: List<String>): String {
        for ((i, row) in details.withIndex()) {
            val m = floor.find(row) ?: continue
            val field = m.groupValues[1].trim()
            if (field.isNotBlank()) {
                if (price.containsMatchIn(field) || clock.containsMatchIn(field)) return ""
                return floorValue.matchEntire(field)?.groupValues?.get(1) ?: field.take(60)
            }
            // Only join an isolated number after a detached label. A free-form
            // line below an empty Patro may be the following customer's name.
            val next = details.getOrNull(i+1) ?: return ""
            return next.removeSuffix(".").takeIf { (it.toIntOrNull() ?: 201) in -10..200 }.orEmpty()
        }
        return ""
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
            full = endOfAddress.find(full)?.let { full.substring(0,it.range.first).trim() } ?: full
            if (price.containsMatchIn(full) || category.containsMatchIn(full)) continue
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
            // The same text can be returned by both the full frame and a
            // re-read region. Only suppress overlapping detections at one location.
            val last = anchors.lastOrNull()
            if (last != null && full == last.address) {
                val prior = rows[last.start]
                val here = rows[i]
                if (abs(here.centerY - prior.centerY) < minOf(prior.height,here.height)*.4 &&
                    abs(here.centerX - prior.centerX) < minOf(prior.height,here.height)) continue
            }
            anchors.add(Anchor(if (prefix) i-1 else i, end, full))
        }
        return anchors.mapIndexedNotNull { pos, a ->
            val end = anchors.getOrNull(pos + 1)?.start ?: clean.size
            val start = maxOf((anchors.getOrNull(pos - 1)?.end ?: -1) + 1,a.start - 5)
            val headerRows = clean.subList(start,a.start)
            val rawHeader = headerRows.drop(headerRows.indexOfLast {
                bagLabel.containsMatchIn(it) || price.containsMatchIn(it) || category.containsMatchIn(it)
            } + 1).joinToString(" ")
            val header = visualHistory.replace(rawHeader, "Doručeno v $1")
            if (history && outsideRun(header,startedAt,now)) return@mapIndexedNotNull null
            val nameIndex = (a.start-1 downTo maxOf(start,a.start-3))
                .firstOrNull { clean[it].any(Char::isLetter) || clock.containsMatchIn(clean[it]) }
            val person = nameIndex?.let { name(clean[it]) }.orEmpty()
            val first = person.substringBefore(' ')
            val last = person.substringAfter(' ', "")
            val whenDue = window.findAll(header).lastOrNull()?.let { it.groupValues[1] + " – " + it.groupValues[2] }.orEmpty()
            val details = clean.subList(a.end+1, end).take(14).takeWhile {
                !section.containsMatchIn(it) && !window.containsMatchIn(it) && !dateAndTime.containsMatchIn(it)
            }
            val block = details.joinToString(" ").replace("K č", "Kč").replace("K c","Kc")
            val count = bags(details)
            val amount = money.find(block) ?: if (!history) suggestedMoney.find(block) else null
            val tip = amount?.groupValues?.get(1)?.let {
                BigDecimal(it.replace(',', '.')).movePointRight(2).longValueExact()
            }
            if (history && tip == null) return@mapIndexedNotNull null
            val level = readFloor(details)
            val boxStart = if (person.isNotEmpty() && nameIndex != null) nameIndex else a.start
            val bagsIndex = details.indexOfFirst { bagLabel.containsMatchIn(it) || category.containsMatchIn(it) }
            val boxEnd = a.end + if (bagsIndex >= 0) bagsIndex + 1 else 0
            // A lone weak, unlabelled glyph near a screen edge should not become an order.
            if (rows[a.end].confidence?.let { it > 0f && it < .38f } == true && count < 0 && person.isEmpty()) return@mapIndexedNotNull null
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

    // A clipped locality or postal code may be restored from another frame,
    // but different complete localities and different house numbers must not match.
    private fun sameAddress(a: Card,b: Card): Boolean {
        if (a.key == b.key) return true
        fun truncated(short: Card,full: Card): Boolean {
            if (!full.key.startsWith(short.key + " ")) return false
            val suffix = full.key.removePrefix(short.key + " ")
            return (suffix.length == 5 && suffix.all(Char::isDigit)) ||
                (',' in full.address && AddressHints.canonical(full.address.substringBefore(',')) == short.key)
        }
        return truncated(a,b) || truncated(b,a)
    }

    private fun compatibleName(a: Card,b: Card): Boolean {
        if (a.fullName.isBlank() || b.fullName.isBlank()) return true
        val left = AddressHints.canonical(a.fullName)
        val right = AddressHints.canonical(b.fullName)
        if (left == right) return true
        return (' ' !in left && (right.startsWith("$left ") || right.endsWith(" $left"))) ||
            (' ' !in right && (left.startsWith("$right ") || left.endsWith(" $right")))
    }

    // Only keep the most frequent reading if it has no equally strong alternative.
    private fun <T> consensus(values: List<T>): T? {
        val votes = values.groupingBy { it }.eachCount()
        val most = votes.values.maxOrNull() ?: return null
        return votes.entries.singleOrNull { it.value == most }?.key
    }

    fun cards(frame: List<Card>, history: Boolean): List<Card> {
        val accepted = mutableListOf<Card>()
        for ((i,c) in frame.withIndex()) {
            if (c.key.isBlank()) continue
            val position = frame.take(i).count { sameAddress(c,it) }
            val occurrences = frame.count { sameAddress(c,it) }
            val peers = recent.mapNotNull { sample ->
                val atAddress = sample.filter { sameAddress(c,it) }
                if (occurrences == atAddress.size) atAddress.getOrNull(position)
                else if (occurrences == 1 && c.fullName.isNotBlank()) {
                    // After scrolling past the first of two customers at one house
                    // the visible customer is no longer occurrence zero in the old view.
                    atAddress.singleOrNull { it.fullName.isNotBlank() && compatibleName(c,it) }
                } else null
            }.filter { other ->
                // The old clipped observation must not be a bridge between two
                // complete addresses that have since resolved to different towns.
                !((other.key.length < c.key.length) && recent.any { old ->
                    old.any { known -> sameAddress(known,other) && !sameAddress(known,c) }
                }) && compatibleName(c,other) && (!history || other.tip == c.tip && other.timed == c.timed)
            }
            if (peers.isEmpty()) continue
            val readings = peers + c
            val address = readings.asReversed().maxByOrNull { it.key.length } ?: continue
            if (readings.any { !sameAddress(it,address) }) continue
            val name = readings.asReversed().maxByOrNull { it.fullName.length } ?: continue
            if (readings.any { !compatibleName(it,name) }) continue
            val packages = consensus(readings.map { it.bags }.filter { it >= 0 }) ?: UNKNOWN_BAGS
            // A partial address alone can be a clipped adjacent card; wait for another field.
            if (!history && packages < 0 && name.fullName.isBlank() && peers.size < 2) continue
            accepted.add(c.copy(address = address.address, firstName = name.firstName, lastName = name.lastName,
                bags = packages, window = consensus(readings.map { it.window }.filter { it.isNotBlank() }).orEmpty(),
                floor = consensus(readings.map { it.floor }.filter { it.isNotBlank() }).orEmpty(),
                suggestedTip = consensus(readings.mapNotNull { it.suggestedTip })))
        }
        recent.addLast(frame)
        if (recent.size > 4) recent.removeFirst()
        return accepted
    }
}
