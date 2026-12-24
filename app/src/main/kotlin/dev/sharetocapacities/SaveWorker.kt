package dev.sharetocapacities

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.sharetocapacities.core.Outcome
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

class SaveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getString(ID) ?: return Result.failure()
        val outcome = try {
            applicationContext.app.processor.process(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The link stays pending and is tried again.
            Outcome.Retry()
        }
        return when (outcome) {
            is Outcome.Saved -> {
                Notifications.saved(applicationContext, outcome.record)
                Result.success()
            }
            is Outcome.Failed -> {
                Notifications.failed(applicationContext, outcome.record)
                Result.success()
            }
            is Outcome.Retry -> {
                delay(outcome.waitSeconds.coerceIn(0, 120) * 1000)
                Result.retry()
            }
            Outcome.Nothing -> Result.success()
        }
    }

    // Only used before Android 12, where expedited work runs as a foreground service.
    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(Notifications.WORKING_ID, Notifications.working(applicationContext))

    companion object {
        private const val ID = "id"

        private fun name(id: String) = "save-$id"

        fun state(context: Context, id: String): Flow<List<WorkInfo>> =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(name(id))

        /** [replace] restarts work that is waiting out a backoff. */
        fun enqueue(context: Context, id: String, replace: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<SaveWorker>()
                .setInputData(workDataOf(ID to id))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork(name(id), policy, request)
        }
    }
}
