package cz.courierledger.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.domain.AnalyticsOverview
import cz.courierledger.domain.PeriodMoneyResult
import cz.courierledger.domain.PeriodReport
import cz.courierledger.domain.PeriodStatistics
import cz.courierledger.domain.ReportSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun ReportDetails(snapshot: ReportSnapshot, report: PeriodReport, payoutTitle: String) {
    Column(Modifier.fillMaxWidth()) {
        DetailsTitle(payoutTitle)
        DetailsCard { Payout(report.money) }
        DetailsTitle("Подробности")
        DetailsCard {
            ExpandableDetails(Icons.Outlined.Route, "Трассы и смены", shiftCount(report.statistics.shifts)) {
                ShiftDetails(report.statistics)
            }
            DetailsDivider()
            ExpandableDetails(Icons.Outlined.EmojiEvents, "Рекорды") { Records(report.analytics) }
            DetailsDivider()
            ExpandableDetails(Icons.Outlined.QrCodeScanner, "Сверка по фото и вручную") { SnapshotDetails(snapshot) }
        }
    }
}

@Composable
private fun DetailsTitle(title: String) {
    Text(
        title, Modifier.padding(start = 4.dp, top = 24.dp, bottom = 12.dp).semantics { heading() },
        fontSize = 21.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp
    )
}

@Composable
private fun DetailsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
        Column(content = content)
    }
}

@Composable
private fun DetailsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .1f))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpandableDetails(
    icon: ImageVector, label: String, hint: String? = null, content: @Composable () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .semantics { stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто" }
            .clickable(role = Role.Button) { expanded = !expanded }
            .heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(22.dp), colors.primary)
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.padding(end = 8.dp), fontSize = 15.sp, fontWeight = FontWeight.Bold)
            if (hint != null) Text(hint, fontSize = 14.sp, color = colors.onSurfaceVariant)
        }
        Icon(if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
            null, Modifier.size(19.dp), colors.onSurfaceVariant)
    }
    if (expanded) Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) { content() }
}

// On narrow displays and at large font scales the value can move to a line of its own.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Reading(
    label: String, value: String, strong: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurface, total: Boolean = false
) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp)
            .heightIn(min = 37.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            label, Modifier.align(Alignment.CenterVertically).padding(end = 9.dp),
            color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal, fontSize = 15.sp
        )
        Text(
            value, Modifier.align(Alignment.CenterVertically),
            fontWeight = FontWeight.Bold, fontSize = if (total) 19.sp else 16.sp, color = tint
        )
    }
}

private fun signedCash(hellers: Long) = (if (hellers > 0) "+" else "") + reportCash(hellers)

@Composable
private fun Payout(money: PeriodMoneyResult) {
    val colors = MaterialTheme.colorScheme
    val bonus = money.bonuses.hellers + money.compensations.hellers
    Column(Modifier.padding(vertical = 11.dp)) {
        Reading("По трассам", reportCash(money.routeGross.hellers))
        Reading("Бонусы и компенсации", signedCash(bonus),
            tint = when { bonus > 0 -> ReportPositive; bonus < 0 -> colors.error; else -> colors.onSurface })
        Reading("Штрафы", reportCash(-money.penalties.hellers),
            tint = if (money.penalties.hellers > 0) colors.error else colors.onSurface)
        DetailsDivider()
        if (money.diesel.hellers != 0L) {
            Reading("Начислено", reportCash(money.accrued.hellers), strong = true)
            Reading("Топливо", reportCash(-money.diesel.hellers))
        }
        Reading("Чистый заработок", reportCash(money.net.hellers), strong = true)
        Reading("Авансы", reportCash(-money.advances.hellers))
        DetailsDivider()
        Reading("Осталось получить", reportCash(money.expectedPayout.hellers),
            strong = true, tint = colors.primary, total = true)
    }
}

private val detailsLocale = Locale.forLanguageTag("ru-RU")
private val dayFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy", detailsLocale)
private val monthFormat = DateTimeFormatter.ofPattern("LLLL yyyy", detailsLocale)
private val captureFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", detailsLocale)
private fun day(date: String) = runCatching { LocalDate.parse(date).format(dayFormat) }.getOrDefault(date)
private fun shiftCount(count: Int): String {
    val word = when {
        count % 100 in 11..14 -> "смен"
        count % 10 == 1 -> "смена"
        count % 10 in 2..4 -> "смены"
        else -> "смен"
    }
    return "$count $word"
}

@Composable
private fun Note(text: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
        fontSize = 14.sp, lineHeight = 20.sp, color = tint)
}

@Composable
private fun ShiftDetails(s: PeriodStatistics) {
    Reading("Отработано", reportTime(s.workedMillis / 60_000))
    Reading("Заказы", s.factualOrders.toString())
    Reading("Клиенты", s.clients.toString())
    Reading("Колечки", s.rings.toString())
    Reading("OT / Region / Express", "${s.ot} / ${s.region} / ${s.express}")
    DetailsDivider()
    Reading("Базовая оплата", reportCash(s.baseHellers))
    Reading("Доплата за Region", signedCash(s.regionBonusHellers))
    Reading("Чаевые", signedCash(s.tipsHellers))
    Reading("По трассам", reportCash(s.grossHellers), strong = true)
    DetailsDivider()
    Reading("Доход за заказ", reportCash(s.kcPerOrderHellers))
    Reading("Доход в час", reportCash(s.kcPerHourHellers))
    Reading("Заказов в час", "%.2f".format(detailsLocale, s.ordersPerHour))
    Reading("Колечек в час", "%.2f".format(detailsLocale, s.ringsPerHour))
    Reading("Чаевые на клиента", reportCash(s.avgTipPerClientHellers))
    Reading("Чаевые за заказ", reportCash(s.avgTipPerOrderHellers))
    Note("Удалённые трассы попадут в расчёт только после восстановления из корзины.")
}

@Composable
private fun Records(a: AnalyticsOverview) {
    if (a.topDay == null && a.topTipDay == null && a.topTipCustomerName == null) {
        Note("За выбранный период пока нет данных.")
        return
    }
    Note("За выбранный период")
    a.topDay?.let { Reading("Максимум за смену · " + day(it.shift.date), reportCash(it.grossHellers)) }
    a.bottomDay?.let { Reading("Минимум за смену · " + day(it.shift.date), reportCash(it.grossHellers)) }
    a.longestShift?.let { Reading("Самая длинная смена · " + day(it.shift.date), reportTime(it.workedMillis / 60_000)) }
    a.shortestShift?.let { Reading("Самая короткая смена · " + day(it.shift.date), reportTime(it.workedMillis / 60_000)) }
    a.mostOrdersDay?.let { Reading("Максимум заказов · " + day(it.shift.date), it.factualOrders.toString()) }
    a.leastOrdersDay?.let { Reading("Минимум заказов · " + day(it.shift.date), it.factualOrders.toString()) }
    DetailsDivider()
    Note("Максимальные чаевые")
    a.topTipCustomerName?.let { Reading(it, reportCash(a.topTipCustomerHellers)) }
    a.topTipDay?.let { Reading("За день · " + day(it), reportCash(a.topTipDayHellers)) }
    a.topTipMonth?.let { month ->
        val name = runCatching { YearMonth.parse(month).format(monthFormat) }.getOrDefault(month)
        Reading("За месяц · " + name, reportCash(a.topTipMonthHellers))
    }
    if (a.topTipDay == null && a.topTipCustomerName == null) Note("Нет данных о чаевых.")
}

@Composable
private fun SnapshotDetails(snapshot: ReportSnapshot) {
    // Reconciliation uses the last two captures, regardless of the graph's date filter.
    val c = snapshot.comparison
    val warning = MaterialTheme.colorScheme.tertiary
    if (c.cumulativeDelta != null && c.routeOrdersBetween != null) {
        Note("Между двумя последними снимками, независимо от периода отчёта")
        Reading("Заказы по снимкам", c.cumulativeDelta.toString())
        Reading("Заказы по трассам", c.routeOrdersBetween.toString())
        if (c.matches == true) Note("Заказы совпадают", ReportPositive)
        else Note("Разница в заказах — ${c.cumulativeDelta - c.routeOrdersBetween}", warning)
        if (c.cumulativeTipsDeltaHellers != null && c.routeTipsBetweenHellers != null) {
            Reading("Чаевые по снимкам", signedCash(c.cumulativeTipsDeltaHellers))
            Reading("Чаевые по клиентам", reportCash(c.routeTipsBetweenHellers))
            if (c.tipsMatch == true) Note("Чаевые совпадают", ReportPositive)
            else Note("Разница в чаевых — " + signedCash(c.cumulativeTipsDeltaHellers - c.routeTipsBetweenHellers), warning)
        } else Note("Для сверки чаевых нужны суммы на обоих снимках.")
    } else Note("Для сравнения нужны два снимка из Rohlík.")
    if (snapshot.snapshots.isNotEmpty()) {
        DetailsDivider()
        Note("Последние снимки · заказы и чаевые")
        snapshot.snapshots.take(10).forEach { shot ->
            val at = Instant.ofEpochMilli(shot.capturedAt).atZone(ZoneId.systemDefault()).format(captureFormat)
            Reading(at, shot.cumulativeOrders.toString() + (shot.cumulativeTipsHellers?.let { " · " + reportCash(it) } ?: ""))
        }
    }
}
