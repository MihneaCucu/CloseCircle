package com.closecircle.app.data

import com.closecircle.app.data.api.ApiException
import com.closecircle.app.data.api.CloseCircleApi
import com.closecircle.app.data.api.LocationDto

/** One round of background work while the user shares: send the position, then announce new zone alerts. */
class SharingTick(private val api: CloseCircleApi, private val repo: AppRepository, private val notifier: AlertNotifier) {
    private var sentAt: String? = null
    private var seen: Set<String>? = null

    /** False when there is nothing left to do: sharing is off everywhere or the session expired. */
    suspend fun run(fix: LocationDto?): Boolean = try {
        val shared = api.mySharing()
        if (shared.isNotEmpty()) {
            if (fix != null && fix.recordedAt != sentAt) upload(shared.map { it.groupId }, fix)
            announce()
        }
        shared.isNotEmpty()
    } catch (e: ApiException) {
        !e.unauthorized // no signal or a server error: try again next round
    }

    private suspend fun upload(groupIds: List<String>, fix: LocationDto) {
        var allSent = true
        groupIds.forEach {
            try {
                api.uploadLocation(it, fix)
            } catch (e: ApiException) {
                if (e.unauthorized) throw e
                allSent = false // one group refusing must not stop the others
            }
        }
        if (allSent) sentAt = fix.recordedAt
    }

    /** The first answer only records what already exists, so old alerts are not replayed. */
    private suspend fun announce() {
        val alerts = repo.alerts(api.groups().associate { it.groupId to it.name })
        seen?.let { known ->
            val fresh = alerts.filter { it.unread && it.id !in known }
            if (fresh.isNotEmpty()) notifier.show(fresh)
        }
        seen = seen.orEmpty() + alerts.map { it.id }
    }
}
