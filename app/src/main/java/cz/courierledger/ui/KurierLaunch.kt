package cz.courierledger.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.pow

@Composable
internal fun CourierWordmark() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("KURIER", fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic,
            letterSpacing = (-1).sp, fontSize = 25.sp, color = Color.White)
        Text("X", fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.primary, fontSize = 28.sp)
    }
}

@Composable
internal fun KurierLaunch(done: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val complete by rememberUpdatedState(done)
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(1900, easing = LinearEasing))
        complete()
    }
    val t = progress.value
    Box(Modifier.fillMaxSize().background(Color(0xFF080A0D)).clickable(onClick = done)) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width * .5f, size.height * .44f)
            drawCircle(Brush.radialGradient(listOf(Color(0x42FF5A16), Color.Transparent), center, size.width * .65f),
                radius = size.width * .65f, center = center)
            for (i in 0..18) {
                val y = ((i * .393f + t * (i % 3 + 1) * .43f) % 1f) * size.height
                val x = center.x - (y - center.y) + ((i*73%250)-125) * size.width/230
                val a = Offset(x,y)
                val b = a + Offset(-112f,112f)
                drawLine(Brush.linearGradient(listOf(Color.Transparent, Color(0x66FF682E)),a,b),a,b,1.8f)
            }
            val scale = size.width.coerceAtMost(540.dp.toPx()) * .39f / 98f
            translate(center.x - 49*scale, center.y - 36*scale) {
                fun blade(index: Int, vararg points: Int) {
                    val d = (1f - ((t - .05f * index) * 3.6f).coerceIn(0f,1f)).pow(4) * size.width
                    val path = Path().apply {
                        moveTo(points[0]*scale,points[1]*scale)
                        for (i in 2 until points.size step 2) lineTo(points[i]*scale,points[i+1]*scale)
                        close()
                    }
                    translate(if (index==1) d else -d, if (index==2) d else -d) {
                        drawPath(path,Brush.verticalGradient(listOf(Color(0xFFFF954A),Color(0xFFFF4011)),0f,72*scale))
                    }
                }
                blade(0,12,0,43,0,86,72,55,72)
                blade(1,67,0,98,0,65,30,52,30,47,22)
                blade(2,0,72,33,41,45,41,50,50,31,72)
            }
        }
        if (t > .22f) Box(Modifier.align(Alignment.Center).offset(y=58.dp)) { CourierWordmark() }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 54.dp, vertical = 78.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (t < .45f) "ЗАПУСК" else "ПОДГОТОВКА СМЕНЫ", fontSize = 11.sp,
                    letterSpacing = 1.sp, color = Color(0xFFB4BCCA))
                Text("${(100*t).toInt()}%", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
            }
            Canvas(Modifier.fillMaxWidth().padding(top=10.dp).height(7.dp)) {
                for (i in 0 until 36) {
                    val step = size.width / 36
                    drawLine(if (i < t * 36) Color(0xFFFF5A28) else Color(0xFF343740),
                        Offset(i*step,size.height),Offset((i+.4f)*step,0f),step*.63f)
                }
            }
        }
    }
}
