package cz.courierledger.portal

import com.google.mlkit.vision.text.Text

internal object PortalLayout {
    // Keep word coordinates. A single ML Kit line can span multiple weekdays.
    fun plan(text: Text): List<PortalPlan.Block> {
        val cells = ArrayList<PortalBoxes.Box>()
        for (block in text.textBlocks) for (line in block.lines) {
            val before = cells.size
            for (word in line.elements) {
                val r = word.boundingBox ?: continue
                cells.add(PortalBoxes.Box(word.text, r.left, r.top, r.right, r.bottom))
            }
            if (cells.size == before) {
                val r = line.boundingBox ?: continue
                cells.add(PortalBoxes.Box(line.text, r.left, r.top, r.right, r.bottom))
            }
        }
        return PortalPlan.read(cells)
    }

    fun read(text: Text): Map<String, String> {
        val boxes = ArrayList<PortalBoxes.Box>()
        for (block in text.textBlocks) for (line in block.lines) {
            val rect = line.boundingBox ?: continue
            // Split large horizontal gutters, e.g. one ML Kit line spanning two cards.
            val words = line.elements
            val parts = mutableListOf<PortalBoxes.Box>()
            var left = -1
            var right = -1
            val current = StringBuilder()
            fun emit() {
                if (current.isNotEmpty()) parts.add(
                    PortalBoxes.Box(current.toString(), left, rect.top, right, rect.bottom)
                )
                current.setLength(0)
            }
            for (word in words) {
                val r = word.boundingBox ?: continue
                if (right >= 0 && r.left - right > rect.height() * 1.45f) emit()
                if (current.isEmpty()) left = r.left else current.append(' ')
                current.append(word.text)
                right = r.right
            }
            emit()
            if (parts.size > 1) boxes.addAll(parts)
            else boxes.add(PortalBoxes.Box(line.text, rect.left, rect.top, rect.right, rect.bottom))
        }
        return PortalBoxes.read(boxes)
    }
}
