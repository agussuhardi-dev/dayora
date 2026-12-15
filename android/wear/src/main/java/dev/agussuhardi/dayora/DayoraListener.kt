package dev.agussuhardi.dayora

import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class DayoraListener : WearableListenerService() {
    override fun onPeerConnected(peer: Node) {
        super.onPeerConnected(peer)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { WatchStore(applicationContext).flush(applicationContext, onlyPending = false) }
                .onFailure { Log.w("DayoraWear", "Peer sync failed", it) }
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(20_000) {
                runCatching {
                    val store = WatchStore(applicationContext)
                    store.receive(event.sourceNodeId, event.path, event.data)
                    when (event.path) {
                        "/dayora/pair" -> store.flush(applicationContext, onlyPending = false)
                        "/dayora/paired", "/dayora/ack", "/dayora/activity/ack", "/dayora/sleep/ack" ->
                            store.flush(applicationContext, onlyPending = true)
                    }
                }.onFailure { Log.e("DayoraWear", "Receive/reply failed: ${event.path}", it) }
            } ?: Log.w("DayoraWear", "Receive/reply timed out: ${event.path}")
        }
    }
}
