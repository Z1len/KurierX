package cz.courierledger.trips

enum class Arrival { AT_START, AWAY, SUGGEST, DISMISSED }

/** Require an actual departure and a fresh, sufficiently precise return fix. */
fun Arrival.observe(distance: Double, accuracy: Double): Arrival {
    if (!distance.isFinite() || !accuracy.isFinite() || accuracy !in 0.0..120.0 || distance < 0) return this
    return when {
        this == Arrival.DISMISSED || this == Arrival.SUGGEST -> this
        this == Arrival.AT_START && distance - accuracy > 800 -> Arrival.AWAY
        this == Arrival.AWAY && distance + accuracy < 300 -> Arrival.SUGGEST
        else -> this
    }
}
