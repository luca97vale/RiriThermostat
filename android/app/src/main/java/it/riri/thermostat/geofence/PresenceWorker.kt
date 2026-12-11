package it.riri.thermostat.geofence

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import it.riri.thermostat.RiriApplication
import it.riri.thermostat.graphql.type.PresenceEvent
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/** Reports one presence event to the server; retried with exponential backoff while offline. */
class PresenceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val event = inputData.getString(KEY_EVENT)
            ?.let { name -> PresenceEvent.entries.firstOrNull { it.rawValue == name } }
            ?: return Result.failure()
        val container = (applicationContext as RiriApplication).container
        val config = container.settingsStore.config.first()
        if (!config.isConfigured || config.memberName.isBlank()) return Result.failure()

        val outcome = workOutcome(container.repository.reportPresence(config.memberName, event), runAttemptCount)
        return when (outcome) {
            WorkOutcome.SUCCESS -> Result.success()
            WorkOutcome.RETRY -> Result.retry()
            WorkOutcome.FAILURE -> Result.failure()
        }
    }

    companion object {
        const val KEY_EVENT = "event"

        private fun uniqueName(event: PresenceEvent) = "presence_${event.rawValue}"

        /** One unique work per event type; a newer ENTER/EXIT supersedes a pending opposite one. */
        fun enqueue(context: Context, event: PresenceEvent) {
            val wm = WorkManager.getInstance(context)
            when (event) {
                PresenceEvent.ENTER -> wm.cancelUniqueWork(uniqueName(PresenceEvent.EXIT))
                PresenceEvent.EXIT -> wm.cancelUniqueWork(uniqueName(PresenceEvent.ENTER))
                else -> Unit
            }
            val request = OneTimeWorkRequestBuilder<PresenceWorker>()
                .setInputData(workDataOf(KEY_EVENT to event.rawValue))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            wm.enqueueUniqueWork(uniqueName(event), ExistingWorkPolicy.REPLACE, request)
        }
    }
}
