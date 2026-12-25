package cz.courierledger.trips

// Draft JSON and Room's integer column both preserve this value. Never reinterpret
// a 0 from an older trip, or an explicit "0" entered by the courier, as unknown.
internal const val UNKNOWN_BAGS = -1

internal fun bagLabel(count: Int): String = if (count < 0) "?" else count.toString()

internal fun bagInput(count: Int): String = if (count < 0) "" else count.toString()

internal fun bagsFromInput(text: String): Int = text.trim().toIntOrNull() ?: UNKNOWN_BAGS

internal fun bagTotal(stops: List<Stop>): String {
    var known = 0
    var anyKnown = false
    var incomplete = false
    for (stop in stops) {
        if (stop.cancelled) continue
        if (stop.bags < 0) incomplete = true
        else {
            known += stop.bags
            anyKnown = true
        }
    }
    return when {
        !incomplete -> known.toString()
        !anyKnown -> "?"
        else -> "$known + ?"
    }
}
