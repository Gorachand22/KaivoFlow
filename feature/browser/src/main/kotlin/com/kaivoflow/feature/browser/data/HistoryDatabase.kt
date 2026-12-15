package com.kaivoflow.feature.browser.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** One visit. [host] is kept apart (without "www.") so the dashboard can count sites without parsing URLs. */
@Entity(
    tableName = "history",
    indices = [Index("visitedAt"), Index("url"), Index("host")],
)
data class HistoryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String,
    val visitedAt: Long,
    val host: String,
)

/** Visits per site in a period, for the dashboard. */
data class HostCount(@ColumnInfo(name = "host") val host: String, @ColumnInfo(name = "n") val n: Int)

@Dao
interface HistoryDao {
    /** The newest visits: what the home page, the address bar and the dashboard work from. */
    @Query("SELECT * FROM history ORDER BY visitedAt DESC, id DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<HistoryRow>>

    /** History search by title or address, newest first. An empty [query] lists everything. */
    @Query(
        "SELECT * FROM history WHERE (:query = '' OR url LIKE '%' || :query || '%' OR title LIKE '%' || :query || '%') " +
            "ORDER BY visitedAt DESC, id DESC LIMIT :limit"
    )
    fun search(query: String, limit: Int): Flow<List<HistoryRow>>

    @Query("SELECT * FROM history ORDER BY visitedAt DESC, id DESC LIMIT 1")
    suspend fun latest(): HistoryRow?

    @Query("SELECT * FROM history ORDER BY visitedAt DESC, id DESC")
    suspend fun all(): List<HistoryRow>

    @Query("SELECT COUNT(*) FROM history")
    suspend fun count(): Int

    @Query("SELECT visitedAt FROM history WHERE visitedAt >= :since")
    fun visitTimesSince(since: Long): Flow<List<Long>>

    @Query("SELECT host, COUNT(*) AS n FROM history WHERE visitedAt >= :since AND host != '' GROUP BY host ORDER BY n DESC LIMIT :limit")
    fun topHostsSince(since: Long, limit: Int): Flow<List<HostCount>>

    @Insert
    suspend fun insert(row: HistoryRow): Long

    @Insert
    suspend fun insertAll(rows: List<HistoryRow>)

    @Query("UPDATE history SET title = :title, visitedAt = :visitedAt WHERE id = :id")
    suspend fun touch(id: Long, title: String, visitedAt: Long)

    @Query("UPDATE history SET title = :title WHERE id = :id")
    suspend fun retitle(id: Long, title: String)

    @Query("DELETE FROM history WHERE url = :url")
    suspend fun deleteUrl(url: String)

    @Query("DELETE FROM history")
    suspend fun clear()

    /** Keeps the newest [keep] visits. */
    @Query("DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY visitedAt DESC, id DESC LIMIT :keep)")
    suspend fun trim(keep: Int)

    @Transaction
    suspend fun replaceAll(rows: List<HistoryRow>) { clear(); insertAll(rows) }
}

/** A page kept to read later. [archive] is its offline copy (a web archive file), when one was saved. */
@Entity(tableName = "read_later", indices = [Index("addedAt")])
data class ReadLaterRow(
    @PrimaryKey val url: String,
    val title: String,
    val host: String,
    val addedAt: Long,
    val read: Boolean = false,
    val archive: String? = null,
)

@Dao
interface ReadLaterDao {
    /** Unread first, newest first. */
    @Query("SELECT * FROM read_later ORDER BY read ASC, addedAt DESC")
    fun all(): Flow<List<ReadLaterRow>>

    @Query("SELECT * FROM read_later WHERE url = :url")
    suspend fun get(url: String): ReadLaterRow?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun put(row: ReadLaterRow)

    @Query("UPDATE read_later SET read = :read WHERE url = :url")
    suspend fun setRead(url: String, read: Boolean)

    @Query("UPDATE read_later SET archive = :archive WHERE url = :url")
    suspend fun setArchive(url: String, archive: String?)

    @Query("DELETE FROM read_later WHERE url = :url")
    suspend fun delete(url: String)
}

@Database(entities = [HistoryRow::class, ReadLaterRow::class], version = 2, exportSchema = false)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun history(): HistoryDao
    abstract fun readLater(): ReadLaterDao

    companion object {
        /** Version 2 added the reading list; the history is kept as it is. */
        private val V1_TO_V2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `read_later` (`url` TEXT NOT NULL, `title` TEXT NOT NULL, `host` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, `read` INTEGER NOT NULL, `archive` TEXT, PRIMARY KEY(`url`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_read_later_addedAt` ON `read_later` (`addedAt`)")
            }
        }

        fun open(context: Context): HistoryDatabase =
            Room.databaseBuilder(context, HistoryDatabase::class.java, "browser_history.db")
                .addMigrations(V1_TO_V2)
                .build()
    }
}
