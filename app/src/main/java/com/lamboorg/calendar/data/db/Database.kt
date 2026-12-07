package com.lamboorg.calendar.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CalendarDao {
    @Query("SELECT * FROM calendars ORDER BY sortOrder, name")
    fun observeAll(): Flow<List<CalendarEntity>>

    @Query("SELECT * FROM calendars ORDER BY sortOrder, name")
    suspend fun all(): List<CalendarEntity>

    @Query("SELECT * FROM calendars WHERE id = :id")
    suspend fun get(id: String): CalendarEntity?

    @Upsert
    suspend fun upsert(cal: CalendarEntity)

    @Query("UPDATE calendars SET visible = :visible WHERE id = :id")
    suspend fun setVisible(id: String, visible: Boolean)

    @Query("DELETE FROM calendars WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM calendars WHERE source = :source")
    suspend fun deleteBySource(source: String)
}

@Dao
interface EventDao {
    @Query("SELECT * FROM events WHERE pending != 3")
    fun observeAll(): Flow<List<EventEntity>>

    @Query("SELECT * FROM events WHERE pending != 3")
    suspend fun allVisible(): List<EventEntity>

    @Query("SELECT * FROM events WHERE calendarId = :calendarId")
    suspend fun byCalendar(calendarId: String): List<EventEntity>

    @Query("SELECT * FROM events WHERE pending != 0")
    suspend fun pendingOps(): List<EventEntity>

    @Query("SELECT * FROM events WHERE id = :id")
    suspend fun get(id: String): EventEntity?

    @Upsert
    suspend fun upsert(e: EventEntity)

    @Upsert
    suspend fun upsertAll(list: List<EventEntity>)

    @Query("DELETE FROM events WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM events WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<String>)

    @Query("DELETE FROM events WHERE calendarId = :calendarId")
    suspend fun deleteByCalendar(calendarId: String)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks WHERE deleted = 0 ORDER BY done, CASE WHEN dueUtc IS NULL THEN 1 ELSE 0 END, dueUtc, createdAt")
    fun observeActive(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks")
    suspend fun allIncludingDeleted(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE deleted = 0")
    suspend fun active(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE uuid = :uuid")
    suspend fun get(uuid: String): TaskEntity?

    @Upsert
    suspend fun upsert(t: TaskEntity)

    @Upsert
    suspend fun upsertAll(list: List<TaskEntity>)

    /** Tombstones older than [before] are safe to forget once every device has synced past them. */
    @Query("DELETE FROM tasks WHERE deleted = 1 AND deletedAt < :before")
    suspend fun purgeTombstones(before: Long)
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects WHERE deleted = 0 ORDER BY archived, sortOrder, name")
    fun observeActive(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects")
    suspend fun allIncludingDeleted(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE uuid = :uuid")
    suspend fun get(uuid: String): ProjectEntity?

    @Upsert
    suspend fun upsert(p: ProjectEntity)

    @Upsert
    suspend fun upsertAll(list: List<ProjectEntity>)

    @Query("DELETE FROM projects WHERE deleted = 1 AND deletedAt < :before")
    suspend fun purgeTombstones(before: Long)
}

@Dao
interface SnoozeDao {
    @Query("SELECT * FROM snoozes ORDER BY at")
    suspend fun all(): List<SnoozeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(s: SnoozeEntity)

    @Delete
    suspend fun remove(s: SnoozeEntity)

    @Query("DELETE FROM snoozes WHERE `key` = :key")
    suspend fun removeKey(key: String)
}

@Dao
interface TimeEntryDao {
    @Query("SELECT * FROM time_entries WHERE deleted = 0 ORDER BY startUtc DESC")
    fun observeActive(): Flow<List<TimeEntryEntity>>

    @Query("SELECT * FROM time_entries")
    suspend fun allIncludingDeleted(): List<TimeEntryEntity>

    @Query("SELECT * FROM time_entries WHERE endUtc IS NULL AND deleted = 0 LIMIT 1")
    suspend fun running(): TimeEntryEntity?

    @Query("SELECT * FROM time_entries WHERE uuid = :uuid")
    suspend fun get(uuid: String): TimeEntryEntity?

    @Upsert
    suspend fun upsert(e: TimeEntryEntity)

    @Upsert
    suspend fun upsertAll(list: List<TimeEntryEntity>)

    @Query("DELETE FROM time_entries WHERE deleted = 1 AND deletedAt < :before")
    suspend fun purgeTombstones(before: Long)
}

@Dao
interface EventMetaDao {
    @Query("SELECT * FROM event_meta")
    fun observeAll(): Flow<List<EventMetaEntity>>

    @Query("SELECT * FROM event_meta")
    suspend fun all(): List<EventMetaEntity>

    @Query("SELECT * FROM event_meta WHERE `key` = :key")
    suspend fun get(key: String): EventMetaEntity?

    @Upsert
    suspend fun upsert(m: EventMetaEntity)

    @Upsert
    suspend fun upsertAll(list: List<EventMetaEntity>)
}

@Database(
    entities = [
        CalendarEntity::class, EventEntity::class, TaskEntity::class, SnoozeEntity::class, ProjectEntity::class,
        TimeEntryEntity::class, EventMetaEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun calendars(): CalendarDao
    abstract fun events(): EventDao
    abstract fun tasks(): TaskDao
    abstract fun snoozes(): SnoozeDao
    abstract fun projects(): ProjectDao
    abstract fun timeEntries(): TimeEntryDao
    abstract fun eventMeta(): EventMetaDao

    companion object {
        /** 1 -> 2: projects, and tasks can belong to one. */
        private val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tasks` ADD COLUMN `projectId` TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_tasks_projectId` ON `tasks` (`projectId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `projects` (`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, `color` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, `archived` INTEGER NOT NULL, " +
                        "`deleted` INTEGER NOT NULL, `deletedAt` INTEGER, PRIMARY KEY(`uuid`))",
                )
            }
        }

        /** 2 -> 3: urgent tasks, task timer, per-event reminder settings, urgent snoozes. */
        private val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `tasks` ADD COLUMN `urgent` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `snoozes` ADD COLUMN `urgent` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `time_entries` (`uuid` TEXT NOT NULL, `taskUuid` TEXT NOT NULL, `startUtc` INTEGER NOT NULL, " +
                        "`endUtc` INTEGER, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `deletedAt` INTEGER, PRIMARY KEY(`uuid`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_time_entries_taskUuid` ON `time_entries` (`taskUuid`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `event_meta` (`key` TEXT NOT NULL, `reminders` TEXT, `urgent` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))",
                )
            }
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "lamboorg.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
