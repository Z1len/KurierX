package cz.courierledger.ui

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cz.courierledger.domain.PortalLine
import cz.courierledger.domain.ReportWindow
import cz.courierledger.domain.reconcilePortal
import cz.courierledger.portal.PortalFields
import cz.courierledger.portal.PortalHistory
import cz.courierledger.portal.PortalRecord
import cz.courierledger.portal.PortalSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class PortalData(
    val uid: String, val reports: ReportsState, val records: List<PortalRecord>, val failed: Boolean
)
internal val LocalPortal = compositionLocalOf<PortalData?> { null }

@Composable
internal fun rememberPortalData(uid: String?, vm: MainViewModel): PortalData? {
    if (uid.isNullOrBlank() || Build.VERSION.SDK_INT < 34) return null
    val context = LocalContext.current.applicationContext
    val reports by vm.reports.collectAsState()
    val revision by PortalHistory.revision.collectAsState()
    // Never render the previous account's values, even during the first frame of an account switch.
    val loaded = key(uid, revision) {
        produceState<Result<List<PortalRecord>>?>(null) {
            value = withContext(Dispatchers.IO) { runCatching { PortalHistory(context, uid).records() } }
        }.value
    } ?: return null
    return PortalData(uid, reports, loaded.getOrDefault(emptyList()), loaded.isFailure)
}

private val portalDay = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private val readTime = DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm")
private fun timeOf(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(readTime)
private fun PortalLine.title() = when (field) {
    "orders_month" -> "Заказы"
    "orders_total" -> "Прирост заказов"
    "bonuses" -> "Бонусы и компенсации"
    "earnings" -> "Начислено"
    else -> PortalFields.label(field)
}
private fun PortalLine.formatValue(value: Long) =
    if (field.startsWith("orders_")) value.toString() else reportCash(value)
private fun PortalLine.difference() = delta?.let { (if (it > 0) "+" else "") + formatValue(it) }.orEmpty()
private fun dates(from: LocalDate, to: LocalDate) = when {
    from == to -> from.format(portalDay)
    from.year == to.year -> from.format(DateTimeFormatter.ofPattern("dd.MM")) + " – " + to.format(portalDay)
    else -> from.format(portalDay) + " – " + to.format(portalDay)
}

@Composable
internal fun PortalComparison(
    range: ReportWindow? = null, home: Boolean = false, inPortal: Boolean = false
) {
    val data = LocalPortal.current ?: return
    val today = data.reports.today
    val report = data.reports.data
    val records = data.records
    val latest = records.firstOrNull()?.through ?: today
    val focus = if (home) today else minOf(latest, today)
    val window = range ?: ReportWindow(focus.withDayOfMonth(1), minOf(today, focus.withDayOfMonth(focus.lengthOfMonth())))
    val visible = remember(records, window, range) {
        if (range == null) records else records.filter { it.through in window.from..window.to }
    }
    if (home && visible.isEmpty()) return
    val lines = key(data.uid, records, report, today, window, home) {
        produceState<List<PortalLine>?>(null) {
            value = withContext(Dispatchers.Default) {
                report?.reconcilePortal(records, window, today, data.uid, closedOnly = home).orEmpty()
            }
        }.value
    } ?: return
    val differences = lines.filter { it.discrepancy }
    val pending = lines.any { it.local != null && it.pending }
    val waiting = lines.any { !it.opening && it.local == null }
    val first = lines.isNotEmpty() && lines.all { it.opening }
    val changed = differences.firstOrNull()
    if (home && changed == null) return
    val colors = MaterialTheme.colorScheme
    val accent = when {
        data.failed || changed != null -> colors.error
        pending || first || waiting || lines.isEmpty() -> colors.onSurfaceVariant
        else -> ReportPositive
    }
    var expanded by remember(data.uid, window) { mutableStateOf(!home) }
    val heading = when {
        data.failed -> "История портала недоступна"
        report == null -> data.reports.error ?: "Загрузка отчёта…"
        changed != null -> "Есть расхождения · " + differences.size
        lines.isEmpty() -> "Сверка с Rohlík"
        pending -> "Предварительные итоги"
        first -> "Точка отсчёта сохранена"
        waiting -> "Для сверки нужны закрытые смены"
        else -> "Проверенные показатели совпадают"
    }
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surface,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (lines.isNotEmpty()) Text("KurierX  /  Rohlík", style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant)
            Text(heading, color = accent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (home && changed != null && !expanded) {
                Text(changed.title() + " · " + changed.difference() + " у Rohlík")
                Text(dates(changed.from, changed.through), style = MaterialTheme.typography.bodySmall)
            }
            if (expanded) {
                if (first) Text("Старые заказы не учитываем. После следующей смены дождитесь обновления портала и сохраните показания за новый день.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (!data.failed && lines.isEmpty() && report != null) {
                    Text(when {
                        visible.isEmpty() -> "За этот период ещё нет показаний портала."
                        visible.any { "orders_total" in it.readings } ->
                            "Для общего счётчика нужны два отчётных дня без сброса. Для одного дня нужен также итог накануне."
                        else -> "Нет сопоставимых итогов. Проверьте даты, аккаунт и период сумм. Для части месяца нужен итог накануне."
                    }, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (lines.isNotEmpty()) {
                    if (lines.any { it.local != null }) Text("Разница = Rohlík − KurierX", style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                    for (line in lines) {
                        HorizontalDivider(color = colors.outlineVariant)
                        if (line.local == null) {
                            val label = if (line.opening && line.field == "orders_total") "Всего заказов" else line.title()
                            Text(label + " в Rohlík · " + line.formatValue(line.portal), fontWeight = FontWeight.Bold)
                            Text(if (line.opening) "Начальное показание по " + line.through.format(portalDay)
                            else dates(line.from, line.through) + ". Проверьте «Отчёты» → «Заказы». Убедитесь, что трассы и смены за эти дни закрыты.",
                                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            if (line.opening && line.pending) Text("После обновления портала повторите скан за этот же день.",
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            continue
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(line.title(), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Text(line.difference(), fontWeight = FontWeight.Bold,
                                color = when {
                                    line.pending -> colors.onSurfaceVariant
                                    line.delta != 0L -> colors.error
                                    else -> ReportPositive
                                })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text("KurierX", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                Text(line.formatValue(line.local), fontWeight = FontWeight.Medium)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("Rohlík", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                Text(line.formatValue(line.portal), fontWeight = FontWeight.Medium)
                            }
                        }
                        Text(dates(line.from, line.through) + (if (line.pending) " · предварительно" else "") +
                            "\nСчитано " + timeOf(line.capturedAt), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    if (pending) Text("Обновите данные после закрытия дня и смены. Предварительные расхождения не вызывают предупреждений.",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (lines.any { it.local != null && (it.through < window.to || it.from > window.from) })
                        Text("Сравнены только даты под каждым показателем.", style = MaterialTheme.typography.bodySmall)
                }
                if (!home && visible.isNotEmpty()) PortalHistoryRows(visible)
                if (!inPortal) OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { PortalSession.show() }) {
                    Text("Обновить из портала")
                }
            }
            if (home) TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Свернуть" else "Посмотреть расхождения")
            }
        }
    }
}

@Composable
private fun PortalHistoryRows(records: List<PortalRecord>) {
    var count by remember(records) { mutableIntStateOf(0) }
    TextButton(onClick = { count = if (count > 0) 0 else 5 }) {
        Text(if (count > 0) "Скрыть историю" else "История показаний (" + records.size + ")")
    }
    for (record in records.take(count)) {
        HorizontalDivider()
        Text("По " + record.through.format(portalDay), fontWeight = FontWeight.Bold)
        Text("Считано " + timeOf(record.capturedAt), style = MaterialTheme.typography.bodySmall)
        for ((key, reading) in record.readings) {
            Text(PortalFields.label(key) + "  ·  " + reading.value, style = MaterialTheme.typography.bodyMedium)
        }
        if (!record.moneyConfirmed && record.readings.keys.any { it in setOf("tips", "bonuses", "penalties", "earnings") })
            Text("Период сумм не подтверждён", style = MaterialTheme.typography.bodySmall)
    }
    if (count > 0 && count < records.size) TextButton(onClick = { count += 5 }) { Text("Показать ещё") }
}
