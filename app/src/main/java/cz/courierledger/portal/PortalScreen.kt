package cz.courierledger.portal

import android.Manifest
import android.app.Activity
import android.app.DatePickerDialog
import android.app.NotificationManager
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val order = listOf("orders_month", "orders_total", "karma", "rating", "delay", "blocks", "shifts",
    "shift_time", "earnings", "tips", "bonuses", "penalties")
private val amounts = setOf("earnings", "tips", "bonuses", "penalties")
private val dateText = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private val stamp = DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm")

@Composable
internal fun PortalScreen(
    owner: String, onBack: () -> Unit,
    onGuide: (() -> Unit)? = null,
    savePlan: (suspend (List<PortalPlan.Block>) -> Int)? = null,
    comparison: (@Composable () -> Unit)? = null
): Unit = key(owner) {
    val context = LocalContext.current
    val job = rememberCoroutineScope()
    val history = remember(owner) { PortalHistory(context.applicationContext, owner) }
    val session by PortalSession.state.collectAsState()
    val state = if (session.owner == owner) session else PortalState(owner)
    var archive by remember { mutableStateOf(PortalArchive()) }
    val saved = archive.display
    var working by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var clearDialog by remember { mutableStateOf(false) }
    var remind by remember { mutableStateOf(history.reminders) }
    val draft = state.draft
    val checked = state.checked
    val readAt = draft.values.maxOfOrNull { it.at }
    val observed = readAt?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
        ?: LocalDate.now()
    var through by rememberSaveable(readAt) { mutableStateOf(observed) }
    var moneyConfirmed by remember(readAt, through, checked.intersect(amounts)) { mutableStateOf(false) }
    val includesMoney = checked.any { it in amounts }
    val opening = comparison != null && archive.startsTracking(through, checked, moneyConfirmed)
    val contradictory = "orders_month" in checked && "orders_total" in checked &&
        (draft["orders_month"]?.value?.toLongOrNull() ?: 0L) >
        (draft["orders_total"]?.value?.toLongOrNull() ?: Long.MAX_VALUE)
    val scroll = rememberScrollState()

    LaunchedEffect(owner) {
        PortalSession.bind(context, owner)
        val loaded = withContext(Dispatchers.IO) { runCatching { history.snapshot() } }
        archive = loaded.getOrDefault(PortalArchive())
        loadFailed = loaded.isFailure
        working = false
    }

    fun setAlert(enable: Boolean) {
        val allowed = enable && context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        history.reminders = allowed
        remind = allowed
        if (!allowed) PortalReminder.cancel(context)
        notice = when {
            enable && !allowed -> "Уведомления отключены в настройках Android."
            allowed -> "После следующего сохранения напомним на следующий день примерно в это же время."
            else -> "Напоминание отключено."
        }
    }

    val notification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        setAlert(allowed)
        if (!allowed) notice = "Без разрешения Android напоминание не появится."
    }
    val selectWindow = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && !state.running) {
            PortalSession.starting(owner)?.let { id ->
                PortalCaptureService.start(context, id, result.resultCode, data)
            }
        } else notice = "Выбор окна отменён."
    }

    fun leave() {
        if (state.running) PortalCaptureService.stop(context)
        onBack()
    }
    BackHandler { if (!working) leave() }

    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { leave() }, enabled = !working) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад")
            }
            Text("Kurýrní portál", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (onGuide != null && !state.running) TextButton(onClick = onGuide, enabled = !working) {
                Text("Обучение")
            }
        }
        Surface(color = scheme.surface, shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    when {
                        state.running -> "Идёт распознавание"
                        state.plan.isNotEmpty() -> "Проверьте график"
                        draft.isNotEmpty() -> "Проверьте показатели"
                        else -> "Данные с экрана"
                    }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
                )
                Text(when {
                    state.running -> "В меню портала откройте нужный раздел. Покажите итог с валютой или весь месяц в «Moje bloky» на пару секунд. Вернитесь сюда и остановите сеанс."
                    state.plan.isNotEmpty() -> if (draft.isEmpty()) "Сверьте блоки с «Moje bloky» перед сохранением."
                        else "Показатели для сверки ниже. График и показания сохраняются отдельно."
                    draft.isNotEmpty() -> "Проверьте аккаунт и дату отчёта. Снимите отметки с неверных значений. Расчёт зарплаты останется без изменений."
                    else -> "Войдите в портал заранее. В Android выберите «Одно приложение» и Kurýrní portál. Если доступен только весь экран, отмените выбор. Во время распознавания не вводите пароли и коды."
                }, color = scheme.onSurfaceVariant)
                if (state.running) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Показателей: ${draft.size}   ·   Блоков: ${state.plan.size}")
                    Button(onClick = { PortalCaptureService.stop(context) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.StopCircle, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Остановить и проверить")
                    }
                } else if (draft.isEmpty() && state.plan.isEmpty()) {
                    Button(
                        enabled = !working && Build.VERSION.SDK_INT >= 34,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                        onClick = {
                            notice = ""
                            val projection = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            try {
                                selectWindow.launch(projection.createScreenCaptureIntent())
                            } catch (_: RuntimeException) {
                                notice = "Android не открыл выбор окна."
                            }
                        }
                    ) {
                        Icon(Icons.Rounded.CropFree, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Выбрать окно портала")
                    }
                    if (savePlan != null) Text("Для графика откройте «Moje bloky». Покажите месяц целиком, с годом и днями недели.",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("До 3 минут. Кадры обрабатываются на телефоне и не сохраняются. Для каждого нового сеанса Android попросит выбрать окно.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    if (comparison != null) Text("Для быстрого доступа добавьте «Сверка KurierX» в быстрые настройки Android.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                if (!state.running && state.message.isNotBlank()) {
                    Text(state.message, style = MaterialTheme.typography.bodyMedium)
                    if (draft.isEmpty() && state.plan.isEmpty() && state.frames > 0) Text(
                        "Данные не найдены. Покажите «Přehled» с цифрами или весь месяц с заголовком в «Moje bloky».",
                        color = scheme.onSurfaceVariant
                    )
                }
            }
        }
        if (notice.isNotBlank()) Text(notice, color = scheme.primary)
        if (!state.running && state.plan.isNotEmpty()) {
            PortalPlanReview(state.plan, working, canSave = savePlan != null, discard = {
                PortalSession.clearPlan(owner)
                notice = ""
            }, save = { selected ->
                if (savePlan != null && !working) {
                    working = true
                    job.launch {
                        try {
                            val added = savePlan(selected)
                            PortalSession.clearPlan(owner)
                            notice = if (added == 0) "Эти блоки уже есть в календаре."
                                else "Добавлено в календарь: $added. Проверьте график в разделе «Смена»."
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: IllegalArgumentException) {
                            notice = e.message ?: "Проверьте выбранные блоки."
                        } catch (_: Exception) {
                            notice = "Не удалось сохранить график. Проверьте аккаунт и повторите попытку."
                        } finally {
                            working = false
                        }
                        scroll.scrollTo(0)
                    }
                }
            })
        }
        if (!state.running && state.plan.isEmpty() && draft.isEmpty() && !working && !loadFailed && saved.isNotEmpty() && comparison != null) {
            comparison()
        }
        if (loadFailed) Text("Не удалось прочитать предыдущую сводку. Сохранение отключено до очистки.", color = scheme.error)
        if (!state.running && draft.isNotEmpty()) {
            Surface(shape = RoundedCornerShape(16.dp), color = scheme.surface) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("По какой день включительно?", fontWeight = FontWeight.Bold)
                    if (opening) Text("Первый скан задаст точку отсчёта. Закройте смену и дождитесь обновления портала. Старые заказы не попадут в разницу.",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("Выберите последний учтённый день. «Aktualizace dat» показывает время обновления портала.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilterChip(enabled = !working, selected = through == observed, onClick = { through = observed },
                            label = { Text("День чтения") })
                        FilterChip(enabled = !working, selected = through == observed.minusDays(1),
                            onClick = { through = observed.minusDays(1) }, label = { Text("Днём ранее") })
                    }
                    OutlinedButton(enabled = !working, onClick = {
                        DatePickerDialog(context, { _, y, m, d ->
                            val chosen = LocalDate.of(y, m + 1, d)
                            if (chosen <= observed) through = chosen
                        }, through.year, through.monthValue - 1, through.dayOfMonth).apply {
                            datePicker.maxDate = observed.plusDays(1).atStartOfDay(ZoneId.systemDefault())
                                .toInstant().toEpochMilli() - 1L
                        }.show()
                    }) { Text("По " + through.format(dateText) + "  ·  Изменить") }
                    if (through == observed) Text("Итог дня предварительный. Обновите его после закрытия дня в Rohlík.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    if (includesMoney) {
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().toggleable(moneyConfirmed, enabled = !working, role = Role.Checkbox,
                            onValueChange = { moneyConfirmed = it }), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = moneyConfirmed, onCheckedChange = null)
                            Spacer(Modifier.width(10.dp))
                            Text("Выбранные суммы — итоги с 1-го по " + through.format(dateText) + " включительно",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        Text("Проверьте итоги за месяц. Повторы при прокрутке не суммируются. Отдельные операции из списка исключите. Бонусы включают компенсации, начисления сверяются до вычета топлива и авансов. Без отметки суммы останутся в истории.",
                            color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (contradictory) Text("Заказов за месяц больше, чем за всё время. Снимите отметку с неверного счётчика.",
                color = scheme.error)
            if (draft.values.any { it.changed }) Text(
                "Во время просмотра были разные значения. Показаны последние. Отметьте их только после сверки с итогом в портале.", color = scheme.secondary
            )
            ReadingList(draft, checked) { field ->
                if (!working) PortalSession.toggle(owner, field)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text("Напомнить на следующий день", fontWeight = FontWeight.SemiBold)
                Text("Одно уведомление примерно в то же время, когда вы сохранили данные. Захват запускаете вы.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            Switch(checked = remind, enabled = !working, onCheckedChange = { enable ->
                if (enable && Build.VERSION.SDK_INT >= 33) notification.launch(Manifest.permission.POST_NOTIFICATIONS)
                else setAlert(enable)
            })
        }
        if (!state.running && draft.isNotEmpty()) {
            Button(
                enabled = !working && !loadFailed && !contradictory && checked.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val accepted = PortalReview.merge(emptyMap(), draft, checked)
                    val record = PortalRecord(through, accepted, includesMoney && moneyConfirmed)
                    val count = checked.size
                    working = true
                    job.launch {
                        val stored = withContext(Dispatchers.IO) { runCatching { history.save(record); history.snapshot() }.getOrNull() }
                        if (stored != null) {
                            archive = stored
                            PortalSession.reset(owner)
                            notice = "Сохранено показателей: $count · по " + record.through.format(dateText)
                            if (remind) runCatching { PortalReminder.schedule(context) }.onFailure {
                                notice += ". Напоминание не установлено."
                            }
                            working = false
                            scroll.scrollTo(0)
                        } else {
                            working = false
                            notice = "Не удалось сохранить данные. Повторите попытку."
                        }
                    }
                }
            ) {
                Text(if (opening) "Сохранить точку отсчёта"
                    else if (comparison == null) "Сохранить выбранные (${checked.size})"
                    else "Сохранить и сверить (${checked.size})")
            }
            TextButton(enabled = !working, onClick = { PortalSession.reset(owner); notice = "" }) {
                Text("Отбросить показания")
            }
        }
        if (saved.isNotEmpty()) {
            HorizontalDivider()
            Text("Последние показания", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            ReadingList(saved)
        }
        if (saved.isNotEmpty() || loadFailed) {
            TextButton(enabled = !working && !state.running, onClick = { clearDialog = true }) {
                Text("Удалить историю портала", color = scheme.error)
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    if (clearDialog) AlertDialog(
        onDismissRequest = { clearDialog = false },
        title = { Text("Удалить всю историю портала?") },
        text = { Text("Все снимки показателей этого аккаунта будут удалены с телефона. Напоминание отключится. Заказы и зарплата сохранятся.") },
        confirmButton = {
            TextButton(onClick = {
                clearDialog = false
                working = true
                job.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { history.clear() }.isSuccess }
                    if (ok) {
                        archive = PortalArchive()
                        loadFailed = false
                        setAlert(false)
                        notice = "Сводка удалена."
                    } else notice = "Не удалось удалить сводку."
                    working = false
                }
            }) { Text("Удалить", color = scheme.error) }
        },
        dismissButton = { TextButton(onClick = { clearDialog = false }) { Text("Отмена") } }
    )
    Unit
}

@Composable
private fun ReadingList(data: Readings, checked: Set<String>? = null, toggle: ((String) -> Unit)? = null) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth()) {
            order.filter { it in data }.forEachIndexed { index, field ->
                val row = data.getValue(field)
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                val select = if (checked != null && toggle != null)
                    Modifier.toggleable(field in checked, role = Role.Checkbox, onValueChange = { toggle(field) })
                else Modifier
                Row(Modifier.fillMaxWidth().then(select).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(PortalFields.label(field), fontWeight = FontWeight.Medium)
                        Text(stamp.format(Instant.ofEpochMilli(row.at).atZone(ZoneId.systemDefault())),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(row.value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        color = if (row.changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    if (checked != null) {
                        Spacer(Modifier.width(12.dp))
                        Checkbox(checked = field in checked, onCheckedChange = null)
                    }
                }
            }
        }
    }
}
