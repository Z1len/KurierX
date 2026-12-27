package cz.courierledger.domain

import cz.courierledger.db.CustomerOrderRow

internal data class ArchiveTiming(
    val route: RouteHistorySummary,
    val stamps: List<Long?>
) {
    // closing a route does not create a fifth interval or overwrite the arrival time
    val parts = stamps.zipWithNext { a, b -> if (a == null || b == null || b < a) null else b - a }
}

internal fun timeline(
    rows: List<RouteHistorySummary>, end: Long?, read: (Long) -> List<Long?>
): List<ArchiveTiming> {
    val ordered = rows.sortedBy { it.route.id }
    val marks = ordered.map { row ->
        val raw = read(row.route.id)
        listOf(raw.getOrNull(0), raw.getOrNull(1), raw.getOrNull(2) ?: row.route.startedAt, raw.getOrNull(3))
    }
    return ordered.mapIndexed { i, row ->
        val finish = if (i == ordered.lastIndex) end else marks[i+1][0]
        ArchiveTiming(row, marks[i] + listOf(finish))
    }
}

internal fun confirmedForProfile(history: List<ShiftHistorySummary>, uid: String?, legacy: Boolean) =
    history.flatMap { shift ->
        shift.routes.filter { row ->
            val route = row.route
            route.confirmed && route.deletedAt == null && shift.shift.deletedAt == null &&
                if (route.accountUid == null) legacy else uid == route.accountUid
        }
    }.distinctBy { it.route.id }

internal fun highestTips(rows: List<CustomerOrderRow>): List<CustomerOrderRow> {
    val high = rows.maxOfOrNull { it.tipHellers }?.takeIf { it > 0L } ?: return emptyList()
    return rows.filter { it.tipHellers == high }.distinctBy { it.orderId }
        .sortedWith(compareBy({ it.routeDate }, { it.orderId }))
}

internal fun archiveQuarter(address: String): String? {
    val parts = address.split(',').map { it.trim() }
    val tail = parts.asReversed().firstOrNull {
        it.isNotBlank() && !it.equals("Česko", true) && !it.equals("Czechia", true) &&
            !it.equals("Česká republika", true) && !it.equals("Czech Republic", true)
    } ?: return null
    val city = tail.replace(Regex("""\b\d{3}\s?\d{2}\b"""), "").trim()
    if (parts.size == 1 && tail == city) return null
    if (city.length !in 2..54 || city.contains('/') || city.none(Char::isLetter)) return null
    return city.substringAfterLast(" - ").trim().takeIf { it.isNotEmpty() }
}

internal fun archiveMedian(values: List<Long>): Long? {
    if (values.isEmpty()) return null
    val ordered = values.sorted()
    val left = ordered[(values.size-1)/2]
    return left + (ordered[values.size/2]-left)/2
}

internal fun mayShowDistrict(orders: Long, couriers: Long) =
    orders >= 30 && couriers >= 5 && couriers <= orders

internal fun archiveInsight(day: List<ArchiveTiming>, past: List<ArchiveTiming>): String {
    val changes = day.flatMapIndexed { i, current ->
        val earlier = past.filter { it.route.route.warehouse == current.route.route.warehouse &&
            it.route.route.routeType == current.route.route.routeType }
        listOf("Ожидание", "Погрузка", "Вне склада", "Мимо фронты").mapIndexedNotNull { j, name ->
            val actual = current.parts[j] ?: return@mapIndexedNotNull null
            val samples = earlier.mapNotNull { it.parts[j] }
            if (samples.size < 5) return@mapIndexedNotNull null
            val usual = archiveMedian(samples) ?: return@mapIndexedNotNull null
            val delta = (actual - usual) / 60_000
            if (kotlin.math.abs(delta) < 5) return@mapIndexedNotNull null
            val relation = if (delta > 0) "дольше" else "меньше"
            kotlin.math.abs(delta) to "Трасса ${i+1} · $name на ${kotlin.math.abs(delta)} мин $relation обычного. Обычно ${usual/60_000} мин по ${samples.size} похожим выездам."
        }
    }
    return changes.maxByOrNull { it.first }?.second ?: when {
        day.any { it.stamps[1] == null } -> "Без времени рампы нельзя разделить очередь и погрузку."
        day.any { it.stamps[3] == null } -> "Нет отметки возвращения на склад. Время сверки в расчёт не входит."
        else -> "Ожидание за день · ${day.sumOf { it.parts.firstOrNull() ?: 0L } / 60_000} мин"
    }
}
