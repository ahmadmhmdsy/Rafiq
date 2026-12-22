package app.rafiq.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.rafiq.core.contracts.TaskState
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE state = :state ORDER BY updatedAt DESC")
    fun observeByState(state: TaskState): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<TaskEntity?>

    @Query("SELECT * FROM tasks WHERE parentTaskId = :parentTaskId ORDER BY createdAt ASC, id ASC")
    fun observeChildren(parentTaskId: String): Flow<List<TaskEntity>>

    @Query("SELECT COUNT(*) FROM tasks")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<TaskEntity>)

    @Query("DELETE FROM tasks")
    suspend fun clear()
}

@Dao
interface ApprovalDao {
    @Query("SELECT * FROM approvals WHERE state = 'pending' ORDER BY createdAt ASC, id ASC")
    fun observePending(): Flow<List<ApprovalEntity>>

    @Query("SELECT * FROM approvals WHERE state != 'pending' ORDER BY COALESCE(decidedAt, createdAt) DESC LIMIT 50")
    fun observeHistory(): Flow<List<ApprovalEntity>>

    @Query("SELECT * FROM approvals WHERE taskId = :taskId ORDER BY createdAt ASC")
    fun observeForTask(taskId: String): Flow<List<ApprovalEntity>>

    @Query("SELECT COUNT(*) FROM approvals")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM approvals WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ApprovalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ApprovalEntity)

    @Query("DELETE FROM approvals")
    suspend fun clear()
}

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages ORDER BY createdAt ASC, rowid ASC")
    fun observeAll(): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE pending = 1 ORDER BY createdAt ASC, rowid ASC")
    suspend fun getPendingMessages(): List<ChatMessageEntity>

    @Query("SELECT id FROM chat_messages WHERE pending = 1")
    suspend fun getPendingIds(): List<String>

    @Query("SELECT * FROM chat_messages WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ChatMessageEntity>)

    @Query("DELETE FROM chat_messages WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM chat_messages")
    suspend fun clear()
}

@Dao
interface EventDao {
    @Query("SELECT * FROM events WHERE taskId = :taskId ORDER BY seq ASC")
    fun observeForTask(taskId: String): Flow<List<EventEntity>>

    @Query("SELECT * FROM events ORDER BY seq DESC LIMIT :limit")
    suspend fun getLatest(limit: Int): List<EventEntity>

    @Query("SELECT * FROM events WHERE seq = :seq LIMIT 1")
    suspend fun getBySeq(seq: Long): EventEntity?

    @Query("SELECT COUNT(*) FROM events")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM events")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(events: List<EventEntity>)

    @Query(
        """
        DELETE FROM events WHERE seq NOT IN (
            SELECT seq FROM events ORDER BY seq DESC LIMIT :maxRows
        )
        """,
    )
    suspend fun trimToLatest(maxRows: Int = MAX_EVENT_ROWS)

    @Query("DELETE FROM events")
    suspend fun clear()

    companion object {
        const val MAX_EVENT_ROWS = 2000
    }
}
