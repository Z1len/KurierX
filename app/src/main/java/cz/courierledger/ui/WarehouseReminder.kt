package cz.courierledger.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cz.courierledger.db.TripDraft
import cz.courierledger.fuel.Finder
import cz.courierledger.fuel.Warehouses
import cz.courierledger.trips.Arrival
import cz.courierledger.trips.observe
import kotlinx.coroutines.*

@Composable
internal fun WarehouseReminder(draft: TripDraft, checkingHistory: Boolean, onReview: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val finder = remember { Finder(context.applicationContext) }
    var stage by rememberSaveable(draft.token) { mutableStateOf(Arrival.AT_START) }
    val fine = Manifest.permission.ACCESS_FINE_LOCATION
    val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
    var granted by remember(draft.token) {
        mutableStateOf(ContextCompat.checkSelfPermission(context, fine) == PackageManager.PERMISSION_GRANTED)
    }
    val settings = remember { context.getSharedPreferences("courier_ledger_settings",0) }
    var ask by rememberSaveable(draft.token) { mutableStateOf(!granted && settings.getBoolean("arrival_enabled", true) && !settings.getBoolean("asked_arrival", false)) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = it[fine] == true
    }
    if (ask) {
        AlertDialog(onDismissRequest = { ask = false }, title = { Text("Напомнить о возврате на склад?") },
            text = { Text("Для этого нужен точный GPS. Проверка идёт, пока KurierX открыт на экране. Закрыть трассу можно и вручную.") },
            confirmButton = { TextButton(onClick = {
                settings.edit().putBoolean("asked_arrival",true).apply()
                ask = false
                request.launch(arrayOf(fine,coarse))
            }) { Text("Включить") } },
            dismissButton = { TextButton(onClick = {
                settings.edit().putBoolean("asked_arrival",true).apply()
                settings.edit().putBoolean("arrival_enabled",false).apply()
                ask = false
            }) { Text("Вручную") } })
    }
    val enabled = settings.getBoolean("arrival_enabled", true)
    LaunchedEffect(owner, draft.token, granted, enabled, checkingHistory) {
        if (!enabled || !granted || checkingHistory) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var target: cz.courierledger.fuel.Geo? = null
            while (isActive && stage != Arrival.DISMISSED && stage != Arrival.SUGGEST) {
                try {
                    val depot = target ?: withContext(Dispatchers.IO) {
                        finder.resolve(Warehouses.addresses.getValue(draft.warehouse))
                    }.also { target = it }
                    val fix = finder.locateFix {
                        it.accuracy in 0.0..120.0 && it.time >= draft.startedAt &&
                            System.currentTimeMillis() - it.time in 0L..60_000L
                    }
                    stage = stage.observe(fix.point.meters(depot), fix.accuracy)
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { /* GPS is optional, manual review stays available. */ }
                delay(35_000)
            }
        }
    }
    if (enabled && !checkingHistory && stage == Arrival.SUGGEST) {
        AlertDialog(onDismissRequest = { stage = Arrival.DISMISSED }, title = { Text("Ты на складе?") },
            text = { Text("По плану заказов  ·  ${draft.expected}. Открой Historie zakázek на рабочем телефоне.") },
            confirmButton = { TextButton(onClick = { stage = Arrival.DISMISSED; onReview() }) { Text("Сверить историю") } },
            dismissButton = { TextButton(onClick = { stage = Arrival.DISMISSED }) { Text("Продолжить трассу") } })
    }
}
