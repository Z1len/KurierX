package cz.courierledger.trips

import cz.courierledger.ocr.OcrText
import cz.courierledger.ocr.OcrParsers
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId

object FrameReader {
    private val address = Regex("""(?iu)^[\p{L}\d][\p{L}\d .’'/-]{1,70}\s+\d{1,5}(?:/\d{1,5})?[a-z]?(?:\s*,.*)?$""")
    private val exclude = Regex("""(?i)^(praha\s*\d|zak[aá]zk|objedn|doru|ta[sš]k|patro|cena|d[yý][sš]ko|rampa|cargo|platba|poschod|zb[yý]v|vchod|zvonek|id\b|telefon|v[aá]ha)""")
    private val bags = Regex("""(?i)ta[sš]ky\s*[:.]?\s*(\d{1,3})\b""")
    private val category = Regex("""(?i)\b[ACF]\s*\(\s*(\d{1,3})\s*\)""")
    private val total = Regex("""=\s*\(?(\d{1,3})\)?""")
    private val money = Regex("""(?i)d[yý][sš]ko\s*[:.]?\s*(\d{1,5}(?:[.,]\d{1,2})?)\s*(?:K[cč]|CZK)\b""")
    private val postal = Regex("""\s+\d{3}\s?\d{2}$""")
    private val continuation = Regex("""^\d{1,5}(?:/\d{1,5})?\s*,.*\d{3}\s?\d{2}$""")
    private val clock = Regex("""\b\d\d?:\d\d\b""")
    private val deliveryTime = Regex("""(?i)doru[cč]eno\s*(?:v\s*)?:?\s*([01]?\d|2[0-3]):([0-5]\d)""")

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

    fun cards(frame: OcrText, history: Boolean, startedAt: Long = 0L, now: Long = System.currentTimeMillis()): List<Card> {
        val lines = if (frame.lines.isEmpty()) frame.text.lines() else
            frame.lines.sortedWith(compareBy({ it.top }, { it.left })).map { it.text }
        val clean = lines.map { it.trim().replace(Regex("""\s+""")," ") }.filter { it.isNotBlank() }
        val anchors = clean.indices.mapNotNull { i ->
            val t = clean[i]
            val previous = clean.getOrNull(i - 1).orEmpty()
            val full = if (continuation.matches(t) && previous.any(Char::isLetter) &&
                previous.none(Char::isDigit) && !exclude.containsMatchIn(previous)) "$previous $t" else t
            if (exclude.containsMatchIn(full) || clock.containsMatchIn(full) || !address.matches(full)) return@mapNotNull null
            // A standalone city + postal code is not an order. Keep complete Czech addresses.
            if (postal.containsMatchIn(full) && !full.substringBefore(',').let { street ->
                ',' in full && street.any(Char::isDigit)
            }) return@mapNotNull null
            i to full
        }
        val result = anchors.mapIndexedNotNull { pos, (i, label) ->
            val end = anchors.getOrNull(pos + 1)?.first ?: clean.size
            val header = clean.subList(maxOf((anchors.getOrNull(pos - 1)?.first ?: -1) + 1,i - 6),i).joinToString(" ")
            if (history && outsideRun(header,startedAt,now)) return@mapIndexedNotNull null
            val block = clean.subList(i,end).take(16).joinToString(" ")
            val bagBlock = block.substringAfter("Tašky",block).take(90)
            val count = bags.find(block)?.groupValues?.get(1)?.toIntOrNull()
                ?: total.find(bagBlock)?.groupValues?.get(1)?.toIntOrNull()
                ?: category.findAll(bagBlock).sumOf { it.groupValues[1].toInt() }
            // In planning mode a tip would also break equality between successive frames.
            if (!history) return@mapIndexedNotNull Card(label, count)
            val tip = money.find(block)?.groupValues?.get(1)?.let {
                BigDecimal(it.replace(',', '.')).movePointRight(2).longValueExact()
            }
            if (tip == null) null else Card(label, count, tip, deliveryTime.containsMatchIn(header))
        }
        if (result.isNotEmpty() || !history || deliveryTime.containsMatchIn(frame.text)) return result
        // The layout parser handles amounts in a separate column. Unknown tips need review.
        return OcrParsers.customers(frame).filter { it.address.isNotBlank() && it.tipHellers > 0L }
            .map { Card(it.address, it.packages, it.tipHellers) }
    }
}
