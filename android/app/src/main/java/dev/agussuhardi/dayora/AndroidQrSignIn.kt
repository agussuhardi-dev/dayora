package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.IOException
import java.net.URI

internal data class AndroidSignInCode(val origin: String, val challenge: String) {
    companion object {
        private val token = Regex("[A-Za-z0-9_-]{32,128}")

        fun parse(value: String?): AndroidSignInCode {
            val url = value?.takeIf { it.length <= 512 }?.let { runCatching { URI(it) }.getOrNull() }
            require(url != null && url.scheme == "https" && url.host != null && url.rawUserInfo == null &&
                url.rawPath == "/android-sign-in" && url.rawQuery == null &&
                (url.port == -1 || url.port in 1..65535) && url.rawFragment?.matches(token) == true) {
                "Scan a Dayora sign-in QR code from Signed-in devices on the web."
            }
            return AndroidSignInCode(URI("https", null, url.host, url.port, null, null, null).toString(), url.rawFragment)
        }
    }
}

@Composable
internal fun AndroidQrSignIn(repository: Repository, enabled: Boolean, onBusy: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<AndroidSignInCode?>(null) }
    var confirmation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var exchange by remember { mutableStateOf<Job?>(null) }
    val scanner = remember(context) {
        GmsBarcodeScanning.getClient(context, GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build())
    }

    Button(onClick = {
        working = true
        onBusy(true)
        error = ""
        scope.launch {
            try {
                code = AndroidSignInCode.parse(scanner.startScan().await().rawValue)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                error = e.message.orEmpty()
            } catch (_: Exception) {
                error = "Could not open the QR scanner. Check Google Play services and try again."
            } finally {
                working = false
                onBusy(false)
            }
        }
    }, enabled = enabled && !working && code == null, modifier = Modifier.fillMaxWidth()) {
        Text(if (exchange != null) "Waiting for web approval…" else "Scan QR")
    }
    Text("On Dayora web, open Settings → Signed-in devices → Add Android device.",
        style = MaterialTheme.typography.bodySmall)
    if (confirmation.isNotEmpty()) {
        Text("Match this code on the web: $confirmation", style = MaterialTheme.typography.titleMedium)
    }
    if (exchange != null) TextButton(onClick = { exchange?.cancel() }) { Text("Cancel QR sign-in") }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

    code?.let { scanned ->
        AlertDialog(
            onDismissRequest = { code = null },
            title = { Text("Sign in to Dayora?") },
            text = { Text("Connect to ${scanned.origin}. Then approve this device in the browser.") },
            dismissButton = { TextButton(onClick = { code = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    code = null
                    working = true
                    onBusy(true)
                    exchange = scope.launch {
                        try {
                            repository.loginByQr(scanned) { confirmation = it }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: HttpFailure) {
                            error = when (e.status) {
                                404 -> "This QR code is no longer available. Open a new code on the web."
                                429 -> "Too many attempts. Wait a minute and open a new code."
                                else -> "Could not finish QR sign-in. Open a new code and try again."
                            }
                        } catch (_: IOException) {
                            error = "Could not reach the Dayora server. Check your connection and try again."
                        } catch (e: IllegalStateException) {
                            error = e.message.orEmpty()
                        } finally {
                            exchange = null
                            confirmation = ""
                            working = false
                            onBusy(false)
                        }
                    }
                }) { Text("Continue") }
            },
        )
    }
}
