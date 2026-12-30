package cz.courierledger.trips

import cz.courierledger.addresses.AddressHints
import cz.courierledger.ocr.OcrText
import cz.courierledger.ocr.OcrLine
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

internal data class LocatedCard(val card: Card, val box: OcrLine, val lowLight: Boolean = false)

object FrameReader {
    private val address = Regex("""(?iu)^[\p{L}\d][\p{L}\d .’'/-]{0,70}\s+\d{1,5}[a-z]?(?:/\d{1,5}[a-z]?)?(?:\s*,.*|\s+\p{L}.*\d{3}\s?\d{2})?$""")
    private val exclude = Regex("""(?iu)^(?:praha\s*\d|zak[aá]zk|odjet|odchylka|teplota|zb[yýj]v|sklad|pl[aá]nov|navigovat|liboc\b|objedn|doru|ta[sš]k|patro|cena|d[yý][sš]ko|rampa|cargo|platba|poschod|zb[yý]v|vchod|zvonek|id\b|telefon|v[aá]ha|[cč][ií]slo|bal[ií][ck]|kur[yý]r|sou[cč]et|typ platby|placeno|historie|seznam|vyzved|trasa\b|pozn[aá]m|nakl[aá]d|celkem|z[aá]kazn[ií]k)""")
    private const val BAG = """t\s*a\s*[sšd]\s*[kķ](?:\s*(?:[yuei]|a(?!\s*[\[(])))?"""
    private const val TIP = """d\s*[yýÿ]\s*[sšś58]\s*[kķ](?:\s*[oó0]|(?=\s*:))"""
    private val bagLabel = Regex("""(?iu)\b$BAG(?!\p{L})\s*[:.]?\s*""")
    private val category = Regex("""(?iu)\b([ACF])\s*[\[(]\s*([0-9o]{1,3})\s*[\])]""")
    private val bagTerm = Regex("""(?iu)(?:([ACF])\s*)?[\[(]\s*([0-9o]{1,3})\s*[\])]""")
    private val afterFrozen = Regex("""^\s*[-–—−=]?\s*[\[(]\s*(\d{1,3})\s*[\])]""")
    private val markedTotal = Regex("""=\s*\(?\s*(\d{1,3})(?!\d|\s*\+)""")
    private val floor = Regex("""(?iu)^patro\b\s*[:.]?\s*([^,;]*?)(?=,|;|\bzvonek\b|$)""")
    private val floorValue = Regex("""^(-?\d{1,3})[.]?(?:\s+.*)?$""")
    private val tipLabel = Regex("""(?iu)\b$TIP(?!\p{L})\s*[:.;]?\s*""")
    private val emptyPrice = Regex("""(?iu)^ce\s*na\s*[:.;]?\s*$""")
    private val money = Regex("""(?iu)^(\d{1,5}(?:[.,]\s*\d{1,2})?)\s*(?:K\s*[cčeé]|CZK)(?![\p{L}\d])""")
    // Android's navigation buttons can appear as isolated OCR glyphs between
    // the tip label and its value. This relaxed rule is for previews only.
    // A degraded Kč glyph can look like K& or Kë. Accept it only as a complete
    // decimal amount beside an explicit tip label on the same line.
    private val damagedInlineMoney = Regex("""(?iu)^(\d{1,5}[.,]\s*\d{2})\s*K\s*[&ëěăå]$""")
    private val suggestedMoney = Regex("""(?iu)^(?:[|¦IJОO]{1,3}\s+)?(\d{1,5}[.,]\s*\d{2})\s*(?:K\s*[cčeé]|CZK|$)(?![\p{L}\d])""")
    private val postal = Regex("""\s+\d{3}\s?\d{2}$""")
    private val continuation = Regex("""^\d{1,5}[a-zA-Z]?(?:/\d{1,5}[a-zA-Z]?)?\s*,.*""")
    private val clock = Regex("""\b\d\d?:\d\d\b""")
    private val deliveryTime = Regex("""(?iu)doru[cč]eno\s*(?:v\s*)?:?\s*([01]?\d|2[0-3]):([0-5]\d)(?!\d|\s*[-–—])""")
    private val window = Regex("""\b((?:[01]?\d|2[0-3]):[0-5]\d)\s*[-–—]\s*((?:[01]?\d|2[0-3]):[0-5]\d)\b""")
    private val noise = Regex("""^[^0-9\p{L}]+|[>›»•|]+$""")
    private val spaces = Regex("""\s+""")
    private val rowNumber = Regex("""^(?:\[\s*\d{1,3}\s*\]\s*(?=\p{L})|#?\d{1,3}[.)\]]?\s+|[AΔIl]\]?\s+(?=\p{L}{2}))""")
    private val companyComma = Regex("""(?iu),\s*(?=s\.?\s*r\.?\s*o\.?$)""")
    private val spacedSlash = Regex("""(\d)\s*/\s*(\d)""")
    private val grid = Regex("""(?iu)zb[yýij]v.*zak[aáeé]zek|odjet[yý]ch\s*kol|odchylka od|\bhistorie\s+zak[aá]zek\b""")
    private val visualHistory = Regex("""(?iu)doru[cč]eno\s*v\b.{0,30}?(?:\d{1,2}[., ]+\d{1,2}[., ]+\d{4}\s+)(\d{1,2}:\d{2})(?!\s*[-–—])""")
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
    private val section = Regex("""(?iu)^(?:pl[aá]nov|objedn|doru[cč]eno|navigovat|typ\s*platby|placeno\b|zaplatit\b)""")
    // Classification only: a blurred č may look like o or 0. Such an
    // amount is never an address, even when the price label loses its C.
    // Keep money/suggestedMoney strict: this does not accept a guessed tip.
    private val price = Regex("""(?iu)\d+\s*(?:[.,]\s*\d{1,2})?\s*(?:K\s*[cčeéoо0]|CZK)(?![\p{L}\d])""")
    private val embeddedField = Regex("""(?iu)\s+(?=(?:patro|ce\s*na|$BAG|$TIP|typ\s*platby)\s*[:.;])""")
    private val endOfAddress = Regex("""(?iu)\s+(?=(?:patro\b|pl[aá]nov|objedn|\d{1,2}:\d{2}\b))|(?<=\d{5})\s+(?=\p{L})""")
    private val directBags = Regex("""^\d{1,3}$""")
    private val currencyEnd = Regex("""(?iu)(?:^|[\s\d])(?:k\s*[cčeé]|czk)\s*$""")
    private val iconAge = Regex("""(?iu)^(?:[oxai\s+()=©⊕®°|]{3,}18\s*\+?|[oxai\s+()=©⊕®°|]*18\s*\+)$""")
    private val attachedBadge = Regex("""(?iu)(\d\s*(?:k\s*[cčeé]|czk))(?=(?:[ox©⊕®°=+]+|18\+)(?:\s|$))""")

    // Both amounts end at the same column, just before the two rows of badges.
    // Recognized badges can look like a street ending in 18, or a second total.
    // Discard detached boxes there before estimating text height or baselines.
    // The delivery window above the customer extends into this column.
    private fun withoutBadges(frame: OcrText): List<OcrLine> {
        val lines = frame.lines.filter { it.text.isNotBlank() }.distinct()
        val ends = frame.elements.filter { currencyEnd.containsMatchIn(it.text) }
            .ifEmpty { lines.filter { price.containsMatchIn(it.text) && currencyEnd.containsMatchIn(it.text) } }
            .ifEmpty { lines.filter { row ->
                category.containsMatchIn(row.text) &&
                    bagTerm.findAll(row.text).elementAtOrNull(3)?.range?.last == row.text.trimEnd().lastIndex
            } }
            .map { it.right }.sorted()
        val edge = ends.getOrNull(ends.size / 2) ?: return lines
        return lines.filter { row ->
            row.left < edge || clock.containsMatchIn(row.text) || section.containsMatchIn(row.text) ||
                postal.containsMatchIn(row.text) || price.containsMatchIn(row.text) ||
                category.containsMatchIn(row.text) || grid.containsMatchIn(row.text) ||
                row.text.trim() in listOf("-","–","—")
        }
    }

    // A rotated line's axis-aligned box includes the tilt across its entire width.
    // In particular, stacked name, street and Patro boxes often overlap vertically.
    // Use known left/right pairs to estimate the local baseline, never box height alone.
    private data class Baseline(val y: Double, val slope: Double)

    private fun layout(frame: OcrText): List<OcrLine> {
        val lines = if (frame.lines.isEmpty()) {
            frame.text.lines().mapIndexed { i,s -> OcrLine(s,0,i*20,300,i*20+16,null) }
                .filter { it.text.isNotBlank() }
        } else withoutBadges(frame)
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
            val text = row.sortedBy { it.left }.joinToString(" ") { it.text }
                .replace('\u00a0',' ').replace('\u202f',' ').replace(spaces," ")
                .replace(spacedSlash,"$1/$2")
                .replace(attachedBadge,"$1 ")
                .let { if (price.containsMatchIn(it)) it else it.replace(trailingControl,"") }
                .let { if (bagTerm.containsMatchIn(it)) it else it.replace(noise, "") }.trim()
            embeddedField.split(text).filter { it.isNotBlank() && !iconAge.matches(it) }.map { span(row,it) }
        }
    }

    private fun name(text: String): String {
        // History sometimes appends the account holder in parentheses after
        // the delivery name. Keep the primary name even when the tail is cut off.
        val main = text.substringBefore('(').trim().replace(rowNumber, "").trim()
            .replace(companyComma, " ")
        val words = main.split(' ')
        val s = if (words.size >= 4 && words.size % 2 == 0 &&
            words.take(words.size/2) == words.drop(words.size/2))
            words.take(words.size/2).joinToString(" ") else main
        return s.takeIf { it.length in 2..70 && !exclude.containsMatchIn(it) && customer.matches(it) &&
            it.count(Char::isLetter) >= 2 && !it.equals("Praha",true) }?.replaceFirstChar { it.titlecase() } ?: ""
    }

    private fun bags(lines: List<String>): Int {
        val index = lines.indexOfFirst { bagLabel.containsMatchIn(it) || category.containsMatchIn(it) }
        if (index < 0) return UNKNOWN_BAGS
        val row = lines[index]
        val label = bagLabel.find(row)
        var value = row.substring(label?.range?.last?.plus(1) ?: 0).trim()
        for (next in lines.drop(index+1).take(4)) {
            if (bagLabel.containsMatchIn(next) ||
                !(category.containsMatchIn(next) || afterFrozen.matches(next) ||
                    markedTotal.matches(next) || value.isEmpty() && directBags.matches(next))) break
            value = "$value $next".trim()
        }
        fun positive(n: Int?) = n?.takeIf { it in 1..999 } ?: UNKNOWN_BAGS
        if (label != null && directBags.matches(value)) return positive(value.toIntOrNull())

        // A dash and parentheses alone are NOT a total. A lost C or F makes
        // "A(3) - (3) - F(0) - (6)" look like a total of three to a first-match regex.
        val terms = bagTerm.findAll(value).toList()
        val groups = terms.take(3)
        fun amount(term: MatchResult) = term.groupValues[2].uppercase().replace('O','0').toInt()
        val slots = groups.map { it.groupValues[1].uppercase() }
        val ordered = slots.size == 3 && slots.indices.all { slots[it].isEmpty() || slots[it] == "ACF"[it].toString() }
        val sum = groups.sumOf(::amount)
        val fourth = terms.getOrNull(3)?.takeIf { it.groupValues[1].isEmpty() }?.let(::amount)
        if (ordered && slots.any { it.isNotEmpty() } && fourth == sum) return positive(sum)
        val f = category.findAll(value).lastOrNull { it.groupValues[1].equals("F",true) }
        val printed = (f?.let {
            afterFrozen.find(value.substring(it.range.last+1))
        } ?: markedTotal.find(value))?.groupValues?.get(1)?.toIntOrNull()
        if (ordered && slots.none { it.isEmpty() }) {
            // A positive but contradictory printed sum needs another frame.
            if (printed != null && printed > 0 && printed != sum) return UNKNOWN_BAGS
            return positive(sum)
        }
        // When clipped, only a total after F or an explicit equals sign is usable.
        val subtotal = terms.filter { it.groupValues[1].isNotEmpty() }.sumOf(::amount)
        return positive(printed?.takeIf { it >= subtotal })
    }

    private fun readTip(details: List<String>, history: Boolean): Long? {
        for ((i, row) in details.withIndex()) {
            val label = tipLabel.find(row) ?: continue
            // Never scan across arbitrary intervening labels. In particular
            // the price above the tip can also be 0,00 Kč on prepaid orders.
            val inline = row.substring(label.range.last + 1).trim()
            if (inline.isEmpty()) {
                // In column-major output the first detached amount is the price.
                if (emptyPrice.matches(details.getOrNull(i-1).orEmpty().trim())) continue
                val following = details.getOrNull(i+2).orEmpty().trim()
                if (money.containsMatchIn(following) || suggestedMoney.containsMatchIn(following)) continue
            }
            val value = inline.ifEmpty { details.getOrNull(i+1).orEmpty().trim() }
            val amount = money.find(value)
                ?: damagedInlineMoney.matchEntire(inline)
                ?: if (!history) suggestedMoney.find(value) else null
            if (amount != null) {
                // ML Kit may collapse both currency cells into one box.
                if (price.containsMatchIn(value.substring(amount.range.last + 1))) return null
                return BigDecimal(amount.groupValues[1].replace(spaces,"").replace(',', '.'))
                    .movePointRight(2).longValueExact()
            }
        }
        return null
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

    internal fun locate(frame: OcrText, history: Boolean, startedAt: Long, now: Long = System.currentTimeMillis(),
                        includeMissingTips: Boolean = false): List<LocatedCard> {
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
            if (price.containsMatchIn(full) || category.containsMatchIn(full) ||
                tipLabel.containsMatchIn(full) || bagLabel.containsMatchIn(full)) continue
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
            val count = bags(details)
            val tip = readTip(details, history)
            // A crop retry can use the box of a known address, but the normal
            // history path only receives explicit tips, including a real zero.
            if (history && tip == null && !includeMissingTips) return@mapIndexedNotNull null
            val level = readFloor(details)
            val boxStart = if (person.isNotEmpty() && nameIndex != null) nameIndex else a.start
            val bagsIndex = details.indexOfFirst { bagLabel.containsMatchIn(it) || category.containsMatchIn(it) }
            val boxEnd = a.end + if (bagsIndex >= 0) bagsIndex + 1 else 0
            // A lone weak, unlabelled glyph near a screen edge should not become an order.
            if (rows[a.end].confidence?.let { it > 0f && it < .38f } == true && count < 0 && person.isEmpty()) return@mapIndexedNotNull null
            val completed = if (history) deliveryTime.findAll(header).lastOrNull()?.let { match ->
                match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt()
            } else null
            val date = if (completed != null) dateAndTime.find(rawHeader)?.value?.let { printed ->
                val parts = Regex("""\d+""").findAll(printed).map { it.value.toInt() }.toList()
                runCatching { java.time.LocalDate.of(parts[2],parts[1],parts[0]).toString() }.getOrNull()
            } else null
            LocatedCard(Card(a.address, count, if (history) tip else null, history && deliveryTime.containsMatchIn(header),
                first, last, whenDue, level, if (!history) tip else null, completed, date),
                span(rows.subList(boxStart,boxEnd+1),a.address))
        }
    }
}


/** One vote per visible card and frame, not equality of two entire screens.
 * Conflicting or partial fields can be completed while the user scrolls. */
internal class ScanVotes {
    private val recent = ArrayDeque<List<Card>>()
    private val counts = ArrayDeque<Int?>()
    private val dayNames by lazy { RouteCheck.NameEvidence() }

    fun collectDay(existing: List<Stop>, raw: List<Card>): List<Stop> {
        dayNames.observeRestorations(existing, raw, history = true)
        return cz.courierledger.trips.collectDay(existing, cards(raw, true, wholeDay = true), dayNames)
    }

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
        return truncated(a,b) || truncated(b,a) || corroboratedStreet(a,b)
    }

    // Two independent frames can disagree on a single street letter. Require
    // the same full house number, locality, two-part recipient and bag count.
    private val numberedAddress = Regex("""^(.{5,}?) (\d+ [0-9]+[a-z]?) (.+ \d{5})$""")

    private fun corroboratedStreet(a: Card, b: Card): Boolean {
        if (a.bags < 0 || a.bags != b.bags || a.lastName.isBlank() || b.lastName.isBlank()) return false
        if (RouteCheck.distinctPeople(a.stop(), b.stop())) return false
        val left = numberedAddress.matchEntire(a.key)?.groupValues ?: return false
        val right = numberedAddress.matchEntire(b.key)?.groupValues ?: return false
        if (left[2] != right[2] || left[3] != right[3]) return false
        val x = left[1]
        val y = right[1]
        val prefix = x.commonPrefixWith(y).length
        val suffix = x.drop(prefix).commonSuffixWith(y.drop(prefix)).length
        return maxOf(x.length, y.length) - prefix - suffix <= 1
    }

    private fun compatibleName(a: Card,b: Card): Boolean {
        if (sameScan(a,b) || corroboratedStreet(a,b)) return true
        if (a.fullName.isBlank() || b.fullName.isBlank()) return true
        val left = a.personKey
        val right = b.personKey
        if (left == right) return true
        // A missing preview amount must not make rn/m or another small name
        // error reset an otherwise stable address + bag observation. This is
        // temporal association only; it is not the complete duplicate rule.
        val amountA = a.tip ?: a.suggestedTip
        val amountB = b.tip ?: b.suggestedTip
        if (a.key == b.key && (a.bags == b.bags && a.bags >= 0 ||
                amountA != null && amountA == amountB && (a.bags < 0 || b.bags < 0)) &&
            (amountA == null || amountB == null || amountA == amountB) &&
            !RouteCheck.distinctPeople(a.stop(),b.stop())) return true
        return (' ' !in left && (right.startsWith("$left ") || right.endsWith(" $left"))) ||
            (' ' !in right && (left.startsWith("$right ") || left.endsWith(" $right")))
    }

    // Only keep the most frequent reading if it has no equally strong alternative.
    private fun <T> consensus(values: List<T>): T? {
        val votes = values.groupingBy { it }.eachCount()
        val most = votes.values.maxOrNull() ?: return null
        return votes.entries.singleOrNull { it.value == most }?.key
    }

    fun cards(observations: List<Card>, history: Boolean, wholeDay: Boolean = false,
              existing: List<Stop> = emptyList()): List<Card> {
        // Two crops or differently spelled recipients cannot vote one order
        // in twice. Only complete fingerprints are collapsed.
        val identities = mutableSetOf<Pair<ScanIdentity,Int?>>()
        val frame = observations.filter { card -> card.scanIdentity()?.let {
            identities.add(it to if(history) card.completedMinute else null)
        } ?: true }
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
                }) && compatibleName(c,other) && (!history || other.tip == c.tip && other.timed == c.timed &&
                    (!wholeDay || c.completedMinute == null || other.completedMinute == null || c.completedMinute == other.completedMinute))
            }
            if (peers.isEmpty()) continue
            val readings = peers + c
            val address = readings.asReversed().maxByOrNull { it.key.length } ?: continue
            if (readings.any { !sameAddress(it,address) }) continue
            val name = readings.asReversed().maxByOrNull { it.fullName.length } ?: continue
            if (readings.any { !compatibleName(it,name) }) continue
            val packages = consensus(readings.map { it.bags }.filter { it >= 0 }) ?: UNKNOWN_BAGS
            val previewAmounts = readings.mapNotNull { it.suggestedTip }
            val previewTip = consensus(previewAmounts)
            // After a scroll the name may have disappeared while the numeric
            // fields are finally visible. Two raw anonymous readings can fill
            // one saved address. Never inherit a name or number from a previous
            // customer or treat two visible neighbours as that one order.
            if (!history && c.fullName.isBlank() && existing.isNotEmpty()) {
                val next = c.stop()
                val matches = existing.filter { RouteCheck.matches(it,next) }
                if (matches.isNotEmpty()) {
                    val saved = matches.singleOrNull() ?: continue
                    if (occurrences != 1 || saved.key != c.key || saved.addressEdited ||
                        saved.cancelled || saved.cargo.isNotEmpty() || saved.tip != null ||
                        c.bags < 0 || packages != c.bags || saved.bags >= 0 && saved.bags != c.bags ||
                        previewAmounts.distinct().size > 1 ||
                        saved.suggestedTip != null && previewAmounts.any { it != saved.suggestedTip } ||
                        readings.any { it.personKey.isNotEmpty() && it.personKey != saved.personKey }) continue
                    val confirmed = peers.filter { it.key == c.key && it.fullName.isBlank() && it.bags == c.bags }
                    if (confirmed.isEmpty()) continue
                    accepted.add(c.copy(window = "", floor = "",
                        suggestedTip = c.suggestedTip?.takeIf { tip -> confirmed.any { it.suggestedTip == tip } }))
                    continue
                }
            }
            // A stable clipped street and a bag count can still be the edge
            // of another order. Retain the observations, but do not save a new
            // anonymous row until its name or an explicit tip becomes readable.
            if (!history && name.fullName.isBlank() && previewTip == null) continue
            // A partial address alone can be a clipped adjacent card; wait for another field.
            if (!history && packages < 0 && name.fullName.isBlank() && peers.size < 2) continue
            accepted.add(c.copy(address = address.address, firstName = name.firstName, lastName = name.lastName,
                bags = packages, window = consensus(readings.map { it.window }.filter { it.isNotBlank() }).orEmpty(),
                floor = consensus(readings.map { it.floor }.filter { it.isNotBlank() }).orEmpty(),
                suggestedTip = previewTip))
        }
        recent.addLast(frame)
        if (recent.size > 4) recent.removeFirst()
        return accepted
    }
}
