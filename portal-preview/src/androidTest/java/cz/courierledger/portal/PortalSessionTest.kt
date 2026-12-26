package cz.courierledger.portal

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PortalSessionTest {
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
