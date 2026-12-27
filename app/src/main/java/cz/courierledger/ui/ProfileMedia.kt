package cz.courierledger.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

// TextureView follows the Compose clip and allows transparent clothing above a video.
// All source clips have the same 16:9 presentation ratio. Only local APK assets are used.
private class ProfilePlayback(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private var current: MediaPlayer? = null
    private var path: String? = null
    private var loop = false
    private var volume = 0f
    private var ready = false
    var callback: (Boolean) -> Unit = {}
    var onPosition: ((Int) -> Unit)? = null

    init { surfaceTextureListener = this }

    fun select(asset: String, repeat: Boolean, sound: Boolean) {
        val audio = if (sound) 1f else 0f
        if (path == asset && loop == repeat) {
            if (volume != audio && ready) current?.setVolume(audio, audio)
            volume = audio
            return
        }
        path = asset
        loop = repeat
        volume = audio
        surfaceTexture?.let { open(it) }
    }

    private fun releasePlayer() {
        ready = false
        val player = current
        current = null
        player?.release()
    }

    private fun open(texture: SurfaceTexture) {
        val asset = path ?: return
        releasePlayer()
        val player = MediaPlayer()
        current = player
        try {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            val surface = Surface(texture)
            try { player.setSurface(surface) } finally { surface.release() }
            context.assets.openFd(asset).use {
                player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            player.setOnPreparedListener {
                if (current === it) {
                    it.isLooping = loop
                    it.setVolume(volume, volume)
                    ready = true
                    it.start()
                }
            }
            player.setOnCompletionListener {
                if (current === it && !loop) callback(true)
            }
            player.setOnErrorListener { failed, _, _ ->
                if (current === failed) {
                    releasePlayer()
                    callback(false)
                }
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            releasePlayer()
            post { if (asset == path) callback(false) }
        }
    }

    fun disposePlayer() {
        callback = {}
        onPosition = null
        path = null
        releasePlayer()
    }
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open(texture)
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (!loop || !ready) return
        val publish = onPosition ?: return
        current?.let { player ->
            try { publish(player.currentPosition) } catch (_: IllegalStateException) { /* Decoder closing. */ }
        }
    }
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        releasePlayer()
        return true
    }
}

@Composable
internal fun ProfileMedia(
    path: String, repeat: Boolean, sound: Boolean, modifier: Modifier = Modifier,
    onPosition: ((Int) -> Unit)? = null, onComplete: () -> Unit = {}
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val done by rememberUpdatedState(onComplete)
    var error by remember(path) { mutableStateOf(false) }
    Box(modifier.background(Color(0xFF090B0D)), contentAlignment = Alignment.Center) {
        if (error) {
            Text("Не удалось открыть видео", color = Color.White)
        } else if (lifecycle == Lifecycle.State.RESUMED) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context -> ProfilePlayback(context) },
                onReset = null,
                onRelease = { it.disposePlayer() },
                update = { view ->
                    view.onPosition = onPosition
                    view.callback = { played ->
                        if (!played) error = true
                        if (!repeat) done()
                    }
                    view.select(path, repeat, sound)
                }
            )
        }
    }
}
