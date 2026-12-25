package cz.courierledger.ui

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cz.courierledger.BuildConfig
import cz.courierledger.domain.KurierXFeatureStore
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

internal data class AvailableApk(val version: String, val url: String, val bytes: Long, val sha: String)

internal fun versionIsNewer(remote: String, local: String): Boolean {
    fun parts(text: String): List<Int>? = text.trim().removePrefix("v").split('.').map {
        it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: return null
    }
    val r = parts(remote) ?: return false
    val l = parts(local) ?: return false
    for (i in 0 until maxOf(r.size, l.size)) {
        val a = r.getOrElse(i) { 0 }
        val b = l.getOrElse(i) { 0 }
        if (a != b) return a > b
    }
    return false
}

internal fun downloadPercent(received: Long, total: Long): Int? =
    if (total <= 0L) null else (received.toDouble() * 100 / total).toInt().coerceIn(0, 100)

private fun latestRelease(api: String): AvailableApk {
    require(api.startsWith("https://")) { "Для проверки обновлений нужен HTTPS" }
    val net = (URL(api).openConnection() as HttpURLConnection).apply {
        connectTimeout = 12_000
        readTimeout = 15_000
        useCaches = false
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "KurierX-Android")
    }
    try {
        val code = net.responseCode
        if (code == 403 || code == 429) error("GitHub ограничил запросы. Попробуй позже.")
        check(code in 200..299) { "GitHub вернул HTTP $code" }
        val json = JSONObject(net.inputStream.bufferedReader().use { it.readText() })
        check(!json.optBoolean("draft") && !json.optBoolean("prerelease")) { "Версия ещё тестируется" }
        val version = json.getString("tag_name").removePrefix("v")
        val assets = json.getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val item = assets.getJSONObject(i)
            if (!item.optString("name").endsWith(".apk", true)) continue
            val url = item.getString("browser_download_url")
            require(url.startsWith("https://")) { "Для загрузки APK нужен HTTPS" }
            val hash = item.optString("digest").removePrefix("sha256:").lowercase()
                .takeIf { it.matches(Regex("[a-f0-9]{64}")) }.orEmpty()
            return AvailableApk(version, url, item.getLong("size"), hash)
        }
        error("В опубликованной версии нет APK")
    } finally { net.disconnect() }
}

internal enum class UpdateStep { IDLE, CHECK, OFFER, DOWNLOAD, VERIFY, READY, FAILED }
internal data class UpdateStatus(
    val step: UpdateStep = UpdateStep.IDLE, val message: String = "",
    val release: AvailableApk? = null, val percent: Int? = null
)

// The Activity owns one observer. DownloadManager owns the transfer even after process death.
// Only the download id and public release metadata are persisted.
internal class KurierUpdates(private val app: Application) : AndroidViewModel(app) {
    private val service get() = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val prefs = app.getSharedPreferences("kurierx_apk", Context.MODE_PRIVATE)
    private val feature = KurierXFeatureStore(app)
    private val installer get() = File(app.cacheDir, "kurierx_verified.apk")
    private var polling: Job? = null
    private var foreground = false
    private var lastSuccess: Long? = null
    private var downloadId = prefs.getLong("id", -1)
    var status by mutableStateOf(UpdateStatus())
        private set

    fun start() {
        foreground = true
        if (downloadId >= 0L) {
            val release = AvailableApk(prefs.getString("version", null).orEmpty(), "",
                prefs.getLong("bytes", 0), prefs.getString("sha", null).orEmpty())
            if (versionIsNewer(release.version, BuildConfig.VERSION_NAME)) {
                if (status.step != UpdateStep.READY || !installer.isFile) observe(release)
                return
            }
            forgetDownload()
        }
        if (status.step != UpdateStep.IDLE) return
        // Returning from e.g. Camera permissions must not spam GitHub or immediately undo “Later”.
        if (lastSuccess?.let { SystemClock.elapsedRealtime() - it < 90_000L } != true) checkNow(false)
    }

    fun stop() { foreground = false }

    fun checkNow(manual: Boolean = true) {
        if (downloadId >= 0L || status.step !in setOf(UpdateStep.IDLE, UpdateStep.FAILED)) return
        status = UpdateStatus(UpdateStep.CHECK, "Проверяю обновления…")
        viewModelScope.launch {
            val api = feature.githubReleaseApiUrl
            try {
                val release = try {
                    withContext(Dispatchers.IO) { latestRelease(api) }
                } catch (e: java.io.IOException) {
                    if (manual) throw e
                    delay(3000)
                    withContext(Dispatchers.IO) { latestRelease(api) }
                }
                lastSuccess = SystemClock.elapsedRealtime()
                status = if (versionIsNewer(release.version, BuildConfig.VERSION_NAME)) {
                    UpdateStatus(UpdateStep.OFFER, "Доступна версия ${release.version}", release)
                } else UpdateStatus(message = "Установлена актуальная версия")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                status = UpdateStatus(message = "Не удалось проверить обновление. ${e.message.orEmpty()}")
            }
        }
    }

    fun later() { status = UpdateStatus() }

    fun download() {
        val release = status.release ?: return
        if (status.step != UpdateStep.OFFER) return
        status = UpdateStatus(UpdateStep.DOWNLOAD, "Начинаю загрузку…", release)
        viewModelScope.launch {
            try {
                downloadId = withContext(Dispatchers.IO) {
                    val request = DownloadManager.Request(Uri.parse(release.url))
                        .setTitle("KurierX ${release.version}")
                        .setMimeType("application/vnd.android.package-archive")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                        .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, "kx-${UUID.randomUUID()}.apk")
                    val id = service.enqueue(request)
                    prefs.edit().putString("version", release.version).putLong("bytes", release.bytes)
                        .putString("sha", release.sha).putLong("id", id).commit()
                    id
                }
                observe(release)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = UpdateStatus(UpdateStep.FAILED, "Проверь системный диспетчер загрузок и свободное место") }
        }
    }

    private fun forgetDownload() {
        val old = downloadId
        downloadId = -1
        prefs.edit().clear().apply()
        if (old >= 0) viewModelScope.launch(Dispatchers.IO) { runCatching { service.remove(old) } }
        installer.delete()
    }

    private fun observe(release: AvailableApk) {
        if (polling?.isActive == true) return
        val id = downloadId
        if (status.step != UpdateStep.DOWNLOAD)
            status = UpdateStatus(UpdateStep.DOWNLOAD, "Проверяю загрузку…", release)
        polling = viewModelScope.launch {
            try {
                while (foreground) {
                    val next = withContext(Dispatchers.IO) { progress(id, release) }
                    status = next
                    if (next.step == UpdateStep.VERIFY) {
                        withContext(Dispatchers.IO) { verify(id, release) }
                        status = UpdateStatus(UpdateStep.READY, "KurierX ${release.version} готов к установке", release)
                        break
                    }
                    delay(700)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                forgetDownload()
                status = UpdateStatus(UpdateStep.FAILED, e.message ?: "Не удалось скачать обновление")
            }
        }
    }

    private fun progress(id: Long, release: AvailableApk): UpdateStatus {
        val cursor = service.query(DownloadManager.Query().setFilterById(id)) ?: error("Загрузка не найдена")
        cursor.use { c ->
            check(c.moveToFirst()) { "Загрузка отменена" }
            fun number(column: String) = c.getLong(c.getColumnIndexOrThrow(column))
            val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES).takeIf { it > 0 } ?: release.bytes
            val percent = downloadPercent(number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR), total)
            val label = when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> return UpdateStatus(UpdateStep.VERIFY, "Проверяю APK и подпись…", release)
                DownloadManager.STATUS_FAILED -> {
                    if (number(DownloadManager.COLUMN_REASON).toInt() == DownloadManager.ERROR_INSUFFICIENT_SPACE)
                        error("Недостаточно места для обновления")
                    error("Загрузка прервалась. Проверь интернет.")
                }
                DownloadManager.STATUS_PAUSED -> "Жду подключения"
                DownloadManager.STATUS_PENDING -> "В очереди"
                else -> "KurierX ${release.version}"
            }
            return UpdateStatus(UpdateStep.DOWNLOAD, label + (percent?.let { " · $it%" } ?: ""), release, percent)
        }
    }

    @Suppress("DEPRECATION")
    private fun verify(id: Long, release: AvailableApk) {
        val uri = service.getUriForDownloadedFile(id) ?: error("Скачанный файл недоступен")
        val digest = MessageDigest.getInstance("SHA-256")
        val input = app.contentResolver.openInputStream(uri) ?: error("Не удалось открыть APK")
        input.use { source ->
            installer.outputStream().buffered().use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = source.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                    out.write(buffer, 0, count)
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        check(installer.length() == release.bytes && (release.sha.isEmpty() || release.sha == sha)) {
            "APK загружен не полностью или повреждён"
        }
        // Check the installed signer as well as the optional release digest. The package installer
        // independently verifies the signature before replacing an application.
        val manager = app.packageManager
        val apk = manager.getPackageArchiveInfo(installer.absolutePath, PackageManager.GET_SIGNATURES)
            ?: error("Некорректный APK")
        val current = manager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES)
        val signatures = current.signatures.orEmpty().toSet()
        check(apk.packageName == current.packageName && apk.versionName == release.version &&
            apk.versionCode > current.versionCode && signatures.isNotEmpty() &&
            signatures == apk.signatures.orEmpty().toSet()) { "Версия или подпись APK не совпадает с KurierX" }
    }

    fun installerIntent(): Intent {
        check(status.step == UpdateStep.READY && installer.isFile) { "APK удалён из кэша" }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", installer)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun installError() {
        if (!installer.isFile) {
            forgetDownload()
            status = UpdateStatus(UpdateStep.FAILED, "Файл удалён из кэша")
        } else status = status.copy(message = "Не удалось открыть установщик")
    }
}

@Composable
internal fun WatchUpdates(vm: KurierUpdates = viewModel()) {
    LifecycleStartEffect(vm) {
        vm.start()
        onStopOrDispose { vm.stop() }
    }
}

@Composable
internal fun UpdateOffer(vm: KurierUpdates = viewModel()) {
    val state = vm.status
    if (state.step != UpdateStep.OFFER) return
    val release = state.release ?: return
    AlertDialog(
        onDismissRequest = vm::later,
        title = { Text("Доступна версия KurierX ${release.version}") },
        text = { Text("Загрузить обновление (${release.bytes / 1_000_000} МБ)? Можно продолжать смену. Для установки Android запросит подтверждение.") },
        confirmButton = { Button(onClick = vm::download) { Text("Скачать") } },
        dismissButton = { TextButton(onClick = vm::later) { Text("Позже") } }
    )
}

@Composable
internal fun UpdateStrip(vm: KurierUpdates = viewModel()) {
    val state = vm.status
    if (state.step in setOf(UpdateStep.IDLE, UpdateStep.CHECK, UpdateStep.OFFER)) return
    val context = LocalContext.current
    fun install() {
        runCatching { context.startActivity(vm.installerIntent()) }.onFailure { vm.installError() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
    }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state.message, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (state.step == UpdateStep.READY) TextButton(onClick = {
                    if (context.packageManager.canRequestPackageInstalls()) install()
                    else runCatching {
                        permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                    }.onFailure { vm.installError() }
                }) { Text("Установить") }
                if (state.step == UpdateStep.FAILED) {
                    TextButton(onClick = { vm.checkNow() }) { Text("Повторить") }
                    TextButton(onClick = vm::later) { Text("Скрыть") }
                }
            }
            if (state.step == UpdateStep.DOWNLOAD || state.step == UpdateStep.VERIFY) {
                val value = state.percent
                if (value == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { value / 100f }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun UpdateSettings(vm: KurierUpdates = viewModel()) {
    val state = vm.status
    if (state.step == UpdateStep.IDLE || state.step == UpdateStep.CHECK) {
        Button(onClick = { vm.checkNow() }, enabled = state.step != UpdateStep.CHECK, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.step == UpdateStep.CHECK) "Проверяю…" else "Проверить обновление")
        }
    }
    if (state.message.isNotBlank()) Text(state.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
