package cz.courierledger.portal

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PortalSessionTest {
    @Test fun repeatedGridFramesAndReadingsCanBeConfirmedSeparately() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            try {
                PortalSession.bind(context, "courier")
                val block = PortalPlan.Block(java.time.LocalDate.of(2025, 6, 9), 390, 4, "L")
                val id = checkNotNull(PortalSession.starting("courier"))
                repeat(6) { PortalSession.observed(id, mapOf("orders_month" to "230"), 10L, listOf(block)) }
                PortalSession.ended(id, "done")
                assertEquals(listOf(block), PortalSession.state.value.plan)
                PortalSession.reset("courier")
                assertTrue(PortalSession.state.value.draft.isEmpty())
                assertTrue(PortalSession.starting("courier") == null)
                PortalSession.clearPlan("other")
                assertEquals(listOf(block), PortalSession.state.value.plan)
                PortalSession.clearPlan("courier")
                val next = checkNotNull(PortalSession.starting("courier"))
                PortalSession.observed(next, mapOf("orders_month" to "235"), 20L, listOf(block))
                PortalSession.ended(next, "done")
                PortalSession.clearPlan("courier")
                assertEquals(setOf("orders_month"), PortalSession.state.value.checked)
                PortalSession.bind(context, "other")
                PortalSession.observed(next, emptyMap(), 30L, listOf(block))
                assertTrue(PortalSession.state.value.plan.isEmpty())
                assertTrue(PortalSession.state.value.draft.isEmpty())
            } finally { PortalSession.bind(context, "") }
        }
    }

    @Test fun delayedResultsCannotCrossSessionsOrAccounts() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            try {
                PortalSession.bind(context, "first")
                PortalSession.starting("first")
                val old = checkNotNull(PortalSession.activeId)
                PortalSession.bind(context, "second")
                PortalSession.starting("second")
                val active = checkNotNull(PortalSession.activeId)
                assertTrue(PortalSession.starting("first") == null)
                assertTrue(PortalSession.starting("second") == null)
                assertEquals(active, PortalSession.activeId)

                PortalSession.started(old)
                PortalSession.observed(old, mapOf("orders_month" to "70"), 10L)
                PortalSession.ended(old, "late callback")
                assertTrue(PortalSession.state.value.running)
                assertTrue(PortalSession.state.value.draft.isEmpty())
                PortalSession.observed(active, mapOf("orders_month" to "42"), 20L)
                PortalSession.ended(active, "done")
                val result = PortalSession.state.value
                assertEquals("second", result.owner)
                assertEquals("42", result.draft.getValue("orders_month").value)
                assertEquals(20L, result.draft.getValue("orders_month").at)
                assertEquals(setOf("orders_month"), result.checked)

                PortalSession.starting("second")
                PortalSession.ended(active, "late callback")
                assertTrue(PortalSession.state.value.running)
                assertTrue(PortalSession.state.value.draft.isEmpty())
            } finally {
                PortalSession.bind(context, "")
            }
        }
    }
}
