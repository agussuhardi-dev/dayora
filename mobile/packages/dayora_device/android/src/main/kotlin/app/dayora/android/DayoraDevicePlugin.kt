package app.dayora.android

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors

class DayoraDevicePlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private lateinit var application: Context
    private lateinit var channel: MethodChannel
    private val main = Handler(Looper.getMainLooper())
    private var executor = Executors.newSingleThreadExecutor()

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        application = binding.applicationContext
        if (executor.isShutdown) executor = Executors.newSingleThreadExecutor()
        channel = MethodChannel(binding.binaryMessenger, "dayora/usage")
        channel.setMethodCallHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel.setMethodCallHandler(null)
        executor.shutdownNow()
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "permission" -> result.success(usageAccess(application))
            "rules" -> {
                val account = call.argument<String>("account").orEmpty()
                val policy = call.argument<Map<String, Any?>>("policy").orEmpty()
                UsageRules.install(application, account, policy)
                result.success(null)
            }
            "clearRules" -> {
                UsageRules.clear(application)
                result.success(null)
            }
            "deviceId" -> {
                val account = call.argument<String>("account").orEmpty()
                val key = "${UUID.nameUUIDFromBytes(account.toByteArray(Charsets.UTF_8))}.device"
                result.success(application.getSharedPreferences("screen-time", Context.MODE_PRIVATE).getString(key, null))
            }
            "capture", "sleep" -> {
                val from = call.argument<Number>("from")?.toLong()
                val until = call.argument<Number>("until")?.toLong()
                val maxRange = if (call.method == "sleep") 172_800_000 else 3_600_000
                if (from == null || until == null || until <= from || until - from > maxRange || until > System.currentTimeMillis() + 30_000) {
                    result.error("invalid_range", null, null)
                    return
                }
                if (!usageAccess(application)) {
                    result.success(null)
                    return
                }
                executor.execute {
                    try {
                        val records = if (call.method == "sleep") sleep(from, until) else capture(from, until)
                        main.post { result.success(records) }
                    } catch (_: SecurityException) {
                        main.post { result.success(null) }
                    } catch (_: RuntimeException) {
                        main.post { result.error("usage_unavailable", null, null) }
                    }
                }
            }
            else -> result.notImplemented()
        }
    }

    private fun capture(from: Long, until: Long): List<Map<String, Any>>? {
        val signals = readUsageSignals(application, from - 86_400_000, until) ?: return null
        return usageSpans(signals, from, until).map {
            mapOf("start" to it.start, "end" to it.end, "target" to it.target, "state" to it.state)
        }
    }

    private fun sleep(from: Long, until: Long): List<Map<String, Long>>? {
        if (Build.VERSION.SDK_INT < 29) return null
        val signals = readUsageSignals(application, from, until) ?: return null
        return estimateSleep(signals, ZoneId.systemDefault()).map {
            mapOf("start" to it.start.toEpochMilli(), "end" to it.end.toEpochMilli())
        }
    }
}

fun usageAccess(context: Context): Boolean {
    val operations = context.getSystemService(AppOpsManager::class.java)
    @Suppress("DEPRECATION")
    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        operations.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    } else {
        operations.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    }
    return mode == AppOpsManager.MODE_ALLOWED
}

fun recordedAppMillis(context: Context, app: String, from: Long, until: Long): Long? {
    if (!usageAccess(context) || until <= from) return null
    val signals = readUsageSignals(context, from - 86_400_000, until) ?: return null
    return usageSpans(signals, from, until).filter { !it.state && it.target == app }.sumOf { it.end - it.start }
}
