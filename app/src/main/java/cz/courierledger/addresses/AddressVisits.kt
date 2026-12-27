package cz.courierledger.addresses

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import cz.courierledger.CourierLedgerApp
import cz.courierledger.ui.legacyOwner
import cz.courierledger.trips.visitDurationMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Only the local, signed-in courier's confirmed visits. One house per route. */
@Composable
internal fun AddressVisits(address: String, report: Reports?) {
    val context = LocalContext.current.applicationContext
    val uid = currentUid()
    val visits by produceState<Pair<Int, List<Long>>?>(null, address, uid) {
        try {
            value = withContext(Dispatchers.IO) {
                val dao = (context as? CourierLedgerApp)?.database?.courierDao() ?: return@withContext null
                val legacy = legacyOwner(context, uid)
                val eligible = dao.observeAllRoutes().first().filter {
                    it.confirmed && if (it.accountUid == null) legacy else it.accountUid == uid
                }.mapTo(hashSetOf()) { it.id }
                val home = AddressHints.canonical(address)
                if (home.isBlank() || home.none(Char::isDigit)) return@withContext null
                val ids = dao.observeCustomerOrders().first().asSequence().filter {
                    it.routeId in eligible && AddressHints.canonical(it.displayAddress) == home
                }.map { it.routeId }.distinct().toList()
                val lengths = ids.mapNotNull { visitDurationMs(context, it, address) }
                    .filter { it > 0L }.map { ((it + 30_000L)/60_000L).coerceAtLeast(1L) }.sorted()
                (ids.size to lengths).takeIf { currentUid() == uid }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = null }
    }
    visits?.let { (count, samples) ->
        Text("Ваши визиты в этот дом · $count", style = MaterialTheme.typography.titleSmall)
        if (samples.size >= 3) {
            val a = samples[samples.lastIndex / 4]
            val b = samples[(samples.lastIndex * 3 + 3) / 4]
            val typical = if (a == b) "$a мин" else "$a–$b мин"
            Text("Обычно у дома · $typical по ${samples.size} замерам", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (report != null && report.confirmations.isNotEmpty()) {
        val date = report.updatedAt?.let {
            " · " + Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
        }.orEmpty()
        Text("Подтверждения курьеров$date", style = MaterialTheme.typography.labelLarge)
        if (Flag.LIFT in report.others && Flag.NO_LIFT in report.others)
            Text("По лифту сведения расходятся", color = MaterialTheme.colorScheme.tertiary)
        report.confirmations.entries.sortedByDescending { it.value }.forEach { (tag, count) ->
            Text("${tag.label} · $count", style = MaterialTheme.typography.bodySmall)
        }
    }
}
