package cz.courierledger.trips

/** Camera identity within a capture, never a global customer/delivery ID.
 * Missing bags or an unreadable tip are not evidence of a zero. Names are
 * deliberately absent: accents, spelling and even the recipient may change.
 */
internal data class ScanIdentity(val address: String, val bags: Int, val tip: Long)

internal fun Card.scanIdentity(): ScanIdentity? =
    identity(key, bags, tip ?: suggestedTip)

internal fun Stop.scanIdentity(): ScanIdentity? =
    identity(key, bags, tip ?: suggestedTip)

private fun identity(address: String, bags: Int, tip: Long?): ScanIdentity? =
    if (address.isNotBlank() && address.any(Char::isDigit) && bags >= 0 && tip != null && tip >= 0)
        ScanIdentity(address, bags, tip) else null

internal fun sameScan(a: Card, b: Card): Boolean =
    a.scanIdentity()?.let { it == b.scanIdentity() } == true

internal fun sameScan(a: Stop, b: Stop): Boolean =
    a.scanIdentity()?.let { it == b.scanIdentity() } == true
