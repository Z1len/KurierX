package cz.courierledger.trips

import cz.courierledger.db.RouteType
import cz.courierledger.ui.RunSample
import cz.courierledger.ui.enoughRuns
import org.junit.Assert.*
import org.junit.Test

class ShiftStageTest {
    private fun minute(h:Int,m:Int)=(h*60L+m)*60_000
    @Test fun warehouseArrivalIsIndependentOfReview() {
        val stamps=Stamps(minute(6,0),minute(6,18),minute(6,40))
            .arrive(minute(9,10)).arrive(minute(9,28))
        val recovered=Stamps.parse(stamps.stored())
        assertEquals(stamps,recovered)
        assertEquals(listOf(18L,22L,150L,30L),
            listOf(recovered.waiting,recovered.loading,recovered.outside,recovered.between(minute(9,40)))
                .map { requireNotNull(it)/60_000 })
        assertEquals(minute(3,40), listOf(stamps.waiting,stamps.loading,stamps.outside,stamps.between(minute(9,40))).filterNotNull().sum())
    }
    @Test fun unknownIntervalsRemainUnknownAndWrongOrderIsRejected() {
        val stamps=Stamps(queue=30L,start=110L,arrival=500L)
        assertNull(stamps.waiting)
        assertNull(stamps.loading)
        assertTrue(stamps.valid(15,600))
        assertFalse(stamps.copy(ramp=140L).valid(15,600))
        assertFalse(stamps.valid(31,600))
        assertFalse(stamps.valid(15,490))
        assertNull(Stamps().arrive(10L).arrival)
        assertEquals(stamps,Stamps.parse(stamps.stored()))
    }
    @Test fun dayRescanOverlappingCardsAndChangedAmountsAreIdempotent() {
        val first=Card("Modelová 10",3,0L,true,"Jan","Novak",completedMinute=510)
        val second=first.copy(address="Modelová 11",tip=1200L,completedMinute=530)
        val last=first.copy(address="Modelová 12",tip=4500L,completedMinute=555)
        val pass=collectDay(collectDay(emptyList(),listOf(last,second)),listOf(second,first))
        assertEquals(3,pass.size)
        assertEquals(pass,collectDay(pass,listOf(first,second,last)))
        assertNull(collectDay(pass,listOf(second.copy(tip=1500L)))[1].tip)
        assertEquals(4,collectDay(pass,listOf(first.copy(completedMinute=590))).size)
        val groups=dailyGroups(pass,listOf(DayRun(RouteType.REGION,1),DayRun(RouteType.OT,2)))
        assertEquals(510,groups[0].second.first().completionMinute())
        assertEquals(5700L,groups[1].second.sumOf{it.tip ?: 0L})
        assertTrue(runCatching{dailyGroups(pass,listOf(DayRun(RouteType.OT,4)))}.isFailure)
    }
    @Test fun gpsRequiresConfirmedVisitDepartureAndSustainedApproach() {
        fun run(gap:Double,accuracy:Double):List<Boolean>{
            val tracker=NextClient()
            return listOf(10.0,12.0,140.0,255.0,365.0).mapIndexed { i,d ->
                tracker.observe((i+1)*15_000L,accuracy,d,500-d,gap)
            }
        }
        assertEquals(listOf(false,false,false,false,true),run(500.0,8.0))
        assertFalse(run(30.0,7.0).any { it })
        assertFalse(run(500.0,75.0).any { it })
        val tracker=NextClient()
        assertFalse((1..8).any { tracker.observe(it*15_000L,5.0,300.0,500.0-it*50,500.0) })
    }
    @Test fun oneVisitNeedsMultipleFixesAndConfirmedDeparture() {
        val monitor=VisitWatch()
        for(i in 1..5) assertNull(monitor.observe(i*15_000L,6.0,12.0))
        assertNull(monitor.observe(90_000L,6.0,195.0))
        assertEquals(90_000L,monitor.observe(105_000L,6.0,300.0))
        assertNull(monitor.observe(120_000L,6.0,600.0))
    }
    @Test fun forecastThresholdRequiresBothPeopleAndVolume() {
        val sample=List(20){RunSample((it%5).toString(),12L,60_000L,1_000L,20_000L,280_000L)}
        assertTrue(enoughRuns(sample))
        assertFalse(enoughRuns(sample.drop(1)))
        assertFalse(enoughRuns(sample.map { it.copy(owner="same") }))
    }
}
