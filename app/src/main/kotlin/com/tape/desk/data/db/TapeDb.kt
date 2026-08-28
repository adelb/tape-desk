package com.tape.desk.data.db

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "watch")
data class WatchEntity(
    @PrimaryKey val symbol: String,
    val name: String,
    val addedAt: Long,
    val sortOrder: Int
)

/** Key/value JSON cache: bar history, daily bars, headlines, backtests, settings. */
@Entity(tableName = "cache")
data class CacheEntity(
    @PrimaryKey val key: String,
    val json: String,
    val updatedAt: Long
)

/** Every signal the engine ever emitted, keyed so a re-run never duplicates one. */
@Entity(tableName = "signals")
data class SignalEntity(
    @PrimaryKey val key: String,
    val symbol: String,
    val date: String,
    val type: String,
    val kind: String,
    val ts: Long,
    val price: Double,
    val text: String,
    val exitReason: String?,
    val notified: Boolean,
    val createdAt: Long
)

/** A trade the user actually took, with real fills. */
@Entity(tableName = "journal")
data class JournalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val date: String,
    val symbol: String,
    val kind: String,
    val entryTs: Long,
    val entry: Double,
    val stop: Double,
    val target: Double,
    val shares: Int,
    val exitTs: Long?,
    val exit: Double?,
    val exitReason: String?,
    val note: String,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = 0L
)

@Dao
interface WatchDao {
    @Query("SELECT * FROM watch ORDER BY sortOrder ASC, addedAt ASC")
    fun observe(): Flow<List<WatchEntity>>

    @Query("SELECT * FROM watch ORDER BY sortOrder ASC, addedAt ASC")
    suspend fun all(): List<WatchEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(w: WatchEntity)

    @Query("DELETE FROM watch WHERE symbol = :symbol")
    suspend fun remove(symbol: String)

    @Query("SELECT COUNT(*) FROM watch")
    suspend fun count(): Int
}

@Dao
interface CacheDao {
    @Query("SELECT * FROM cache WHERE `key` = :key LIMIT 1")
    suspend fun get(key: String): CacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(e: CacheEntity)

    @Query("DELETE FROM cache WHERE `key` LIKE :prefix || '%'")
    suspend fun deletePrefix(prefix: String)

    @Query("DELETE FROM cache WHERE updatedAt < :olderThan AND `key` NOT LIKE 'config%'")
    suspend fun purgeOlderThan(olderThan: Long)
}

@Dao
interface SignalDao {
    @Query("SELECT * FROM signals WHERE date = :date ORDER BY ts ASC, createdAt ASC")
    fun observeDay(date: String): Flow<List<SignalEntity>>

    @Query("SELECT * FROM signals WHERE symbol = :symbol AND date = :date ORDER BY ts ASC, createdAt ASC")
    suspend fun forSymbolDay(symbol: String, date: String): List<SignalEntity>

    @Query("SELECT `key` FROM signals WHERE symbol = :symbol AND date = :date")
    suspend fun keysForSymbolDay(symbol: String, date: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(list: List<SignalEntity>): List<Long>

    @Query("UPDATE signals SET notified = 1 WHERE `key` = :key")
    suspend fun markNotified(key: String)

    @Query("UPDATE signals SET price = :price, text = :text WHERE `key` = :key")
    suspend fun revise(key: String, price: Double, text: String)

    @Query("DELETE FROM signals WHERE `key` IN (:keys)")
    suspend fun deleteKeys(keys: List<String>)

    @Query("DELETE FROM signals WHERE createdAt < :olderThan")
    suspend fun purgeOlderThan(olderThan: Long)

    @Query("SELECT * FROM signals ORDER BY ts DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<SignalEntity>>
}

@Dao
interface JournalDao {
    @Query("SELECT * FROM journal ORDER BY entryTs DESC")
    fun observeAll(): Flow<List<JournalEntity>>

    @Query("SELECT * FROM journal ORDER BY entryTs DESC")
    suspend fun all(): List<JournalEntity>

    @Query("SELECT * FROM journal WHERE date = :date ORDER BY entryTs ASC")
    suspend fun forDate(date: String): List<JournalEntity>

    @Query("SELECT * FROM journal WHERE date = :date ORDER BY entryTs ASC")
    fun observeDate(date: String): Flow<List<JournalEntity>>

    @Query("SELECT * FROM journal WHERE id = :id LIMIT 1")
    suspend fun byId(id: Long): JournalEntity?

    @Query("SELECT * FROM journal WHERE symbol = :symbol AND exit IS NULL ORDER BY entryTs DESC LIMIT 1")
    suspend fun openFor(symbol: String): JournalEntity?

    @Insert
    suspend fun insert(e: JournalEntity): Long

    @Update
    suspend fun update(e: JournalEntity)

    @Delete
    suspend fun delete(e: JournalEntity)
}

@Database(
    entities = [WatchEntity::class, CacheEntity::class, SignalEntity::class, JournalEntity::class],
    version = 1,
    exportSchema = false
)
abstract class TapeDb : RoomDatabase() {
    abstract fun watch(): WatchDao
    abstract fun cache(): CacheDao
    abstract fun signals(): SignalDao
    abstract fun journal(): JournalDao

    companion object {
        fun build(context: Context): TapeDb =
            Room.databaseBuilder(context.applicationContext, TapeDb::class.java, "tape.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}
