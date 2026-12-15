package com.closecircle.app

import com.closecircle.app.data.alertFromPush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushTest {
    @Test
    fun aPushBecomesTheSameAlertAsThePolledOne() {
        val a = alertFromPush(mapOf("notificationId" to "n1", "title" to "Ana a ajuns la Acasă", "eventAt" to "1800000000000"))!!
        assertEquals("n1", a.id) // the notification tag: poll and push never show the event twice
        assertEquals("Ana a ajuns la Acasă", a.sentence)
        assertEquals(1_800_000_000_000L, a.at)
        assertTrue(a.unread)
    }

    @Test
    fun messagesThatAreNotOursAreIgnored() {
        assertNull(alertFromPush(emptyMap()))
        assertNull(alertFromPush(mapOf("notificationId" to "n1")))
        assertNull(alertFromPush(mapOf("title" to "x", "notificationId" to " ")))
        // A missing or broken time falls back to now instead of dropping the alert.
        assertTrue(alertFromPush(mapOf("notificationId" to "n1", "title" to "x", "eventAt" to "soon"))!!.at > 0)
    }
}
