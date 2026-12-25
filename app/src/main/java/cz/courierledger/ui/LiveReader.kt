package cz.courierledger.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import cz.courierledger.ocr.OcrLine
import cz.courierledger.ocr.OcrText

/** Live frames stay on the device. Only the reviewed fields enter the database. */
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
internal fun LiveReader(instruction: String, onFrame: (OcrText) -> Unit, onStop: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val currentFrame by rememberUpdatedState(onFrame)
    var permission by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var problem by remember { mutableStateOf<String?>(null) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        permission = allowed
        if (!allowed) problem = "Камера недоступна. Можно ввести данные вручную."
    }
    LaunchedEffect(Unit) { if (!permission) request.launch(Manifest.permission.CAMERA) }
    if (permission && problem == null) {
        val preview = remember(context) { PreviewView(context).also {
            it.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            it.scaleType = PreviewView.ScaleType.FIT_CENTER
        } }
        DisposableEffect(owner, preview) {
            val main = ContextCompat.getMainExecutor(context)
            val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val future = ProcessCameraProvider.getInstance(context)
            val view = Preview.Builder().build()
            val scanner = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            var provider: ProcessCameraProvider? = null
            var open = true
            var last = 0L
            future.addListener({
                if (open) runCatching {
                    val camera = future.get()
                    provider = camera
                    view.setSurfaceProvider(preview.surfaceProvider)
                    scanner.setAnalyzer(main) { proxy ->
                        val now = SystemClock.elapsedRealtime()
                        val image = proxy.image
                        if (!open || image == null || now - last < 240) {
                            proxy.close()
                        } else {
                            last = now
                            try {
                                client.process(InputImage.fromMediaImage(image, proxy.imageInfo.rotationDegrees))
                                    .addOnCompleteListener(main) { task ->
                                        try {
                                            if (open && task.isSuccessful) {
                                                val text = task.result
                                                val rows = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                                                    val box = line.boundingBox ?: return@mapNotNull null
                                                    OcrLine(line.text, box.left, box.top, box.right, box.bottom, line.confidence)
                                                }
                                                currentFrame(OcrText(text.text, .8, rows))
                                            } else if (open) problem = "Не удалось прочитать кадр. Перезапусти сканер."
                                        } catch (_: Exception) {
                                            if (open) problem = "Не удалось разобрать карточку. Проверь её вручную."
                                        } finally { proxy.close() }
                                    }
                            } catch (_: Exception) {
                                proxy.close()
                                problem = "Не удалось получить изображение."
                            }
                        }
                    }
                    camera.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, view, scanner)
                }.onFailure { problem = "Камера недоступна. Проверь разрешение или введи данные вручную." }
            }, main)
            onDispose {
                open = false
                scanner.clearAnalyzer()
                provider?.unbind(view, scanner)
                client.close()
            }
        }
        val shape = RoundedCornerShape(18.dp)
        Box(Modifier.fillMaxWidth().height(315.dp).clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.primary, shape)) {
            AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
            HorizontalDivider(Modifier.align(Alignment.Center), 1.dp, MaterialTheme.colorScheme.primary)
        }
    }
    Text(problem ?: instruction, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("Завершить сканирование") }
}
