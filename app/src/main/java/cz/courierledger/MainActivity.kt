package cz.courierledger

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import cz.courierledger.portal.PortalSession
import cz.courierledger.ui.CourierApp
import cz.courierledger.ui.WarehouseService

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PortalSession.route(intent)
        cz.courierledger.capacity.CapacityNavigation.route(intent)
        WarehouseService.handleReviewIntent(this, intent)
        setContent { CourierApp((application as CourierLedgerApp).repository) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        PortalSession.route(intent)
        cz.courierledger.capacity.CapacityNavigation.route(intent)
        WarehouseService.handleReviewIntent(this, intent)
    }
}
