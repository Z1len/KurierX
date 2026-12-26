package cz.courierledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.db.RouteCustomerRow
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.EarningsCalculator
import cz.courierledger.domain.KurierXFeatureStore
import cz.courierledger.maps.MapLauncher
import cz.courierledger.settings.AppSettings
import cz.courierledger.trips.bagLabel
import kotlinx.coroutines.launch

@Composable
internal fun RouteDetailScreen(
    repo: CourierRepository,
    summary: RouteUiSummary,
    developerUnlocked: Boolean,
    onBack: () -> Unit,
    onDeveloperUnlocked: () -> Unit,
    routePicker: (@Composable () -> Unit)? = null
) {
    BackHandler(onBack = onBack)
    // Switching rings must reset the previous route's customers, dialogs and pending PIN requests.
    key(summary.route.id) {
        ClosedRoute(repo, summary, developerUnlocked, onBack, onDeveloperUnlocked, routePicker)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClosedRoute(
    repo: CourierRepository,
    summary: RouteUiSummary,
    developerUnlocked: Boolean,
    onBack: () -> Unit,
    onDeveloperUnlocked: () -> Unit,
    routePicker: (@Composable () -> Unit)?
) {
    val context = LocalContext.current
    val settings = remember { AppSettings(context) }
    val featureStore = remember { KurierXFeatureStore(context) }
    val scope = rememberCoroutineScope()
    val route = summary.route
    val customers by remember(repo, route.id) { repo.dao.observeRouteCustomers(route.id) }
        .collectAsState(initial = emptyList())
    val activeGroups by remember(repo, route.id) { repo.dao.observeActiveMergeGroups(route.id) }
        .collectAsState(initial = emptyList())
    val mileageRevision by KurierXFeatureStore.mileageRevision.collectAsState()
    val km = remember(route.id, mileageRevision) { featureStore.routeKm(route.id) }
    val authorize = rememberDeveloperAccess(developerUnlocked, onDeveloperUnlocked, route.id)
    var editingRow by remember { mutableStateOf<RouteCustomerRow?>(null) }
    var deletingCustomerRow by remember { mutableStateOf<RouteCustomerRow?>(null) }
    var showRouteEdit by remember { mutableStateOf(false) }
    var showRouteDelete by remember { mutableStateOf(false) }
    var showMileageDialog by remember(km) { mutableStateOf(false) }
    var mileageInput by remember { mutableStateOf("") }
    val messages = remember { SnackbarHostState() }
    fun notifyUser(message: String) {
        scope.launch { messages.showSnackbar(message) }
    }

    val repeated = remember(customers) {
        customers.filter { it.normalizedAddress.isNotBlank() }.groupingBy { it.normalizedAddress }.eachCount()
    }
    val grouped = remember(customers) { customers.groupBy { it.mergeGroupId } }
    val standalone = grouped[null].orEmpty()
    val customer: @Composable (RouteCustomerRow) -> Unit = { row ->
        CustomerLine(
            row,
            onAddress = { MapLauncher.openAddress(context, row.displayAddress, settings.mapProvider) },
            onEdit = { editingRow = row },
            onDelete = { authorize("Удаление клиента") { deletingCustomerRow = row } },
            developerUnlocked = developerUnlocked
        )
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                AppBackHeader(
                    title = routeTypeLabel(route.routeType),
                    subtitle = "Трасса #${route.id} · ${warehouseLabel(route.warehouse)}",
                    onBack = onBack
                )
            }
            if (routePicker != null) item { routePicker() }

            item { RouteEarnings(summary) }
            item {
                RouteMileage(km) {
                    val edit = {
                        mileageInput = km?.let { formatRouteKm(it) }.orEmpty()
                        showMileageDialog = true
                    }
                    if (km == null) edit() else authorize("Изменение километража", edit)
                }
            }
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { showRouteEdit = true }, modifier = Modifier.weight(1f)) {
                        Text("Изменить трассу")
                    }
                    TextButton(
                        onClick = { authorize("Удаление трассы") { showRouteDelete = true } },
                        colors = deleteColors(developerUnlocked)
                    ) { Text("Удалить") }
                }
            }

            if (activeGroups.isNotEmpty()) {
                item {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SectionTitle("Объединения", Modifier.align(Alignment.CenterVertically))
                        TextButton(onClick = {
                            scope.launch {
                                runCatching { repo.splitAllMergeGroups(route.id) }
                                    .onSuccess { notifyUser("Все объединения разделены. Сумма пересчитана.") }
                                    .onFailure { notifyUser(it.message ?: "Не удалось разделить объединения") }
                            }
                        }) { Text("Разделить все") }
                    }
                }
            }
            activeGroups.forEach { group ->
                val members = grouped[group.id].orEmpty()
                if (members.isNotEmpty()) {
                    item(key = "merge-${group.id}") {
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Link, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
                                    Text("Клиентов ${members.size} · 1 заказ", Modifier.padding(start = 8.dp),
                                        fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                }
                                Text(group.reason, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                members.forEach { row ->
                                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .1f))
                                    customer(row)
                                }
                                OutlinedButton(
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        scope.launch {
                                            runCatching { repo.splitMergeGroup(group.id) }
                                                .onSuccess { notifyUser("Объединение разделено. Перерасчёт выполнен.") }
                                                .onFailure { notifyUser(it.message ?: "Не удалось разделить объединение") }
                                        }
                                    }
                                ) { Text("Разделить") }
                            }
                        }
                    }
                }
            }

            if (standalone.isNotEmpty()) {
                item { SectionTitle("Клиенты") }
                items(standalone, key = { "order-${it.orderId}" }) { row ->
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            if ((repeated[row.normalizedAddress] ?: 0) > 1) {
                                Text("Один адрес · отдельная ставка", color = MaterialTheme.colorScheme.tertiary)
                            }
                            customer(row)
                        }
                    }
                }
            } else if (summary.clients == 0) {
                item { Text("Клиентов пока нет", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
    }

    editingRow?.let { row ->
        EditCustomerDialog(
            row = row,
            onDismiss = { editingRow = null },
            repo = repo,
            onSaved = {
                notifyUser("Изменения сохранены.")
                editingRow = null
            }
        )
    }
    deletingCustomerRow?.let { row ->
        TrashConfirmation(
            title = "Удалить клиента?",
            description = "Заказ клиента попадёт в корзину и перестанет влиять на трассу, статистику и расчёты до восстановления.",
            onDismiss = { deletingCustomerRow = null },
            onConfirm = {
                scope.launch {
                    runCatching { repo.deleteCustomerOrder(row.orderId) }
                        .onSuccess { notifyUser("Клиент отправлен в корзину. Трасса пересчитана.") }
                        .onFailure { notifyUser("Не удалось удалить клиента: ${it.message}") }
                    deletingCustomerRow = null
                }
            }
        )
    }
    if (showMileageDialog) {
        MileageInputDialog(
            title = "Километраж трассы #${route.id}",
            value = mileageInput,
            onValue = { mileageInput = it },
            onDismiss = { showMileageDialog = false },
            onSave = { value ->
                runCatching { featureStore.setRouteKm(route.id, value) }
                    .onSuccess { notifyUser("Километраж сохранён: ${formatRouteKm(value)} км") }
                    .onFailure { notifyUser(it.message ?: "Не удалось сохранить километраж") }
                showMileageDialog = false
            }
        )
    }
    if (showRouteEdit) {
        EditRouteDialog(
            route = route,
            onDismiss = { showRouteEdit = false },
            onSave = { type, wh, orders, externalId ->
                scope.launch {
                    runCatching { repo.updateRouteDetails(route.id, type, wh, orders, externalId) }
                        .onSuccess { notifyUser("Трасса изменена. Кольца и доход пересчитаны.") }
                        .onFailure { notifyUser("Не удалось изменить трассу: ${it.message}") }
                    showRouteEdit = false
                }
            }
        )
    }
    if (showRouteDelete) {
        TrashConfirmation(
            title = "Удалить трассу?",
            description = "Трасса попадёт в корзину. Связанные данные не уничтожаются безвозвратно.",
            onDismiss = { showRouteDelete = false },
            onConfirm = {
                scope.launch {
                    runCatching { repo.deleteRoute(route.id) }
                        .onSuccess { onBack() }
                        .onFailure { notifyUser("Не удалось удалить трассу: ${it.message}") }
                    showRouteDelete = false
                }
            }
        )
    }
}

@Composable
private fun TrashConfirmation(title: String, description: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(description) },
        confirmButton = {
            Button(
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = onConfirm
            ) { Text("В корзину") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
private fun deleteColors(unlocked: Boolean) = ButtonDefaults.textButtonColors(
    contentColor = if (unlocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
)

@Composable
private fun SectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(start = 4.dp).semantics { heading() }, fontSize = 21.sp,
        lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp)
}

private data class EarningsPart(val label: String, val hellers: Long, val color: Color)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RouteEarnings(summary: RouteUiSummary) {
    val colors = MaterialTheme.colorScheme
    val total = reportCash(summary.grossHellers)
    val size = when {
        total.length > 13 -> 29
        total.length > 10 -> 35
        else -> 43
    }
    val parts = buildList {
        add(EarningsPart("Базовая оплата", summary.baseHellers, colors.primary))
        if (summary.regionBonusHellers != 0L) {
            add(EarningsPart("Доплата за Region", summary.regionBonusHellers, colors.tertiary))
        }
        add(EarningsPart("Чаевые", summary.tipsHellers, ReportPositive))
    }
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
            Text("Доход за трассу", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant)
            Text(buildAnnotatedString {
                append(total.dropLast(2))
                withStyle(SpanStyle(fontSize = (size * .69f).sp)) { append("Kč") }
            }, fontSize = size.sp, lineHeight = (size + 8).sp, letterSpacing = (-1.4).sp,
                fontWeight = FontWeight.Bold)
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RouteCount("Заказы", summary.factualOrders)
                RouteCount("Клиенты", summary.clients)
                RouteCount("Кольца", EarningsCalculator.rings(summary.route.routeType))
            }
            if (summary.mergedGroups > 0) {
                Text("Объединений в трассе · ${summary.mergedGroups}", color = colors.onSurfaceVariant)
            }
            summary.route.reportedOrderCount?.let { count ->
                if (count != summary.factualOrders) {
                    Text("Заказов в сообщении · $count", color = colors.onSurfaceVariant)
                }
            }
        }
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 13.dp)) {
                if (summary.grossHellers > 0L && parts.all { it.hellers >= 0L }) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 9.dp)
                            .height(10.dp).clip(CircleShape),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        parts.filter { it.hellers > 0L }.forEach { part ->
                            Spacer(Modifier.weight(part.hellers.toFloat()).fillMaxHeight().background(part.color))
                        }
                    }
                }
                parts.forEach { part ->
                    FlowRow(
                        Modifier.fillMaxWidth().heightIn(min = 34.dp).semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).background(part.color, CircleShape))
                            Text(part.label, Modifier.padding(horizontal = 9.dp), fontSize = 15.sp,
                                color = colors.onSurfaceVariant)
                        }
                        Text(reportCash(part.hellers), Modifier.align(Alignment.CenterVertically),
                            fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteCount(title: String, count: Int) {
    Column(Modifier.padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
        Text(title, fontSize = 15.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(count.toString(), fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold,
            letterSpacing = (-.6).sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RouteMileage(km: Double?, onEdit: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Column(Modifier.align(Alignment.CenterVertically).padding(end = 8.dp)) {
                Text("Километраж трассы", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(km?.let { "${formatRouteKm(it)} км" } ?: "Не указан", fontWeight = FontWeight.Bold,
                    fontSize = if (km == null) 18.sp else 23.sp, lineHeight = 29.sp)
            }
            OutlinedButton(onClick = onEdit, modifier = Modifier.align(Alignment.CenterVertically),
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp)) {
                Text(if (km == null) "Добавить км" else "Изменить км")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomerLine(
    row: RouteCustomerRow,
    onAddress: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    developerUnlocked: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val name = listOf(row.firstName, row.lastName).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Без имени" }
    Column(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, Modifier.padding(end = 9.dp), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("Пакеты ${bagLabel(row.packages)}", color = colors.onSurfaceVariant, fontSize = 15.sp)
        }
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Открыть на карте", onClick = onAddress)
                .heightIn(min = 48.dp).padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Outlined.LocationOn, null, Modifier.size(19.dp), tint = colors.secondary)
            Text(row.displayAddress, Modifier.padding(start = 6.dp), color = colors.secondary, fontSize = 15.sp)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Чаевые ${reportCash(row.tipHellers)}", Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                color = if (row.tipHellers > 0) ReportPositive else colors.onSurfaceVariant,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = onEdit) { Text("Изменить") }
            TextButton(onClick = onDelete, colors = deleteColors(developerUnlocked)) { Text("Удалить") }
        }
    }
}
