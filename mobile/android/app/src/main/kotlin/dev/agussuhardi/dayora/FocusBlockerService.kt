package dev.agussuhardi.dayora

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityEvent
import app.dayora.android.DeviceOwnerEngine
import app.dayora.android.UsageRules
import java.util.concurrent.Executors

class FocusBlockerService : AccessibilityService() {
    private var lastRedirect = 0L
    private var activeApp: String? = null
    private var since = 0L
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var evaluatingSince: Long? = null
    private val check = Runnable { activeApp?.let(::evaluate) }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val app = event.packageName?.toString() ?: return
        val now = SystemClock.elapsedRealtime()
        if (app != activeApp) {
            activeApp = app
            since = now
        }
        main.removeCallbacks(check)
        evaluate(app)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        activeApp = null
        main.removeCallbacks(check)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun evaluate(app: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRedirect < 500) return
        if (FocusBlockPolicy.shouldRedirect(this, app, now)) {
            if (performGlobalAction(GLOBAL_ACTION_HOME)) lastRedirect = now
            return
        }
        if (!UsageRules.hasRule(this, app) || FocusBlockPolicy.eligibleApps(this).none { it["package"] == app }) return
        val generation = since
        if (evaluatingSince == generation) return
        evaluatingSince = generation
        worker.execute {
            val block = UsageRules.shouldBlock(this, app, FocusBlockPolicy.isFocusing(this, now), now - generation)
            main.post {
                if (evaluatingSince == generation) evaluatingSince = null
                if (activeApp != app || since != generation) return@post
                if (block) {
                    if (performGlobalAction(GLOBAL_ACTION_HOME)) lastRedirect = SystemClock.elapsedRealtime()
                } else {
                    main.removeCallbacks(check)
                    main.postDelayed(check, 15_000)
                }
            }
        }
    }
}

object FocusBlockPolicy {
    private const val MAX_FOCUS_MILLIS = 24L * 60 * 60 * 1000
    private fun prefs(context: Context) = context.getSharedPreferences("flutter-focus", Context.MODE_PRIVATE)

    fun eligibleApps(context: Context): List<Map<String, String>> {
        val manager = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val critical = manager.queryIntentActivities(home, 0).map { it.activityInfo.packageName }.toMutableSet()
        critical.add(context.packageName)
        context.getSystemService(TelecomManager::class.java).defaultDialerPackage?.let(critical::add)
        return manager.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName !in critical &&
                it.activityInfo.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0 }
            .distinctBy { it.activityInfo.packageName }
            .map { mapOf("package" to it.activityInfo.packageName, "name" to it.loadLabel(manager).toString()) }
            .sortedBy { it["name"] }
    }

    fun getApps(context: Context, account: String): Set<String> =
        prefs(context).getStringSet("apps:$account", emptySet()).orEmpty().toSet()

    fun setApps(context: Context, account: String, apps: Set<String>) {
        val eligible = eligibleApps(context).mapNotNull { it["package"] }.toSet()
        prefs(context).edit().putStringSet("apps:$account", apps.intersect(eligible)).apply()
    }

    fun deviceOwnerEnabled(context: Context, account: String): Boolean =
        DeviceOwnerEngine.isOwner(context) && prefs(context).getBoolean("owner:$account", false)

    fun setDeviceOwner(context: Context, account: String, enabled: Boolean) {
        prefs(context).edit().putBoolean("owner:$account", enabled).apply()
        if (!enabled) DeviceOwnerEngine.releaseIfTracked(context, "Device Owner paused")
    }

    fun enableUntil(context: Context, account: String, duration: Long) {
        val now = SystemClock.elapsedRealtime()
        val bounded = duration.coerceIn(0, MAX_FOCUS_MILLIS)
        val deadline = now + bounded
        val until = System.currentTimeMillis() + bounded
        prefs(context).edit()
            .putString("activeAccount", account)
            .putLong("fromElapsed", now)
            .putLong("untilElapsed", deadline)
            .putLong("untilWall", until)
            .apply()
        if (bounded == 0L || !deviceOwnerEnabled(context, account)) {
            DeviceOwnerEngine.releaseIfTracked(context, "Focus ended")
            return
        }
        val apps = getApps(context, account)
        if (!DeviceOwnerEngine.isCurrent(context, apps, until)) DeviceOwnerEngine.apply(context, apps, until)
    }

    fun shouldRedirect(context: Context, app: String, now: Long): Boolean {
        val data = prefs(context)
        val account = data.getString("activeAccount", null) ?: return false
        if (app == context.packageName || !isFocusing(context, now)) return false
        // The allowlist is evaluated again in case the user changed their launcher or dialer.
        return app in getApps(context, account) && eligibleApps(context).any { it["package"] == app }
    }

    fun isFocusing(context: Context, now: Long): Boolean {
        val data = prefs(context)
        return now >= data.getLong("fromElapsed", now) && now < data.getLong("untilElapsed", 0) &&
            System.currentTimeMillis() < data.getLong("untilWall", 0L)
    }

    fun hasAccess(context: Context): Boolean {
        val service = ComponentName(context, FocusBlockerService::class.java)
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').mapNotNull(ComponentName::unflattenFromString).contains(service)
    }
}
