package app.rafiq.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

object AssistantMessageRole {
    const val USER = "user"
    const val ASSISTANT = "assistant"
    const val TOOL = "tool"
}

object AssistantToolStatus {
    const val RUNNING = "running"
    const val AWAITING_CONFIRMATION = "awaiting_confirmation"
    const val CONFIRMED = "confirmed"

    /** Started but cut off by Stop or by the app closing. A confirmed action may still have happened. */
    const val INTERRUPTED = "interrupted"
    const val CANCELLED = "cancelled"
    const val DONE = "done"
    const val FAILED = "failed"
}

object ScheduledTaskStatus {
    const val SCHEDULED = "scheduled"
    const val RUNNING = "running"
    const val COMPLETED = "completed"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

@Entity(
    tableName = "assistant_messages",
    indices = [
        Index(value = ["createdAtEpochMs"]),
        Index(value = ["toolCallId"]),
    ],
)
data class AssistantMessageEntity(
    @PrimaryKey val id: String,
    val role: String,
    val text: String? = null,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolArgsJson: String? = null,
    val toolStatus: String? = null,
    val toolRisk: String? = null,
    val createdAtEpochMs: Long,
)

@Entity(
    tableName = "scheduled_tasks",
    indices = [
        Index(value = ["status", "runAtEpochMs"]),
    ],
)
data class ScheduledTaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val prompt: String,
    val agent: String,
    val repo: String,
    val runAtEpochMs: Long,
    val workManagerId: String? = null,
    val status: String = ScheduledTaskStatus.SCHEDULED,
    val createdTaskId: String? = null,
    val errorMessage: String? = null,
    val createdAtEpochMs: Long,
    /** The server this task was scheduled for. Null means unknown, and it never runs. */
    val serverId: String? = null,
    /** When the first try to start it was made; tries stop about an hour later. */
    val firstAttemptAtEpochMs: Long? = null,
    /** Set from the first try whose outcome is unknown: the server may already have the task. */
    val uncertainSinceEpochMs: Long? = null,
)

@Dao
interface AssistantMessageDao {
    @Query("SELECT * FROM assistant_messages ORDER BY createdAtEpochMs ASC, rowid ASC")
    fun observeAll(): Flow<List<AssistantMessageEntity>>

    @Query("SELECT * FROM assistant_messages ORDER BY createdAtEpochMs ASC, rowid ASC")
    suspend fun getAll(): List<AssistantMessageEntity>

    @Query("SELECT * FROM assistant_messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AssistantMessageEntity?

    @Query("SELECT * FROM assistant_messages WHERE toolCallId = :toolCallId AND role = 'tool' LIMIT 1")
    suspend fun getToolByCallId(toolCallId: String): AssistantMessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AssistantMessageEntity)

    @Query("DELETE FROM assistant_messages")
    suspend fun clear()
}

@Dao
interface ScheduledTaskDao {
    @Query("SELECT * FROM scheduled_tasks ORDER BY runAtEpochMs ASC, createdAtEpochMs DESC")
    fun observeAll(): Flow<List<ScheduledTaskEntity>>

    @Query("SELECT * FROM scheduled_tasks ORDER BY runAtEpochMs ASC, createdAtEpochMs DESC")
    suspend fun getAll(): List<ScheduledTaskEntity>

    @Query("SELECT * FROM scheduled_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ScheduledTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ScheduledTaskEntity)

    /**
     * Records progress of a run. Returns 0 when the row is gone (server forgotten) or no longer
     * active (cancelled), so a late worker can never bring it back.
     */
    @Query(
        "UPDATE scheduled_tasks SET status = :status, createdTaskId = :createdTaskId, " +
            "errorMessage = :errorMessage, firstAttemptAtEpochMs = :firstAttemptAtEpochMs, " +
            "uncertainSinceEpochMs = :uncertainSinceEpochMs " +
            "WHERE id = :id AND status IN ('scheduled', 'running')",
    )
    suspend fun updateActive(
        id: String,
        status: String,
        createdTaskId: String?,
        errorMessage: String?,
        firstAttemptAtEpochMs: Long?,
        uncertainSinceEpochMs: Long?,
    ): Int

    @Query("DELETE FROM scheduled_tasks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM scheduled_tasks")
    suspend fun clear()
}
