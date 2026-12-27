package cz.courierledger.capacity

internal object CapacityNavigation {
    val requested=kotlinx.coroutines.flow.MutableStateFlow(false)
    fun route(intent:android.content.Intent?) {if(intent?.getBooleanExtra("capacity",false)==true)requested.value=true}
}
