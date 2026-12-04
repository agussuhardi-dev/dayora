package dev.agussuhardi.dayora

import android.app.usage.UsageStatsManager
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import app.dayora.android.DeviceOwnerEngine
import app.dayora.android.usageAccess
import io.flutter.FlutterInjector
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.util.TimeZone

class MainActivity : FlutterFragmentActivity() {
    private var wearChannel: WearChannel? = null
    private var player: MediaPlayer? = null
    private var pendingNotificationPermission: MethodChannel.Result? = null
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingNotificationPermission?.success(TimerNotices.hasPermission(this))
        pendingNotificationPermission = null
    }

    private val displaySettings get() = getSharedPreferences("visual-accessibility", MODE_PRIVATE)

    private fun applyKeepScreenOn(enabled: Boolean) {
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun playEffect(name: String) {
        if (!displaySettings.getBoolean("effects", false) || name !in setOf("confirm", "phase", "page")) return
        player?.release()
        val next = MediaPlayer()
        player = next
        try {
            val path = FlutterInjector.instance().flutterLoader().getLookupKeyForAsset("assets/sounds/$name.wav")
            assets.openFd(path).use { next.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            next.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            next.setVolume(.32f, .32f)
            next.setOnPreparedListener { if (player == it) it.start() }
            next.setOnCompletionListener { if (player == it) stopEffect() }
            next.setOnErrorListener { media, _, _ ->
                if (player == media) stopEffect()
                true
            }
            next.prepareAsync()
        } catch (_: Exception) {
            stopEffect()
        }
    }

    private fun stopEffect() {
        player?.release()
        player = null
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        applyKeepScreenOn(displaySettings.getBoolean("keepScreenOn", false))
        // A cold launch releases old journal entries until Go verifies a current session.
        DeviceOwnerEngine.releaseIfTracked(this, "Dayora opened")
        wearChannel = WearChannel(this, flutterEngine.dartExecutor.binaryMessenger)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "dayora/timers").setMethodCallHandler { call, result ->
            when (call.method) {
                "permission" -> {
                    if (TimerNotices.hasPermission(this) || Build.VERSION.SDK_INT < 33) {
                        result.success(TimerNotices.hasPermission(this))
                    } else if (pendingNotificationPermission != null) {
                        result.error("permission_active", "Notification permission request is active", null)
                    } else {
                        pendingNotificationPermission = result
                        notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                "updateTimer" -> {
                    TimerNotices.update(this,
                        call.argument<String>("kind").orEmpty(), call.argument("id"), call.argument("title"), call.argument("detail"),
                        call.argument<Number>("deadline")?.toLong() ?: 0,
                        call.argument<Number>("started")?.toLong() ?: 0,
                        call.argument<Boolean>("localAlert") == true,
                        call.argument<Boolean>("clearDelivered") == true,
                    )
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        }
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "dayora/device").setMethodCallHandler { call, result ->
            when (call.method) {
                "timezone" -> result.success(TimeZone.getDefault().id)
                "displaySetting" -> {
                    val key = call.argument<String>("key")
                    if (key != "keepScreenOn" && key != "effects") {
                        result.notImplemented()
                        return@setMethodCallHandler
                    }
                    val enabled = call.argument<Boolean>("enabled")
                    if (enabled != null) {
                        displaySettings.edit().putBoolean(key, enabled).apply()
                        if (key == "keepScreenOn") applyKeepScreenOn(enabled)
                        if (key == "effects" && !enabled) stopEffect()
                    }
                    result.success(displaySettings.getBoolean(key, false))
                }
                "playEffect" -> {
                    playEffect(call.argument<String>("name").orEmpty())
                    result.success(null)
                }
                "focusConfiguration" -> {
                    val account = call.argument<String>("account").orEmpty()
                    val accessibility = FocusBlockPolicy.hasAccess(this)
                    val owner = DeviceOwnerEngine.isOwner(this)
                    val exactAlarm = owner && DeviceOwnerEngine.exactAlarmsAllowed(this)
                    val ownerEnabled = FocusBlockPolicy.deviceOwnerEnabled(this, account)
                    result.success(mapOf(
                        "enabled" to (accessibility || (ownerEnabled && exactAlarm)),
                        "accessibility" to accessibility,
                        "deviceOwner" to owner,
                        "deviceOwnerEnabled" to ownerEnabled,
                        "exactAlarm" to exactAlarm,
                        "apps" to FocusBlockPolicy.eligibleApps(this),
                        "selected" to FocusBlockPolicy.getApps(this, account).toList(),
                    ))
                }
                "setDeviceOwnerFocus" -> {
                    val account = call.argument<String>("account").orEmpty()
                    val enabled = call.argument<Boolean>("enabled") == true
                    if (account.isBlank() || (enabled && (!DeviceOwnerEngine.isOwner(this) || !DeviceOwnerEngine.exactAlarmsAllowed(this)))) {
                        result.error("policy_unavailable", "Device Owner dan izin alarm presisi diperlukan", null)
                    } else {
                        FocusBlockPolicy.setDeviceOwner(this, account, enabled)
                        result.success(null)
                    }
                }
                "openExactAlarmSettings" -> {
                    if (Build.VERSION.SDK_INT >= 31) {
                        try {
                            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                        } catch (_: android.content.ActivityNotFoundException) {
                            result.error("settings_unavailable", "Pengaturan alarm presisi tidak tersedia", null)
                            return@setMethodCallHandler
                        }
                    }
                    result.success(null)
                }
                "saveFocusApps" -> {
                    val account = call.argument<String>("account").orEmpty()
                    val apps = call.argument<List<String>>("apps").orEmpty().toSet()
                    FocusBlockPolicy.setApps(this, account, apps)
                    result.success(null)
                }
                "focusDeadline" -> {
                    val account = call.argument<String>("account").orEmpty()
                    val duration = call.argument<Number>("duration")?.toLong() ?: 0L
                    FocusBlockPolicy.enableUntil(this, account, duration)
                    result.success(null)
                }
                "openAccessibility" -> {
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        result.success(null)
                    } catch (_: android.content.ActivityNotFoundException) {
                        result.error("settings_unavailable", "Accessibility settings are unavailable", null)
                    }
                }
                "openUsageSettings" -> {
                    try {
                        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        result.success(null)
                    } catch (_: android.content.ActivityNotFoundException) {
                        result.error("settings_unavailable", "Usage settings are unavailable", null)
                    }
                }
                "usageSummary" -> {
                    val from = call.argument<Number>("from")?.toLong()
                    val to = call.argument<Number>("to")?.toLong()
                    when {
                        from == null || to == null || to <= from || to - from > 26L * 60 * 60 * 1000 ->
                            result.error("invalid_range", "Expected a local day", null)
                        !usageAccess(this) -> result.success(null)
                        else -> {
                            val manager = getSystemService(UsageStatsManager::class.java)
                            val rows = manager.queryAndAggregateUsageStats(from, to).values
                                .filter { it.totalTimeInForeground > 0 }
                                .sortedByDescending { it.totalTimeInForeground }
                                .take(30)
                                .map { mapOf("package" to it.packageName, "milliseconds" to it.totalTimeInForeground) }
                            result.success(rows)
                        }
                    }
                }
                else -> result.notImplemented()
            }
        }
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        stopEffect()
        wearChannel?.close()
        wearChannel = null
        super.cleanUpFlutterEngine(flutterEngine)
    }

}
