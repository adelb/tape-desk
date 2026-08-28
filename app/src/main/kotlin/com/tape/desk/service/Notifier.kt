package com.tape.desk.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.tape.desk.MainActivity
import com.tape.desk.R
import com.tape.desk.core.Fmt
import com.tape.desk.engine.Signal
import com.tape.desk.engine.SignalType

/** Two channels: the quiet foreground notice and the loud signal alerts. */
class Notifier(private val context: Context) {
    companion object {
        const val CHANNEL_SERVICE = "tape.service"
        const val CHANNEL_SIGNALS = "tape.signals"
        const val ID_SERVICE = 1
        const val EXTRA_SYMBOL = "symbol"
    }

    private val manager: NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "Live desk", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while the desk is polling the watchlist"
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SIGNALS, "Signals", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Armed plans, entries, stop moves and exits"
                enableVibration(true)
            }
        )
    }

    fun enabled(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun serviceNotification(text: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_tape)
            .setContentTitle("Tape live desk")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(null))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    fun updateService(text: String) {
        if (!enabled()) return
        runCatching { manager.notify(ID_SERVICE, serviceNotification(text)) }
    }

    fun postSignal(symbol: String, s: Signal) {
        if (!enabled()) return
        val title = "$symbol · ${s.type.label} · ${Fmt.timeNy(s.ts)} ET"
        val n = NotificationCompat.Builder(context, CHANNEL_SIGNALS)
            .setSmallIcon(R.drawable.ic_stat_tape)
            .setContentTitle(title)
            .setContentText(s.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(s.text))
            .setPriority(if (s.type == SignalType.ENTRY || s.type == SignalType.EXIT) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openApp(symbol))
            .build()
        runCatching { manager.notify(s.key.hashCode(), n) }
    }

    private fun openApp(symbol: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (symbol != null) putExtra(EXTRA_SYMBOL, symbol)
        }
        return PendingIntent.getActivity(
            context, symbol?.hashCode() ?: 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
