package com.closecircle.app

import com.closecircle.app.data.AppRepository
import com.closecircle.app.data.SharingTick
import com.closecircle.app.data.api.ApiException
import com.closecircle.app.data.api.LocationDto
import com.closecircle.app.data.api.SharedGroupDto
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharingTickTest {
    private val api = FakeApi()
    private val tick = SharingTick(api, AppRepository(api)) { }
    private val fix = LocationDto(44.43, 26.1, 8.0, "2026-12-13T10:00:00Z")

    private fun share(vararg ids: String) {
        api.shared = ids.map { SharedGroupDto(it, "Grup $it") }.toMutableList()
    }

    @Test
    fun nothingIsSentAndTheServiceStopsWhenSharingIsOff() = runTest {
        assertFalse(tick.run(fix))
        assertTrue(api.uploads.isEmpty())
    }

    @Test
    fun eachSharedGroupGetsAFixOnce() = runTest {
        share("g1", "g2")
        assertTrue(tick.run(fix))
        assertTrue(tick.run(fix))
        assertEquals(listOf("g1", "g2"), api.uploads.map { it.first })
    }

    @Test
    fun aRefusingGroupDoesNotStopTheOthersAndTheFixIsRetried() = runTest {
        share("g1", "g2")
        api.refuseUpload = "g1"
        assertTrue(tick.run(fix))
        api.refuseUpload = null
        assertTrue(tick.run(fix))
        assertEquals(listOf("g2", "g1", "g2"), api.uploads.map { it.first })
    }

    @Test
    fun anExpiredSessionStopsButALostSignalDoesNot() = runTest {
        share("g1")
        api.failNext = ApiException(0, "NETWORK")
        assertTrue(tick.run(fix))
        api.failNext = ApiException(401, "INVALID_TOKEN")
        assertFalse(tick.run(fix))
    }
}
