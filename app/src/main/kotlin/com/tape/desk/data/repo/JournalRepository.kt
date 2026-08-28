package com.tape.desk.data.repo

import com.tape.desk.data.db.JournalDao
import com.tape.desk.data.db.JournalEntity
import com.tape.desk.engine.DeskConfig
import com.tape.desk.engine.Risk
import com.tape.desk.engine.Sessions
import com.tape.desk.engine.SetupKind
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

/** What the journal says about one bucket of trades. */
data class JournalSummary(
    val label: String,
    val trades: Int,
    val wins: Int,
    val losses: Int,
    val totalR: Double,
    val totalPnl: Double,
    val avgR: Double?,
    val avgWinR: Double?,
    val avgLossR: Double?,
    val profitFactor: Double?,
    val bestR: Double?,
    val worstR: Double?,
    val maxConsecutiveLosses: Int
) {
    val winRatePct: Double? get() = if (trades > 0) wins * 100.0 / trades else null
    /** Expectancy per trade in R — the number that says whether the method pays. */
    val expectancyR: Double? get() = avgR
}

data class JournalStats(
    val overall: JournalSummary,
    val byKind: List<JournalSummary>,
    val equityCurveR: List<Pair<LocalDate, Double>>,
    val open: List<JournalEntity>
)

class JournalRepository(private val dao: JournalDao) {

    fun observe(): Flow<List<JournalEntity>> = dao.observeAll()
    fun observeDate(date: LocalDate): Flow<List<JournalEntity>> = dao.observeDate(date.toString())
    suspend fun all(): List<JournalEntity> = dao.all()
    suspend fun byId(id: Long): JournalEntity? = dao.byId(id)
    suspend fun openFor(symbol: String): JournalEntity? = dao.openFor(symbol)

    suspend fun add(
        symbol: String, kind: SetupKind, entryTs: Long, entry: Double, stop: Double, target: Double,
        shares: Int, note: String = ""
    ): Long {
        val now = System.currentTimeMillis()
        return dao.insert(
            JournalEntity(
                date = Sessions.dateOf(entryTs).toString(), symbol = symbol.uppercase(), kind = kind.name,
                entryTs = entryTs, entry = entry, stop = stop, target = target, shares = shares,
                exitTs = null, exit = null, exitReason = null, note = note, createdAt = now, updatedAt = now
            )
        )
    }

    suspend fun close(id: Long, exitTs: Long, exit: Double, reason: String, note: String? = null) {
        val e = dao.byId(id) ?: return
        dao.update(e.copy(exitTs = exitTs, exit = exit, exitReason = reason, note = note ?: e.note, updatedAt = System.currentTimeMillis()))
    }

    suspend fun update(e: JournalEntity) = dao.update(e.copy(updatedAt = System.currentTimeMillis()))
    suspend fun delete(e: JournalEntity) = dao.delete(e)

    /** Today's standing against the account's own rules, from real fills only. */
    suspend fun railsForToday(config: DeskConfig, today: LocalDate = Sessions.todayNy()): Risk.Rails {
        val trades = dao.forDate(today.toString())
        val realized = trades.sumOf { rOf(it) ?: 0.0 }
        return Risk.Rails(trades.size, realized, config.maxTradesPerDay, config.dailyLossLimitR)
    }

    companion object {
        fun rOf(e: JournalEntity): Double? {
            val x = e.exit ?: return null
            val r = Risk.r(e.entry, e.stop, x)
            return if (r.isNaN()) null else r
        }

        fun pnlOf(e: JournalEntity): Double? = e.exit?.let { (it - e.entry) * e.shares }

        fun stats(list: List<JournalEntity>): JournalStats {
            val closed = list.filter { it.exit != null }.sortedBy { it.exitTs ?: it.entryTs }
            val byKind = SetupKind.values().mapNotNull { k ->
                val sub = closed.filter { it.kind == k.name }
                if (sub.isEmpty()) null else summarize(k.label, sub)
            }
            var cum = 0.0
            val curve = closed.map { e -> cum += rOf(e) ?: 0.0; Sessions.dateOf(e.exitTs ?: e.entryTs) to cum }
            return JournalStats(summarize("All trades", closed), byKind, curve, list.filter { it.exit == null })
        }

        private fun summarize(label: String, closed: List<JournalEntity>): JournalSummary {
            val rs = closed.mapNotNull { rOf(it) }
            val wins = rs.filter { it > 0.0 }; val losses = rs.filter { it <= 0.0 }
            var streak = 0; var maxStreak = 0
            for (r in rs) { if (r <= 0.0) { streak++; if (streak > maxStreak) maxStreak = streak } else streak = 0 }
            val gw = wins.sum(); val gl = -losses.sum()
            return JournalSummary(
                label = label, trades = rs.size, wins = wins.size, losses = losses.size,
                totalR = rs.sum(), totalPnl = closed.sumOf { pnlOf(it) ?: 0.0 },
                avgR = rs.takeIf { it.isNotEmpty() }?.average(),
                avgWinR = wins.takeIf { it.isNotEmpty() }?.average(),
                avgLossR = losses.takeIf { it.isNotEmpty() }?.average(),
                profitFactor = when {
                    rs.isEmpty() -> null
                    gl > 0.0 -> gw / gl
                    gw > 0.0 -> Double.POSITIVE_INFINITY
                    else -> null
                },
                bestR = rs.maxOrNull(), worstR = rs.minOrNull(),
                maxConsecutiveLosses = maxStreak
            )
        }
    }
}
