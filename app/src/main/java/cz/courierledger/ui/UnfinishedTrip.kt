package cz.courierledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cz.courierledger.db.TripDraft
import cz.courierledger.trips.TripStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun UnfinishedTripCard(store: TripStore, shiftId: Long, active: TripDraft?,
                               input: TripInput, onOpen: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var discard by remember(input) { mutableStateOf(false) }
    var deleting by remember(input) { mutableStateOf(false) }
    var error by remember(input) { mutableStateOf<String?>(null) }
    val expected = input.count.toIntOrNull() ?: 0
    val count = input.rows.size
    fun open(edit: Boolean) {
        input.inList = expected >= count && expected > 0 && (count > 0 || edit)
        if (edit) input.history = false
        input.editClients = edit && expected == count
        onOpen()
    }
    ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    input.history -> "Сверка заказов"
                    active != null -> "Трасса в пути"
                    count == 0 -> "План трассы"
                    count == expected -> "Можно выезжать"
                    else -> "Список клиентов"
                }, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                val progress = if (input.history) input.rows.count { it.tip != null || it.cancelled }
                    else if (active != null) input.selected + 1 else count
                Text("$progress / ${expected.takeIf { it > 0 } ?: "—"}", color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold)
            }
            input.remainingKm?.let {
                Text("План трассы  ·  ${formatRouteKm(it)} км", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (input.persistenceError) Text("Не удалось сохранить изменения. Не закрывай приложение.",
                color = MaterialTheme.colorScheme.error)
            Button(onClick = { open(false) }, enabled = !deleting,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                Text(if (input.history) "Продолжить сверку" else if (active != null) "Вернуться к трассе"
                    else "Вернуться к незаконченной трассе")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (count > 0 || expected > 0) OutlinedButton(onClick = { open(true) }, enabled = !deleting, modifier = Modifier.weight(1.25f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                    Text(if (count > 0) "Изменить клиентов" else "К списку клиентов")
                }
                TextButton(onClick = { discard = true; error = null }, enabled = !deleting,
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("Удалить трассу", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (discard) AlertDialog(
        onDismissRequest = { if (!deleting) discard = false },
        title = { Text("Удалить незакрытую трассу?") },
        text = {
            val state = if (active == null) "До выезда" else "В пути"
            Text(error ?: buildString {
                append("$state · $count заказов")
                input.remainingKm?.let { append("\nКилометраж · ${formatRouteKm(it)} км") }
                input.rows.firstOrNull()?.let { append("\nПервый адрес — ${it.address}") }
                append("\n\nЗакрытые трассы и начисления сохранятся.")
            })
        },
        dismissButton = { TextButton(onClick = { discard = false }, enabled = !deleting) { Text("Назад") } },
        confirmButton = {
            TextButton(enabled = !deleting, onClick = {
                deleting = true
                scope.launch {
                    try {
                        if (active != null) store.discard(active) else input.discardPlan(store, shiftId)
                        discard = false
                    } catch (e: CancellationException) { throw e }
                    catch (_: cz.courierledger.trips.DraftChanged) {
                        discard = false
                        android.widget.Toast.makeText(context,
                            "Трасса изменилась. Проверь список и подтверди удаление заново.", android.widget.Toast.LENGTH_LONG).show()
                    }
                    catch (_: Exception) {
                        store.refresh()
                        error = "Не удалось записать изменения. Проверь свободное место на телефоне. Данные приложения очищать не нужно."
                    }
                    finally { deleting = false }
                }
            }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
        })
}

@Composable
internal fun OrderMoves(input: TripInput, index: Int) {
    val size = input.rows.size
    var target by remember { mutableStateOf<String?>(null) }
    val label = "Заказ №${index + 1}"
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = { input.moveStop(index, index - 1) }, enabled = index > 0) {
            Icon(Icons.Rounded.KeyboardArrowUp, "$label выше")
        }
        if (size > 2) IconButton(onClick = { target = "" }) {
            Icon(Icons.Rounded.SwapVert, "$label на другое место", tint = MaterialTheme.colorScheme.primary)
        }
        IconButton(onClick = { input.moveStop(index, index + 1) }, enabled = index < size - 1) {
            Icon(Icons.Rounded.KeyboardArrowDown, "$label ниже")
        }
    }
    target?.let { value ->
        val position = value.toIntOrNull() ?: 0
        AlertDialog(onDismissRequest = { target = null }, title = { Text("Переместить заказ №${index + 1}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(input.rows.getOrNull(index)?.address.orEmpty())
                    OutlinedTextField(value, { target = it.filter(Char::isDigit).take(3) },
                        label = { Text("Место от 1 до $size") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = {
                TextButton(enabled = position in 1..size && position != index + 1,
                    onClick = { input.moveStop(index, position - 1); target = null }) { Text("Переместить") }
            },
            dismissButton = { TextButton(onClick = { target = null }) { Text("Назад") } })
    }
}
