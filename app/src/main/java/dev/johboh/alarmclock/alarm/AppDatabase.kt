package dev.johboh.alarmclock.alarm

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface AlarmDao : AlarmStore {
    /** In the user's order, whatever their times: an alarm keeps its place in the list. */
    @Query("SELECT * FROM alarms ORDER BY position, id")
    override fun observeAll(): Flow<List<Alarm>>

    @Query("SELECT * FROM alarms ORDER BY position, id")
    override suspend fun all(): List<Alarm>

    @Query("SELECT * FROM alarms WHERE id = :id")
    override suspend fun get(id: Long): Alarm?

    @Insert
    override suspend fun insert(alarm: Alarm): Long

    @Update
    override suspend fun update(alarm: Alarm)

    @Query("DELETE FROM alarms WHERE id = :id")
    override suspend fun delete(id: Long)
}

private const val KEPT = "`id`, `hour`, `minute`, `days`, `label`, `enabled`, `vibrate`, `publish`, `entityId`, `position`, `nextAt`, " +
    "`snoozedUntil`, `sound_kind`, `sound_file`, `sound_title`, `sound_source`"

private val MIGRATION_1_2 = listOf(
    "CREATE TABLE `new_alarms` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `hour` INTEGER NOT NULL, `minute` INTEGER NOT NULL, " +
        "`days` INTEGER NOT NULL, `label` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `vibrate` INTEGER NOT NULL, `publish` INTEGER NOT NULL, " +
        "`entityId` TEXT NOT NULL, `position` INTEGER NOT NULL, `nextAt` INTEGER, `snoozedUntil` INTEGER, `skippedDays` TEXT NOT NULL, " +
        "`sound_kind` TEXT NOT NULL, `sound_file` TEXT NOT NULL, `sound_title` TEXT NOT NULL, `sound_source` TEXT NOT NULL)",
    // The day on the phone's clock.
    "INSERT INTO `new_alarms` ($KEPT, `skippedDays`) SELECT $KEPT, " +
        "IFNULL(CAST(strftime('%s', `skippedAt` / 1000, 'unixepoch', 'localtime') AS INTEGER) / 86400, '') FROM `alarms`",
    "DROP TABLE `alarms`",
    "ALTER TABLE `new_alarms` RENAME TO `alarms`",
)

private val MIGRATION_2_3 = listOf(
    "CREATE TABLE `new_alarms` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `hour` INTEGER NOT NULL, `minute` INTEGER NOT NULL, " +
        "`days` INTEGER NOT NULL, `label` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `vibrate` INTEGER, `publish` INTEGER NOT NULL, " +
        "`entityId` TEXT NOT NULL, `position` INTEGER NOT NULL, `nextAt` INTEGER, `snoozedUntil` INTEGER, `skippedDays` TEXT NOT NULL, " +
        "`sound_kind` TEXT NOT NULL, `sound_file` TEXT NOT NULL, `sound_title` TEXT NOT NULL, `sound_source` TEXT NOT NULL)",
    "INSERT INTO `new_alarms` ($KEPT, `skippedDays`) SELECT $KEPT, `skippedDays` FROM `alarms`",
    // On was what every alarm started with, and is now the setting for all of them. Off was chosen for that alarm.
    "UPDATE `new_alarms` SET `vibrate` = NULL WHERE `vibrate` = 1",
    "DROP TABLE `alarms`",
    "ALTER TABLE `new_alarms` RENAME TO `alarms`",
)

class Converters {
    @TypeConverter
    fun toDays(text: String): List<Long> = text.split(',').filter { it.isNotEmpty() }.map { it.toLong() }

    @TypeConverter
    fun fromDays(days: List<Long>): String = days.joinToString(",")
}

@Database(entities = [Alarm::class], version = 3)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun alarmDao(): AlarmDao

    companion object {
        /** Version 1 (0.1.0 and 0.1.1) had one skipped time, now there are skipped days. SQLite can't remove a column, so the table is made again. */
        private val FROM_1 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) = MIGRATION_1_2.forEach(db::execSQL)
        }

        /** Version 2 (0.2.0) had vibration on or off for every alarm, without a setting for all. */
        private val FROM_2 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = MIGRATION_2_3.forEach(db::execSQL)
        }

        /** [context] is the device-protected one: alarms ring after a restart, before the phone is unlocked. */
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "alarms.db").addMigrations(FROM_1, FROM_2).build()
    }
}
