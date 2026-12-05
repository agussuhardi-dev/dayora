package dev.agussuhardi.dayora

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

internal object HabitReminderNotifications {
    private const val LEGACY_CHANNEL = "dayora_habits_audio"
    private const val ALARM_CHANNEL = "dayora_habits_alarm"
    private const val LOG_TAG = "DayoraPush"

    enum class SoundStatus(val label: String) {
        NOTIFICATIONS_OFF("Dayora notifications are turned off."),
        CHANNEL_OFF("Habit reminder notifications are turned off."),
        SILENT("Habit reminder sound is turned off."),
        ENABLED("Habit reminder sound is enabled."),
    }

    private fun channel(context: Context, manager: NotificationManager): NotificationChannel {
        manager.getNotificationChannel(ALARM_CHANNEL)?.let { return it }
        val legacy = manager.getNotificationChannel(LEGACY_CHANNEL)
        // Keep the legacy channel when the user changed its sound or importance.
        if (legacy != null && !usesLegacyDefault(context, legacy)) return legacy
        val channel = NotificationChannel(ALARM_CHANNEL, "Habit reminder alarms", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Scheduled reminders for your Dayora habits"
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
            )
        }
        manager.createNotificationChannel(channel)
        return manager.getNotificationChannel(ALARM_CHANNEL) ?: channel
    }

    private fun usesLegacyDefault(context: Context, channel: NotificationChannel): Boolean {
        if (channel.importance != NotificationManager.IMPORTANCE_DEFAULT || channel.hasUserSetImportance()) return false
        if (Build.VERSION.SDK_INT >= 30 && channel.hasUserSetSound()) return false
        return channel.sound?.let { it.scheme == "android.resource" && it.authority == context.packageName } == true
    }

    private fun notificationsAllowed(context: Context, manager: NotificationManager): Boolean =
        manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    fun soundStatus(context: Context): SoundStatus {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!notificationsAllowed(context, manager)) return SoundStatus.NOTIFICATIONS_OFF
        val channel = channel(context, manager)
        return when {
            channel.importance == NotificationManager.IMPORTANCE_NONE -> SoundStatus.CHANNEL_OFF
            channel.importance < NotificationManager.IMPORTANCE_DEFAULT ||
                channel.sound == null || channel.sound == Uri.EMPTY -> SoundStatus.SILENT
            else -> SoundStatus.ENABLED
        }
    }

    fun settingsIntent(context: Context): Intent {
        val manager = context.getSystemService(NotificationManager::class.java)
        val allowed = notificationsAllowed(context, manager)
        return Intent(if (allowed) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .apply { if (allowed) putExtra(Settings.EXTRA_CHANNEL_ID, channel(context, manager).id) }
    }

    @Synchronized
    fun postGoalReached(context: Context, timerId: String, habitName: String) {
        if (timerId.isBlank()) return
        val sent = context.getSharedPreferences("habit-goal-notifications", Context.MODE_PRIVATE)
        if (sent.contains(timerId)) return
        if (!post(context, "goal:$timerId", "Habit target reached", "$habitName reached its time target.", goalReached = true)) return
        val now = System.currentTimeMillis()
        sent.edit().apply {
            sent.all.forEach { (id, stamp) ->
                if (stamp is Long && now - stamp >= 86_400_000L) remove(id)
            }
            putLong(timerId, now)
        }.apply()
    }

    private fun post(context: Context, habitId: String, title: String, body: String, goalReached: Boolean): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!notificationsAllowed(context, manager)) {
            android.util.Log.i(LOG_TAG, "Habit reminder skipped: app notifications are disabled")
            return false
        }
        val channel = channel(context, manager)
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) {
            android.util.Log.i(LOG_TAG, "Habit reminder skipped: notification channel is disabled")
            return false
        }
        val intent = Intent(context, MainActivity::class.java).putExtra(if (goalReached) "openToday" else "openHabits", true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(context, if (goalReached) 3 else 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(if (goalReached) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        return try {
            manager.notify("habit:$habitId", 1, notification)
            android.util.Log.i(LOG_TAG, "Habit reminder posted: channel=" + channel.id + ", importance=" + channel.importance)
            true
        } catch (_: SecurityException) {
            android.util.Log.i(LOG_TAG, "Habit reminder skipped: notification permission changed")
            false
        }
    }

    fun post(context: Context, habitId: String, title: String, body: String): Boolean =
        post(context, habitId, title, body, goalReached = false)
}
