package cz.courierledger.ui

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText
import cz.courierledger.trips.FrameReader
import cz.courierledger.trips.LocatedCard
import cz.courierledger.trips.RouteCheck
import cz.courierledger.trips.ScanVotes
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private val scannerExecutor by lazy { Executors.newSingleThreadExecutor() }
private val orange = Color(0xFFFF622C)
private val mint = Color(0xFF58E3B0)
private val ink = Color(0xFF0C0E12)
private val panel = Color(0xFF21252B)

private data class Capture(val frame: OcrText, val width: Int, val height: Int, val overexposed: Boolean,
                           val cards: List<LocatedCard>, val count: Int?)
private data class Feedback(val hint: String, val current: String, val done: Set<Int> = emptySet())

@Composable
internal fun TripScanner(input: TripInput, startedAt: Long, earlier: Set<String>, onStop: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val votes = remember { ScanVotes() }
    val history = input.history
    val counter = !input.inList
    val expected = input.count.toIntOrNull() ?: 0
    val progress = if (history) input.rows.count { it.tip != null || it.cancelled } else input.rows.size
    val hint = when {
        history -> "Веди от новых к старым. Покажи адрес и Dýško вместе."
        counter -> "Покажи левую ячейку Zbýv. zakázek и число под ней."
        else -> "Листай плавно. Оставляй одну карточку с прошлого кадра."
    }
    var finished by remember { mutableStateOf(false) }
    var noChange by remember { mutableIntStateOf(0) }
    val title = when { history -> "История заказов"; counter -> "Сколько заказов?"; else -> "Список клиентов" }
    val status = when {
        counter -> "01 / 02"
        else -> "$progress / $expected"
    }
    Scanner(title, status, hint, !counter, history, startedAt, progress, expected, onStop) { shot ->
        val frame = shot.frame
        if (finished) return@Scanner Feedback("Готово", "")
        if (counter) {
            votes.counter(shot.count)?.let { count ->
                input.count = count.toString()
                input.remainingKm = RouteCheck.remainingKm(frame.text)
                RouteCheck.warehouse(frame.text)?.let { input.warehouse = it }
                finished = true
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onStop()
            }
            Feedback(hint, shot.count?.let { "Zbýv. zakázek  ·  $it" } ?: "Ищу счётчик")
        } else {
            val cards = shot.cards.map { it.card }
            val accepted = votes.cards(cards,history)
            val before = input.rows
            val after = if (history) RouteCheck.reconcile(before,accepted,earlier) else RouteCheck.extend(before,accepted,expected)
            val changed = after.indices.filter { after[it] != before.getOrNull(it) }
            if (changed.isNotEmpty()) {
                input.rows = after
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                noChange = 0
            } else noChange++
            val done = cards.indices.filter { index ->
                val card = cards[index]
                val visible = cards.take(index + 1).count { it.key == card.key }
                after.count { it.key == card.key && (!history || it.tip != null || it.cancelled) } >= visible
            }.toSet()
            val active = cards.indices.firstOrNull { it !in done }
            val focus = active?.let { cards[it] } ?: cards.lastOrNull()
            val complete = after.size == expected && (!history || after.all { it.tip != null || it.cancelled })
            val message = when {
                complete && history -> "Сверка окончена. Проверь суммы и карго."
                complete -> "Готово. Проверь имена, адреса и пакеты."
                cards.isEmpty() -> if (history) "Покажи всю строку Dýško с суммой и адрес выше." else "Покажи имя, адрес с номером дома и строку Tašky."
                active != null && noChange > 12 -> if (history) "Неоднозначное совпадение. Проверь вручную." else "Останови прокрутку. Дождись зелёной рамки."
                active != null -> "Оранжевая рамка — считываю. Дождись зелёной."
                noChange > 15 -> "Уже считано. Прокрути дальше или вернись к пропуску."
                else -> hint
            }
            val current = if (focus == null) {
                if (complete) "✓ Все $expected заказов" else "Ищу заказы"
            } else {
                val slot = after.indexOfFirst { it.key == focus.key && (it.fullName == focus.fullName || focus.fullName.isEmpty()) }
                val label = when {
                    active != null -> "Считываю"
                    slot >= 0 -> "✓ №${slot+1}"
                    else -> "✓"
                }
                "$label  ·  ${focus.fullName.ifBlank { focus.address }}  ·  ${focus.bags.takeIf { it > 0 } ?: "?"} пак."
            }
            Feedback(message,current,done)
        }
    }
}

@Composable
internal fun LiveReader(instruction: String, onFrame: (OcrText) -> Unit, onStop: () -> Unit) {
    Scanner("Номер карго", "", instruction, false,false,0L,0,0,onStop) {
        onFrame(it.frame)
        Feedback(instruction,RouteCheck.readCargo(it.frame.text) ?: "Ищу Cargo")
    }
}

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
private fun Scanner(title: String, status: String, hint: String, list: Boolean, history: Boolean,
                    startedAt: Long, progress: Int, expected: Int, onStop: () -> Unit, read: (Capture) -> Feedback) {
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
                    scanner.setAnalyzer(main) { proxy ->
                        val image = proxy.image
                        if (!open.get() || paused || image == null) { proxy.close(); return@setAnalyzer }
                        val rotation = proxy.imageInfo.rotationDegrees
                        val w = if (rotation % 180 == 0) proxy.width else proxy.height
                        val h = if (rotation % 180 == 0) proxy.height else proxy.width
                        try {
                            val y = proxy.planes.first().buffer
                            val step = (y.limit() / 1200).coerceAtLeast(1)
                            var bright = 0
                            for (i in 0 until y.limit() step step) if ((y.get(i).toInt() and 255) > 243) bright++
                            client.process(InputImage.fromMediaImage(image, rotation)).addOnCompleteListener(worker) { task ->
                                try {
                                    if (!open.get()) return@addOnCompleteListener
                                    val result = task.result
                                    val rows = result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                                        val box = line.boundingBox ?: return@mapNotNull null
                                        OcrLine(line.text, box.left, box.top, box.right, box.bottom, line.confidence.takeIf { it > 0f })
                                    }
                                    val confidence = rows.mapNotNull { it.confidence }.average()
                                    val words = if (list) emptyList() else result.textBlocks.flatMap { it.lines }
                                        .flatMap { it.elements }.mapNotNull { element ->
                                            val b = element.boundingBox ?: return@mapNotNull null
                                            OcrLine(element.text,b.left,b.top,b.right,b.bottom,element.confidence.takeIf { it > 0f })
                                        }
                                    val raw = OcrText(result.text, if (confidence.isNaN()) .7 else confidence, rows, words)
                                    val shot = Capture(raw,w,h,bright > 85,
                                        if (list) FrameReader.locate(raw,history,startedAt) else emptyList(),
                                        if (list) null else RouteCheck.expected(raw))
                                    main.execute {
                                        if (open.get() && !paused) try {
                                            last = shot
                                            notice = currentRead(shot)
                                            failures = 0
                                        } catch (_: Exception) { fail() }
                                    }
                                } catch (_: Exception) { main.execute { fail() } }
                                finally { proxy.close() }
                            }
                        } catch (_: Exception) { proxy.close(); fail() }
                    }
                    camera = source.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,view,scanner)
                }.onFailure { problem = "Камера занята или недоступна. Закрой другие приложения с камерой." }
            }, main)
            onDispose {
                open.set(false)
                scanner.clearAnalyzer()
                provider?.unbind(view,scanner)
                camera = null
                client.close()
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
                        shot.cards.forEachIndexed { index, located ->
                            val box = located.box
                            val ok = index in notice.done
                            val tint = if (ok) mint else orange
                            val pad = 5.dp.toPx()
                            val start = Offset(dx + box.left*scale-pad,dy+box.top*scale-pad)
                            val rect = androidx.compose.ui.geometry.Size((box.right-box.left)*scale+2*pad,(box.bottom-box.top)*scale+2*pad)
                            drawRoundRect(tint.copy(alpha=.09f),start,rect,CornerRadius(10.dp.toPx()))
                            drawRoundRect(tint,start,rect,CornerRadius(10.dp.toPx()),style=Stroke(1.7.dp.toPx()))
                            val dot = Offset((start.x + rect.width).coerceAtMost(size.width - 12.dp.toPx()),start.y + rect.height/2)
                            drawCircle(tint,10.dp.toPx(),dot)
                            if (ok) {
                                drawLine(ink,dot + Offset(-5.dp.toPx(),0f),dot + Offset(-1.dp.toPx(),4.dp.toPx()),2.dp.toPx())
                                drawLine(ink,dot + Offset(-1.dp.toPx(),4.dp.toPx()),dot + Offset(5.dp.toPx(),-4.dp.toPx()),2.dp.toPx())
                            } else drawCircle(ink,4.dp.toPx(),dot,style=Stroke(1.5.dp.toPx()))
                        }
                        if (!list && shot.count != null) {
                            shot.frame.elements.ifEmpty { shot.frame.lines }
                                .filter { it.text.trim() == shot.count.toString() }.forEach { b ->
                                drawRoundRect(mint,Offset(dx + b.left*scale-8f,dy + b.top*scale-8f),
                                    androidx.compose.ui.geometry.Size((b.right-b.left)*scale+16f,b.height*scale+16f),
                                    CornerRadius(8f),style=Stroke(2.dp.toPx()))
                            }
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
                        },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                        colors = ButtonDefaults.textButtonColors(containerColor=ink.copy(alpha=.85f), contentColor=Color.White)
                    ) { Text(java.lang.String.format(java.util.Locale.ROOT, "%.1f×", zoom)) }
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
                    list && progress == expected -> notice.hint
                    shot.overexposed && shot.cards.isEmpty() -> "Возможны блики. Выключи фонарик и слегка наклони экран."
                    shot.frame.lines.isEmpty() || shot.frame.confidence < .55 ->
                        "Коснись текста для фокусировки. Убери блики и держи телефон ровно."
                    shot.cards.isEmpty() && shot.frame.lines.size > 4 && shot.frame.lines.map { it.height }.average() < 15 ->
                        "Текст слишком мелкий. Поднеси экран поближе."
                    shot.frame.lines.any { it.left < 3 || it.right >= shot.width-3 } && shot.cards.isEmpty() ->
                        "Отодвинь телефон, чтобы края экрана вошли в кадр."
                    else -> notice.hint
                }
                Text(notice.current, color=if (notice.done.isNotEmpty()) mint else orange,
                    fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(advice, color=Color.White,fontSize=14.sp,lineHeight=18.sp,minLines=2)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { paused = !paused; last = null }, enabled=problem == null,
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
