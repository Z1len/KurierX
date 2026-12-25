package cz.courierledger.security

/** Local state may restrict access, but never substitutes for Firebase credentials.
 * A courier's initial anonymous identity is permanent once the key is bound to it. */
internal enum class SessionAccess {
    REGISTER, CHECK_PROFILE, OWNER, OWNER_LOGIN, RECOVERY;

    companion object {
        fun resolve(current: String?, bound: String?, anonymous: Boolean): SessionAccess = when {
            bound == KURIERX_OWNER_UID && current != bound -> OWNER_LOGIN
            !bound.isNullOrBlank() && current != bound -> RECOVERY
            current == KURIERX_OWNER_UID -> OWNER
            current == null -> REGISTER
            anonymous -> CHECK_PROFILE
            else -> RECOVERY
        }

        fun permitsUnlock(current: String?, bound: String?, active: String?): Boolean =
            !active.isNullOrBlank() && active == current && current == bound
    }
}
