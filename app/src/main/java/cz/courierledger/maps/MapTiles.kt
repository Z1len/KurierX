package cz.courierledger.maps

import kotlin.math.floor

internal data class Tile(val z: Int, val x: Int, val y: Int) {
    fun parent(): Tile = Tile(z-1, x/2, y/2)
}

/** The centre of the screen is useful before the corners. Never request invisible neighbours. */
internal fun visibleTiles(z: Int, tl: World, br: World): List<Tile> {
    val n = 1 shl z
    val cx = (tl.x + br.x) * n / 2.0
    val cy = (tl.y + br.y) * n / 2.0
    return buildList<Tile> {
        for (x in floor(tl.x*n).toInt().coerceAtLeast(0) until kotlin.math.ceil(br.x*n).toInt().coerceAtMost(n))
            for (y in floor(tl.y*n).toInt().coerceAtLeast(0) until kotlin.math.ceil(br.y*n).toInt().coerceAtMost(n))
                add(Tile(z,x,y))
    }.sortedBy {
        val dx = it.x + .5 - cx
        val dy = it.y + .5 - cy
        dx*dx + dy*dy
    }
}
