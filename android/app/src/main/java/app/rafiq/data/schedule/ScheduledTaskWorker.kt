package app.rafiq.data.schedule

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.rafiq.RafiqApplication

class ScheduledTaskWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getString(KEY_SCHEDULE_ID) ?: return Result.failure()
        val app = applicationContext as? RafiqApplication ?: return Result.failure()
        return when (app.container.scheduledTaskRunner.run(scheduleId)) {
            ScheduledTaskRunner.Outcome.DONE -> Result.success()
            ScheduledTaskRunner.Outcome.RETRY -> Result.retry()
            ScheduledTaskRunner.Outcome.FAILED -> Result.failure()
        }
    }

    companion object {
        const val KEY_SCHEDULE_ID = "schedule_id"
    }
}
