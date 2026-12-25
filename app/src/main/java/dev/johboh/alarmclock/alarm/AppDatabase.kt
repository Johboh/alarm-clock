package dev.johboh.alarmclock.alarm

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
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

@Database(entities = [Alarm::class], version = 1)
abstract class AppDatabase : RoomDatabase() {
    abstract fun alarmDao(): AlarmDao

    companion object {
        /** [context] is the device-protected one: alarms ring after a restart, before the phone is unlocked. */
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "alarms.db").build()
    }
}
