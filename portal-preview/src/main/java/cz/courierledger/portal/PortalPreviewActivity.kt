package cz.courierledger.portal

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

private val previewColors = darkColorScheme(
    primary = Color(0xFFFFA247),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF542B0A),
    onPrimaryContainer = Color(0xFFFFDDB8),
    secondary = Color(0xFFFFC285),
    onSecondary = Color.Black,
    background = Color.Black,
    onBackground = Color(0xFFF9F6F2),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFF9F6F2),
    surfaceVariant = Color(0xFF2C2926),
    onSurfaceVariant = Color(0xFFE2D6CA)
)

class PortalPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            MaterialTheme(colorScheme = previewColors) {
                Surface(
                    modifier = Modifier.fillMaxSize().systemBarsPadding(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    PortalScreen(owner = "local-preview", onBack = { finish() })
                }
            }
        }
    }
}
