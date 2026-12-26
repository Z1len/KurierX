package cz.courierledger.portal

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.annotation.RequiresApi
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/** One user-authorized projection. Neither the grant nor the pixels go to disk. */
class PortalCaptureService : Service() {
    companion object {
        private const val STOP = "cz.courierledger.portal.STOP"
        private const val SESSION = "portal_session"
        private const val CHANNEL = "portal_capture"
        private const val ID = 7463
        private const val INTERVAL_MS = 850L
        private const val TIMEOUT_MS = 180_000L

        fun start(context: Context, id: Long, resultCode: Int, data: Intent) {
            if (id != PortalSession.activeId) return
            if (Build.VERSION.SDK_INT < 34 || resultCode != Activity.RESULT_OK) {
                PortalSession.ended(id, "Не удалось получить разрешение на показ окна.")
                return
            }
            try {
                val request = Intent(context, PortalCaptureService::class.java)
                    .putExtra(SESSION, id).putExtra("grant", data)
                checkNotNull(context.startForegroundService(request))
            } catch (_: RuntimeException) {
                PortalSession.ended(id, "Android не разрешил запуск. Откройте KurierX и повторите.")
            }
        }

        fun stop(context: Context) {
            PortalSession.activeId?.let { PortalSession.ended(it, "Распознавание остановлено.") }
            context.stopService(Intent(context, PortalCaptureService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("portal-ocr")
    private lateinit var worker: Handler
    @Volatile private var closed = false
    private var running = false
    private var sessionId = 0L
    private val timeout = Runnable { finish("Сеанс завершён через 3 минуты.") }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) finish("Экран выключен. Сеанс завершён.")
        }
    }

    // Only the worker touches capture resources, including during rotation and teardown.
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var recognizer: TextRecognizer? = null
    private var pending: Image? = null
    private var pendingAt = 0L
    private var visible = true
    private var busy = false
    private var nextRead = 0L
    private var epoch = 0L
    private val dispatch = Runnable { processLatest() }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        thread.start()
        worker = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent == null || intent.action == STOP || Build.VERSION.SDK_INT < 34 -> {
                finish("Распознавание остановлено.")
            }
            !running && !closed -> begin(intent)
        }
        return START_NOT_STICKY
    }

    @RequiresApi(34)
    private fun begin(intent: Intent) {
        sessionId = intent.getLongExtra(SESSION, 0L)
        if (sessionId != PortalSession.activeId) {
            stopSelf()
            return
        }
        running = true
        try {
            val grant = requireNotNull(intent.getParcelableExtra("grant", Intent::class.java))
            // Android 14+ requires the typed foreground service before getMediaProjection.
            startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
            PortalSession.started(sessionId)
            main.postDelayed(timeout, TIMEOUT_MS)
            worker.post {
                if (closed) return@post
                try {
                    val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val capture = requireNotNull(manager.getMediaProjection(Activity.RESULT_OK, grant))
                    projection = capture
                    capture.registerCallback(callback, worker)
                    recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                    val bounds = wm.maximumWindowMetrics.bounds
                    configure(bounds.width(), bounds.height())
                } catch (_: Exception) {
                    fail("Не удалось открыть выбранное окно. Начните новый сеанс.")
                }
            }
        } catch (_: Exception) {
            finish("Не удалось запустить распознавание. Повторите выбор окна.")
        }
    }

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = fail("Показ окна завершён.")

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (closed || width <= 0 || height <= 0) return
            try {
                configure(width, height)
            } catch (_: Exception) {
                fail("Размер окна изменился. Начните новый сеанс.")
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (closed) return
            visible = isVisible
            if (!visible) discardPending()
        }
    }

    private fun configure(width: Int, height: Int) {
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        if (reader?.width == w && reader?.height == h) return
        val dpi = resources.configuration.densityDpi
        val previous = reader
        discardPending()
        val target = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        reader = target
        try {
            target.setOnImageAvailableListener({ source -> onFrame(source) }, worker)
            val active = display
            if (active == null) {
                display = requireNotNull(requireNotNull(projection).createVirtualDisplay(
                    "KurierX portal", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    target.surface, null, worker
                ))
            } else {
                // A projection token can create exactly one virtual display.
                active.resize(w, h, dpi)
                active.surface = target.surface
            }
        } finally {
            previous?.close()
        }
    }

    private fun onFrame(source: ImageReader) {
        if (closed || reader !== source) return
        try {
            val image = source.acquireLatestImage() ?: return
            if (!visible) {
                image.close()
                return
            }
            // Keep at most one waiting frame, so the final static frame survives a scroll.
            val scheduled = pending != null
            pending?.close()
            pending = image
            pendingAt = System.currentTimeMillis()
            if (!scheduled && !busy) worker.postAtTime(dispatch, nextRead)
        } catch (_: Exception) {
            fail("Не удалось получить кадр окна. Повторите выбор окна.")
        }
    }

    private fun processLatest() {
        if (closed || !visible || busy) return
        val client = recognizer ?: return
        val frame = pending ?: return
        val capturedAt = pendingAt
        pending = null
        val pixels = try {
            frame.use { bitmap(it) }
        } catch (_: Exception) {
            fail("Не удалось прочитать изображение. Начните новый сеанс.")
            return
        }
        busy = true
        nextRead = SystemClock.uptimeMillis() + INTERVAL_MS
        val generation = epoch
        readFrame(client, pixels, generation, capturedAt, null)
    }

    private fun readFrame(client: TextRecognizer, pixels: Bitmap, generation: Long, capturedAt: Long,
                          detail: PortalCalendarFrame?) {
        fun done() {
            busy = false
            if (pending != null) worker.postAtTime(dispatch, nextRead)
        }
        try {
            client.process(InputImage.fromBitmap(pixels, 0))
                .addOnCompleteListener(Executor { it.run() }) { task ->
                    // Keep the frame alive only while OCR and the optional crop need its pixels.
                    if (closed || !worker.post {
                        var followUp: PortalCalendarFrame? = null
                        try {
                            if (!closed && visible && generation == epoch) {
                                if (!task.isSuccessful) error("OCR failed")
                                val text = task.result
                                val fields = if (detail == null) PortalLayout.read(text) else emptyMap()
                                val plan = detail?.read(text) ?: PortalLayout.plan(text)
                                if (detail == null || plan.isNotEmpty()) main.post {
                                    if (!closed) PortalSession.observed(sessionId, fields, capturedAt, plan)
                                }
                                if (detail == null) {
                                    followUp = try { PortalCalendarFrame.prepare(pixels, text) }
                                        catch (_: RuntimeException) { null }
                                }
                            }
                        } catch (_: Exception) {
                            if (detail == null) fail("Не удалось распознать текст. Повторите сеанс.")
                        } finally {
                            pixels.recycle()
                        }
                        val extra = followUp
                        if (extra != null && !closed) readFrame(client, extra.bitmap, generation, capturedAt, extra)
                        else {
                            extra?.bitmap?.recycle()
                            done()
                        }
                    }) pixels.recycle()
                }
        } catch (_: Exception) {
            pixels.recycle()
            if (detail == null) fail("Не удалось запустить распознавание текста.")
            done()
        }
    }

    /** Row stride can exceed the visible width. The final row may omit trailing padding. */
    private fun bitmap(image: Image): Bitmap {
        val plane = image.planes.first()
        val bytes = plane.buffer
        val row = image.width * 4
        require(plane.pixelStride == 4 && plane.rowStride >= row)
        val packed = if (plane.rowStride == row) bytes else {
            val output = ByteBuffer.allocateDirect(row * image.height)
            val start = bytes.position()
            val limit = bytes.limit()
            repeat(image.height) { y ->
                val from = start + y * plane.rowStride
                require(from + row <= limit)
                bytes.limit(from + row)
                bytes.position(from)
                output.put(bytes)
            }
            output.rewind()
            output
        }
        return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).also {
            it.copyPixelsFromBuffer(packed)
        }
    }

    private fun discardPending() {
        epoch++
        worker.removeCallbacks(dispatch)
        pending?.close()
        pending = null
    }

    private fun fail(reason: String) {
        main.post { if (!closed) finish(reason) }
    }

    private fun finish(reason: String) {
        release(reason)
        stopSelf()
    }

    override fun onDestroy() {
        release("Распознавание остановлено.")
        super.onDestroy()
    }

    private fun release(reason: String) {
        if (closed) return
        closed = true
        main.removeCallbacks(timeout)
        if (running) runCatching { unregisterReceiver(screenOff) }
        worker.post {
            discardPending()
            runCatching { projection?.unregisterCallback(callback) }
            runCatching { display?.release() }
            runCatching { reader?.close() }
            runCatching { projection?.stop() }
            runCatching { recognizer?.close() }
            thread.quitSafely()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (running) PortalSession.ended(sessionId, reason)
    }

    @RequiresApi(34)
    private fun notification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Чтение портала", NotificationManager.IMPORTANCE_LOW)
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(
            this, ID, Intent(this, PortalCaptureService::class.java).setAction(STOP), flags
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("KurierX · Распознавание окна")
            .setContentText("Кадры не сохраняются. Сеанс длится до 3 минут.")
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Остановить", stop
            ).build())
            .apply {
                packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    launch.putExtra("open_portal_ocr", true)
                    setContentIntent(PendingIntent.getActivity(this@PortalCaptureService, ID, launch, flags))
                }
            }.build()
    }
}
