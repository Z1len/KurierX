package cz.courierledger.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.domain.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

internal val ReportPositive = Color(0xFF76E0B0)
private val ru = Locale("ru")
private val shortDate = DateTimeFormatter.ofPattern("dd.MM.yy", ru)
private val fullDate = DateTimeFormatter.ofPattern("d MMMM", ru)
private val shortMonth = DateTimeFormatter.ofPattern("LLL", ru)
private fun YearMonth.name(year: Boolean = false): String =
    month.getDisplayName(TextStyle.FULL_STANDALONE, ru).replaceFirstChar { it.titlecase(ru) } +
        if (year) " ${this.year}" else ""

private val instrumentals = listOf("январём","февралём","мартом","апрелем","маем","июнем",
    "июлем","августом","сентябрём","октябрём","ноябрём","декабрём")
private val datives = listOf("январю","февралю","марту","апрелю","маю","июню",
    "июлю","августу","сентябрю","октябрю","ноябрю","декабрю")
private fun ReportWindow.caption(): String = when {
    from == to -> from.format(fullDate)
    YearMonth.from(from) == YearMonth.from(to) -> "${from.dayOfMonth}–${to.format(fullDate)}"
    else -> "${from.format(shortDate)} – ${to.format(shortDate)}"
}

private fun grouped(value: Long) = (if (value < 0) "−" else "") +
    value.toString().removePrefix("-").reversed().chunked(3).joinToString("\u00a0").reversed()
internal fun reportCash(hellers: Long): String {
    val rest = abs(hellers % 100)
    val whole = if (hellers in -99L..-1L) "−0" else grouped(hellers / 100)
    return whole + (if (rest == 0L) "" else "," + rest.toString().padStart(2,'0')) + " Kč"
}

internal fun reportTime(minutes: Long): String {
    val hours = abs(minutes / 60)
    val rest = abs(minutes % 60)
    return (if (minutes < 0) "−" else "") + when {
        rest == 0L -> "$hours ч"
        hours == 0L -> "$rest мин"
        else -> "$hours ч $rest мин"
    }
}

private fun dayCount(n: Long) = "$n " + when {
    n % 100 in 11L..14L -> "дней"
    n % 10 == 1L -> "день"
    n % 10 in 2L..4L -> "дня"
    else -> "дней"
}

private val ReportMetric.title get() = when (this) {
    ReportMetric.INCOME -> "Доход по трассам"
    ReportMetric.ORDERS -> "Заказы"
    ReportMetric.TIPS -> "Чаевые"
    ReportMetric.WORK -> "Время работы"
}

private fun ReportMetric.display(n: Long) = when (this) {
    ReportMetric.INCOME, ReportMetric.TIPS -> reportCash(n)
    ReportMetric.ORDERS -> grouped(n)
    ReportMetric.WORK -> reportTime(n)
}

private fun ReportMetric.axis(n: Long): String {
    if (this == ReportMetric.WORK) return reportTime(n)
    val value = if (this == ReportMetric.ORDERS) n else n / 100
    return when {
        value >= 1_000_000L -> String.format(ru, "%.1f млн", value / 1e6).replace(",0 ", " ")
        value >= 1000 && value % 100 == 0L -> String.format(ru, "%.1f тыс.", value / 1e3).replace(",0 ", " ")
        else -> grouped(value)
    }
}

private enum class Picker { PERIOD, MONTH, COMPARE_MONTH, CUSTOM, DATE }

@Composable
internal fun ReportsDashboard(snapshot: ReportSnapshot, today: LocalDate, state: ReportsState? = null) {
    var scope by rememberSaveable { mutableStateOf(ReportScope.MONTH) }
    var day by rememberSaveable { mutableStateOf<Long?>(null) }
    val anchor = day?.let { LocalDate.ofEpochDay(it) } ?: today
    var first by rememberSaveable { mutableLongStateOf(today.withDayOfMonth(1).toEpochDay()) }
    var last by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val custom = ReportWindow(LocalDate.ofEpochDay(first), LocalDate.ofEpochDay(last))
    var metric by rememberSaveable { mutableStateOf(ReportMetric.INCOME) }
    var enabled by rememberSaveable { mutableStateOf(true) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var other by rememberSaveable { mutableStateOf<String?>(null) }
    var picker by remember { mutableStateOf<Picker?>(null) }
    val range = remember(scope, today, anchor, custom, snapshot) {
        reportWindow(scope, anchor, today, custom, snapshot.history)
    }
    var archive by rememberSaveable { mutableStateOf("") }
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? cz.courierledger.CourierLedgerApp
    if (archive == "months" && app != null) {
        MyMonthsScreen(app.repository) { archive = "" }
        return
    }
    if (archive == "districts") {
        DistrictScreen(snapshot, today) { archive = "" }
        return
    }
    if (archive == "day") {
        ArchiveDayScreen(snapshot, range.from.toString()) { archive = "" }
        return
    }
    val focusMonth = YearMonth.from(range.from)
    val monthly = scope == ReportScope.MONTH
    val buckets = scope == ReportScope.ALL || range.days > 62
    val canPair = !buckets
    val compareAll = monthly && enabled && showAll
    val pair = enabled && canPair && !compareAll
    val compareMonth = other?.let { YearMonth.parse(it) }?.takeUnless { it == focusMonth }
        ?: focusMonth.minusMonths(1)
    val prior = if (monthly && other != null) {
        val end = if (range.to.dayOfMonth == focusMonth.lengthOfMonth()) compareMonth.lengthOfMonth()
            else minOf(range.to.dayOfMonth, compareMonth.lengthOfMonth())
        ReportWindow(compareMonth.atDay(1), compareMonth.atDay(end))
    } else range.previous(scope)
    val report = remember(snapshot, state, scope, range) {
        val from = range.from.takeUnless { scope == ReportScope.ALL }
        val to = range.to.takeUnless { scope == ReportScope.ALL }
        state?.period(from, to) ?: snapshot.period(from, to)
    }
    val previous = remember(snapshot, state, prior, pair) {
        if (pair && prior != null) snapshot.period(prior.from, prior.to).statistics else null
    }
    val compareLabel = when (scope) {
        ReportScope.MONTH -> if (showAll) "Все месяцы" else "Сравнить с " + instrumentals[compareMonth.monthValue-1] +
            if (compareMonth.year != focusMonth.year) " ${compareMonth.year}" else ""
        ReportScope.DAY -> if (range.from == today) "Сравнить со вчерашним днём" else "С предыдущим днём"
        ReportScope.WEEK -> "С предыдущей неделей"
        else -> "С предыдущим периодом"
    }
    val periodTitle = when (scope) {
        ReportScope.MONTH -> focusMonth.name(true)
        ReportScope.ALL -> "Календарь"
        ReportScope.CUSTOM -> "Свой период"
        else -> range.caption()
    }
    val stats = report.statistics
    val total = stats.metricValue(metric)
    val baseline = previous?.takeIf { it.shifts > 0 }?.metricValue(metric)
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp)
        .padding(top = 12.dp, bottom = 28.dp)) {
        ReportHeader(periodTitle, scope, { picker = Picker.PERIOD }) {
            scope = it
            day = null
            other = null
        }
        if (scope == ReportScope.CUSTOM) {
            Text(range.caption(), Modifier.clickable { picker = Picker.CUSTOM }.padding(6.dp),
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }
        if (canPair) {
            Spacer(Modifier.height(18.dp))
            CompareControl(compareLabel, monthly, enabled, { enabled = it },
                onAll = { showAll = true; enabled = true },
                onChoose = { picker = Picker.COMPARE_MONTH },
                onPrevious = { showAll = false; other = null; enabled = true })
        }
        Spacer(Modifier.height(14.dp))
        Column(Modifier.padding(horizontal = 5.dp)) {
            MetricMenu(metric, when {
                buckets -> "По месяцам"
                scope == ReportScope.DAY -> "За день"
                !enabled -> "По дням"
                monthly -> "С начала месяца"
                scope == ReportScope.WEEK -> "С начала недели"
                else -> "За период"
            }) { metric = it }
            HeroTotal(metric, total, baseline)
            val note = when {
                compareAll -> "Каждая линия — отдельный месяц. Коснись дня для сверки."
                pair && baseline != null && prior != null -> {
                    val difference = total - baseline
                    val whenPrior = prior.caption() + if (prior.to.year != range.to.year && prior.from.month == prior.to.month) " ${prior.to.year}" else ""
                    if (difference == 0L) "Столько же, сколько $whenPrior"
                    else "На ${metric.display(abs(difference))} ${if (difference > 0) "больше" else "меньше"}, чем $whenPrior"
                }
                stats.shifts == 0 -> "За выбранный период смен нет"
                pair -> "В прошлом периоде нет смен для сравнения"
                scope == ReportScope.ALL -> "За всё время · ${range.from.format(shortDate)} – ${range.to.format(shortDate)}"
                else -> range.caption()
            }
            Text(note,
                Modifier.padding(top = 5.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = (-0.2).sp)
        }
        Spacer(Modifier.height(19.dp))
        key(scope, metric, range, compareAll, pair) {
            TrendPanel(snapshot, today, state, range, prior, scope, metric, total, baseline, pair, compareAll, buckets)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (app != null) TextButton(onClick = { archive = "months" }, modifier = Modifier.weight(1f)) { Text("Мои месяцы") }
            TextButton(onClick = { archive = "districts" }, modifier = Modifier.weight(1f)) { Text("Карта районов") }
        }
        if (scope == ReportScope.DAY) OutlinedButton(onClick = { archive = "day" },
            modifier = Modifier.fillMaxWidth()) { Text("Куда ушло время") }
        Spacer(Modifier.height(22.dp))
        HorizontalDivider(Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f))
        val subtitle = when {
            !pair || baseline == null -> ""
            monthly -> "к " + datives[compareMonth.monthValue - 1]
            scope == ReportScope.WEEK -> "к прошлой неделе"
            scope == ReportScope.DAY -> "к прошлому дню"
            else -> "к прошлому периоду"
        }
        val summaryTitle = when (scope) {
            ReportScope.ALL -> "За всё время"
            ReportScope.DAY -> "За день"
            else -> "За ${dayCount(range.days)}"
        }
        ReportSummary(summaryTitle, subtitle, stats, previous?.takeIf { baseline != null })
        if (LocalPortal.current != null) {
            Spacer(Modifier.height(16.dp))
            PortalComparison(range = range)
        }
        ReportDetails(snapshot, report, when (scope) {
            ReportScope.MONTH -> "Выплата за " + focusMonth.name().lowercase(ru)
            ReportScope.DAY -> "Выплата за день"
            ReportScope.WEEK -> "Выплата за неделю"
            ReportScope.ALL -> "Выплата за всё время"
            else -> "Выплата за период"
        })
    }

    when (picker) {
        Picker.PERIOD -> AlertDialog(onDismissRequest = { picker = null }, title = { Text("Период отчёта") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    fun reset() { other = null; day = null; picker = null }
                    listOf("Текущий месяц", "Выбрать месяц", "Выбрать день", "Свой период", "Всё время")
                        .forEachIndexed { index, label ->
                            TextButton(onClick = {
                                when (index) {
                                    0 -> { reset(); scope = ReportScope.MONTH }
                                    1 -> picker = Picker.MONTH
                                    2 -> picker = Picker.DATE
                                    3 -> picker = Picker.CUSTOM
                                    else -> { reset(); scope = ReportScope.ALL }
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text(label, fontSize = 16.sp) }
                        }
                }
            }, confirmButton = { TextButton(onClick = { picker = null }) { Text("Закрыть") } })
        Picker.MONTH, Picker.COMPARE_MONTH -> {
            val comparing = picker == Picker.COMPARE_MONTH
            MonthYearPickerDialog(if (comparing) compareMonth else focusMonth, { picker = null }, onPick = { month ->
                if (comparing) {
                    other = month.toString(); showAll = false; enabled = true
                } else {
                    other = null; day = month.atDay(1).toEpochDay(); scope = ReportScope.MONTH
                }
                picker = null
            }, latest = if (comparing) focusMonth.minusMonths(1) else YearMonth.from(today))
        }
        Picker.CUSTOM, Picker.DATE -> {
            val single = picker == Picker.DATE
            StatisticsRangeDialog(if (single) anchor else custom.from, if (single) anchor else custom.to,
                onDismiss = { picker = null }, onApply = { from, to ->
                    first = from.toEpochDay(); last = to.toEpochDay(); day = from.toEpochDay()
                    scope = if (single || from == to) ReportScope.DAY else ReportScope.CUSTOM
                    picker = null
                }, singleDay = single)
        }
        null -> Unit
    }
}

@Composable
private fun ReportHeader(period: String, current: ReportScope, onDate: () -> Unit, select: (ReportScope) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Отчёты", Modifier.padding(start = 2.dp, end = 12.dp), fontWeight = FontWeight.Bold,
            fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-1).sp)
        Spacer(Modifier.weight(1f))
        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(colors.surface)
            .clickable(onClick = onDate).heightIn(min = 40.dp).padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.CalendarMonth, null, Modifier.size(19.dp), tint = colors.primary)
            Text(period, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Bold,
                fontSize = 14.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
    }
    Spacer(Modifier.height(9.dp))
    Box {
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = colors.onSurface.copy(alpha = .14f))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            listOf(ReportScope.DAY to "День", ReportScope.WEEK to "Неделя",
                ReportScope.MONTH to "Месяц", ReportScope.ALL to "Всё время").forEach { (period, name) ->
                val isActive = current == period
                Column(Modifier.weight(if (period == ReportScope.ALL) 1.24f else 1f)
                    .semantics { selected = isActive }.clickable(role = Role.Tab) { select(period) },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                        Text(name, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp,
                            color = if (isActive) colors.primary else colors.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                    Spacer(Modifier.fillMaxWidth(.83f).height(3.dp).background(
                        if (isActive) colors.primary else Color.Transparent, RoundedCornerShape(2.dp)))
                }
            }
        }
    }
}

@Composable
private fun CompareControl(label: String, monthly: Boolean, enabled: Boolean, onToggle: (Boolean) -> Unit,
                           onAll: () -> Unit, onChoose: () -> Unit, onPrevious: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 2.dp), color = colors.surfaceVariant,
        shape = RoundedCornerShape(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 4.dp)) {
            Box(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().clickable { if (monthly) open = true else onToggle(!enabled) }
                    .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(23.dp), colors.secondary)
                    Spacer(Modifier.width(10.dp))
                    Text(label, Modifier.weight(1f, fill = false), fontSize = 15.sp, lineHeight = 19.sp,
                        fontWeight = FontWeight.Bold)
                    if (monthly) Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp), colors.onSurfaceVariant)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = colors.surfaceVariant) {
                    listOf("Все месяцы" to onAll, "Предыдущий месяц" to onPrevious,
                        "Выбрать другой месяц" to onChoose).forEach { (option, action) ->
                        DropdownMenuItem(text = { Text(option) }, onClick = { open = false; action() })
                    }
                }
            }
            Box(Modifier.size(54.dp,48.dp).toggleable(value = enabled, role = Role.Switch, onValueChange = onToggle)
                .semantics { contentDescription = "Сравнение периодов" }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(38.dp,22.dp).background(if (enabled) colors.primary else colors.onSurfaceVariant,
                    RoundedCornerShape(15.dp)).padding(3.dp)) {
                    Spacer(Modifier.align(if (enabled) Alignment.CenterEnd else Alignment.CenterStart)
                        .size(16.dp).background(colors.background, RoundedCornerShape(10.dp)))
                }
            }
        }
    }
}

@Composable
private fun MetricMenu(metric: ReportMetric, caption: String, onPick: (ReportMetric) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.clickable { open = true }.heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(metric.title, Modifier.weight(1f, fill = false), fontSize = 17.sp, lineHeight = 21.sp,
                    fontWeight = FontWeight.Bold)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.padding(start = 3.dp).size(20.dp),
                    MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false },
                containerColor = MaterialTheme.colorScheme.surfaceVariant) {
                ReportMetric.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(option.title, color = if (metric == option)
                        MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                        onClick = { onPick(option); open = false })
                }
            }
        }
        Text(caption, Modifier.padding(start = 5.dp).widthIn(max = 125.dp), fontSize = 14.sp, lineHeight = 18.sp,
            textAlign = TextAlign.End, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroTotal(metric: ReportMetric, amount: Long, baseline: Long?) {
    val colors = MaterialTheme.colorScheme
    val value = metric.display(amount)
    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val sz = when { value.length > 13 -> 29; value.length > 10 -> 35; else -> 43 }
        Text(buildAnnotatedString {
            if (value.endsWith("Kč")) {
                append(value.dropLast(2))
                withStyle(SpanStyle(fontSize = (sz * .69f).sp)) { append("Kč") }
            } else append(value)
        }, Modifier.align(Alignment.CenterVertically), fontSize = sz.sp, lineHeight = (sz + 8).sp,
            letterSpacing = (-1.4).sp, fontWeight = FontWeight.Bold)
        if (baseline != null && baseline > 0) {
            val color = when {
                amount > baseline -> ReportPositive
                amount < baseline -> colors.error
                else -> colors.onSurfaceVariant
            }
            val change = abs((amount.toDouble() - baseline) * 100.0 / baseline)
            Row(Modifier.align(Alignment.CenterVertically).background(color.copy(alpha = .13f), RoundedCornerShape(11.dp))
                .padding(vertical = 7.dp, horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                if (amount != baseline) {
                    Icon(if (amount > baseline) Icons.Rounded.NorthEast else Icons.Rounded.SouthEast,
                        if (amount > baseline) "Рост" else "Снижение", Modifier.size(18.dp), tint = color)
                    Spacer(Modifier.width(4.dp))
                }
                Text(String.format(ru, "%.1f%%", change), fontSize = 16.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold, color = color)
            }
        }
    }
}

@Composable
private fun LegendValue(title: String, value: String, modifier: Modifier, dashed: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.padding(horizontal = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(22.dp, 5.dp)) {
                drawLine(if (dashed) colors.tertiary else colors.primary, Offset(0f, center.y),
                    Offset(size.width, center.y), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round,
                    pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())) else null)
            }
            Text(title, Modifier.padding(start = 9.dp), color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 18.sp)
        }
        Text(value, Modifier.padding(top = 5.dp), fontSize = if (value.length > 11) 17.sp else 21.sp,
            lineHeight = 26.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TrendPanel(snapshot: ReportSnapshot, today: LocalDate, state: ReportsState?,
                       range: ReportWindow, prior: ReportWindow?, scope: ReportScope, metric: ReportMetric,
                       total: Long, baseline: Long?, pair: Boolean, compareAll: Boolean, buckets: Boolean) {
    val colors = MaterialTheme.colorScheme
    val day = scope == ReportScope.DAY
    val trends = remember(snapshot, state, metric) { ReportTrends(snapshot.history, metric) }
    val chartWindow = if (day) ReportWindow(range.to.minusDays(6), range.to) else range
    val current = remember(trends, chartWindow, buckets, compareAll, pair) {
        trends.line(chartWindow, cumulative = !day && (pair || compareAll), monthly = buckets)
    }
    val previous = remember(trends, prior, baseline, pair, day) {
        if (pair && !day && prior != null && baseline != null) trends.line(prior, true) else null
    }
    var full by rememberSaveable { mutableStateOf(false) }
    val months = remember(trends, range, compareAll, today, full) {
        if (compareAll) trends.otherMonths(range, today, full) else emptyMap()
    }
    var hidden by remember(range) { mutableStateOf(emptySet<YearMonth>()) }
    val visible = months.keys.filterNot { it in hidden }
    val focusMonth = YearMonth.from(range.from)
    val colorMap = remember(months.keys) {
        months.keys.mapIndexed { i, month ->
            // Well-separated hues for overlays only. Keep the primary curve in KurierX orange.
            val hue = (49f + 137.508f * i) % 360f
            month to Color.hsv(if (hue in 5f..32f) hue + 30f else hue,
                if (i % 2 == 0) .55f else .38f, 1f)
        }.toMap()
    }
    val overlays = visible.map { months.getValue(it).values }
    val count = maxOf(current.values.size, previous?.values?.size ?: 0, overlays.maxOfOrNull { it.size } ?: 0)
    val labels = List(count) { i ->
        val date = current.dates.getOrNull(i)
        when {
            buckets && date != null -> date.format(shortMonth).trimEnd('.') +
                if (range.from.year != range.to.year) " ’${date.year.toString().takeLast(2)}" else ""
            scope == ReportScope.WEEK || day -> date?.dayOfWeek?.getDisplayName(TextStyle.SHORT, ru).orEmpty()
            scope == ReportScope.CUSTOM && date != null -> date.format(shortDate).take(5)
            else -> (i+1).toString()
        }
    }
    val dates = List(count) { i ->
        val date = current.dates.getOrNull(i) ?: previous?.dates?.getOrNull(i)
        when {
            compareAll || date == null -> "${i+1}-е число"
            buckets -> YearMonth.from(date).name(true)
            else -> date.format(fullDate)
        }
    }
    var selected by remember(current.values, previous, dates, overlays) { mutableStateOf<Int?>(null) }
    if (day) {
        Text("По дням · ${chartWindow.caption()}", Modifier.padding(start = 5.dp, bottom = 8.dp),
            fontSize = 14.sp, color = colors.onSurfaceVariant)
    }
    ReportChart(current.values, previous?.values, labels, dates, { metric.display(it) }, { metric.axis(it) },
        modifier = Modifier.padding(horizontal = 5.dp), overlays = overlays, overlayColors = visible.map { colorMap.getValue(it) },
        axisUnit = when (metric) {
            ReportMetric.WORK -> if ((current.values.maxOrNull() ?: 0) < 120) 1L else 60L
            ReportMetric.ORDERS -> 1L
            else -> 100L
        }, onSelection = { selected = it })
    if (compareAll) {
        Spacer(Modifier.height(13.dp))
        if (range.to.dayOfMonth < range.to.lengthOfMonth() && months.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!full, onClick = { full = false }, label = { Text("По ${range.to.dayOfMonth}-е число") })
                FilterChip(full, onClick = { full = true }, label = { Text("Полные месяцы") })
            }
        }
        val point = selected
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (point == null) "Итоги по месяцам" else "На ${point + 1}-е число", Modifier.weight(1f),
                fontSize = 17.sp, fontWeight = FontWeight.Bold)
            if (months.isNotEmpty()) TextButton(onClick = {
                hidden = if (hidden.isEmpty()) months.keys else emptySet()
            }) { Text(if (hidden.isEmpty()) "Скрыть остальные" else "Показать все") }
        }
        Surface(color = colors.surface, shape = RoundedCornerShape(20.dp)) {
            Column {
                (listOf(focusMonth) + months.keys).forEach { m ->
                    val values = if (m == focusMonth) current.values else months.getValue(m).values
                    val tint = if (m == focusMonth) colors.primary else colorMap.getValue(m)
                    val on = m !in hidden
                    val click = if (m == focusMonth) Modifier else Modifier.toggleable(on) {
                        hidden = if (it) hidden - m else hidden + m
                    }
                    val amount = if (point == null) values.lastOrNull() else values.getOrNull(point)
                    Row(Modifier.fillMaxWidth().then(click).heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(when {
                            m == focusMonth -> Icons.Rounded.FiberManualRecord
                            on -> Icons.Outlined.Visibility
                            else -> Icons.Outlined.VisibilityOff
                        }, null, Modifier.size(19.dp), if (on) tint else colors.onSurfaceVariant)
                        Text(m.name(true), Modifier.weight(1f).padding(horizontal = 10.dp), fontSize = 15.sp,
                            color = if (on) colors.onSurface else colors.onSurfaceVariant)
                        Text(amount?.let { metric.display(it) } ?: "—", fontWeight = FontWeight.Bold,
                            color = if (on) tint else colors.onSurfaceVariant, fontSize = 16.sp)
                    }
                }
            }
        }
        if (months.isEmpty()) Text("Других месяцев со сменами пока нет", Modifier.padding(8.dp),
            color = colors.onSurfaceVariant, fontSize = 14.sp)
    } else if (pair && prior != null) {
        val first = YearMonth.from(prior.from)
        val years = first.year != focusMonth.year
        Row(Modifier.fillMaxWidth().padding(top = 22.dp, start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            LegendValue(if (scope == ReportScope.MONTH) focusMonth.name(years) else range.caption(),
                metric.display(total), Modifier.weight(1f))
            VerticalDivider(Modifier.height(44.dp), color = colors.onSurface.copy(alpha = .14f))
            LegendValue(if (scope == ReportScope.MONTH) first.name(years) else prior.caption(),
                baseline?.let { metric.display(it) } ?: "Нет смен", Modifier.weight(1f).padding(start = 12.dp), dashed = true)
        }
    }
}

@Composable
private fun ReportSummary(title: String, subtitle: String, current: PeriodStatistics, previous: PeriodStatistics?) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 21.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 21.sp, lineHeight = 26.sp,
            fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp)
        Text(subtitle, fontSize = 14.sp, color = colors.onSurfaceVariant)
    }
    val icons = listOf(Icons.Outlined.Inventory2, Icons.Outlined.Payments, Icons.Outlined.Schedule, Icons.Outlined.Speed)
    val titles = listOf("Заказы", "Чаевые", "Время работы", "Доход в час")
    fun values(s: PeriodStatistics) = listOf(s.factualOrders.toLong(), s.tipsHellers,
        s.workedMillis / 60_000L, s.kcPerHourHellers)
    val now = values(current)
    val old = previous?.let { values(it) }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = colors.surface) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            titles.forEachIndexed { index, label ->
                val delta = old?.let { now[index] - it[index] }
                fun format(n: Long) = when (index) {
                    0 -> grouped(n)
                    2 -> reportTime(n)
                    else -> reportCash(n)
                }
                val amount = format(now[index])
                val change = if (delta == null) "" else (if (delta > 0) "+" else "") + format(delta)
                val color = when {
                    delta == null || delta == 0L -> colors.onSurfaceVariant
                    delta > 0 -> ReportPositive
                    else -> colors.error
                }
                if (index > 0) HorizontalDivider(color = colors.onSurface.copy(alpha = .1f))
                BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 62.dp), contentAlignment = Alignment.Center) {
                    val stack = maxWidth.value / LocalDensity.current.fontScale < 318 ||
                        amount.length + change.length > 18
                    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icons[index], null, Modifier.size(21.dp), tint = colors.secondary)
                        Text(label, Modifier.weight(1f).padding(start = 11.dp, end = 4.dp),
                            fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold)
                        Column(horizontalAlignment = Alignment.End) {
                            Text(amount, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
                            if (stack && old != null) Text(change, fontSize = 14.sp, lineHeight = 18.sp,
                                color = color, fontWeight = FontWeight.Bold)
                        }
                        if (!stack && old != null) Text(change, Modifier.widthIn(min = 95.dp).padding(start = 6.dp),
                            textAlign = TextAlign.End, color = color, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
