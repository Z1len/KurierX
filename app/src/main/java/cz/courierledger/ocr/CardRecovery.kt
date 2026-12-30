package cz.courierledger.ocr

import cz.courierledger.trips.LocatedCard
import cz.courierledger.trips.Card

/** Choose disjoint crops for a second ML Kit pass. Unreadable history
 * amounts are never returned to the caller as zero or as suggested tips. */
internal object CardRecovery {
    internal data class Region(val top: Int, val bottom: Int, val index: Int)
    private val clock = Regex("""\b\d\d?:\d\d\s*[-–—]\s*\d\d?:\d\d\b""")
    val addressNumber = Regex("""\p{L}.*\s+\d{1,5}(?:/\d{1,5})?\p{L}?\s*,""")
    private val bags = Regex("""(?iu)ta[sš]k|[ACF]\s*\(""")
    private val tips = Regex("""(?iu)d[yý][sš]|\d[.,]\d\d\s*(?:K[cč]|CZK)""")

    fun needsName(card: Card): Boolean = card.firstName.length < 2 || card.lastName.isBlank()

    private fun nearToken(a: String, b: String): Boolean {
        if (a == b) return true
        if (minOf(a.length,b.length)<4 || kotlin.math.abs(a.length-b.length)>1) return false
        val costs=IntArray(b.length+1) { it }
        for (i in a.indices) {
            var diagonal=costs[0]; costs[0]=i+1
            for (j in b.indices) {
                val up=costs[j+1]
                costs[j+1]=minOf(up+1,costs[j]+1,diagonal+if(a[i]==b[j]) 0 else 1)
                diagonal=up
            }
        }
        return costs.last()<=1
    }

    // The full street must be read from this same physical crop, never supplied
    // by a dictionary or an adjacent customer. House, town and postcode stay exact.
    private fun restoredPrefix(a: Card,b: Card): Boolean {
        if (a.key==b.key || !b.key.endsWith(a.key) ||
            a.address.substringBefore(',').count(Char::isLetter)<4) return false
        val prefix=b.key.dropLast(a.key.length)
        return prefix.length in 1..24 && prefix.any(Char::isLetter) &&
            prefix.all { it.isLetter() || it==' ' } && a.bags>=0 && a.bags==b.bags
    }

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
                if (card != null && !needsName(card) && !(showAmount && noTip) &&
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
        val prefix=restoredPrefix(a,b)
        if ((a.key != b.key && !prefix) || (history &&
                (a.tip == null && b.tip == null || a.tip != null && b.tip != null && a.tip != b.tip))) return null
        if (!history && a.suggestedTip!=null && b.suggestedTip!=null && a.suggestedTip!=b.suggestedTip) return null
        val fullerName=needsName(a) && !needsName(b) && a.bags>=0 && a.bags==b.bags &&
            b.personKey.split(' ').any { nearToken(a.personKey.substringAfterLast(' '),it) }
        if (a.personKey.isNotEmpty() && b.personKey.isNotEmpty() && a.personKey != b.personKey && !fullerName) {
            // Scaling this same isolated card can change "rn" to "m". Recover
            // only its missing amount; keep the original name and other fields.
            // A name change still needs independent camera-frame observations.
            val missingAmount=if(history) a.tip==null && b.tip!=null
                else a.suggestedTip==null && b.suggestedTip!=null
            val sameCard=a.key==b.key && a.bags>=0 && a.bags==b.bags &&
                !needsName(a) && !needsName(b) &&
                a.personKey.replace("rn","m")==b.personKey.replace("rn","m")
            if (!missingAmount || !sameCard) return null
            return before.copy(card=if(history) a.copy(tip=b.tip) else a.copy(suggestedTip=b.suggestedTip))
        }
        if (a.bags >= 0 && b.bags >= 0 && a.bags != b.bags) return null
        val address=if(prefix) b.address else a.address
        return before.copy(box=before.box.copy(text=address,
            left=minOf(before.box.left,read.box.left),right=maxOf(before.box.right,read.box.right),
            top=minOf(before.box.top,read.box.top),bottom=maxOf(before.box.bottom,read.box.bottom)),card=a.copy(
            address=address,
            firstName=if (a.fullName.isBlank() || fullerName) b.firstName else a.firstName,
            lastName=if (a.fullName.isBlank() || fullerName) b.lastName else a.lastName,
            bags=if (a.bags < 0) b.bags else a.bags,
            window=a.window.ifBlank { b.window }, floor=a.floor.ifBlank { b.floor },
            tip=if (history) a.tip ?: b.tip else null,
            suggestedTip=a.suggestedTip ?: b.suggestedTip))
    }
}
