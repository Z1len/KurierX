package cz.courierledger.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import cz.courierledger.db.*
import cz.courierledger.domain.CourierRepository
import cz.courierledger.ocr.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate

private enum class ScanMode(val title: String, val subtitle: String) {
    STATISTICS("Статистика курьера", "Снимок накопительной статистики"),
    FINANCE("Бонусы / штрафы", "Бонус / компенсация или штраф")
}

private data class StoredPhoto(val uri: Uri, val localPath: String, val sha256: String)

@Composable
fun ScannerScreen(repo: CourierRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember { OcrEngine(context) }
    var mode by remember { mutableStateOf(ScanMode.STATISTICS) }
    var rawText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("После обновления счётчика один раз в день") }
    var isWorking by remember { mutableStateOf(false) }
    var lastPhotoId by remember { mutableStateOf<Long?>(null) }
    var financeParses by remember { mutableStateOf<List<FinancialRowParse>>(emptyList()) }
    var statisticsParse by remember { mutableStateOf<StatisticsParse?>(null) }
    var showRawStatisticsOcr by remember { mutableStateOf(false) }

    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraPath by remember { mutableStateOf<String?>(null) }

    fun processStored(stored: StoredPhoto) {
        scope.launch {
            isWorking = true
            status = "Распознаю текст…"
            runCatching {
                val existing = withContext(Dispatchers.IO) { repo.dao.photoByHash(stored.sha256) }
                val reusedPhoto = existing != null
                val photoId = existing?.id ?: withContext(Dispatchers.IO) {
                    repo.dao.insertSourcePhoto(
                        SourcePhotoEntity(
                            uri = stored.uri.toString(),
                            localPath = stored.localPath,
                            sha256 = stored.sha256,
                            createdAt = System.currentTimeMillis(),
                            kind = mode.name
                        )
                    )
                }
                lastPhotoId = photoId

                val result = engine.recognize(stored.uri)
                rawText = result.text
                if (mode == ScanMode.FINANCE) financeParses = OcrParsers.financialRows(result)
                if (mode == ScanMode.STATISTICS) {
                    statisticsParse = OcrParsers.statistics(result)
                    showRawStatisticsOcr = false
                }

                withContext(Dispatchers.IO) {
                    repo.dao.insertOcrResult(
                        OcrResultEntity(
                            photoId = photoId,
                            kind = mode.name,
                            rawText = result.text,
                            confidence = result.confidence,
                            parsedJson = "{}"
                        )
                    )
                }

                status = if (result.text.isBlank()) {
                    "Текст не найден. Можно выбрать другое фото или заполнить данные вручную."
                } else if (reusedPhoto) {
                    "Фото уже было импортировано, но OCR выполнен заново. Можно добавить недостающие записи повторно после проверки."
                } else {
                    "OCR готов · уверенность ${(result.confidence * 100).toInt()}%"
                }
            }.onFailure { error ->
                status = "Ошибка: ${error.message ?: error::class.java.simpleName}"
            }
            isWorking = false
        }
    }

    fun processIncoming(uri: Uri, cameraPath: String? = null) {
        scope.launch {
            isWorking = true
            status = "Сохраняю оригинал…"
            runCatching {
                val stored = withContext(Dispatchers.IO) { persistPhoto(context, uri, cameraPath) }
                processStored(stored)
            }.onFailure { error ->
                status = "Не удалось открыть изображение: ${error.message}"
                isWorking = false
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = pendingCameraUri
        val path = pendingCameraPath
        if (success && uri != null) {
            processIncoming(uri, path)
        } else {
            status = "Съёмка отменена"
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val uri = pendingCameraUri
            if (uri != null) cameraLauncher.launch(uri)
        } else {
            status = "Без разрешения на камеру приложение не может сделать снимок. Галерея работает без него."
        }
    }

    fun launchCameraSafely() {
        runCatching {
            val dir = File(context.filesDir, "photos").apply { mkdirs() }
            val file = File(dir, "camera_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            pendingCameraUri = uri
            pendingCameraPath = file.absolutePath

            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                cameraLauncher.launch(uri)
            } else {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }.onFailure { error -> status = "Не удалось запустить камеру: ${error.message}" }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { processIncoming(it) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Сверка с Rohlík", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        PortalComparison()
        Text("Ввод по фото или вручную", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Каждый тип экрана распознаётся отдельно — так надёжнее.", color = MaterialTheme.colorScheme.onSurfaceVariant)

        ScanMode.entries.forEach { item ->
            ElevatedCard(
                onClick = {
                    mode = item
                    rawText = ""
                    financeParses = emptyList()
                    statisticsParse = null
                    lastPhotoId = null
                    showRawStatisticsOcr = false
                    status = item.subtitle
                },
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (mode == item) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                )
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { launchCameraSafely() }, enabled = !isWorking, modifier = Modifier.weight(1f)) { Text("Камера") }
            OutlinedButton(
                onClick = {
                    galleryLauncher.launch("image/*")
                },
                enabled = !isWorking,
                modifier = Modifier.weight(1f)
            ) { Text("Галерея") }
        }

        if (isWorking) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (rawText.isNotBlank()) {
            val rawVisible = mode == ScanMode.FINANCE || showRawStatisticsOcr
            if (mode == ScanMode.STATISTICS) {
                TextButton(onClick = { showRawStatisticsOcr = !showRawStatisticsOcr }) {
                    Text(if (rawVisible) "Скрыть исходный OCR" else "Показать исходный OCR")
                }
            }
            if (rawVisible) {
                OutlinedTextField(
                    value = rawText,
                    onValueChange = {
                        rawText = it
                        if (mode == ScanMode.STATISTICS) statisticsParse = OcrParsers.statistics(it, .80)
                    },
                    label = { Text("Исходный OCR-текст") },
                    supportingText = { if (mode == ScanMode.STATISTICS) Text("Диагностический OCR. Основные значения показаны ниже.") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 6
                )
            }
        }

        when (mode) {
            ScanMode.STATISTICS -> StatisticsConfirmation(repo, rawText, statisticsParse, lastPhotoId) { status = it }
            ScanMode.FINANCE -> FinanceConfirmation(repo, rawText, financeParses, lastPhotoId) { status = it }
        }

        Spacer(Modifier.height(20.dp))
    }
}

private fun hellersToEditableKc(hellers: Long): String =
    if (hellers % 100L == 0L) (hellers / 100L).toString() else "%.2f".format(java.util.Locale.US, hellers / 100.0)

private fun editableKcToHellers(value: String): Long {
    val normalized = value.trim().replace(',', '.')
    return normalized.toBigDecimalOrNull()?.movePointRight(2)?.setScale(0, java.math.RoundingMode.HALF_UP)?.longValueExact() ?: 0L
}

@Composable
private fun StatisticsConfirmation(repo: CourierRepository, rawText: String, geometryParsed: StatisticsParse?, photoId: Long?, onStatus: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val parsed = geometryParsed ?: remember(rawText) { OcrParsers.statistics(rawText, .9) }
    var orders by remember(rawText, parsed.cumulativeOrders) { mutableStateOf(parsed.cumulativeOrders?.toString().orEmpty()) }
    var tips by remember(rawText, parsed.cumulativeTipsHellers) { mutableStateOf(parsed.cumulativeTipsHellers?.let(::hellersToEditableKc).orEmpty()) }
    var comparisonText by remember { mutableStateOf<String?>(null) }
    var internalStats by remember { mutableStateOf<cz.courierledger.domain.PeriodStatistics?>(null) }
    LaunchedEffect(rawText) { internalStats = runCatching { withContext(Dispatchers.IO) { repo.periodStatistics(null, null) } }.getOrNull() }

    Text("Накопительная статистика", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(orders, { orders = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text("Всего заказов") }, singleLine = true)
        OutlinedTextField(tips, { tips = it.filter { ch -> ch.isDigit() || ch == ',' || ch == '.' }.take(12) }, Modifier.weight(1f), label = { Text("Чаевые, Kč") }, singleLine = true)
    }
    val missing = buildList { if (parsed.cumulativeOrders == null) add("заказы"); if (parsed.cumulativeTipsHellers == null) add("чаевые") }
    Text(if (missing.isEmpty()) "✓ Заказы и чаевые распознаны по расположению на экране." else "▲ Проверь: ${missing.joinToString()} — OCR не уверен.", color = if (missing.isEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
    internalStats?.let { local ->
        ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Ориентир KurierX", fontWeight = FontWeight.SemiBold)
            Text("В приложении: ${local.factualOrders} заказов · ${hellersToEditableKc(local.tipsHellers)} Kč чаевых", style = MaterialTheme.typography.bodySmall)
            if (orders.isNotBlank() || tips.isNotBlank()) Text("OCR: ${orders.ifBlank { "—" }} заказов · ${tips.ifBlank { "—" }} Kč чаевых", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Официальный счётчик может включать данные до начала использования KurierX — это ориентир, а не автокоррекция.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
    }
    Button(enabled = orders.toIntOrNull() != null, modifier = Modifier.fillMaxWidth(), onClick = {
        val value = orders.toIntOrNull() ?: return@Button
        val tipValue = tips.takeIf { it.isNotBlank() }?.let(::editableKcToHellers)
        scope.launch {
            runCatching { repo.saveStatisticsSnapshot(value, tipValue, rawText, photoId) }.onSuccess { c ->
                val orderPart = if (c.cumulativeDelta == null) "Для заказов нужен ещё один снимок." else if (c.matches == true) "Заказы +${c.cumulativeDelta}, по трассам ${c.routeOrdersBetween} — совпадает." else "Заказы +${c.cumulativeDelta}, по трассам ${c.routeOrdersBetween}; разница ${c.cumulativeDelta!! - (c.routeOrdersBetween ?: 0)}."
                val tipPart = if (c.cumulativeTipsDeltaHellers == null) "Для чаевых нужны два снимка с распознанными чаевыми." else if (c.tipsMatch == true) "Чаевые +${hellersToEditableKc(c.cumulativeTipsDeltaHellers)} Kč, по клиентам ${hellersToEditableKc(c.routeTipsBetweenHellers ?: 0)} Kč — совпадает." else "Чаевые +${hellersToEditableKc(c.cumulativeTipsDeltaHellers)} Kč, по клиентам ${hellersToEditableKc(c.routeTipsBetweenHellers ?: 0)} Kč; разница ${hellersToEditableKc(c.cumulativeTipsDeltaHellers - (c.routeTipsBetweenHellers ?: 0))} Kč."
                comparisonText = (if (c.matches != false && c.tipsMatch != false) "✓ " else "▲ ") + orderPart + " " + tipPart
                onStatus("Снимок статистики сохранён")
            }.onFailure { onStatus("Ошибка: ${it.message}") }
        }
    }) { Text("Сохранить и сверить") }
    comparisonText?.let { Text(it, color = if (it.startsWith("✓")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary) }
}

@Composable
private fun FinanceConfirmation(
    repo: CourierRepository,
    rawText: String,
    parsedRows: List<FinancialRowParse>,
    sourcePhotoId: Long?,
    onStatus: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val fallback = remember(rawText) { OcrParsers.financial(rawText, .9) }
    val initialRows = remember(rawText, parsedRows) {
        if (parsedRows.isNotEmpty()) parsedRows else listOf(
            FinancialRowParse(fallback.type, fallback.amountHellers, fallback.date, fallback.description, fallback.confidence)
        )
    }
    var drafts by remember(rawText, parsedRows) {
        mutableStateOf(initialRows.map { row ->
            FinanceDraft(
                type = row.type ?: FinancialType.BONUS,
                amount = row.amountHellers?.let(::hellersToEditableKc).orEmpty(),
                date = normalizeOcrDate(row.date) ?: LocalDate.now().toString(),
                description = row.description
            )
        })
    }
    var saving by remember { mutableStateOf(false) }

    Text("Проверка бонусов / штрафов", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    Text("Экран Rohlík разбирается построчно: Datum → Částka → Položka → Poznámka. Перед сохранением всё можно исправить.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (drafts.isEmpty()) Text("Записи не найдены. Попробуй более ровный скриншот или добавь запись вручную.", color = MaterialTheme.colorScheme.error)

    drafts.forEachIndexed { index, draft ->
        ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Запись ${index + 1}", fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { drafts = drafts.toMutableList().also { it.removeAt(index) } }) { Text("Удалить") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(FinancialType.BONUS, FinancialType.PENALTY).forEach { type ->
                        FilterChip(
                            selected = (if (draft.type == FinancialType.COMPENSATION) FinancialType.BONUS else draft.type) == type,
                            onClick = { drafts = drafts.updatedFinance(index, draft.copy(type = type)) },
                            label = { Text(financeTypeShort(type)) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(draft.amount, { value -> drafts = drafts.updatedFinance(index, draft.copy(amount=value.filter { it.isDigit() || it==',' || it=='.' }.take(12))) }, label={Text("Сумма, Kč")}, singleLine=true, modifier=Modifier.weight(1f))
                    OutlinedTextField(draft.date, { value -> drafts = drafts.updatedFinance(index, draft.copy(date=value.take(10))) }, label={Text("Дата")}, singleLine=true, modifier=Modifier.weight(1f))
                }
                OutlinedTextField(draft.description, { value -> drafts = drafts.updatedFinance(index, draft.copy(description=value.take(500))) }, label={Text("Položka / Poznámka")}, minLines=2, modifier=Modifier.fillMaxWidth())
                if (draft.type == FinancialType.PENALTY && moneyInputToHellers(draft.amount) == 0L) {
                    Text("0 Kč сохранится как информационный штраф.", style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.tertiary)
                }
            }
        }
    }

    OutlinedButton(onClick={ drafts = drafts + FinanceDraft() }, modifier=Modifier.fillMaxWidth()) { Text("+ Добавить запись вручную") }
    Button(
        enabled = drafts.isNotEmpty() && !saving,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            scope.launch {
                saving = true
                runCatching {
                    drafts.forEach { draft ->
                        val amount = moneyInputToHellers(draft.amount) ?: error("Проверь сумму")
                        val date = runCatching { LocalDate.parse(draft.date) }.getOrElse { error("Проверь дату ${draft.date}") }
                        repo.addFinancialEntry(draft.type, amount, date, draft.description, DataSource.OCR)
                    }
                }.onSuccess { onStatus("Сохранено финансовых записей: ${drafts.size}") }
                    .onFailure { onStatus("Ошибка: ${it.message}") }
                saving = false
            }
        }
    ) { Text(if (saving) "Сохраняю…" else "Сохранить все записи") }
}

private data class FinanceDraft(
    val type: FinancialType = FinancialType.BONUS,
    val amount: String = "",
    val date: String = LocalDate.now().toString(),
    val description: String = ""
)

private fun List<FinanceDraft>.updatedFinance(index: Int, value: FinanceDraft): List<FinanceDraft> =
    toMutableList().also { it[index] = value }

private fun financeTypeShort(type: FinancialType): String = when(type) {
    FinancialType.BONUS -> "Бонус"
    FinancialType.COMPENSATION -> "Компенс."
    FinancialType.PENALTY -> "Штраф"
}

private fun moneyInputToHellers(value: String): Long? = runCatching {
    val normalized = value.trim().replace(" ", "").replace(',', '.')
    if (normalized.isBlank()) return null
    java.math.BigDecimal(normalized).movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact()
}.getOrNull()

private fun normalizeOcrDate(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.split('.', '/', '-').mapNotNull { it.trim().toIntOrNull() }
    if (parts.size < 2) return null
    val year = when {
        parts.size >= 3 && parts[2] >= 1000 -> parts[2]
        parts.size >= 3 -> 2000 + parts[2]
        else -> LocalDate.now().year
    }
    return runCatching { LocalDate.of(year, parts[1], parts[0]).toString() }.getOrNull()
}

private suspend fun persistPhoto(context: Context, inputUri: Uri, existingPath: String?): StoredPhoto {
    if (existingPath != null) {
        val file = File(existingPath)
        require(file.exists() && file.length() > 0) { "Камера не сохранила изображение" }
        return StoredPhoto(inputUri, file.absolutePath, sha256(file))
    }

    val dir = File(context.filesDir, "photos").apply { mkdirs() }
    val file = File(dir, "import_${System.currentTimeMillis()}_${(0..9999).random()}.jpg")
    context.contentResolver.openInputStream(inputUri)?.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        ?: error("Не удалось прочитать изображение")
    require(file.length() > 0) { "Изображение пустое" }
    val stableUri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    return StoredPhoto(stableUri, file.absolutePath, sha256(file))
}

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
