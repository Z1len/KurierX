package cz.courierledger.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import cz.courierledger.CourierLedgerApp
import cz.courierledger.MainActivity
import cz.courierledger.db.TripDraft
import cz.courierledger.fuel.Finder
import cz.courierledger.fuel.Geo
import cz.courierledger.fuel.Warehouses
import cz.courierledger.trips.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Only the random trip token and coarse state persist. An on-screen GPS marker expires in one minute. */
internal class ArrivalState(private val context: Context, val token: String) {
    val prefs = context.getSharedPreferences("courier_ledger_settings", Context.MODE_PRIVATE)
    val enabled get() = prefs.getBoolean("arrival_enabled", true)
    val approved get() = prefs.getBoolean("asked_arrival", false) &&
        prefs.getBoolean("arrival_navigation_consent", false)
    val precise get() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val notifications get() = context.getSystemService(NotificationManager::class.java)?.let { manager ->
        manager.areNotificationsEnabled() && listOf(TRACKING, RETURNED).none {
            manager.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE
        }
    } == true

    var stage: Arrival
        get() {
            if (prefs.getString("arrival_token", null) != token) return Arrival.AT_START
            return Arrival.entries.firstOrNull { it.name == prefs.getString("arrival_stage", null) } ?: Arrival.AT_START
        }
        set(value) {
            prefs.edit().putString("arrival_token", token).putString("arrival_stage", value.name).apply()
        }

    fun dismiss() {
        stage = Arrival.DISMISSED
        context.getSystemService(NotificationManager::class.java)?.cancel(RETURN_ID)
    }

    suspend fun monitor(draft: TripDraft, background: Boolean) {
        val finder = Finder(context.applicationContext)
        var depot: Geo? = null
        val clock = ShiftClock(context)
        var tracker = NextClient()
        var visit = VisitWatch()
        var tracked = -1
        val trips = (context.applicationContext as CourierLedgerApp).repository.trips
        while (currentCoroutineContext().isActive && enabled && approved && precise &&
            canMonitorArrival(draft.startedAt, System.currentTimeMillis()) &&
            stage != Arrival.DISMISSED && stage != Arrival.SUGGEST && (!background || notifications)) {
            try {
                val point = depot ?: withContext(Dispatchers.IO) {
                    finder.resolve(Warehouses.addresses.getValue(draft.warehouse))
                }.also { depot = it }
                val fix = finder.locateFix {
                    usableArrivalFix(draft.startedAt, it.time, System.currentTimeMillis(), it.accuracy)
                }
                currentCoroutineContext().ensureActive()
                if (!enabled || !approved || !precise || !canMonitorArrival(draft.startedAt, System.currentTimeMillis())) return
                val marker = draft.token to fix
                WarehouseService.position.value = marker
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    WarehouseService.position.compareAndSet(marker, null)
                }, 60_000L)
                if (stage == Arrival.DISMISSED) return
                if (clock.autoNext && prefs.getString("manual_stop_token", null) != token) {
                    val current = (context.applicationContext as CourierLedgerApp).repository.dao.draft(draft.shiftId)
                    if (current != null && current.token == token && !TripStore.reviewing(current)) {
                        val index = TripStore.selected(current)
                        if (index != tracked) { tracker = NextClient(); visit = VisitWatch(); tracked = index }
                        val activePoint=TripStore.activePoint(current,index)
                        if (activePoint != null) {
                            visit.observe(fix.time,fix.accuracy,fix.point.meters(activePoint.second))?.let {
                                clock.visit(current,activePoint.first,it)
                            }
                        }
                        val segment = TripStore.segment(current, index)
                        if (segment != null && tracker.observe(fix.time, fix.accuracy,
                                fix.point.meters(segment.first), fix.point.meters(segment.second),
                                segment.first.meters(segment.second)) &&
                            prefs.getString("manual_stop_token",null) != token && clock.autoNext &&
                            trips.advance(current,index)) {
                            WarehouseService.advanced.value = token to (index+1)
                        }
                    }
                }
                val next = stage.observe(fix.point.meters(point), fix.accuracy)
                if (next != stage) stage = next
                if (next == Arrival.SUGGEST || next == Arrival.DISMISSED) return
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Location or geocoding may be temporarily offline. Retry without logging coordinates.
            }
            delay(if (clock.autoNext) 12_000L else 35_000L)
        }
    }
}

private const val TRACKING = "warehouse_tracking"
private const val RETURNED = "warehouse_return"
private const val GPS_ID = 8501
private const val RETURN_ID = 8502
private const val TOKEN = "trip_token"
private const val SHIFT = "shift_id"
private const val REVIEW = "cz.courierledger.REVIEW_RETURN"
private const val STOP = "cz.courierledger.STOP_RETURN"

class WarehouseService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var current: String? = null

    companion object {
        internal val advanced = MutableStateFlow<Pair<String,Int>?>(null)
        internal val position = MutableStateFlow<Pair<String,Finder.Fix>?>(null)
        internal val pendingReview = MutableStateFlow<String?>(null)
        internal val limited = MutableStateFlow<String?>(null)

        internal fun handleReviewIntent(context: Context, intent: Intent?) {
            if (intent?.action != REVIEW) return
            val token = intent.getStringExtra(TOKEN) ?: return
            if (ArrivalState(context, token).stage == Arrival.SUGGEST) pendingReview.value = token
            intent.removeExtra(TOKEN)
        }

        internal fun start(context: Context, draft: TripDraft) {
            val command = Intent(context, WarehouseService::class.java)
                .putExtra(SHIFT, draft.shiftId).putExtra(TOKEN, draft.token)
            try {
                if (context.startForegroundService(command) == null) limited.value = draft.token
            } catch (_: RuntimeException) {
                limited.value = draft.token
            }
        }

        internal fun stop(context: Context) {
            context.stopService(Intent(context, WarehouseService::class.java))
            context.getSystemService(NotificationManager::class.java)?.cancel(RETURN_ID)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getStringExtra(TOKEN)
        if (intent == null || token == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val state = ArrivalState(this, token)
        if (intent.action == STOP) {
            if (current == null || current == token) {
                if (current == token || state.prefs.getString("arrival_token", null) == token) state.dismiss()
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (current == token && worker?.isActive == true) return START_NOT_STICKY
        val shift = intent.getLongExtra(SHIFT, -1L)
        current = token
        worker?.cancel()
        try {
            val manager = getSystemService(NotificationManager::class.java) ?: error("NotificationManager")
            manager.createNotificationChannel(NotificationChannel(TRACKING, "GPS на трассе", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel(RETURNED, "Возврат на склад", NotificationManager.IMPORTANCE_HIGH))
            val cancel = PendingIntent.getService(this, GPS_ID, Intent(this, WarehouseService::class.java)
                .setAction(STOP).putExtra(TOKEN, token), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val note = NotificationCompat.Builder(this, TRACKING)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("KurierX · Трасса в пути")
                .setContentText("GPS проверяет возврат на склад")
                .setOngoing(true).setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(openApp(token, false))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Остановить GPS", cancel)
                .build()
            ServiceCompat.startForeground(this, GPS_ID, note,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            manager.cancel(RETURN_ID)
        } catch (_: RuntimeException) {
            limited.value = token
            stopSelf()
            return START_NOT_STICKY
        }

        val dao = (application as CourierLedgerApp).database.courierDao()
        worker = scope.launch {
            try {
                combine(dao.watchDraft(shift), dao.observeActiveShift()) { draft, active ->
                    draft?.takeIf { it.token == token && active?.id == shift }
                }.distinctUntilChanged().collectLatest { draft ->
                    if (draft != null) {
                        state.monitor(draft, background = true)
                        ensureActive()
                        if (state.enabled && state.approved && state.stage == Arrival.SUGGEST &&
                            state.notifications && dao.draft(shift)?.token == token && dao.activeShift()?.id == shift) {
                            notifyReturn(token)
                        }
                    }
                    if (current == token) stopSelf()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                limited.value = token
                if (current == token) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun openApp(token: String, review: Boolean): PendingIntent {
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (review) launch.setAction(REVIEW).putExtra(TOKEN, token)
        return PendingIntent.getActivity(this, if (review) RETURN_ID else GPS_ID, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    @SuppressLint("MissingPermission")
    private fun notifyReturn(token: String) {
        val note = NotificationCompat.Builder(this, RETURNED)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Ты на складе?")
            .setContentText("Нажми, чтобы отметить возврат и сверить историю.")
            .setContentIntent(openApp(token, true)).setAutoCancel(true)
            .setTimeoutAfter(60 * 60 * 1000L).build()
        getSystemService(NotificationManager::class.java)?.notify(RETURN_ID, note)
    }

    override fun onDestroy() {
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
