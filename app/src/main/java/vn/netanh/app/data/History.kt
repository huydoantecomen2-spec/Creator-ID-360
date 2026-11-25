package vn.netanh.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** Một lần xuất ảnh (đặc tả mục 12). Chỉ lưu trên máy. */
@Entity(tableName = "history")
data class HistoryEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val sourceName: String,
    val outputUri: String,
    val mode: String,
    val preset: String,
    val width: Int,
    val height: Int,
    val millis: Long,
    val thumbPath: String,
    val settingsJson: String,
)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY createdAt DESC")
    fun all(): Flow<List<HistoryEntry>>

    @Insert
    suspend fun add(e: HistoryEntry): Long

    @Delete
    suspend fun delete(e: HistoryEntry)

    @Query("DELETE FROM history")
    suspend fun clear()
}

@Database(entities = [HistoryEntry::class], version = 1, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun history(): HistoryDao

    companion object {
        @Volatile private var inst: AppDb? = null
        fun get(ctx: Context): AppDb = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, AppDb::class.java, "net_anh.db").build().also { inst = it }
        }
    }
}
