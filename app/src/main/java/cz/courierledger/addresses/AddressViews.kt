package cz.courierledger.addresses

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
private fun store(): AddressStore {
    val context = LocalContext.current
    val uid = currentUid()
    return remember(context, uid) { AddressStore.get(context, uid) }
}

private fun labels(tags: Set<Flag>) = tags.sortedByDescending { it.caution }.joinToString(" · ") { it.label }

@Composable
fun AddressFlags(address: String) {
    val vault = store()
    val id = remember(address) { AddressHints.id(address) }
    key(vault, id) {
        val version by vault.version.collectAsState()
        val enabled by vault.enabled.collectAsState()
        val remote by vault.reports.collectAsState()
        var local by remember { mutableStateOf<Mark?>(null) }
        var error by remember { mutableStateOf(false) }
        var edit by remember { mutableStateOf(false) }
        LaunchedEffect(version) {
            try { local = vault.one(id) ?: Mark(address) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
        }
        LaunchedEffect(enabled) { if (enabled) vault.refresh(id) }
        val report = remote[id]
        val tags = local?.tags.orEmpty() + report?.mine.orEmpty() + report?.others.orEmpty()
        val note = local?.note.orEmpty()
        val suggestion = remember(address) { AddressHints.inText(address) }
        val caption = when {
            error -> "Не удалось открыть метки"
            tags.isNotEmpty() -> labels(tags)
            note.isNotEmpty() -> note
            suggestion != null -> "Возможно · " + suggestion.label
            report?.unavailable == true -> "Метки · нет связи с базой"
            else -> "+ Метки адреса"
        }
        val difficult = tags.any { it.caution }
        Column(Modifier.fillMaxWidth().clickable(enabled = local != null) { edit = true }
            .padding(vertical = 7.dp)) {
            Text(if (difficult) "⚠  $caption" else caption,
                color = if (difficult) Color(0xFFFFB265) else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (difficult) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
            if (tags.isNotEmpty() && note.isNotBlank()) Text(note, maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
        if (edit) local?.let { EditMark(vault, it) { edit = false } }
    }
}

@Composable
fun AddressBookScreen(onBack: () -> Unit) {
    val vault = store()
    val version by vault.version.collectAsState()
    val enabled by vault.enabled.collectAsState()
    var rows by remember(vault) { mutableStateOf(emptyList<Mark>()) }
    var selected by remember(vault) { mutableStateOf<Mark?>(null) }
    var query by remember(vault) { mutableStateOf("") }
    var error by remember(vault) { mutableStateOf(false) }
    LaunchedEffect(vault, version) {
        try { rows = vault.list() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
    }
    BackHandler(onBack = onBack)
    val filtered = remember(query, rows) {
        rows.filter { (it.address + " " + it.note + " " + labels(it.tags)).contains(query.trim(), true) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = onBack) { Text("‹  Назад") }
            Text("Метки адресов", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Личные заметки хранятся на этом телефоне в зашифрованном виде. Не указывай имена, коды и телефоны.",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Показывать метки курьеров", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Switch(checked = enabled, onCheckedChange = vault::allowReads, enabled = vault.online)
            }
            Text(if (vault.online) "Для видимых адресов в Firebase запрашиваются метки по хешу. Кнопка публикации находится в карточке."
                else "Для общих меток нужна активация в KurierX.", style = MaterialTheme.typography.bodySmall)
        }
        item {
            OutlinedTextField(query, { query = it.take(200) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Поиск или новый адрес") }, singleLine = true)
            if (query.any { it.isLetter() } && query.any { it.isDigit() } && !error) {
                TextButton(onClick = {
                    selected = rows.firstOrNull { AddressHints.id(it.address) == AddressHints.id(query) } ?: Mark(query.trim())
                }) { Text("Открыть адрес") }
            }
            if (error) Text("Не удалось прочитать личные записи", color = MaterialTheme.colorScheme.error)
            else if (filtered.isEmpty()) Text(if (query.isBlank()) "Нажми «+ Метки адреса» в списке доставок." else "Совпадений нет",
                Modifier.padding(top = 16.dp))
        }
        items(filtered, key = { AddressHints.id(it.address) }) { row ->
            ElevatedCard(Modifier.fillMaxWidth().clickable { selected = row }) {
                Column(Modifier.padding(14.dp)) {
                    Text(row.address, fontWeight = FontWeight.Bold)
                    if (row.tags.isNotEmpty()) Text(labels(row.tags), color = MaterialTheme.colorScheme.primary)
                    if (row.note.isNotEmpty()) Text(row.note)
                }
            }
        }
    }
    selected?.let { EditMark(vault, it) { selected = null } }
}

@Composable
private fun EditMark(vault: AddressStore, mark: Mark, close: () -> Unit) {
    val id = remember(mark.address) { AddressHints.id(mark.address) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tags by remember { mutableStateOf(mark.tags) }
    var note by remember { mutableStateOf(mark.note) }
    var message by remember { mutableStateOf("") }
    var sharing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val remote by vault.reports.collectAsState()
    val enabled by vault.enabled.collectAsState()
    val report = remote[id]
    LaunchedEffect(id, enabled) { if (enabled) vault.refresh(id) }

    fun perform(failure: String, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = failure }
            finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(mark.address, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!report?.others.isNullOrEmpty()) Text("От курьеров · " + labels(report?.others.orEmpty()),
                    color = MaterialTheme.colorScheme.primary)
                if (!report?.mine.isNullOrEmpty()) Text("Мои общие · " + labels(report?.mine.orEmpty()))
                if (report?.unavailable == true) Text("Общая база недоступна. Личные метки работают.")
                Text("Мои метки", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                Flag.entries.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        pair.forEach { tag ->
                            FilterChip(selected = tag in tags, enabled = !busy, modifier = Modifier.weight(1f),
                                onClick = { tags = AddressHints.toggle(tags, tag) }, label = { Text(tag.label, fontSize = 12.sp) })
                        }
                    }
                }
                OutlinedTextField(note, { note = it.take(180) }, modifier = Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("Личная заметка") }, maxLines = 4)
                Text("При проверке адрес получает геокодер, координаты — Overpass. Данные © OpenStreetMap contributors.",
                    modifier = Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !busy, onClick = {
                    perform("Карта недоступна. Укажи тип дома вручную.") {
                        val hint = lookupBuilding(context, mark.address)
                        if (hint == null) message = "Тип дома не подтверждён"
                        else {
                            if (Flag.HOUSE !in tags && Flag.FLATS !in tags) tags = tags + hint
                            message = "По карте · " + hint.label + ". Проверь перед сохранением."
                        }
                    }
                }) { Text("Определить тип дома") }
                if (vault.online) {
                    HorizontalDivider()
                    TextButton(onClick = { sharing = !sharing }, enabled = !busy) {
                        Text(if (sharing) "Скрыть публикацию" else "Метки для курьеров")
                    }
                    if (sharing) {
                        Text("Другие курьеры увидят выбранные метки. Firebase получит хеш адреса и ID аккаунта. Личная заметка останется здесь.",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled = !busy && tags.isNotEmpty(), onClick = {
                            perform("Нет подтверждения от сервера. Проверь доступ к общей базе.") {
                                vault.publish(id, tags)
                                message = "Метки опубликованы"
                            }
                        }) { Text("Опубликовать выбранные") }
                        TextButton(enabled = !busy, onClick = {
                            perform("Нет подтверждения удаления. Проверь доступ к общей базе.") {
                                vault.publish(id, emptySet())
                                message = "Мои общие метки удалены"
                            }
                        }) { Text("Снять мою публикацию") }
                    }
                }
                if (!mark.empty) TextButton(enabled = !busy, onClick = { tags = emptySet(); note = "" }) {
                    Text("Очистить личные метки")
                }
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.tertiary)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = !busy, onClick = {
                perform("Не удалось сохранить на телефоне") {
                    vault.save(Mark(mark.address, tags, note.trim()))
                    close()
                }
            }) { Text("Сохранить у себя") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Назад") } }
    )
}

/** One opted-in check for the route, including stops below the fold. No automatic publications. */
@Composable
internal fun RouteWarnings(addresses: List<String>, onWarnings: (Set<String>) -> Unit) {
    val context = LocalContext.current
    val vault = store()
    val enabled by vault.enabled.collectAsState()
    val reports by vault.reports.collectAsState()
    val revision by vault.version.collectAsState()
    val idMap = remember(addresses) { addresses.associateWith { AddressHints.id(it) } }
    var marked by remember(idMap) { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    var checking by remember(idMap) { mutableStateOf(false) }
    var finished by remember(idMap) { mutableStateOf(0) }
    val mapped = remember(idMap) { mutableStateMapOf<String,Flag>() }
    val onChange by rememberUpdatedState(onWarnings)
    LaunchedEffect(vault, idMap, revision) {
        try {
            marked = idMap.values.filter { id -> vault.one(id)?.tags?.any { it.caution } == true }.toSet()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Per-address cards display storage errors. */ }
    }
    LaunchedEffect(enabled, idMap) {
        if (enabled) for (id in idMap.values.distinct()) vault.refresh(id)
    }
    val important = idMap.filterValues { id ->
        id in marked || reports[id]?.others?.any { it.caution } == true || reports[id]?.mine?.any { it.caution } == true
    }.keys
    LaunchedEffect(important) { onChange(important) }
    LaunchedEffect(checking, idMap) {
        if (checking) {
            for ((address, id) in idMap.entries.distinctBy { it.value }.drop(finished)) {
                if (finished > 0) kotlinx.coroutines.delay(2000L)
                try {
                    val kind = lookupBuilding(context, address)
                    if (kind != null) mapped[id] = kind
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Unknown buildings remain unlabelled. */ }
                finished++
            }
            checking = false
        }
    }
    if (important.isNotEmpty()) Text("Сложные точки  ·  " +
        addresses.indices.filter { addresses[it] in important }.joinToString { "#${it + 1}" },
        color = Color(0xFFFF8777), fontWeight = FontWeight.Bold)
    val total = idMap.values.distinct().size
    if (finished < total) {
        TextButton(onClick = { if (checking) checking = false else confirm = true }) {
            Text(if (checking) "Проверено домов  $finished / $total  ·  Стоп" else "Проверить дома по карте")
        }
    }
    if (finished > 0) {
        val flats = addresses.indices.filter { mapped[idMap.getValue(addresses[it])] == Flag.FLATS }
        val houses = addresses.indices.filter { mapped[idMap.getValue(addresses[it])] == Flag.HOUSE }
        Text("По карте  ·  определено ${mapped.size} из $finished", style = MaterialTheme.typography.bodySmall)
        if (flats.isNotEmpty()) Text("Многоквартирные  " + flats.joinToString { "#${it+1}" },color = MaterialTheme.colorScheme.tertiary)
        if (houses.isNotEmpty()) Text("Частные дома  " + houses.joinToString { "#${it+1}" })
    }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Проверить дома на трассе?")},
        text={Text("Системный геокодер получит адреса, Overpass — координаты домов. Карта © OpenStreetMap contributors. Данные могут быть неполными. Лифт и доступ ко входу отмечай вручную.")},
        confirmButton={TextButton(onClick={confirm=false;checking=true}) { Text("Проверить") }},
        dismissButton={TextButton(onClick={confirm=false}) { Text("Назад") }})
}
