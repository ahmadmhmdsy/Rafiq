package app.rafiq.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TaskEntity::class,
        ApprovalEntity::class,
        ChatMessageEntity::class,
        EventEntity::class,
        AssistantMessageEntity::class,
        ScheduledTaskEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
@TypeConverters(RafiqRoomConverters::class)
abstract class RafiqDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
    abstract fun approvalDao(): ApprovalDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun eventDao(): EventDao
    abstract fun assistantMessageDao(): AssistantMessageDao
    abstract fun scheduledTaskDao(): ScheduledTaskDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN parentTaskId TEXT")
                db.execSQL("ALTER TABLE tasks ADD COLUMN agentRole TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tasks_parentTaskId ON tasks(parentTaskId)")
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `assistant_messages` (
                        `id` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `text` TEXT,
                        `toolCallId` TEXT,
                        `toolName` TEXT,
                        `toolArgsJson` TEXT,
                        `toolStatus` TEXT,
                        `toolRisk` TEXT,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_assistant_messages_createdAtEpochMs` " +
                        "ON `assistant_messages` (`createdAtEpochMs`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_assistant_messages_toolCallId` " +
                        "ON `assistant_messages` (`toolCallId`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_tasks` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `prompt` TEXT NOT NULL,
                        `agent` TEXT NOT NULL,
                        `repo` TEXT NOT NULL,
                        `runAtEpochMs` INTEGER NOT NULL,
                        `workManagerId` TEXT,
                        `status` TEXT NOT NULL,
                        `createdTaskId` TEXT,
                        `errorMessage` TEXT,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_status_runAtEpochMs` " +
                        "ON `scheduled_tasks` (`status`, `runAtEpochMs`)",
                )
            }
        }

        /**
         * Ties each scheduled task to a server. Tasks saved by older versions don't say which
         * server they were for, so they get the one paired at the moment of the update. If there
         * is none they stay without a server: they won't run, and the user is told when they are due.
         */
        fun migration3To4(pairedServerId: () -> String?): Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN serverId TEXT")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN firstAttemptAtEpochMs INTEGER")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN uncertainSinceEpochMs INTEGER")
                val serverId = pairedServerId() ?: return
                db.execSQL("UPDATE scheduled_tasks SET serverId = ?", arrayOf<Any>(serverId))
            }
        }
    }
}
