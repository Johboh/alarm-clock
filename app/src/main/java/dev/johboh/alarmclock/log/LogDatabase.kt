package dev.johboh.alarmclock.log

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import java.io.File

enum class LogLevel { INFO, WARN, ERROR }

enum class LogCategory {
    /** What the alarms were set to, and when they rang. */
    ALARM,

    /** Everything said to and by Home Assistant. */
    HASS,

    /** Restarts, updates, permissions, and Android stopping the app. */
    APP,
}

@Entity(tableName = "log_event", indices = [Index("time")])
data class LogEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val level: LogLevel,
    val category: LogCategory,
    val message: String,
)

@Dao
interface LogDao {
    @Insert
    suspend fun insert(event: LogEvent)

    @Query("SELECT * FROM log_event WHERE category IN (:categories) AND level IN (:levels) ORDER BY time DESC, id DESC LIMIT :limit")
    fun observe(categories: List<LogCategory>, levels: List<LogLevel>, limit: Int): Flow<List<LogEvent>>

    @Query("DELETE FROM log_event WHERE time < :before")
    suspend fun deleteOlderThan(before: Long)
}

/** Apart from the alarms: nothing that happens to the log can touch them. */
@Database(entities = [LogEvent::class], version = 1)
abstract class LogDatabase : RoomDatabase() {
    abstract fun logDao(): LogDao

    companion object {
        /**
         * [context] is the device-protected one: alarms ring before the phone is unlocked. In the folder that
         * Android leaves out of the backup, as this is about this phone.
         */
        fun build(context: Context): LogDatabase =
            Room.databaseBuilder(context, LogDatabase::class.java, File(context.noBackupFilesDir, "log.db").path)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
