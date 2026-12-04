package dev.agussuhardi.dayora

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import io.flutter.FlutterInjector
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WearChannel(context: Context, messenger: BinaryMessenger, private val background: Boolean = false) {
    private val application = context.applicationContext
    private val channel = MethodChannel(messenger, "dayora/wear")
    private val client = Wearable.getMessageClient(application)
    var ready = false
        private set
    var onReady: (() -> Unit)? = null

    init {
        if (!background) foreground = this
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "ready" -> {
                    ready = true
                    result.success(null)
                    onReady?.invoke()
                }
                "notReady" -> {
                    ready = false
                    result.success(null)
                }
                "nodes" -> Wearable.getNodeClient(application).connectedNodes
                    .addOnSuccessListener { nodes ->
                        result.success(nodes.map { mapOf("id" to it.id, "name" to it.displayName, "nearby" to it.isNearby) })
                    }
                    .addOnFailureListener { result.error("wear_unavailable", "Wear OS is unavailable", null) }
                "send" -> {
                    val node = call.argument<String>("node").orEmpty()
                    val path = call.argument<String>("path").orEmpty()
                    val bytes = call.argument<String>("body").orEmpty().toByteArray()
                    if (node.isEmpty() || path !in outgoing || bytes.size > 65_536) {
                        result.error("invalid_message", "Invalid Wear OS message", null)
                    } else {
                        client.sendMessage(node, path, bytes)
                            .addOnSuccessListener { result.success(null) }
                            .addOnFailureListener { result.error("wear_unavailable", "Wear OS is unavailable", null) }
                    }
                }
                else -> result.notImplemented()
            }
        }
    }

    fun deliver(event: MessageEvent, completion: () -> Unit) {
        channel.invokeMethod("message", mapOf(
            "node" to event.sourceNodeId, "path" to event.path, "body" to event.data.toString(Charsets.UTF_8),
        ), object : MethodChannel.Result {
            override fun success(result: Any?) = completion()
            override fun error(errorCode: String, errorMessage: String?, errorDetails: Any?) = completion()
            override fun notImplemented() = completion()
        })
    }

    fun close() {
        if (foreground === this) foreground = null
        ready = false
        onReady = null
        channel.setMethodCallHandler(null)
    }

    companion object {
        var foreground: WearChannel? = null
            private set
        val incoming = setOf("/dayora/hello", "/dayora/pair/claim", "/dayora/sync", "/dayora/focus")
        private val outgoing = setOf("/dayora/pair", "/dayora/paired", "/dayora/revoked", "/dayora/state", "/dayora/ack", "/dayora/error")
    }
}

class DayoraWearListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path !in WearChannel.incoming || event.data.size > 65_536) return
        val done = CountDownLatch(1)
        val main = Handler(Looper.getMainLooper())
        var engine: FlutterEngine? = null
        var bridge: WearChannel? = null
        fun finish() {
            bridge?.close()
            bridge = null
            engine?.destroy()
            engine = null
            done.countDown()
        }
        main.post {
            try {
                val existing = WearChannel.foreground
                if (existing?.ready == true) {
                    existing.deliver(event) { done.countDown() }
                } else if (event.path == "/dayora/hello") {
                    // Pairing tokens are issued only while the user is pairing from Flutter.
                    finish()
                } else {
                    val background = FlutterEngine(applicationContext)
                    engine = background
                    val relay = WearChannel(applicationContext, background.dartExecutor.binaryMessenger, background = true)
                    bridge = relay
                    relay.onReady = { relay.deliver(event) { main.post { finish() } } }
                    val loader = FlutterInjector.instance().flutterLoader()
                    background.dartExecutor.executeDartEntrypoint(DartExecutor.DartEntrypoint(
                        loader.findAppBundlePath(), "package:dayora_mobile/wear_relay.dart", "wearBackgroundMain",
                    ))
                }
            } catch (_: Exception) {
                finish()
            }
        }
        if (!done.await(25, TimeUnit.SECONDS)) main.post { finish() }
    }
}
