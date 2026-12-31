package com.secondeye.app

import android.content.Context
import androidx.room.*
import org.json.JSONArray

@Entity(tableName = "saved_analyses")
data class SavedAnalysis(
    @PrimaryKey val id: String,
    val summary: String,
    val isMock: Boolean,
    val risk: String,
    val savedAt: Long,
    val guideJson: String = "[]",
    val guideNotice: String = "",
    val guideIndex: Int = 0,
    val guideFinished: Boolean = false,
    val helpful: Boolean? = null
) {
    fun steps(): List<String> {
        if (risk !in listOf("low", "unknown")) return emptyList()
        val a = JSONArray(guideJson)
        return List(a.length()) { a.getString(it) }
    }
}

@Dao
interface HistoryDao {
    @Upsert suspend fun save(row: SavedAnalysis)
    @Query("SELECT * FROM saved_analyses ORDER BY savedAt DESC")
    suspend fun list(): List<SavedAnalysis>
    @Query("SELECT * FROM saved_analyses WHERE id = :id")
    suspend fun find(id: String): SavedAnalysis?
    @Query("DELETE FROM saved_analyses WHERE id = :id")
    suspend fun delete(id: String)
    @Query("DELETE FROM saved_analyses")
    suspend fun deleteAll()
    @Query("UPDATE saved_analyses SET helpful = :helpful WHERE id = :id")
    suspend fun feedback(id: String, helpful: Boolean)
}

@Database(entities = [SavedAnalysis::class], version = 1, exportSchema = false)
abstract class HistoryDb : RoomDatabase() {
    abstract fun history(): HistoryDao
    companion object {
        @Volatile private var instance: HistoryDb? = null
        fun get(context: Context): HistoryDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, HistoryDb::class.java, "second-eye-history.db")
                .build().also { instance = it }
        }
    }
}
