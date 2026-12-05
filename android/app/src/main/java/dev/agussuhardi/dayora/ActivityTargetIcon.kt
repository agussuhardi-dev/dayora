package dev.agussuhardi.dayora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

internal fun activityAppTarget(type: String, target: String, application: String = ""): String? = when (type) {
    "APP" -> target
    "FEATURE" -> BlockableFeature.fromTarget(target)?.app ?: application.takeIf { it == target.substringBefore('/') }
    else -> null
}

internal fun activityFaviconHost(type: String, target: String, app: String?): String? {
    if (app != null || type !in listOf("DOMAIN", "FEATURE")) return null
    val host = target.substringBefore('/').lowercase(Locale.ROOT)
    val suffix = host.substringAfterLast('.')
    if (host.length > 253 || suffix in setOf("example", "home", "internal", "invalid", "lan", "local", "localhost", "onion", "test")) return null
    return host.takeIf { it.matches(Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+(?:[a-z]{2,63}|xn--[a-z0-9-]{1,59})")) }
}

private val faviconClient by lazy {
    OkHttpClient.Builder().followSslRedirects(false)
        .callTimeout(4, TimeUnit.SECONDS)
        .dns { host ->
            Dns.SYSTEM.lookup(host).filter { address ->
                val first = address.address[0].toInt() and 255
                val second = address.address[1].toInt() and 255
                !address.isAnyLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress &&
                    !address.isSiteLocalAddress && !address.isMulticastAddress &&
                    !(address.address.size == 16 && first and 254 == 252) &&
                    !(address.address.size == 4 && (first == 0 || first == 100 && second in 64..127))
            }
        }.build()
}
private val favicons by lazy { LruCache<String, Bitmap>(80) }

private suspend fun loadActivityFavicon(host: String): Bitmap? = withContext(Dispatchers.IO) {
    favicons.get(host)?.let { return@withContext it }
    try {
        val request = Request.Builder().url("https://$host/favicon.ico").build()
        faviconClient.newCall(request).execute().use { response ->
            val body = response.body
            if (!response.isSuccessful || body.contentLength() > 131072) return@use null
            val source = body.source()
            if (source.request(131073)) return@use null
            val bytes = source.readByteArray()
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            if (size.outWidth !in 1..512 || size.outHeight !in 1..512) return@use null
            val sample = Integer.highestOneBit((maxOf(size.outWidth, size.outHeight) / 48).coerceAtLeast(1))
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { favicons.put(host, it) }
        }
    } catch (_: IOException) { null }
}

@Composable
internal fun ActivityTargetIcon(local: Drawable?, png: String?, faviconHost: String?, fallback: ImageVector) {
    val appBitmap = remember(local, png) {
        local?.toBitmap(48, 48) ?: png?.let {
            runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()?.let { bytes ->
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }
    }
    val favicon by produceState<Bitmap?>(null, faviconHost, appBitmap) {
        value = if (faviconHost != null && appBitmap == null) loadActivityFavicon(faviconHost) else null
    }
    val image = appBitmap ?: favicon
    if (image == null) Icon(fallback, null, Modifier.size(24.dp))
    else Image(remember(image) { image.asImageBitmap() }, null, Modifier.size(24.dp))
}
