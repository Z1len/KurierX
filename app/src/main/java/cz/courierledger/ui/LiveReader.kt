package cz.courierledger.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.graphics.Bitmap
import android.graphics.Matrix
import cz.courierledger.ocr.ScreenReader
import cz.courierledger.ocr.Patch
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import cz.courierledger.trips.ListCapture
import cz.courierledger.trips.LocatedCard
import cz.courierledger.trips.RouteCheck
import cz.courierledger.trips.ScanVotes
import cz.courierledger.trips.Stop
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private val scannerExecutor by lazy { Executors.newSingleThreadExecutor() }
private val orange = Color(0xFFFF622C)
private val amber = Color(0xFFFFBD55)
private val mint = Color(0xFF58E3B0)
private val ink = Color(0xFF0C0E12)
private val panel = Color(0xFF21252B)

private data class Capture(val frame: OcrText, val width: Int, val height: Int, val glare: List<Patch>,
                           val counterBox:OcrLine?,
                           val cards: List<LocatedCard>, val count: Int?, val remainingKm: Double?)
private data class Feedback(val hint: String, val current: String, val confirmed: Map<Int, Stop> = emptyMap(),
                            val hidden: Set<Int> = emptySet(), val uncertain: Boolean = false,
                            val facts: AnnotatedString? = null, val address: String = "",
                            val recent: List<IndexedValue<Stop>> = emptyList(),
                            val checked: Boolean = false)

@Composable
internal fun TripScanner(input: TripInput, startedAt: Long, earlier: Set<String>, onStop: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val history = input.history
    val counter = !input.inList
    val votes = remember(input, history, counter) { ScanVotes() }
    val listCapture = remember(input, history, counter) { ListCapture() }
    val confirmations = remember(input, history, counter) { RecentConfirmations() }
    val dashboard = remember(input, history, counter) { RouteCheck.DashboardScan() }
    val expected = input.count.toIntOrNull() ?: 0
    val progress = if (history) input.rows.count { it.tip != null || it.cancelled } else input.rows.size
    val hint = when {
        history -> "Веди от новых к старым. Покажи адрес и Dýško вместе."
        counter -> "Покажи Zbýv. zakázek и Zbývající trasa вместе с числами."
        else -> "Листай плавно. Оставляй одну карточку с прошлого кадра."
    }
    var finished by remember { mutableStateOf(false) }
    var noChange by remember { mutableIntStateOf(0) }
    val title = when { history -> "История заказов"; counter -> "Заказы и километры"; else -> "Список клиентов" }
    val status = when {
        counter -> "01 / 02"
        else -> "$progress / $expected"
    }
    Scanner(title, status, hint, !counter, history, startedAt, progress, expected, onStop) { shot ->
        val frame = shot.frame
        if (finished) return@Scanner Feedback("Готово", "")
        if (counter) {
            val now = SystemClock.elapsedRealtime()
            dashboard.observe(shot.count, shot.remainingKm, now)
            val orders = dashboard.orders
            if (orders != null) {
                input.applyDashboard(orders, dashboard.distance)
                RouteCheck.warehouse(frame.text)?.let { input.warehouse = it }
                if (input.mileageEdited || dashboard.ready(now)) {
                    finished = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onStop()
                }
            }
            val message = when {
                orders != null -> "Покажи Zbývající trasa. Километры можно ввести вручную."
                dashboard.distance != null -> "Покажи Zbýv. zakázek и число под ним."
                else -> hint
            }
            val count = (orders ?: shot.count)?.let { "Заказов · $it" } ?: "Ищу счётчик"
            val distance = (dashboard.distance ?: shot.remainingKm)?.let { "  ·  ${formatRouteKm(it)} км" }.orEmpty()
            Feedback(message, count + distance)
        } else {
            val cards = shot.cards.map { it.card }
            val before = input.rows
            val reading = if (history) null else listCapture.read(before,shot.cards,expected,shot.width,shot.height)
            val voted = if (history) votes.cards(cards, true) else emptyList()
            val after = reading?.rows ?: RouteCheck.reconcile(before, voted, earlier)
            val recent = if (history) confirmations.history(before, after, voted, earlier)
                else confirmations.list(before, after)
            val added = after.size > before.size
            if (after != before) {
                input.rows = after
                if (added || history && after.indices.any { before[it].tip == null && after[it].tip != null })
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                noChange = 0
            } else noChange++
            val slots = reading?.slots ?: RouteCheck.visibleSlots(after,cards,true)
            val confirmed = cards.indices.mapNotNull { i ->
                val row = slots[i]?.let { after[it] } ?: return@mapNotNull null
                val card = cards[i]
                if (history && !card.timed && (card.key in earlier || row.key in earlier)) null
                else i to row
            }.toMap()
            val hidden = reading?.hidden.orEmpty()
            val held = reading?.uncertain.orEmpty()
            val active = held.keys.firstOrNull()
                ?: cards.indices.firstOrNull { it !in confirmed && it !in hidden }
            val uncertain = active != null && active in held
            val suspect = active?.let { held[it] }
            val focusIndex = active ?: cards.indices.lastOrNull { it !in hidden }
            val focus = focusIndex?.let { cards[it] }
            val complete = after.size == expected && (!history || after.all { it.tip != null || it.cancelled })
            val conflict = active != null && RouteCheck.addressSeen(after,cards[active]) &&
                (complete || noChange >= 3)
            val message = when {
                suspect != null -> "Похож на №${suspect+1}. Покажи оба заказа вместе. Повтор не добавлен."
                uncertain -> "Похожие заказы. Покажи обе карточки вместе. Повтор не добавлен."
                conflict && history -> "Сверь клиента и карго вручную. Данные не совпали."
                conflict -> "Один адрес? Покажи обе карточки вместе или проверь заказ вручную."
                active != null && complete -> "Список заполнен. Проверь заказ без галочки."
                complete && history -> "Сверка окончена. Проверь суммы и карго."
                complete && after.any { !it.cancelled && it.bags < 0 } ->
                    "Не все пакеты видны. Покажи Tašky целиком или впиши количество вручную."
                complete && after.any { !it.cancelled && it.fullName.isBlank() } ->
                    "Покажи имя над адресом или выбери «Добавить имя» в списке."
                complete -> "Готово. Проверь имена, пакеты, чаевые и адреса."
                cards.isEmpty() -> if (history) "Покажи всю строку Dýško с суммой и адрес выше." else "Покажи имя, адрес с номером дома и строку Tašky."
                active != null && noChange > 12 -> if (history) "Неоднозначное совпадение. Проверь вручную." else "Останови прокрутку. Дождись зелёной рамки."
                active != null -> "Считываю заказ. Дождись зелёной рамки с галочкой."
                noChange > 15 -> "Уже считано. Прокрути дальше или вернись к пропуску."
                else -> hint
            }
            val slot = focusIndex?.let { slots[it] }
            val saved = focusIndex?.let { confirmed[it] }
            val current = if (focus == null) {
                when {
                    complete -> "✓ Все $expected заказов"
                    !history && after.isNotEmpty() -> "Сохранено ${after.size} из $expected · ищу заказы"
                    else -> "Ищу заказы"
                }
            } else {
                val label = when {
                    suspect != null -> "Сверь №${suspect+1}"
                    uncertain || conflict -> "Проверить"
                    active != null -> "Считываю"
                    slot != null && !history && !added -> "✓ Уже учтён №${slot+1}"
                    slot != null -> "✓ №${slot+1}"
                    else -> "✓"
                }
                val name = saved?.fullName?.takeIf { it.isNotBlank() } ?: focus.fullName.ifBlank { "Имя не считано" }
                "$label  ·  $name"
            }
            // Only a matched slot can be shown as checked. An amount detected
            // in a single frame is still a preview until the vote completes.
            val facts = focus?.let {
                orderFacts(saved?.bags?.takeIf { n -> n >= 0 } ?: it.bags,
                    saved?.floor?.takeIf { text -> text.isNotBlank() } ?: it.floor,
                    saved?.tip, it.tip ?: saved?.suggestedTip ?: it.suggestedTip,
                    cancelled=saved?.cancelled == true,reviewing=history,camera=true)
            }
            Feedback(message, current, confirmed, hidden, uncertain || conflict, facts,
                saved?.address ?: focus?.address.orEmpty(), recent, saved != null || focus == null && complete)
        }
    }
}

@Composable
internal fun DayHistoryScanner(input: TripInput, date: String, onStop: () -> Unit) {
    val votes = remember(input) { ScanVotes() }
    val haptic = LocalHapticFeedback.current
    val hint = "Покажи время доставки, адрес и Dýško. Листай от новых к старым."
    Scanner("Historie zakázek", "Заказов · ${input.rows.size}", hint, true, true, 0L,
        input.rows.size, input.rows.size+1, onStop) { shot ->
        val raw = shot.cards.map { it.card }
        val voted = votes.cards(raw.filter { it.deliveryDate == null || it.deliveryDate == date }, true)
        val before = input.rows
        val after = cz.courierledger.trips.collectDay(before,voted)
        if (after != before) {
            input.rows = after
            input.count = after.size.toString()
            if (after.size > before.size) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        val confirmed = raw.mapIndexedNotNull { i,c ->
            if (c.deliveryDate != null && c.deliveryDate != date) return@mapIndexedNotNull null
            val match = after.singleOrNull { it.key==c.key && it.tip==c.tip && !it.cancelled &&
                (c.fullName.isBlank() || c.personKey==it.personKey) }
            match?.let { i to it }
        }.toMap()
        val invalidDay = raw.any { it.deliveryDate != null && it.deliveryDate != date }
        Feedback(if (invalidDay) "Карточки за другой день пропущены" else hint,
            if (after.size>before.size) "✓ Добавлено · ${after.size-before.size}" else "Сохранено · ${after.size}",
            confirmed = confirmed, recent = after.withIndex().toList().takeLast(4).reversed(), checked=confirmed.isNotEmpty())
    }
}

@Composable
internal fun LiveReader(instruction: String, onFrame: (OcrText) -> Unit, onStop: () -> Unit) {
    Scanner("Номер карго", "", instruction, false,false,0L,0,0,onStop,cargo=true) {
        onFrame(it.frame)
        Feedback(instruction,RouteCheck.readCargo(it.frame.text) ?: "Ищу Cargo")
    }
}

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
private fun Scanner(title: String, status: String, hint: String, list: Boolean, history: Boolean,
                    startedAt: Long, progress: Int, expected: Int, onStop: () -> Unit, cargo:Boolean = false, read: (Capture) -> Feedback) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val currentRead by rememberUpdatedState(read)
    var permission by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var problem by remember { mutableStateOf<String?>(null) }
    var paused by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var last by remember { mutableStateOf<Capture?>(null) }
    var notice by remember { mutableStateOf(Feedback(hint,"Наведи камеру на экран")) }
    val tracker = remember { ScannerTracker() }
    // Discard in-flight results captured before a pause or zoom change.
    val previewRevision = remember { AtomicInteger() }
    var overlay by remember { mutableStateOf(BoxFrame()) }
    LaunchedEffect(overlay.expiresAt) {
        val deadline = overlay.expiresAt ?: return@LaunchedEffect
        delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        overlay = tracker.expire(SystemClock.elapsedRealtime())
    }
    var failures by remember { mutableIntStateOf(0) }
    var tap by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(tap) { if (tap != null) { delay(850); tap = null } }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        permission = allowed
        if (!allowed) problem = "Нет доступа к камере. Разреши его в настройках или введи данные вручную."
    }
    LaunchedEffect(Unit) { if (!permission) request.launch(Manifest.permission.CAMERA) }
    val preview = remember(context) { PreviewView(context).also {
        it.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        it.scaleType = PreviewView.ScaleType.FIT_CENTER
        it.keepScreenOn = true
    } }
    if (permission && problem == null) {
        DisposableEffect(owner,preview) {
            val main = ContextCompat.getMainExecutor(context)
            val worker = scannerExecutor
            val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val reader = ScreenReader(client)
            val future = ProcessCameraProvider.getInstance(context)
            val ratio = AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            val resolution = ResolutionSelector.Builder().setAspectRatioStrategy(ratio).setResolutionStrategy(
                ResolutionStrategy(Size(1920,1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
            val view = Preview.Builder().setResolutionSelector(resolution).build()
            val scanner = ImageAnalysis.Builder().setResolutionSelector(resolution)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            var provider: ProcessCameraProvider? = null
            val open = AtomicBoolean(true)
            fun fail() {
                if (open.get() && !paused && ++failures > 8) problem = "Камера не передаёт читаемые кадры. Перезапусти сканирование."
            }
            future.addListener({
                if (open.get()) runCatching {
                    val source = future.get()
                    provider = source
                    view.setSurfaceProvider(preview.surfaceProvider)
                    // ML Kit, pixel conversion and zone analysis run off the UI thread.
                    // Close the proxy only after analysis so CameraX drops stale frames.
                    scanner.setAnalyzer(worker) { proxy ->
                        var bitmap: Bitmap? = null
                        var upright: Bitmap? = null
                        try {
                            val revision = previewRevision.get()
                            if (!open.get() || paused) return@setAnalyzer
                            val sourceBitmap = proxy.toBitmap()
                            bitmap = sourceBitmap
                            val rotation = proxy.imageInfo.rotationDegrees
                            val image = if (rotation == 0) sourceBitmap else Bitmap.createBitmap(
                                sourceBitmap, 0, 0, sourceBitmap.width, sourceBitmap.height,
                                Matrix().apply { setRotate(rotation.toFloat()) }, false)
                            upright = image
                            val result = reader.read(image, list, history, startedAt, !list && !cargo)
                            val shot = Capture(result.text, image.width, image.height, result.glare,
                                result.countBox, result.cards, result.count, result.remainingKm)
                            main.execute {
                                if (open.get() && !paused && revision == previewRevision.get()) try {
                                    val feedback = currentRead(shot)
                                    if (list) {
                                        overlay = tracker.update(shot.cards, feedback.confirmed, feedback.hidden,
                                            shot.width, shot.height, SystemClock.elapsedRealtime())
                                    }
                                    last = shot
                                    // Avoid flashing an empty footer during a brief OCR dropout.
                                    if (!list || shot.cards.isNotEmpty() || overlay.boxes.isEmpty()) notice = feedback
                                    failures = 0
                                } catch (_: Exception) { fail() }
                            }
                        } catch (_: Exception) {
                            main.execute { fail() }
                        } finally {
                            if (upright !== bitmap) upright?.recycle()
                            bitmap?.recycle()
                            proxy.close()
                        }
                    }
                    camera = source.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,view,scanner)
                }.onFailure { problem = "Камера занята или недоступна. Закрой другие приложения с камерой." }
            }, main)
            onDispose {
                open.set(false)
                scanner.clearAnalyzer()
                provider?.unbind(view,scanner)
                camera = null
                worker.execute { client.close() }
            }
        }
    }

    Dialog(onDismissRequest = onStop, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = SecureFlagPolicy.SecureOn, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(ink).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(end = 8.dp),verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onStop) { Icon(Icons.Default.Close,"Закрыть",tint = Color.White) }
                Text(title,Modifier.weight(1f),fontWeight = FontWeight.Bold,fontSize = 18.sp,
                    color = Color.White,maxLines = 1,overflow = TextOverflow.Ellipsis)
                Text(status, color = orange,fontWeight = FontWeight.Bold,fontSize = 17.sp)
                if (camera?.cameraInfo?.hasFlashUnit() == true) IconButton(onClick = {
                    torch = !torch
                    camera?.cameraControl?.enableTorch(torch)
                }) { Icon(if (torch) Icons.Default.FlashlightOn else Icons.Default.FlashlightOff,"Фонарик",
                    tint = if (torch) orange else Color.White) }
            }
            if (list) LinearProgressIndicator(progress = { (progress.toFloat() / expected.coerceAtLeast(1)).coerceIn(0f,1f) },
                color = if (progress == expected) mint else orange,trackColor = panel,modifier = Modifier.fillMaxWidth())
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black)) {
                if (permission && problem == null) AndroidView(factory = { preview },modifier = Modifier.fillMaxSize())
                if (list) last?.let { shot ->
                    ScannerBoxes(overlay.boxes, shot.width, shot.height, Modifier.matchParentSize())
                }
                Canvas(Modifier.matchParentSize().pointerInput(camera) {
                    detectTapGestures { point ->
                        tap = point
                        val sensor = preview.meteringPointFactory.createPoint(point.x,point.y)
                        runCatching { camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(sensor).build()) }
                    }
                }) {
                    last?.let { shot ->
                        val scale = minOf(size.width / shot.width,size.height / shot.height)
                        val dx = (size.width - scale*shot.width)/2
                        val dy = (size.height - scale*shot.height)/2
                        shot.counterBox?.let { b ->
                            drawRoundRect(mint,Offset(dx + b.left*scale-8f,dy + b.top*scale-8f),
                                androidx.compose.ui.geometry.Size((b.right-b.left)*scale+16f,b.height*scale+16f),
                                CornerRadius(8f),style=Stroke(2.dp.toPx()))
                        }
                        for (patch in shot.glare) {
                            val start = Offset(dx + patch.left * scale, dy + patch.top * scale)
                            val area = androidx.compose.ui.geometry.Size((patch.right - patch.left) * scale,
                                (patch.bottom - patch.top) * scale)
                            val amber = Color(0xFFFFC047)
                            drawRoundRect(amber.copy(alpha=.16f), start, area, CornerRadius(16f))
                            drawRoundRect(amber, start, area, CornerRadius(16f),style=Stroke(2.dp.toPx()))
                        }
                    }
                    tap?.let { drawCircle(Color.White,27.dp.toPx(),it,style=Stroke(1.5.dp.toPx())) }
                }
                camera?.cameraInfo?.zoomState?.value?.let { state ->
                    val stops = listOf(state.minZoomRatio, 1f, 1.5f.coerceAtMost(state.maxZoomRatio)).distinct()
                    if (stops.size > 1) TextButton(
                        onClick = {
                            zoom = stops[(stops.indexOf(zoom)+1) % stops.size]
                            camera?.cameraControl?.setZoomRatio(zoom)
                            previewRevision.incrementAndGet()
                            overlay = tracker.clear()
                        },
                        modifier = Modifier.align(if (list) Alignment.TopEnd else Alignment.BottomEnd).padding(6.dp),
                        colors = ButtonDefaults.textButtonColors(containerColor=ink.copy(alpha=.85f), contentColor=Color.White)
                    ) { Text(java.lang.String.format(java.util.Locale.ROOT, "%.1f×", zoom)) }
                }
                if (list && notice.recent.isNotEmpty()) {
                    RecentOrdersPanel(notice.recent, history,
                        Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 6.dp))
                }
                if (paused) Text("Пауза", modifier = Modifier.align(Alignment.Center).background(ink,RoundedCornerShape(12.dp)).padding(16.dp),
                    color = Color.White,fontWeight = FontWeight.Bold)
            }
            Column(Modifier.padding(horizontal=16.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                val shot = last
                val advice = when {
                    problem != null -> problem.orEmpty()
                    paused -> "Поставь нужную карточку в кадр и продолжи."
                    shot == null -> hint
                    shot.glare.isNotEmpty() -> if (torch) "Блик в жёлтой рамке. Выключи фонарик."
                        else "Блик в жёлтой рамке. Чуть поверни рабочий телефон."
                    notice.uncertain || list && progress == expected -> notice.hint
                    shot.frame.lines.isEmpty() || shot.frame.confidence < .55 ->
                        "Коснись текста для фокусировки. Убери блики и держи телефон ровно."
                    shot.cards.isEmpty() && shot.frame.lines.size > 4 && shot.frame.lines.map { it.height }.average() < 15 ->
                        "Текст слишком мелкий. Поднеси экран поближе."
                    shot.frame.lines.any { it.left < 3 || it.right >= shot.width-3 } && shot.cards.isEmpty() ->
                        "Отодвинь телефон, чтобы края экрана вошли в кадр."
                    else -> notice.hint
                }
                Column {
                    val statusColor = when {
                        !list -> orange
                        notice.checked && overlay.boxes.all { it.accepted } -> mint
                        else -> amber
                    }
                    Text(notice.current, color=statusColor,
                        fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                    // Fixed rows keep the preview and overlay coordinates stable
                    // across blurred frames, even when the name disappears.
                    if (list) {
                        Text(notice.facts ?: AnnotatedString(""),color=Color(0xFFA6AFBE),fontSize=13.sp,lineHeight=17.sp,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(notice.address,color=Color(0xFFD4DCE7),fontSize=13.sp,lineHeight=17.sp,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
                if (list && problem == null) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val lines = if (maxWidth.value / LocalDensity.current.fontScale < 320f) 3 else 2
                        Text(advice, color=Color.White, fontSize=14.sp, lineHeight=18.sp,
                            minLines=lines, maxLines=lines, overflow=TextOverflow.Ellipsis)
                    }
                } else Text(advice, color=Color.White, fontSize=14.sp, lineHeight=18.sp, minLines=2)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        paused = !paused
                        previewRevision.incrementAndGet()
                        last = null
                        overlay = tracker.clear()
                    }, enabled=problem == null,
                        colors=ButtonDefaults.buttonColors(containerColor=panel,contentColor=Color.White),
                        shape=RoundedCornerShape(16.dp),modifier=Modifier.weight(1f).heightIn(min=50.dp)) {
                        Text(if (paused) "Продолжить" else "Пауза",maxLines=1)
                    }
                    Button(onClick = onStop, colors=ButtonDefaults.buttonColors(containerColor=orange,contentColor=ink),
                        shape=RoundedCornerShape(16.dp),modifier=Modifier.weight(1.25f).heightIn(min=50.dp)) {
                        Text(if (list) "Проверить" else "Ввести вручную",fontWeight=FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ScannerBoxes(boxes: List<ScanBox>, width: Int, height: Int, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val scale = minOf(size.width / width.coerceAtLeast(1), size.height / height.coerceAtLeast(1))
        val dx = (size.width - scale * width) / 2
        val dy = (size.height - scale * height) / 2
        val pad = 5.dp.toPx()
        val corner = CornerRadius(10.dp.toPx())
        for (box in boxes) {
            val tint = if (box.accepted) mint else amber
            val start = Offset(dx + box.left * scale - pad, dy + box.top * scale - pad)
            val rect = androidx.compose.ui.geometry.Size((box.right - box.left) * scale + 2 * pad,
                (box.bottom - box.top) * scale + 2 * pad)
            drawRoundRect(tint.copy(alpha = .07f), start, rect, corner)
            drawRoundRect(ink.copy(alpha = .52f), start, rect, corner, style = Stroke(3.dp.toPx()))
            drawRoundRect(tint, start, rect, corner, style = Stroke(1.8.dp.toPx()))
            val dot = Offset((start.x + rect.width).coerceAtMost(size.width - 12.dp.toPx()),
                start.y + rect.height / 2)
            drawCircle(ink.copy(alpha = .65f), 11.dp.toPx(), dot)
            drawCircle(tint, 10.dp.toPx(), dot)
            if (box.accepted) {
                val elbow = dot + Offset(-1.dp.toPx(), 4.dp.toPx())
                drawLine(ink, dot + Offset(-5.dp.toPx(), 0f), elbow, 2.dp.toPx())
                drawLine(ink, elbow, dot + Offset(5.dp.toPx(), -4.dp.toPx()), 2.dp.toPx())
            } else drawCircle(ink, 4.dp.toPx(), dot, style = Stroke(1.5.dp.toPx()))
        }
    }
}

@Composable
internal fun RecentOrdersPanel(
    recent: List<IndexedValue<Stop>>, history: Boolean, modifier: Modifier = Modifier
) {
    if (recent.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        val compact = maxHeight.value / LocalDensity.current.fontScale < 230f
        var expanded by remember(compact) { mutableStateOf(!compact) }
        val visible = if (expanded) recent.takeLast(4) else recent.takeLast(1)
        val shape = RoundedCornerShape(14.dp)
        Column(Modifier.widthIn(max = 490.dp).fillMaxWidth()
            .clip(shape).background(Color(0xF114191F))
            .border(1.dp, Color(0xFF3D4950), shape)
            .padding(horizontal = 11.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth().clickable(
                onClickLabel = if (expanded) "Свернуть" else "Развернуть"
            ) { expanded = !expanded }.padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.CheckCircle, null, Modifier.size(15.dp), tint = mint)
                Text(if (history) "Последние сверенные заказы" else "Последние считанные заказы",
                    Modifier.weight(1f), fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold,
                    color = mint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(if (expanded) Icons.Default.ExpandMore else Icons.Default.ExpandLess, null,
                    Modifier.size(18.dp), tint = Color(0xFFB4C0CC))
            }
            // On a very short landscape preview the header remains reachable
            // while the list scrolls, initially showing the latest confirmation.
            val scroll = if (compact && expanded)
                Modifier.verticalScroll(rememberScrollState(), reverseScrolling = true) else Modifier
            Column(scroll) {
                for ((i, entry) in visible.withIndex()) {
                    val latest = i == visible.lastIndex
                    val stop = entry.value
                    val (street, number) = remember(stop.address) { scannerStreet(stop.address) }
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("№${entry.index + 1}", fontSize = 12.sp, lineHeight = 16.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, color = if (latest) ink else mint,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(min = 38.dp).background(if (latest) mint else Color(0xFF233F38), RoundedCornerShape(5.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp))
                        Text(stop.fullName.ifBlank { "Без имени" }, Modifier.weight(1f), color = Color.White,
                            fontWeight = if (latest) FontWeight.Bold else FontWeight.Medium, fontSize = 13.sp,
                            lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.weight(1.32f), verticalAlignment = Alignment.CenterVertically) {
                            Text(street, Modifier.weight(1f, fill = false), color = Color(0xFFD4DCE7),
                                fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (number.isNotBlank()) Text(" $number", fontWeight = FontWeight.SemiBold, color = Color.White,
                                fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
