package app.rafiq.data.schedule

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.rafiq.RafiqApplication
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.data.local.ScheduledTaskStatus

class ScheduledTaskWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getString(KEY_SCHEDULE_ID) ?: return Result.failure()
        val app = applicationContext as? RafiqApplication ?: return Result.failure()
        val container = app.container
        val dao = container.database.scheduledTaskDao()

        val scheduled = dao.getById(scheduleId) ?: return Result.success()
        if (scheduled.status != ScheduledTaskStatus.SCHEDULED) {
            return Result.success()
        }

        dao.upsert(scheduled.copy(status = ScheduledTaskStatus.RUNNING))
        return try {
            val created = container.agentApi.startTask(
                NewTaskRequest(
                    title = scheduled.title,
                    prompt = scheduled.prompt,
                    agent = scheduled.agent,
                    repo = scheduled.repo,
                ),
            )
            dao.upsert(
                scheduled.copy(
                    status = ScheduledTaskStatus.COMPLETED,
                    createdTaskId = created.id,
                    errorMessage = null,
                ),
            )
            runCatching { container.syncRepository.refresh() }
            Result.success()
        } catch (e: Exception) {
            container.rafiqLog.warn(TAG, "Scheduled task $scheduleId failed: ${e.message}")
            dao.upsert(
                scheduled.copy(
                    status = ScheduledTaskStatus.FAILED,
                    errorMessage = e.message?.take(200) ?: "Failed to start scheduled task",
                ),
            )
            Result.failure()
        }
    }

    companion object {
        const val KEY_SCHEDULE_ID = "schedule_id"
        private const val TAG = "ScheduledTaskWorker"
    }
}
