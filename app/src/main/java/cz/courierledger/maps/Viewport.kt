package cz.courierledger.maps

import cz.courierledger.fuel.Geo
import kotlin.math.*

/** Normalised Web Mercator. Double precision is essential when placing an entrance at street zoom. */
internal data class World(val x: Double, val y: Double) {
    fun geo() = Geo(Math.toDegrees(atan(sinh(PI * (1 - 2 * y)))), (x * 360 - 180).coerceIn(-180.0,180.0))
}
internal fun Geo.world() = World((lon + 180) / 360, (1 - asinh(tan(Math.toRadians(lat.coerceIn(-85.051128,85.051128)))) / PI) / 2)

internal data class Viewport(val center: World, val zoom: Double) {
    fun scale(tile: Double) = tile * 2.0.pow(zoom)
    fun at(x: Double, y: Double, tile: Double) = World(center.x + x/scale(tile), center.y + y/scale(tile))
    fun move(dx: Double, dy: Double, factor: Double, x: Double, y: Double, tile: Double): Viewport {
        val fixed = at(x,y,tile)
        val next = copy(zoom = (zoom + log2(factor)).coerceIn(3.0,20.0))
        val s = next.scale(tile)
        return next.copy(center = World((fixed.x-(x+dx)/s).coerceIn(0.0,1.0), (fixed.y-(y+dy)/s).coerceIn(0.0,1.0)))
    }
    companion object {
        fun fit(points: List<Geo>, width: Double, height: Double, tile: Double, detail: Boolean = false): Viewport {
            val p = points.map { it.world() }
            require(p.isNotEmpty())
            val left = p.minOf { it.x }; val top = p.minOf { it.y }
            val right = p.maxOf { it.x }; val bottom = p.maxOf { it.y }
            val scale = min(width.coerceAtLeast(1.0)/(right-left),height.coerceAtLeast(1.0)/(bottom-top))
            return Viewport(World((left + right) / 2,(top + bottom) / 2),
                log2(scale/tile).coerceIn(3.0, if(detail) 18.5 else 16.0))
        }
    }
}
