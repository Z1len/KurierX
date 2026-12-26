package cz.courierledger.ocr

import cz.courierledger.trips.LocatedCard

/** Choose disjoint crops for a second ML Kit pass. Unreadable history
 * amounts are never returned to the caller as zero or as suggested tips. */
internal object CardRecovery {
    internal data class Region(val top: Int, val bottom: Int, val index: Int)
    private val clock = Regex("""\b\d\d?:\d\d\s*[-–—]\s*\d\d?:\d\d\b""")
    private val addressNumber = Regex("""\p{L}.*\s+\d{1,5}(?:/\d{1,5})?\p{L}?\s*,""")
    private val bags = Regex("""(?iu)ta[sš]k|[ACF]\s*\(""")
    private val tips = Regex("""(?iu)d[yý][sš]|\d[.,]\d\d\s*(?:K[cč]|CZK)""")

    fun regions(raw: OcrText, anchors: List<LocatedCard>, height: Int, history: Boolean): List<Region> {
        val bounds = (listOf(0,height) + raw.lines.filter { clock.containsMatchIn(it.text) }
            .map { (it.top-it.height*2).coerceIn(0,height) }).distinct().sorted()
        val regions = mutableListOf<Region>()
        for ((top,bottom) in bounds.zipWithNext()) {
            val indices = anchors.indices.filter { anchors[it].box.centerY in top until bottom }
            // When the time row vanishes, split at the next name/address.
            // A crop with two addresses is rejected again after recognition.
            for (i in 0 until maxOf(1, indices.size)) {
                val index = indices.getOrNull(i) ?: -1
                if (history && index < 0) continue // unsafe to infer the run from a crop
                val start = if (i <= 0) top else anchors[index].box.top
                val end = indices.getOrNull(i+1)?.let { anchors[it].box.top } ?: bottom
                if (end-start < 40) continue
                val zone = raw.lines.filter { it.centerY in start until end }
                if (zone.size < 3) continue
                val card = anchors.getOrNull(index)?.card
                val hasBags = zone.any { bags.containsMatchIn(it.text) }
                if (card == null && !hasBags && zone.none { addressNumber.containsMatchIn(it.text) }) continue
                val showAmount = hasBags || zone.any { tips.containsMatchIn(it.text) }
                val noTip = if (history) card?.tip == null else card?.suggestedTip == null
                if (card != null && card.fullName.isNotBlank() && !(showAmount && noTip) &&
                    !(hasBags && card.bags < 0)) continue
                // Bound the enlargement when just one card fills the camera.
                val margin = zone.map { it.height }.sorted()[zone.size/2]*2
                val t = maxOf(start,zone.minOf { it.top }-margin)
                val b = minOf(end,zone.maxOf { it.bottom }+margin)
                if (b-t>=40) regions.add(Region(t,b,index))
            }
        }
        return regions
    }

    fun combine(zone: Region, before: LocatedCard?, read: LocatedCard, history: Boolean): LocatedCard? {
        val b = read.card
        if (read.box.centerY !in zone.top until zone.bottom) return null
        if (before == null) return read.takeIf { !history && (b.fullName.isNotBlank() || b.bags >= 0) }
        val a = before.card
        if (a.key != b.key || (history && (b.tip == null || a.tip != null && a.tip != b.tip))) return null
        if (a.personKey.isNotEmpty() && b.personKey.isNotEmpty() && a.personKey != b.personKey) return null
        if (a.bags >= 0 && b.bags >= 0 && a.bags != b.bags) return null
        return before.copy(card=a.copy(
            firstName=if (a.fullName.isBlank()) b.firstName else a.firstName,
            lastName=if (a.fullName.isBlank()) b.lastName else a.lastName,
            bags=if (a.bags < 0) b.bags else a.bags,
            window=a.window.ifBlank { b.window }, floor=a.floor.ifBlank { b.floor },
            tip=if (history) a.tip ?: b.tip else null,
            suggestedTip=a.suggestedTip ?: b.suggestedTip))
    }
}
