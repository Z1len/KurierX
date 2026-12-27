package cz.courierledger.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cz.courierledger.addresses.AddressStore
import cz.courierledger.addresses.currentUid
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.KurierXFeatureStore
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val lime = Color(0xFFC8FA32)
private val ink = Color(0xFF101217)
private val panel = Color(0xFF1A1E25)
private val muted = Color(0xFFB4BDC8)
private val rounded = RoundedCornerShape(18.dp)
private val orderedLayers = listOf(2,3,5,10,13,14,16,19,24,30,18,25,26,21,17,7,8,4,23,28,9,27,20,6,12,29,1,11,15,22)
private fun groupedCount(n: Int) = n.toString().reversed().chunked(3).joinToString(" ").reversed()

@Composable
private fun profileBitmap(path: String): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val image by produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
        }
    }
    return image
}

@Composable
internal fun ProfileScreen(
    repo: CourierRepository,
    onBack: () -> Unit,
    history: @Composable () -> Unit = {}
) {
    val context = LocalContext.current.applicationContext
    val uid = LocalReactions.current?.owner ?: currentUid()
    val prefs = remember(uid) { profilePrefs(context, uid) }
    val mileage by KurierXFeatureStore.mileageRevision.collectAsState()
    val changes by repo.dataRevision.collectAsState()
    val marks by remember(uid) { AddressStore.get(context, uid).version }.collectAsState()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var month by remember { mutableStateOf(YearMonth.now()) }
    var section by rememberSaveable(uid) { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var failed by remember(uid) { mutableStateOf(false) }
    var progress by remember(uid) { mutableStateOf<ProfileProgress?>(null) }
    var outfit by remember(uid) {
        mutableStateOf(prefs.getStringSet("outfit", null).orEmpty().mapNotNull { it.toIntOrNull() }
            .filter { it in 1..profileAwards.size }.toSet())
    }
    var sound by remember(uid) { mutableStateOf(prefs.getBoolean("sound", true)) }
    val atlas = profileBitmap("dressing/atelier.webp")
    LaunchedEffect(lifecycle) {
        if (lifecycle == Lifecycle.State.RESUMED) {
            while (isActive) {
                month = YearMonth.now()
                delay(30_000L)
            }
        }
    }
    LaunchedEffect(uid, repo, mileage, changes, marks, month, revision, lifecycle) {
        if (lifecycle != Lifecycle.State.RESUMED) return@LaunchedEffect
        failed = false
        try {
            val result = profileProgress(context, repo, uid)
            progress = result
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }

    val back: () -> Unit = { if (section == 0) onBack() else section = 0 }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = back) { Text("‹ Назад") }
            Text("Мой прогресс", Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = {
                sound = !sound
                prefs.edit().putBoolean("sound", sound).apply()
            }) { Text(if (sound) "Со звуком" else "Без звука", color = if (sound) lime else muted) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("Горилла", "Гардероб", "Звания", "Мемы").forEachIndexed { index, text ->
                FilterChip(section == index, onClick = { section = index }, label = { Text(text) })
            }
        }
        if (failed) {
            TextButton(onClick = { revision++ }) { Text("Не удалось обновить профиль. Попробовать ещё раз") }
        }
        val state = progress
        if (section == 3) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 10.dp)) { history() }
        } else if (state == null) {
            if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
        } else {
            val worn = outfit.intersect(state.unlocks.keys)
            when (section) {
                1 -> Wearables(state, atlas, worn) { selected ->
                    outfit = selected.intersect(state.unlocks.keys)
                    prefs.edit().putStringSet("outfit", outfit.map { it.toString() }.toSet()).apply()
                }
                2 -> RankShelf(state, sound)
                else -> Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(state, month, atlas, worn, lifecycle == Lifecycle.State.RESUMED, sound)
                    RankCard(state) { section = 2 }
                    Row(Modifier.fillMaxWidth().clip(rounded).background(panel).clickable { section = 1 }
                        .padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Гардероб", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                            Text("Открыто ${state.unlocks.size} из 30 · Надето ${worn.size}", color = muted)
                        }
                        Text("Примерить  ›", color = lime, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun Avatar(
    state: ProfileProgress, month: YearMonth, atlas: ImageBitmap?,
    worn: Set<Int>, active: Boolean, sound: Boolean
) {
    val form = state.form
    val pose = profileForms[form - 1]
    var action by remember(form, month, active) { mutableStateOf(false) }
    LaunchedEffect(active, action, form, month) {
        if (!active) return@LaunchedEffect
        if (!action) {
            delay(Random.nextLong(5000, 10001))
            action = true
        }
    }
    val frame = remember(form, action) { mutableIntStateOf(0) }
    val subtitle = if (action) pose.second else pose.first
    val id = form.toString().padStart(2, '0')
    val monthName = month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale("ru"))
    Column(Modifier.fillMaxWidth().clip(rounded).background(panel)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clickable { action = !action }
            .semantics { contentDescription = "Форма $form. $subtitle. Сменить движение" }) {
            ProfileMedia("ape/$id-" + (if (action) "action" else "idle") + ".mp4", !action,
                sound, Modifier.fillMaxSize(), onPosition = if (action || worn.isEmpty()) null else
                    { ms: Int -> frame.intValue = ms }) { action = false }
            if (!action && atlas != null && worn.isNotEmpty()) {
                // Special actions use their complete cinematic framing, including close-ups.
                Canvas(Modifier.matchParentSize()) {
                    val growth = (form - 1) / 21f
                    val samples = idleAnchors[form - 1]
                    val t = (frame.intValue.coerceAtLeast(0) / 200f + 23.5f) % 24f
                    val k = t.toInt()
                    val fraction = t - k
                    val j = (k + 1) % 24
                    val crown = samples[k * 2 + 1] * (1f - fraction) + samples[j * 2 + 1] * fraction
                    val face = samples[k * 2] * (1f - fraction) + samples[j * 2] * fraction
                    val body = 477f + (face - 477f) * .46f
                    val sx = (.55f + .27f * growth) * size.width / 960f
                    val floor = size.height * .867f
                    val sy = (floor - crown * size.height / 540f) / (482 - 70)
                    for (piece in orderedLayers) if (piece in worn) {
                        val sprite = profileSprites[piece]
                        val head = piece == 1 || piece == 11 || piece == 15
                        val xScale = if (head) (.69f + .11f * growth) * size.width / 960f else sx
                        val cx = (if (head) face else body) * size.width / 960f
                        val y = if (head) (crown + (sprite.y - 70) * .93f) * size.height / 540f
                            else floor + (sprite.y - 482) * sy
                        drawPiece(atlas, sprite, cx + (sprite.x - 320) * xScale, y, xScale, sy)
                    }
                }
            }
            Text("$form / 22", Modifier.padding(10.dp).clip(RoundedCornerShape(9.dp))
                .background(Color.Black.copy(alpha = .7f)).padding(horizontal = 9.dp, vertical = 4.dp),
                color = lime, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(subtitle, fontWeight = FontWeight.Bold, fontSize = 19.sp)
            Text("Заказы за $monthName · ${groupedCount(state.monthly)}", color = muted)
            val next = ((state.monthly / 50) + 1) * 50
            Meter(if (form == 22) 1f else state.monthly % 50 / 50f)
            Text(when {
                form == 22 -> "Открыта последняя форма"
                state.monthly < 50 -> "Первая форма откроется на 50 заказах"
                else -> "До следующей формы ещё ${next - state.monthly}"
            }, color = muted, fontSize = 14.sp)
            Text(if (action) "Вернуться к стойке" else "Смотреть движение  ▶",
                Modifier.clickable { action = !action }.padding(vertical = 8.dp), color = lime, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Meter(value: Float) {
    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF363B43))) {
        Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).fillMaxHeight().background(lime))
    }
}

@Composable
private fun RankCard(state: ProfileProgress, open: () -> Unit) {
    val rank = profileRanks.getOrNull(state.rank)
    val next = profileRanks.getOrNull(state.rank + 1)
    val start = rank?.first ?: 0
    Column(Modifier.fillMaxWidth().clip(rounded).background(panel).clickable(onClick = open).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (rank != null) {
                profileBitmap("medals/${state.rank}.webp")?.let {
                    Image(it, null, Modifier.size(66.dp, 52.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(rank?.second ?: "Без звания", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("Всего заказов · ${groupedCount(state.total)}", color = muted)
            }
        }
        Meter(if (next == null) 1f else (state.total - start).toFloat() / (next.first - start))
        Text(if (next == null) "Высшее звание" else "До звания «${next.second}» ещё ${groupedCount(next.first - state.total)}",
            fontSize = 14.sp, color = muted)
    }
}

@Composable
private fun RankShelf(state: ProfileProgress, sound: Boolean) {
    var playing by remember(state.rank) { mutableIntStateOf(-1) }
    var replay by remember { mutableIntStateOf(0) }
    if (playing in 0..state.rank) {
        val selected = playing
        BackHandler { playing = -1 }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(profileRanks[selected].second, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 12.dp))
            key(selected, replay) {
                ProfileMedia("medals/$selected.mp4", false, sound, Modifier.fillMaxWidth()
                    .aspectRatio(16f / 9f).clip(rounded))
            }
            Row {
                TextButton(onClick = { replay++ }) { Text("Повторить") }
                TextButton(onClick = { playing = -1 }) { Text("Все звания") }
            }
        }
    } else {
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("Звания за всё время · ${state.rank + 1} из 7", color = muted) }
            items(profileRanks.size) { i ->
                val (threshold, title) = profileRanks[i]
                val open = i <= state.rank
                Row(Modifier.fillMaxWidth().clip(rounded).background(panel).clickable(enabled = open) { playing = i }
                    .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    profileBitmap("medals/$i.webp")?.let {
                        Image(it, null, Modifier.size(64.dp, 52.dp), alpha = if (open) 1f else .34f)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(title, fontWeight = FontWeight.Bold, color = if (open) Color.White else muted)
                        Text("${groupedCount(threshold)} заказов", color = muted, fontSize = 13.sp)
                    }
                    if (open) Text("▶", color = lime)
                }
            }
        }
    }
}

private fun DrawScope.drawPiece(
    bitmap: ImageBitmap, piece: ProfileSprite, left: Float, top: Float, sx: Float, sy: Float
) {
    drawImage(bitmap, srcOffset = IntOffset(piece.left, piece.top), srcSize = IntSize(piece.width, piece.height),
        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
        dstSize = IntSize((piece.width * sx).roundToInt().coerceAtLeast(1), (piece.height * sy).roundToInt().coerceAtLeast(1)))
}

@Composable
private fun ColumnScope.Wearables(
    state: ProfileProgress, atlas: ImageBitmap?, worn: Set<Int>, equip: (Set<Int>) -> Unit
) {
    var category by rememberSaveable { mutableIntStateOf(0) }
    var preview by remember { mutableIntStateOf(0) }
    val showing = if (preview == 0) worn else changeOutfit(worn, preview)
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(minOf(234.dp, this@BoxWithConstraints.maxHeight * .4f))
                .clip(rounded).background(Brush.radialGradient(listOf(Color(0xFF38412B), ink)))) {
                if (atlas != null) {
                    Canvas(Modifier.matchParentSize().semantics { contentDescription =
                        "Примерка. " + showing.joinToString { profileAwards[it - 1].name } }) {
                        val scale = minOf(size.width / 640f, size.height / 540f)
                        val left = (size.width - 640 * scale) / 2f
                        fun layer(index: Int) {
                            val sprite = profileSprites[index]
                            drawPiece(atlas, sprite, left + sprite.x * scale, sprite.y * scale, scale, scale)
                        }
                        if (30 in showing) layer(31)
                        layer(0)
                        orderedLayers.filter { it in showing }.forEach { layer(it) }
                    }
                }
                Text("${state.unlocks.size} / 30", Modifier.padding(10.dp), fontWeight = FontWeight.Bold, color = lime)
                if (preview != 0 || worn.isNotEmpty()) {
                    TextButton(onClick = { if (preview == 0) equip(emptySet()) else preview = 0 },
                        modifier = Modifier.align(Alignment.TopEnd)) {
                        Text(if (preview == 0) "Снять всё" else "Отмена", color = lime)
                    }
                }
                if (preview != 0) {
                    Text("Примерка · " + profileAwards[preview - 1].name, Modifier.align(Alignment.BottomCenter)
                        .background(Color.Black.copy(alpha = .72f), rounded).padding(horizontal = 10.dp, vertical = 4.dp),
                        fontSize = 13.sp)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (profileCategories + "Надето").forEachIndexed { index, group ->
                    FilterChip(category == index, onClick = { category = index; preview = 0 }, label = { Text(group) })
                }
            }
            val inventory = profileAwards.filter {
                category == 0 || category == it.category || (category == profileCategories.size && it.id in worn)
            }
            key(category) {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)) {
                    if (inventory.isEmpty()) item { Text("Пока ничего не надето", color = muted) }
                    items(inventory, key = { it.id }) { item ->
                        val unlocked = item.id in state.unlocks
                        val active = item.id in worn
                        val value = state.values[item.metric] ?: 0
                        Row(Modifier.fillMaxWidth().clip(rounded).background(panel).padding(11.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (atlas != null) {
                                Canvas(Modifier.size(48.dp)) {
                                    val sprite = profileSprites[item.id]
                                    val scale = minOf(size.width / sprite.width, size.height / sprite.height)
                                    drawPiece(atlas, sprite, (size.width - sprite.width * scale) / 2f,
                                        (size.height - sprite.height * scale) / 2f, scale, scale)
                                }
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 9.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(item.name, fontWeight = FontWeight.Bold, color = if (active) lime else Color.White)
                                Text("«${item.title}»", color = muted, fontSize = 13.sp, lineHeight = 16.sp)
                                Text(item.rule, color = muted, fontSize = 13.sp, lineHeight = 16.sp)
                                if (!unlocked) {
                                    Meter(value.toFloat() / item.target)
                                    Text("$value / ${item.target}", fontSize = 12.sp, color = muted)
                                }
                            }
                            TextButton(onClick = {
                                if (unlocked) {
                                    preview = 0
                                    equip(changeOutfit(worn, item.id))
                                } else preview = if (preview == item.id) 0 else item.id
                            }, contentPadding = PaddingValues(4.dp)) {
                                Text(when {
                                    active -> "Снять"
                                    unlocked -> "Надеть"
                                    preview == item.id -> "Убрать"
                                    else -> "Примерить"
                                }, color = if (unlocked) lime else muted, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
