package com.tape.desk.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.tape.desk.TapeApp
import com.tape.desk.core.Fmt
import com.tape.desk.engine.Phase
import com.tape.desk.engine.Sessions
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalTime

/**
 * Keeps the desk polling through the session while the user has it switched
 * on. Sleeps outside 8:00–16:10 ET and on weekends, polling the clock every
 * few minutes instead of the market.
 */
class DeskService : LifecycleService() {
    companion object {
        const val ACTION_START = "com.tape.desk.START"
        const val ACTION_STOP = "com.tape.desk.STOP"
        private val WAKE_FROM: LocalTime = LocalTime.of(8, 0)
        private val SLEEP_AFTER: LocalTime = LocalTime.of(16, 10)
        private const val IDLE_POLL_S = 300L

        fun start(context: Context) {
            val i = Intent(context, DeskService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DeskService::class.java).setAction(ACTION_STOP))
        }
    }

    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val app = application as TapeApp
        if (intent?.action == ACTION_STOP) {
            stopLoop()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return Service.START_NOT_STICKY
        }
        app.container.notifier.ensureChannels()
        val notification = app.container.notifier.serviceNotification("Starting…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(Notifier.ID_SERVICE, notification)
        }
        if (loop == null) loop = lifecycleScope.launch { runLoop(app) }
        return Service.START_STICKY
    }

    private suspend fun runLoop(app: TapeApp) {
        val c = app.container
        while (lifecycleScope.isActive) {
            val prefs = c.settings.prefs.value
            if (!prefs.liveDesk) { stopSelf(); return }
            val now = Sessions.nowTs()
            val date = Sessions.dateOf(now)
            val t = Sessions.timeOf(now)
            val active = !Sessions.isWeekend(date) && !t.isBefore(WAKE_FROM) && t.isBefore(SLEEP_AFTER)
            if (active) {
                holdWakeLock(true)
                val started = System.currentTimeMillis()
                val state = runCatching { c.desk.refreshAll() }.getOrNull()
                val names = state?.reads?.size ?: 0
                val phase = Sessions.phase(Sessions.nowTs())
                val label = if (state?.rateLimited == true) "Yahoo is throttling — polling slower" else phase.label
                c.notifier.updateService("$names names · $label · polled ${Fmt.timeNy(state?.lastPollTs)} ET")
                val interval = (if (state?.rateLimited == true) prefs.pollSeconds * 2 else prefs.pollSeconds) * 1000L
                val elapsed = System.currentTimeMillis() - started
                delay((interval - elapsed).coerceAtLeast(5_000L))
            } else {
                holdWakeLock(false)
                val phase = Sessions.phase(now)
                val note = if (Sessions.isWeekend(date)) "Weekend — sleeping until Monday 8:00 ET"
                else if (phase == Phase.CLOSED || phase == Phase.PRE) "Sleeping until 8:00 ET" else "Session over — sleeping until tomorrow 8:00 ET"
                c.notifier.updateService(note)
                delay(IDLE_POLL_S * 1000L)
            }
        }
    }

    private fun holdWakeLock(hold: Boolean) {
        try {
            if (hold) {
                if (wakeLock == null) {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tape:desk")
                }
                if (wakeLock?.isHeld != true) wakeLock?.acquire(9 * 3600 * 1000L)
            } else {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            }
        } catch (_: Exception) {
            // A wake lock is a nicety; polling continues either way while the process lives.
        }
    }

    private fun stopLoop() {
        loop?.cancel()
        loop = null
        holdWakeLock(false)
    }

    override fun onDestroy() {
        stopLoop()
        super.onDestroy()
    }
}
