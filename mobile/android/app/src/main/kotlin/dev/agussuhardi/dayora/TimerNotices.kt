package dev.agussuhardi.dayora

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlin.math.abs

internal object TimerNotices {
    private const val RUNNING_CHANNEL = "dayora_running_timers"
    private const val ALERT_CHANNEL = "dayora_timer_alerts"
    private const val ACTION = "dev.agussuhardi.dayora.TIMER_DEADLINE"
    private const val DAY_MILLIS = 86_400_000L
    val kinds = setOf("focus", "habit")

    private fun prefs(context: Context) = context.getSharedPreferences("flutter-timers", Context.MODE_PRIVATE)
    private fun id(kind: String) = if (kind == "focus") 230 else 231

    fun hasPermission(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    fun update(context: Context, kind: String, session: String?, title: String?, detail: String?, deadline: Long, started: Long, alert: Boolean, clearDelivered: Boolean) {
        if (kind !in kinds) return
        val saved = prefs(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        if (clearDelivered) manager.cancel(id(kind) + 10)
        if (session.isNullOrBlank() || title.isNullOrBlank() || !hasPermission(context)) {
            saved.edit().remove("$kind.session").remove("$kind.deadline").apply()
            context.getSystemService(AlarmManager::class.java).cancel(alarm(context, kind))
            manager.cancel(id(kind))
            return
        }
        val now = System.currentTimeMillis()
        if (deadline > now + DAY_MILLIS || (deadline in 1..now && kind == "focus")) return
        val previous = saved.getLong("$kind.deadline", 0)
        val same = session == saved.getString("$kind.session", null) &&
            abs(previous - deadline) < 2000 && saved.getBoolean("$kind.alert", false) == alert
        if (!same) {
            saved.edit().putString("$kind.session", session).putString("$kind.title", title)
                .putString("$kind.detail", detail).putLong("$kind.deadline", deadline)
                .putLong("$kind.started", started).putBoolean("$kind.alert", alert).apply()
            schedule(context, kind, deadline, alert)
        }
        showRunning(context, kind, title, detail, if (same) previous else deadline, started)
    }

    private fun schedule(context: Context, kind: String, at: Long, alert: Boolean) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val pending = alarm(context, kind)
        manager.cancel(pending)
        val delay = at - System.currentTimeMillis()
        if (delay <= 0 || (kind == "habit" && !alert)) return
        val elapsed = SystemClock.elapsedRealtime() + delay
        if (Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, pending)
                return
            } catch (_: SecurityException) {
                // Exact timing access can be revoked between checking and scheduling.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, pending)
    }

    fun deadline(context: Context, kind: String) {
        if (kind !in kinds) return
        val saved = prefs(context)
        val at = saved.getLong("$kind.deadline", 0)
        if (at <= 0 || !saved.contains("$kind.session")) return
        val alert = saved.getBoolean("$kind.alert", false)
        if (System.currentTimeMillis() + 1000 < at) {
            schedule(context, kind, at, alert)
            return
        }
        saved.edit().putLong("$kind.deadline", 0).apply()
        val manager = manager(context)
        if (kind == "focus") {
            saved.edit().remove("$kind.session").apply()
            manager.cancel(id(kind))
        }
        if (!alert || !hasPermission(context)) return
        val message = if (kind == "habit") "Target waktu kebiasaan tercapai" else "Sesi timer selesai"
        manager.notify(id(kind) + 10, builder(context, ALERT_CHANNEL, message)
            .setContentText(saved.getString("$kind.title", "Dayora"))
            .setAutoCancel(true).build())
    }

    fun restore(context: Context) {
        if (!hasPermission(context)) return
        val saved = prefs(context)
        for (kind in kinds) {
            if (!saved.contains("$kind.session")) continue
            val at = saved.getLong("$kind.deadline", 0)
            if (kind == "focus" && at in 1..System.currentTimeMillis()) {
                saved.edit().remove("$kind.session").remove("$kind.deadline").apply()
                continue
            }
            val title = saved.getString("$kind.title", "Dayora") ?: "Dayora"
            showRunning(context, kind, title, saved.getString("$kind.detail", null), at, saved.getLong("$kind.started", 0))
            schedule(context, kind, at, saved.getBoolean("$kind.alert", false))
        }
    }

    private fun showRunning(context: Context, kind: String, title: String, detail: String?, at: Long, started: Long) {
        val manager = manager(context)
        val notification = builder(context, RUNNING_CHANNEL, title)
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(started > 0 || at > 0)
        if (started > 0 || at > 0) notification.setWhen(if (started > 0) started else at)
            .setUsesChronometer(true).setChronometerCountDown(started <= 0)
        if (kind == "focus" && at > 0) notification.setTimeoutAfter((at - System.currentTimeMillis()).coerceAtLeast(1))
        manager.notify(id(kind), notification.build())
    }

    private fun builder(context: Context, channel: String, title: String) = Notification.Builder(context, channel)
        .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
        .setContentTitle(title)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

    private fun manager(context: Context): NotificationManager = context.getSystemService(NotificationManager::class.java).also {
        it.createNotificationChannel(NotificationChannel(RUNNING_CHANNEL, "Timer aktif", NotificationManager.IMPORTANCE_LOW))
        it.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Timer dan target kebiasaan", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun alarm(context: Context, kind: String) = PendingIntent.getBroadcast(context, id(kind),
        Intent(context, DayoraTimerReceiver::class.java).setAction(ACTION).putExtra("kind", kind),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

class DayoraTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            TimerNotices.restore(context)
        } else {
            intent.getStringExtra("kind")?.let { TimerNotices.deadline(context, it) }
        }
    }
}
