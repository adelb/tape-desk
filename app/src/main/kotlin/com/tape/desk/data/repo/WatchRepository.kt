package com.tape.desk.data.repo

import com.tape.desk.data.db.WatchDao
import com.tape.desk.data.db.WatchEntity
import kotlinx.coroutines.flow.Flow

class WatchRepository(private val dao: WatchDao) {
    companion object {
        /** Yahoo's public endpoints tolerate a small desk polled every half minute; more is throttled. */
        const val MAX_SYMBOLS = 15
    }

    fun observe(): Flow<List<WatchEntity>> = dao.observe()
    suspend fun all(): List<WatchEntity> = dao.all()

    /** Returns false when the desk is full. */
    suspend fun add(symbol: String, name: String): Boolean {
        val s = symbol.trim().uppercase()
        if (s.isEmpty()) return false
        val existing = dao.all()
        if (existing.any { it.symbol == s }) return true
        if (existing.size >= MAX_SYMBOLS) return false
        dao.upsert(WatchEntity(s, name.trim(), System.currentTimeMillis(), existing.size))
        return true
    }

    suspend fun remove(symbol: String) = dao.remove(symbol.trim().uppercase())

    suspend fun rename(symbol: String, name: String) {
        val cur = dao.all().firstOrNull { it.symbol == symbol } ?: return
        if (cur.name.isBlank() && name.isNotBlank()) dao.upsert(cur.copy(name = name))
    }
}
