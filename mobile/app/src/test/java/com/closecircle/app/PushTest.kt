package com.closecircle.app

import com.closecircle.app.data.AlertItem
import com.closecircle.app.data.AlertKind
import com.closecircle.app.data.alertFromPush
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PushTest {
    private val hint = mapOf("notificationId" to "n1")
    private val alert = AlertItem("n1", AlertKind.LEAVE, "Ana", " a plecat de la ", "Acasă", "", "", 0, unread = true)

    @Test
    fun onlyTheCurrentAccountsUnreadAlertIsShown() = runTest {
        assertEquals(alert, alertFromPush(hint, { "a" }) { listOf(alert) })
        assertNull(alertFromPush(hint, { "b" }) { listOf(alert.copy(id = "n2")) })
        assertNull(alertFromPush(hint, { "a" }) { listOf(alert.copy(unread = false)) })
    }

    @Test
    fun missingSessionOrIdSkipsTheLookup() = runTest {
        assertNull(alertFromPush(hint, { null }) { error("signed out") })
        assertNull(alertFromPush(emptyMap(), { "a" }) { error("missing id") })
        assertNull(alertFromPush(mapOf("notificationId" to " "), { "a" }) { error("blank id") })
    }

    @Test
    fun aSessionChangeWhileFetchingDiscardsTheAlert() = runTest {
        var current: String? = "a"
        assertNull(alertFromPush(hint, { current }) { current = "b"; listOf(alert) })
        assertNull(alertFromPush(hint, { current }) { current = null; listOf(alert) })
    }
}
