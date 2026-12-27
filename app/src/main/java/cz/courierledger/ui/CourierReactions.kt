package cz.courierledger.ui

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.location.LocationManager
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cz.courierledger.db.ShiftStatus
import cz.courierledger.db.TripDraft
import cz.courierledger.domain.CourierRepository
import cz.courierledger.domain.ReportSnapshot
import cz.courierledger.trips.ShiftClock
import cz.courierledger.trips.timingRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter

// Only the first signed-in profile can claim device-only history from older versions.
@Synchronized
internal fun legacyOwner(context: Context, uid: String?): Boolean {
    if (uid.isNullOrBlank()) return false
    val p = context.getSharedPreferences("kx_local_history_v1", Context.MODE_PRIVATE)
    if (!p.contains("owner")) p.edit().putString("owner", uid).apply()
    return p.getString("owner", null) == uid
}

internal enum class Reaction(val clip: String, val label: String, val aspect: Float, val priority: Int) {
    CAT("cat","Первые 100 заказов",208f/374,7),
    FIFTY("fifty","50 за смену",480f/852,5),
    QUEUE("queue","Час в очереди",9f/16,2),
    HUNDRED("sotka","Чаевые от 100 Kč",848f/810,3),
    TOTEM("totem","Чаевые от 200 Kč",9f/16,6),
    COFFEE("coffee","5 без чаевых подряд",414f/720,1),
    RECORD("record","Личный рекорд дня",9f/16,8)
}

internal fun tipEvent(tip: Long, precedingZeroes: Int): Reaction? = when {
    tip >= 20_000L -> Reaction.TOTEM
    tip >= 10_000L -> Reaction.HUNDRED
    tip == 0L && precedingZeroes == 4 -> Reaction.COFFEE
    else -> null
}
internal fun hitFifty(done: Int, added: Int) = done in 0..49 && added >= 50 - done
internal fun dayRecord(previous: Int, today: Int) = previous > 0 && today > previous
internal data class Highlight(val key: String, val kind: Reaction, val time: Long = System.currentTimeMillis())
internal val LocalReactions = staticCompositionLocalOf<CourierReactions?> { null }

internal class CourierReactions(private val context: Context, val owner: String?) {
    private val pref = profilePrefs(context, owner)
    var enabled by mutableStateOf(pref.getBoolean("humor", true))
        private set
    var crowd by mutableStateOf(pref.getBoolean("crowd", true))
        private set
    var history by mutableStateOf(pref.getString("history", null).orEmpty().lineSequence().mapNotNull { line ->
        runCatching {
            val (key, kind, at) = line.split('|')
            Highlight(key, Reaction.valueOf(kind), at.toLong())
        }.getOrNull()
    }.toList())
        private set
    var pending by mutableStateOf(pref.getString("pending", null))
        private set
    fun chooseHumor(on: Boolean) {
        enabled = on
        pref.edit().putBoolean("humor",on).apply()
        if (!on && pending?.startsWith("memes/")==true) dismiss()
    }
    fun chooseMix(on: Boolean) {
        crowd = on
        pref.edit().putBoolean("crowd",on).apply()
    }
    fun path(r: Reaction) = "memes/" + (if (!crowd && r == Reaction.RECORD) "record-music" else r.clip) + ".mp4"
    fun dismiss() {
        pending = null
        pref.edit().remove("pending").apply()
    }
    fun queue(shift: Long, time: Long) = offer(listOf(Highlight("queue.$shift.$time",Reaction.QUEUE)))
    fun planned(shift: Long, done: Int, added: Int) {
        if (hitFifty(done,added)) offer(listOf(Highlight("fifty.$shift",Reaction.FIFTY)))
    }
    @Synchronized
    private fun offer(events: List<Highlight>, medal: Int? = null) {
        val fresh = events.distinctBy { it.key }.filterNot { pref.contains("seen."+it.key) }
        if (fresh.isEmpty() && medal == null) return
        val editor = pref.edit()
        fresh.forEach { editor.putBoolean("seen."+it.key,true) }
        if (fresh.isNotEmpty()) {
            history = (fresh.sortedByDescending { it.kind.priority } + history).take(100)
            editor.putString("history",history.joinToString("\n") { "${it.key}|${it.kind.name}|${it.time}" })
        }
        // A batch never queues a string of pop-ups. All of it is available in the profile.
        val winner = if (enabled) fresh.maxByOrNull { it.kind.priority } else null
        val clip = winner?.let { path(it.kind) } ?: medal?.let { "medals/$it.mp4" }
        if (clip != null) {
            pending = clip
            editor.putString("pending",clip)
        }
        editor.apply()
    }

    suspend fun refresh(repo: CourierRepository, data: ReportSnapshot) {
        val legacy = legacyOwner(context,owner)
        val mine = data.history.flatMap { it.routes }.filter { summary ->
            val route = summary.route
            route.confirmed && (if (route.accountUid == null) legacy else route.accountUid == owner)
        }
        val byShift = mine.groupBy { it.route.shiftId }
        val total = mine.sumOf { it.factualOrders }
        val closed = data.history.filter {
            it.shift.id in byShift && (it.shift.status == ShiftStatus.COMPLETE || it.shift.status == ShiftStatus.PARTIAL)
        }
        val lastClose = closed.maxOfOrNull { it.shift.endedAt ?: 0L } ?: 0L
        val lastRoute = mine.maxOfOrNull { it.route.id } ?: 0L
        val ready = pref.contains("routeMark")
        val floor = pref.getLong("routeMark",0L)
        val prevClose = pref.getLong("closedMark",0L)
        val previous = pref.getInt("peak",0)
        val newRoutes = mine.filter { it.route.id > floor }.mapTo(hashSetOf()) { it.route.id }
        val fresh = mutableListOf<Highlight>()
        if (ready && newRoutes.isNotEmpty()) {
            if (previous < 100 && total >= 100) fresh.add(Highlight("cat",Reaction.CAT))
            for ((shift, routes) in byShift) {
                val added = routes.filter { it.route.id in newRoutes }.sumOf { it.factualOrders }
                if (hitFifty(routes.sumOf { it.factualOrders } - added,added))
                    fresh.add(Highlight("fifty.$shift",Reaction.FIFTY))
            }
            val valid = mine.mapTo(hashSetOf()) { it.route.id }
            val rewards = withContext(Dispatchers.IO) {
                val orders = repo.dao.rewardOrders().filter { it.routeId in valid }
                val result = mutableListOf<Highlight>()
                var zeros = 0
                for (o in orders) {
                    if (o.routeId in newRoutes) {
                        val kind = tipEvent(o.tipHellers,zeros)
                        if (kind != null) result.add(Highlight("order.${o.id}",kind))
                    }
                    zeros = if (o.tipHellers==0L) zeros+1 else 0
                }
                result
            }
            fresh.addAll(rewards)
        }
        if (ready && lastClose > prevClose) {
            val totals = closed.groupBy { it.shift.date }.mapValues { (_, shifts) ->
                shifts.sumOf { day -> byShift[day.shift.id].orEmpty().sumOf { it.factualOrders } }
            }
            for (day in closed.filter { (it.shift.endedAt ?: 0L)>prevClose }) {
                val date = day.shift.date
                val best = totals.filterKeys { it < date }.values.maxOrNull() ?: 0
                if (dayRecord(best,totals.getValue(date))) fresh.add(Highlight("record.$date",Reaction.RECORD))
            }
        }
        val medal = profileRankIndex(total).takeIf { ready && it > profileRankIndex(previous) }
        offer(fresh,medal)
        pref.edit().putLong("routeMark",maxOf(lastRoute,floor)).putLong("closedMark",maxOf(lastClose,prevClose))
            .putInt("peak",maxOf(previous,total)).apply()
    }
}

@Suppress("MissingPermission")
private fun safeToPlay(context: Context): Boolean {
    val audio = context.getSystemService(AudioManager::class.java) ?: return false
    if (audio.mode != AudioManager.MODE_NORMAL) return false
    if (context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
        val last = runCatching { context.getSystemService(LocationManager::class.java)?.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
        if (last!=null && last.hasSpeed() && SystemClock.elapsedRealtimeNanos()-last.elapsedRealtimeNanos in 0L..30_000_000_000L && last.speed>1.3f) return false
    }
    return true
}

@Composable
internal fun RewardObserver(repo: CourierRepository,vm: MainViewModel,events: CourierReactions,
                            state: MainUiState,trip: TripDraft?,input: TripInput,home: Boolean) {
    val report by vm.reports.collectAsState()
    val context = LocalContext.current.applicationContext
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val rev by timingRevision(context).collectAsState()
    val data = report.data
    LaunchedEffect(events,data) {
        if (data!=null) {
            try {
                events.refresh(repo,data)
                profileProgress(context,repo,events.owner)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("KurierRewards","Progress refresh interrupted",e) }
        }
    }
    val count = input.rows.count { !it.cancelled }
    val planned = input.count.toIntOrNull() ?: 0
    val sid = state.activeShift?.id
    LaunchedEffect(events,sid,state.factualOrders,count,planned,trip?.token) {
        if (sid!=null && count>0 && (trip!=null || count==planned) && state.displayShift?.id==sid)
            events.planned(sid,state.factualOrders,count)
    }
    val stopped = remember(rev,trip) { trip==null || ShiftClock(context).live(trip.shiftId,trip).arrival!=null }
    val file=events.pending
    if (home && stopped && lifecycle==Lifecycle.State.RESUMED && file!=null) {
        var safe by remember(file) { mutableStateOf(false) }
        LaunchedEffect(file) {
            delay(450)
            while (true) { safe=safeToPlay(context); delay(650) }
        }
        if (safe) PlayReaction(file) { events.dismiss() }
    }
}

@Composable
private fun PlayReaction(file: String,close: ()->Unit) {
    val ratio = Reaction.entries.firstOrNull { file.startsWith("memes/"+it.clip+".") }?.aspect
        ?: if (file.startsWith("medals/")) 16f/9 else 9f/16
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel="Пропустить",onClick=close),
            contentAlignment=Alignment.Center) {
            key(file) { ProfileMedia(file,false,true,Modifier.aspectRatio(ratio),onComplete=close) }
            Text("Пропустить  ×", Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(20.dp),
                color=Color.White,style=MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun ReactionHistory() {
    val events = LocalReactions.current ?: return
    var clip by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(12.dp)) {
        Text("История реакций",style=MaterialTheme.typography.titleMedium)
        if (events.history.isEmpty()) Text("Здесь появятся мемы за твои доставки и смены.")
        val format = remember { DateTimeFormatter.ofPattern("dd.MM · HH:mm") }
        val context = LocalContext.current
        var blocked by remember { mutableStateOf(false) }
        for (h in events.history.take(if (expanded) 100 else 4)) {
            TextButton(enabled=events.enabled,onClick={
                blocked = !safeToPlay(context)
                if (!blocked) clip = events.path(h.kind)
            }) { Text("▶  "+h.kind.label+"  ·  "+Instant.ofEpochMilli(h.time).atZone(ZoneId.systemDefault()).format(format)) }
        }
        if (blocked) Text("Посмотри ролик после остановки или звонка.")
        if (events.history.size>4) TextButton(onClick={ expanded=!expanded }) { Text(if(expanded) "Свернуть" else "Показать все") }
    }
    clip?.let { PlayReaction(it) { clip=null } }
}

@Composable
internal fun ReactionSettings() {
    val events = LocalReactions.current ?: return
    val prefs = LocalContext.current.getSharedPreferences("courier_ledger_settings",Context.MODE_PRIVATE)
    var classic by remember { mutableStateOf(prefs.getBoolean("classic_launch",false)) }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("Юмор без цензуры",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        Switch(events.enabled,events::chooseHumor)
    }
    Text("У роликов есть звук и мат. Если отключить юмор, звания и награды останутся.",style=MaterialTheme.typography.bodySmall)
    if (events.enabled) Row(verticalAlignment=Alignment.CenterVertically) {
        Text("Крик толпы в ролике рекорда", Modifier.weight(1f))
        Switch(events.crowd,events::chooseMix)
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("Классическая заставка",Modifier.weight(1f))
        Switch(classic,{classic=it; prefs.edit().putBoolean("classic_launch",it).apply()})
    }
}
