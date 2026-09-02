package com.tape.desk

import android.app.Application
import com.tape.desk.data.db.TapeDb
import com.tape.desk.data.remote.YahooClient
import com.tape.desk.data.repo.BacktestRepository
import com.tape.desk.data.repo.DeskRepository
import com.tape.desk.data.repo.JournalRepository
import com.tape.desk.data.repo.MarketRepository
import com.tape.desk.data.repo.ScanRepository
import com.tape.desk.data.repo.SettingsRepository
import com.tape.desk.data.repo.WatchRepository
import com.tape.desk.service.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Plain manual wiring — one instance of everything, built lazily. */
class Container(app: Application) {
    val db: TapeDb by lazy { TapeDb.build(app) }
    val yahoo: YahooClient by lazy { YahooClient() }
    val notifier: Notifier by lazy { Notifier(app) }
    val settings: SettingsRepository by lazy { SettingsRepository(db.cache()) }
    val market: MarketRepository by lazy { MarketRepository(yahoo, db.cache()) }
    val watch: WatchRepository by lazy { WatchRepository(db.watch()) }
    val journal: JournalRepository by lazy { JournalRepository(db.journal()) }
    val scan: ScanRepository by lazy { ScanRepository(market, yahoo) }
    val backtest: BacktestRepository by lazy { BacktestRepository(market, settings) }
    val desk: DeskRepository by lazy {
        DeskRepository(market, settings, watch, db.signals(), journal, backtest) { symbol, signal -> notifier.postSignal(symbol, signal) }
    }
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

class TapeApp : Application() {
    lateinit var container: Container
        private set

    override fun onCreate() {
        super.onCreate()
        container = Container(this)
        container.scope.launch {
            runCatching { container.settings.load() }
            runCatching { container.market.purgeOld() }
            runCatching { container.db.signals().purgeOlderThan(System.currentTimeMillis() - 30L * 86_400_000L) }
        }
    }
}
