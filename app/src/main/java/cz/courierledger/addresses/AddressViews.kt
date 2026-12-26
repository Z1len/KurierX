package cz.courierledger.addresses

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.courierledger.fuel.Geo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val orange = Color(0xFFFF713B)
private val mint = Color(0xFF53DFBA)
private val amber = Color(0xFFFFBF5E)
private val red = Color(0xFFFF6B79)
private val dim = Color(0xFFADB4C2)
private val panel = Color(0xFF191D24)
private const val MAP_NOTICE = "Системный геокодер получит адреса. Для маршрута OSRM получит координаты, для зданий — ČÚZK (RÚIAN) и Overpass. OpenStreetMap загрузит видимые участки карты. Имена, пакеты и заметки не передаются."
private const val SHARE_NOTICE = "Firebase получает хеш адреса. Активированные курьеры видят только опубликованные метки и точки. Личные заметки остаются на телефоне."

@Composable
private fun store(): AddressStore {
    val context = LocalContext.current
    val uid = currentUid()
    return remember(context, uid) { AddressStore.get(context, uid) }
}

@Composable
private fun ChoiceRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Switch(checked = checked, onCheckedChange = change)
    }
}

/** Only geocode accepted, stable addresses. No per-frame restarts or tile prefetch. */
@Composable
internal fun PrepareRouteMap(addresses: List<String>) {
    val context = LocalContext.current.applicationContext
    val vault = store()
    val allowed by vault.mapsAllowed.collectAsState()
    if (!allowed) return
    val unique = remember(addresses) { addresses.filter { it.any(Char::isDigit) && it.any(Char::isLetter) }.distinct() }
    unique.forEach { address ->
        key(vault, address) {
            LaunchedEffect(Unit) {
                if (vault.buildings.peek(address) == null) {
                    kotlinx.coroutines.delay(360)
                    if (vault.mapsAllowed.value) vault.buildings.prepare(context, address)
                }
            }
        }
    }
}

/** Called once above the route list, including off-screen stops. All I/O runs off the UI thread. */
@Composable
internal fun rememberRouteHints(addresses: List<String>): Map<String, RouteHint> {
    val vault = store()
    val context = LocalContext.current
    val enabled by vault.enabled.collectAsState()
    val maps by vault.mapsAllowed.collectAsState()
    val reports by vault.reports.collectAsState()
    val revision by vault.version.collectAsState()
    val ids = remember(addresses) { addresses.filter { it.isNotBlank() }.associateWith { AddressHints.id(it) } }
    val distinct = remember(ids) { ids.entries.distinctBy { it.value }.associate { it.key to it.value } }
    val textual = remember(ids) { ids.mapValues { AddressHints.inText(it.key) } }
    val marks = remember(vault, ids) { mutableStateMapOf<String, Mark>() }
    val buildings = remember(vault, ids, maps) {
        mutableStateMapOf<String, BuildingResult>().apply {
            if (maps) distinct.forEach { (address,id) -> vault.buildings.peek(address)?.let { put(id,it) } }
        }
    }
    LaunchedEffect(vault, ids, revision) {
        for ((address, id) in distinct) {
            try { marks[id] = vault.one(id) ?: Mark(address) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Editor shows decryption errors without overwriting the record. */ }
        }
    }
    LaunchedEffect(vault, ids, enabled) {
        if (enabled) distinct.values.forEach { id -> launch { vault.refresh(id) } }
    }
    LaunchedEffect(vault, ids, maps) {
        if (maps) vault.buildings.lookup(context, distinct.keys.toList()) { address, building ->
            buildings[distinct.getValue(address)] = building
        }
    }
    return ids.mapValues { (address, id) ->
        val mark = marks[id]
        val report = reports[id]
        val building = buildings[id]
        val mine = report?.takeUnless { it.unavailable }?.mine ?: mark?.published.orEmpty()
        val others = report?.others.orEmpty()
        val personal = mark?.tags.orEmpty()
        val suggested = building?.type ?: textual[address]
        val baseTags = AddressHints.mergeTags(personal, mine, others, suggested)
        val lift = building?.lift
        val tags = if (lift != null && Flag.FLATS in baseTags && Flag.NO_LIFT !in baseTags && Flag.LIFT !in baseTags)
            baseTags + lift else baseTags
        val type = tags.firstOrNull { it == Flag.HOUSE || it == Flag.FLATS }
        val origin = when {
            type == null -> null
            type in personal -> "Личная"
            type in mine -> "Моя публикация"
            type in others -> "Курьеры"
            textual[address] != null -> "По адресу"
            else -> building?.source ?: "OpenStreetMap"
        }
        // The route opens the first entrance for navigation. Prefer the rider's
        // latest private pin, then their own published point, then the team.
        val points = (mark?.pins.orEmpty().asReversed().filterNot { it.shared } +
            report?.pins.orEmpty() + mark?.pins.orEmpty().asReversed().filter { it.shared })
            .distinctBy { it.id }.sortedByDescending { it.mine }
        RouteHint(point = building?.point, tags = tags, note = mark?.note.orEmpty(),
            loading = maps && building == null, pins = points, source = origin,
            unavailable = report?.unavailable == true || building?.failed == true, mapsAllowed = maps)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagBadges(tags: Set<Flag>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        tags.sortedByDescending { it.caution }.forEach { flag ->
            val color = when (flag) { Flag.NO_LIFT -> red; Flag.WALK, Flag.PARKING -> amber; else -> mint }
            Text(flag.label, Modifier.background(color.copy(alpha = .11f), RoundedCornerShape(7.dp))
                .padding(horizontal = 7.dp, vertical = 4.dp), color = color, fontSize = 12.sp,
                lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun AddressFlags(address: String, hint: RouteHint? = null) {
    var edit by remember(address) { mutableStateOf(false) }
    val item = hint ?: rememberRouteHints(listOf(address))[address] ?: RouteHint()
    Column(Modifier.fillMaxWidth().clickable { edit = true }.padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (item.tags.isNotEmpty()) TagBadges(item.tags)
        if (item.note.isNotBlank()) Text(item.note, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.source ?: when {
                item.loading -> "Ищем адрес…"
                item.unavailable -> "Нет данных сети"
                item.tags.isNotEmpty() -> "Метки адреса"
                else -> "Нет отметок"
            }, Modifier.weight(1f), color = dim, fontSize = 12.sp)
            Text(if (item.tags.isEmpty() && item.note.isBlank()) "＋ Метка" else "✎ Изменить",
                fontSize = 13.sp, color = orange, fontWeight = FontWeight.Bold)
        }
    }
    if (edit) EditAddressFlags(address) { edit = false }
}

@Composable
fun AddressBookScreen(onBack: () -> Unit) {
    val vault = store()
    val version by vault.version.collectAsState()
    val enabled by vault.enabled.collectAsState()
    val maps by vault.mapsAllowed.collectAsState()
    var rows by remember(vault) { mutableStateOf(emptyList<Mark>()) }
    var selected by remember(vault) { mutableStateOf<String?>(null) }
    var query by remember(vault) { mutableStateOf("") }
    var error by remember(vault) { mutableStateOf(false) }
    LaunchedEffect(vault, version) {
        try { rows = vault.list(); error = false }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
    }
    BackHandler(onBack = onBack)
    val filtered = remember(query, rows) {
        rows.filter { row -> (row.address + " " + row.note + " " +
            (row.tags + row.published).joinToString(" ") { it.label }).contains(query.trim(), true) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = onBack) { Text("‹  Назад") }
            Text("Метки адресов", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            if (vault.online) {
                ChoiceRow("Метки и точки курьеров", enabled, vault::allowReads)
                Text(SHARE_NOTICE, style = MaterialTheme.typography.bodySmall)
            }
            ChoiceRow("Карта и проверка зданий", maps, vault::allowMaps)
            Text(MAP_NOTICE, style = MaterialTheme.typography.bodySmall)
        }
        item {
            OutlinedTextField(query, { query = it.take(200) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Поиск или новый адрес") }, singleLine = true)
            if (query.any { it.isLetter() } && query.any { it.isDigit() } && !error) {
                TextButton(onClick = { selected = query.trim() }) { Text("Открыть адрес") }
            }
            if (error) Text("Не удалось прочитать личные записи", color = MaterialTheme.colorScheme.error)
            else if (filtered.isEmpty()) Text(if (query.isBlank()) "Нажми «＋ Метка» в списке доставок." else "Совпадений нет",
                Modifier.padding(top = 16.dp))
        }
        items(filtered, key = { AddressHints.id(it.address) }) { row ->
            ElevatedCard(Modifier.fillMaxWidth().clickable { selected = row.address }) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.address, fontWeight = FontWeight.Bold)
                    TagBadges(AddressHints.mergeTags(row.tags, row.published, emptySet(), null))
                    if (row.note.isNotEmpty()) Text(row.note)
                    if (row.pins.isNotEmpty()) Text("📍 Точек · " + row.pins.size)
                    Text("✎ Изменить", color = orange)
                }
            }
        }
    }
    selected?.let { address ->
        val hint = rememberRouteHints(listOf(address))[address]
        EditAddressFlags(address, hint) { selected = null }
    }
}

@Composable
internal fun EditAddressFlags(address: String, onClose: () -> Unit) = EditAddressFlags(address, null, onClose)

@Composable
private fun EditAddressFlags(address: String, mapHint: RouteHint?, onClose: () -> Unit) {
    val vault = store()
    val id = remember(address) { AddressHints.id(address) }
    val version by vault.version.collectAsState()
    val enabled by vault.enabled.collectAsState()
    val remote by vault.reports.collectAsState()
    val report = remote[id]
    var mark by remember(vault, id) { mutableStateOf<Mark?>(null) }
    var failure by remember(vault, id) { mutableStateOf(false) }
    LaunchedEffect(vault, id, version) {
        try { mark = vault.one(id) ?: Mark(address) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure = true }
    }
    LaunchedEffect(vault, id, enabled, mapHint == null) { if (enabled && mapHint == null) vault.refresh(id) }
    val record = mark
    if (failure) {
        AlertDialog(onDismissRequest = onClose, title = { Text("Не удалось открыть личную запись") },
            confirmButton = { TextButton(onClick = onClose) { Text("Назад") } })
    } else if (record != null) key(vault, id) { MarkEditor(vault, record, report, mapHint, onClose) }
}

@Composable
private fun MarkEditor(vault: AddressStore, record: Mark, report: Reports?, mapHint: RouteHint?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val enabled by vault.enabled.collectAsState()
    val shared = report?.takeUnless { it.unavailable }?.mine ?: record.published
    var personal by remember { mutableStateOf(record.tags) }
    var publicEdit by remember { mutableStateOf<Set<Flag>?>(null) }
    var note by remember { mutableStateOf(record.note) }
    var sharing by remember { mutableStateOf(record.tags.isEmpty() && record.note.isBlank() && shared.isNotEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf<AddressPin?>(null) }
    val selected = if (sharing) publicEdit ?: shared else personal
    val hasPublished = report?.published == true || shared.isNotEmpty()
    val points = (report?.pins.orEmpty().filter { it.mine } + record.pins).distinctBy { it.id }
    val empty = selected.isEmpty() && (sharing || note.isBlank())
    val removing = empty && (if (sharing) hasPublished else record.tags.isNotEmpty() || record.note.isNotBlank())
    val changed = if (sharing) (selected != shared || removing)
        else personal != record.tags || note != record.note
    fun save() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (sharing) vault.publish(record.address, selected)
                else vault.change(record.address) { it.copy(tags = personal, note = note.trim()) }
                onClose()
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { error = if (sharing) "Нет подтверждения от сервера. Проверь доступ к общей базе."
                else "Не удалось записать метки на телефоне." }
            finally { busy = false }
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = { if (!busy) onClose() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 510.dp).fillMaxWidth().padding(12.dp).imePadding(),
            color = Color(0xFF101319), contentColor = Color.White, shape = RoundedCornerShape(22.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(record.address, fontWeight = FontWeight.Bold, fontSize = 19.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (mapHint != null && mapHint.mapsAllowed) {
                        cz.courierledger.ui.AddressPinMap(record.address, mapHint, Modifier.fillMaxWidth().height(170.dp))
                        if (mapHint.source != null) {
                            Text(mapHint.source, color = dim, fontSize = 12.sp)
                            TagBadges(mapHint.tags)
                        }
                    }
                    if (vault.online) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(false, true).forEach { sharedTab ->
                                val active = sharing == sharedTab
                                val count = if (sharedTab) (publicEdit ?: shared).size else personal.size
                                val label = if (sharedTab) "Для курьеров" else "Личные"
                                Text("$label · $count", color = if (active) Color.White else dim,
                                    fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f).background(if (active) Color(0xFF383E49) else panel,
                                        RoundedCornerShape(10.dp)).clickable(enabled = !busy) { sharing = sharedTab }
                                        .padding(12.dp))
                            }
                        }
                    }
                    if (sharing) {
                        Text("В общую базу попадут только выбранные здесь метки, хеш адреса и ID автора.",
                            color = dim, fontSize = 13.sp, lineHeight = 17.sp)
                        if (!enabled) TextButton(onClick = { vault.allowReads(true) }) { Text("Включить показ меток курьеров") }
                        else if (report == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if (report.unavailable) Text("Нет связи с общей базой", color = amber)
                        if (personal.isNotEmpty() && personal != selected) {
                            TextButton(onClick = { publicEdit = personal }, enabled = !busy) { Text("Выбрать как в личных") }
                        }
                    }
                    listOf("ЛИФТ" to listOf(Flag.NO_LIFT, Flag.LIFT),
                        "ДОМ" to listOf(Flag.FLATS, Flag.HOUSE),
                        "ОТ МАШИНЫ ДО ДВЕРИ" to listOf(Flag.PARKING, Flag.WALK)).forEach { (heading, flags) ->
                        Text(heading, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = dim, letterSpacing = 1.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                            flags.forEach { flag ->
                                val active = flag in selected
                                val tint = if (flag.caution) amber else mint
                                val shape = RoundedCornerShape(11.dp)
                                Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = 50.dp)
                                    .background(if (active) tint.copy(alpha = .14f) else panel, shape)
                                    .border(1.dp, if (active) tint else Color(0xFF303540), shape)
                                    .clickable(enabled = !busy) {
                                        val next = AddressHints.toggle(selected, flag)
                                        if (sharing) publicEdit = next else personal = next
                                    }.padding(horizontal = 8.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                                    Text(flag.label, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
                                        color = if (active) tint else Color.White)
                                }
                            }
                        }
                    }
                    // A correction may combine two notes. Editing must not truncate their saved text.
                    if (!sharing) OutlinedTextField(note, { note = it.take(maxOf(180, record.note.length)) }, modifier = Modifier.fillMaxWidth(),
                        enabled = !busy, label = { Text("Личная заметка") }, maxLines = 4,
                        supportingText = { Text("Не добавляй имена, коды и телефоны.") })
                    if (selected.isNotEmpty() || (!sharing && note.isNotEmpty())) {
                        TextButton(enabled = !busy, onClick = {
                            if (sharing) publicEdit = emptySet() else { personal = emptySet(); note = "" }
                        }) { Text(if (sharing) "Снять все отметки" else "Очистить личные отметки", color = red) }
                    }
                    if (!report?.others.isNullOrEmpty()) {
                        Text("Другие курьеры", fontWeight = FontWeight.Bold)
                        TagBadges(report?.others.orEmpty())
                    }
                    if (points.isNotEmpty() && mapHint?.mapsAllowed != true) {
                        Text("Мои точки", fontWeight = FontWeight.Bold)
                        points.forEachIndexed { index, p ->
                            TextButton(enabled = !busy, onClick = { pin = p }) {
                                Text("${p.kind.label} · ${index + 1}  /  " + if (p.shared) "Общая" else "Личная")
                            }
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = red)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose, enabled = !busy) { Text("Назад") }
                    Button(onClick = { save() }, enabled = !busy && changed &&
                        (!sharing || !enabled || report != null) && (!empty || removing),
                        colors = ButtonDefaults.buttonColors(containerColor = if (removing) red else orange, contentColor = Color.Black),
                        modifier = Modifier.weight(1f)) {
                        Text(when {
                            sharing && removing -> "Удалить публикацию"
                            removing -> "Удалить личные"
                            sharing && hasPublished -> "Обновить публикацию"
                            sharing -> "Опубликовать"
                            else -> "Сохранить у себя"
                        }, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    pin?.let { p -> AddressPinEditor(record.address, p.point, p) { pin = null } }
}

@Composable
internal fun AddressPinEditor(address: String, point: Geo, existing: AddressPin? = null, onClose: () -> Unit) {
    val vault = store()
    val scope = rememberCoroutineScope()
    val base = remember(address, point, existing) { existing ?: AddressPin(PinKind.ENTRANCE, point) }
    var kind by remember(base) { mutableStateOf(base.kind) }
    var busy by remember(base) { mutableStateOf(false) }
    var error by remember(base) { mutableStateOf("") }
    var confirm by remember(base) { mutableStateOf(false) }
    fun write(shared: Boolean, remove: Boolean = false) {
        if (busy || !base.mine) return
        busy = true
        scope.launch {
            try {
                vault.updatePin(address, base.copy(kind = kind, shared = shared), remove)
                onClose()
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { error = if (shared) "Нет подтверждения от сервера. Проверь связь и доступ к общим точкам."
                else "Не удалось сохранить точку" }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = {
        Text(if (confirm) "Удалить точку?" else if (existing == null) "Новая точка" else base.kind.label)
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(address, fontWeight = FontWeight.Bold)
            Text(String.format(java.util.Locale.US,"%.6f, %.6f", point.lat, point.lon), fontSize = 13.sp)
            if (!base.mine) Text("Точка другого курьера")
            else if (!confirm) {
                PinKind.entries.forEach { option ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { kind = option },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = kind == option, onClick = { kind = option }, enabled = !busy)
                        Text(option.label)
                    }
                }
                if (!base.shared) OutlinedButton(enabled = !busy, onClick = { write(false) }) { Text("Сохранить у себя") }
                if (vault.online) Text("После публикации курьеры увидят точку. Firebase получит координаты, хеш адреса и ID автора.",
                    style = MaterialTheme.typography.bodySmall)
                if (existing != null) TextButton(enabled = !busy, onClick = { confirm = true }) { Text("Удалить точку", color = red) }
            } else if (base.shared) Text("Она исчезнет и у других курьеров после обновления.")
            if (error.isNotEmpty()) Text(error, color = red)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = {
        if (base.mine && confirm) Button(enabled = !busy, onClick = { write(base.shared, true) }) { Text("Удалить") }
        else if (base.mine && vault.online) Button(enabled = !busy, onClick = { write(true) }) {
            Text(if (base.shared) "Обновить" else "Опубликовать")
        }
    }, dismissButton = { TextButton(enabled = !busy, onClick = { if (confirm) confirm = false else onClose() }) { Text("Назад") } })
}
