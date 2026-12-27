package cz.courierledger.ui

import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import cz.courierledger.R
import kotlinx.coroutines.delay

@Composable
internal fun CourierWordmark() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("KURIER", fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic,
            letterSpacing = (-1).sp, fontSize = 25.sp, color = Color.White)
        Text("X", fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.primary, fontSize = 28.sp)
    }
}

private const val INTRO_TAG = "KurierLaunch"

@Composable
internal fun KurierLaunch(done: () -> Unit) {
    val complete by rememberUpdatedState(done)
    // An unsupported decoder, a lost surface or a tap must never block the license screen.
    val finish: (String) -> Unit = remember {
        var finished = false
        { reason: String ->
            if (!finished) {
                finished = true
                Log.i(INTRO_TAG, reason)
                complete()
            }
        }
    }
    LaunchedEffect(Unit) {
        delay(7_500L)
        finish("timeout")
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xFF050608)),
        contentAlignment = Alignment.Center
    ) {
        // Fit the whole 9:16 frame, including the loading bar, inside the display insets.
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            AndroidView(
                modifier = Modifier.aspectRatio(9f / 16f),
                factory = { context ->
                    VideoView(context).apply {
                        setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
                        isFocusable = false
                        setOnInfoListener { _, what, _ ->
                            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                                Log.i(INTRO_TAG, "first-frame")
                            }
                            false
                        }
                        setOnCompletionListener { finish("completed") }
                        setOnErrorListener { _, _, _ ->
                            finish("unavailable")
                            true
                        }
                        val classic = context.getSharedPreferences("courier_ledger_settings", android.content.Context.MODE_PRIVATE)
                            .getBoolean("classic_launch", false)
                        val movie = if (classic) R.raw.kurierx_launch else R.raw.kx_night
                        setVideoURI(Uri.parse("android.resource://${context.packageName}/$movie"))
                        start()
                    }
                },
                onReset = null,
                onRelease = { player ->
                    player.setOnInfoListener(null)
                    player.setOnCompletionListener(null)
                    player.setOnErrorListener { _, _, _ -> true }
                    player.`suspend`()
                }
            )
        }
        Box(Modifier.matchParentSize().clickable(onClickLabel = "Пропустить заставку") {
            finish("skipped")
        })
    }
}
