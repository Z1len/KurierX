package cz.courierledger.security

import org.junit.Assert.*
import org.junit.Test

class SessionAccessTest {
    @Test fun registrationIsSeparateFromReturningToAnExistingAccount() {
        assertEquals(SessionAccess.REGISTER, SessionAccess.resolve(null, null, false))
        assertEquals(SessionAccess.CHECK_PROFILE, SessionAccess.resolve("a", null, true))
        assertEquals(SessionAccess.CHECK_PROFILE, SessionAccess.resolve("a", "a", true))
    }

    @Test fun ownerCanReturnAfterFullSignOutWithoutCreatingACourier() {
        assertEquals(SessionAccess.OWNER, SessionAccess.resolve(KURIERX_OWNER_UID, null, false))
        assertEquals(SessionAccess.OWNER_LOGIN, SessionAccess.resolve(null, KURIERX_OWNER_UID, false))
        assertEquals(SessionAccess.OWNER_LOGIN, SessionAccess.resolve("b", KURIERX_OWNER_UID, true))
        assertEquals(SessionAccess.OWNER, SessionAccess.resolve(KURIERX_OWNER_UID, KURIERX_OWNER_UID, false))
    }

    @Test fun missingOrReplacedCourierIdentityCannotBecomeAnActivation() {
        assertEquals(SessionAccess.RECOVERY, SessionAccess.resolve(null, "a", false))
        assertEquals(SessionAccess.RECOVERY, SessionAccess.resolve("b", "a", true))
        assertEquals(SessionAccess.RECOVERY, SessionAccess.resolve(KURIERX_OWNER_UID, "a", false))
        assertEquals(SessionAccess.RECOVERY, SessionAccess.resolve("unrelated", null, false))
    }

    @Test fun pinOnlyUnlocksTheSameAuthenticatedAndActiveAccount() {
        for (uid in listOf("a", KURIERX_OWNER_UID)) {
            assertTrue(SessionAccess.permitsUnlock(uid, uid, uid))
            assertFalse(SessionAccess.permitsUnlock(null, uid, uid))
            assertFalse(SessionAccess.permitsUnlock("b", uid, uid))
            assertFalse(SessionAccess.permitsUnlock(uid, "b", uid))
            assertFalse(SessionAccess.permitsUnlock(uid, uid, null))
        }
        assertFalse(SessionAccess.permitsUnlock(null, null, null))
    }
}
