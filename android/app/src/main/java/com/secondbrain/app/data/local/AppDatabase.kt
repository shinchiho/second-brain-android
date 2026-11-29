package com.secondbrain.app.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(tableName = "pending_shares")
data class PendingShareEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rawText: String,
    val sourceUrl: String?,
    val sharedTitle: String?,
    val imageUri: String?,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val uploaded: Boolean = false
)

@Dao
interface PendingShareDao {
    @Insert
    suspend fun insert(item: PendingShareEntity): Long

    @Query("SELECT * FROM pending_shares WHERE uploaded = 0 ORDER BY createdAtMillis ASC")
    suspend fun getPending(): List<PendingShareEntity>

    @Query("UPDATE pending_shares SET uploaded = 1 WHERE id IN (:ids)")
    suspend fun markUploaded(ids: List<Long>)
}

@Database(entities = [PendingShareEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun pendingShareDao(): PendingShareDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "second_brain.db"
                ).build().also { INSTANCE = it }
            }
    }
}
