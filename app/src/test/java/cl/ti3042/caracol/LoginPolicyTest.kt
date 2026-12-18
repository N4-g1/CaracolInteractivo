package cl.ti3042.caracol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoginPolicyTest {
    @Test fun threeFailuresWarnThenRequireAdminReactivation() {
        val first = LoginFailures().afterFailure()
        assertEquals(LoginResult.INVALID, first.failureResult())
        assertNull(first.blocked())
        val second = first.afterFailure()
        assertEquals(LoginResult.LAST_ATTEMPT, second.failureResult())
        assertNull(second.blocked())
        val third = second.afterFailure()
        assertEquals(LoginResult.RECOVERY_REQUIRED, third.failureResult())
        assertEquals(LoginResult.RECOVERY_REQUIRED, third.blocked())
        assertEquals(third, third.afterFailure())
    }

    @Test fun olderAccountsWithThreeOrMoreFailuresStayBlocked() {
        assertEquals(LoginResult.RECOVERY_REQUIRED, LoginFailures(3).blocked())
        assertEquals(LoginResult.RECOVERY_REQUIRED, LoginFailures(5).blocked())
        assertNull(LoginFailures().blocked())
    }
}
