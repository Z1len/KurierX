package cz.courierledger.trips

import cz.courierledger.ocr.OcrText
import cz.courierledger.ocr.OcrParsers
import java.math.BigDecimal

object FrameReader {
    private val address = Regex("""(?iu)^[\p{L}][\p{L} .’'/-]{1,70}\s+\d{1,5}(?:/\d{1,5})?[a-z]?(?:\s*,.*)?$""")
    private val exclude = Regex("""(?i)^(praha\s*\d|zak[aá]zk|objedn|doru|ta[sš]k|patro|cena|d[yý][sš]ko|rampa|cargo|platba|poschod|zby|zb[yý]v|vchod|zvonek|id\b|telefon|v[aá]ha)""")
    private val bags = Regex("""(?i)ta[sš]k[yа]\s*[:.]?\s*(\d{1,3})\b""")
    private val money = Regex("""(?i)d[yý][sš]ko\s*[:.]?\s*(\d{1,5}(?:[.,]\d{1,2})?)\s*(?:K[cč]|CZK)\b""")
    private val postal = Regex("""\s+\d{3}\s?\d{2}$""")
    private val clock = Regex("""\b\d\d?:\d\d\b""")

    fun cards(frame: OcrText, history: Boolean): List<Card> {
        val lines = if (frame.lines.isEmpty()) frame.text.lines() else
            frame.lines.sortedWith(compareBy({ it.top }, { it.left })).map { it.text }
        val clean = lines.map { it.trim() }.filter { it.isNotBlank() }
        val anchors = clean.indices.filter { i ->
            val t = clean[i]
            address.matches(t) && !exclude.containsMatchIn(t) && !postal.containsMatchIn(t) &&
                !clock.containsMatchIn(t)
        }
        val result = anchors.mapIndexedNotNull { pos, i ->
            val end = anchors.getOrNull(pos + 1) ?: clean.size
            val block = clean.subList(i, end).take(16).joinToString(" ")
            val count = bags.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val tip = money.find(block)?.groupValues?.get(1)?.let {
                BigDecimal(it.replace(',', '.')).movePointRight(2).longValueExact()
            }
            if (history && tip == null) null else Card(clean[i], count, tip)
        }
        if (result.isNotEmpty() || !history) return result
        // Existing geometry parser can read labels and values split across columns.
        // Never interpret a missing tip label as a zero payment.
        return OcrParsers.customers(frame).filter { it.address.isNotBlank() && it.tipHellers > 0L }
            .map { Card(it.address, it.packages, it.tipHellers) }
    }
}
