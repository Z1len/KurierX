package cz.courierledger.maps

import cz.courierledger.fuel.Geo
import org.junit.Assert.*
import org.junit.Test

class ViewportTest {
    @Test fun loadCentreFirstAndNeverRequestOutsideTheVisibleArea() {
        val tiles = visibleTiles(3,World(.25,.25),World(.625,.625))
        assertEquals(9,tiles.size)
        assertEquals(Tile(3,3,3),tiles.first())
        assertTrue(tiles.all { it.x in 2..4 && it.y in 2..4 })
        assertEquals(Tile(2,1,1),tiles.first().parent())
    }
    @Test fun clippedWorldDoesNotRequestNegativeTileNumbers() {
        val tiles = visibleTiles(4,World(-.001,.97),World(.04,1.005))
        assertEquals(listOf(Tile(4,0,15)),tiles)
    }
    @Test fun streetLocationIsStableDuringZoomAndDrag() {
        val pin=Geo(50.0738,14.4759)
        val view=Viewport(pin.world(),17.0)
        val before=view.at(33.0,-52.0,512.0).geo()
        val zoom=view.move(10.0,31.0,1.8,33.0,-52.0,512.0)
        val after=zoom.at(43.0,-21.0,512.0).geo()
        assertTrue(before.meters(after)<0.001)
        assertTrue(pin.meters(pin.world().geo())<0.001)
    }
    @Test fun repeatedOrdersAtOneBuildingDoNotCorruptCamera() {
        val point=Geo(50.02,14.38)
        val camera=Viewport.fit(listOf(point,point),480.0,300.0,512.0,true)
        assertEquals(18.5,camera.zoom,0.0)
        assertTrue(camera.center.geo().meters(point)<0.001)
    }
    @Test fun distantAndNearbyStopsAreVisible() {
        val pts=listOf(Geo(50.08,14.4),Geo(50.00,14.2),Geo(50.05,14.3))
        val view=Viewport.fit(pts,460.0,350.0,512.0)
        pts.forEach {
            assertTrue(kotlin.math.abs(it.world().x-view.center.x)*view.scale(512.0)<=230.00001)
            assertTrue(kotlin.math.abs(it.world().y-view.center.y)*view.scale(512.0)<=175.00001)
        }
    }
}
