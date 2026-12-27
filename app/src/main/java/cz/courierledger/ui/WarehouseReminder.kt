package cz.courierledger.ui

import android.Manifest
import android.content.SharedPreferences
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cz.courierledger.db.TripDraft
import cz.courierledger.trips.Arrival
import cz.courierledger.trips.canMonitorArrival
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun WarehouseReminder(draft: TripDraft, checkingHistory: Boolean, onReview: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val state = remember(draft.token) { ArrivalState(context.applicationContext, draft.token) }
    val review by rememberUpdatedState(onReview)
    fun acknowledge(checkNow: Boolean) {
        cz.courierledger.trips.ShiftClock(context).arrive(draft)
        state.dismiss()
        WarehouseService.stop(context)
        if (checkNow) review()
    }
    var revision by remember(draft.token) { mutableIntStateOf(0) }
    var requesting by remember(draft.token) { mutableStateOf(false) }
    val pending by WarehouseService.pendingReview.collectAsState()
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requesting = false
        revision++
        val note = when {
            !state.precise -> "Нет точного GPS. Для сверки нажми «На складе» вручную."
            !state.notifications -> "Уведомления отключены. Проверка работает при открытом KurierX."
            else -> null
        }
        note?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    DisposableEffect(state) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "asked_arrival" || key?.startsWith("arrival_") == true) revision++
        }
        state.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { state.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val enabled = remember(revision, state) { state.enabled }
    val approved = remember(revision, state) { state.approved }
    val stage = remember(revision, state) { state.stage }
    val live = stage != Arrival.SUGGEST && stage != Arrival.DISMISSED

    if (enabled && !approved && !checkingHistory && !requesting) {
        fun decline() {
            state.prefs.edit().putBoolean("asked_arrival", true).putBoolean("arrival_enabled", false)
                .putBoolean("arrival_navigation_consent", false).apply()
        }
        AlertDialog(onDismissRequest = { decline() }, title = { Text("Напомнить о возврате на склад?") },
            text = { Text("С точным GPS KurierX проверяет возврат и при открытом навигаторе. Проверку можно остановить из уведомления. При надёжном сигнале меняется карточка клиента, если автопереход включён в настройках. Координаты поездки не сохраняются. Трассу закрываешь только ты.") },
            confirmButton = { TextButton(onClick = {
                requesting = true
                WarehouseService.limited.value = null
                state.prefs.edit().putBoolean("asked_arrival", true)
                    .putBoolean("arrival_navigation_consent", true).apply()
                val permissions = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permissions += Manifest.permission.POST_NOTIFICATIONS
                askPermissions.launch(permissions.toTypedArray())
            }) { Text("Включить") } },
            dismissButton = { TextButton(onClick = { decline() }) { Text("Вручную") } })
    }

    LaunchedEffect(owner, state, checkingHistory, enabled, approved, requesting, live) {
        if (!enabled || !approved || checkingHistory || stage == Arrival.DISMISSED) {
            WarehouseService.stop(context)
            return@LaunchedEffect
        }
        if (requesting || !live) return@LaunchedEffect
        // Never start a location service while the app is in the background. Once started
        // it tracks only this Room draft, even if a navigation app covers our Activity.
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            WarehouseService.limited.collectLatest { fallback ->
                if (!state.precise || !canMonitorArrival(draft.startedAt, System.currentTimeMillis())) {
                    WarehouseService.stop(context)
                } else if (state.notifications && fallback != draft.token) {
                    WarehouseService.start(context, draft)
                } else {
                    WarehouseService.stop(context)
                    if (fallback == draft.token) {
                        Toast.makeText(context, "Фоновый GPS недоступен. Оставь KurierX открытым.", Toast.LENGTH_LONG).show()
                    }
                    state.monitor(draft, background = false)
                }
            }
        }
    }

    LaunchedEffect(state, pending, stage, checkingHistory, enabled) {
        if (pending == state.token) {
            WarehouseService.pendingReview.value = null
            if (enabled && stage == Arrival.SUGGEST && !checkingHistory) {
                acknowledge(true)
            }
        }
    }
    if (enabled && !checkingHistory && stage == Arrival.SUGGEST && pending != draft.token) {
        AlertDialog(onDismissRequest = { state.dismiss() }, title = { Text("Ты на складе?") },
            text = { Text("Отметь возврат сейчас. Историю заказов можно сверить позже, трасса останется открытой.") },
            confirmButton = { TextButton(onClick = { acknowledge(false) }) { Text("Я уже на складе") } },
            dismissButton = {
                androidx.compose.foundation.layout.Column {
                    TextButton(onClick = { acknowledge(true) }) { Text("Сверить сейчас") }
                    TextButton(onClick = { state.dismiss() }) { Text("Продолжить трассу") }
                }
            })
    }
}
