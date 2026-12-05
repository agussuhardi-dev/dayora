package dev.agussuhardi.dayora

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle

internal class DeviceAppLock(private val activity: ComponentActivity) {
    private val preferences = activity.getSharedPreferences("app-lock", 0)
    private val changes = mutableStateMapOf<String, Boolean>()
    private var unlockedOwner by mutableStateOf<String?>(null)
    private var pending: CancellationSignal? = null
    private var automaticAttemptedOwner: String? = null
    var authenticating by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set

    fun enabled(owner: String) = owner.isNotBlank() &&
        (changes[owner] ?: preferences.getBoolean(owner, false))
    fun locked(owner: String) = enabled(owner) && unlockedOwner != owner
    fun lock() {
        unlockedOwner = null
        // The system credential screen can temporarily stop this activity.
        if (pending == null) automaticAttemptedOwner = null
    }
    fun close() {
        pending?.cancel()
        finishAuthentication()
        lock()
    }

    fun unlockAutomatically(owner: String, isCurrent: () -> Boolean, onUnlocked: () -> Unit) {
        if (!locked(owner) || !isCurrent() || pending != null || automaticAttemptedOwner == owner) return
        unlock(owner, isCurrent, onUnlocked)
    }

    fun unlock(owner: String, isCurrent: () -> Boolean, onUnlocked: () -> Unit) {
        automaticAttemptedOwner = owner
        authenticate {
            if (isCurrent()) {
                unlockedOwner = owner
                onUnlocked()
            }
        }
    }

    fun setEnabled(owner: String, enable: Boolean, isCurrent: () -> Boolean) = authenticate {
        if (isCurrent()) {
            preferences.edit().putBoolean(owner, enable).apply()
            changes[owner] = enable
            unlockedOwner = owner.takeIf { enable }
        }
    }

    private fun finishAuthentication() {
        pending = null
        authenticating = false
    }

    @Suppress("DEPRECATION")
    private fun authenticate(onSuccess: () -> Unit) {
        if (pending != null) return
        error = ""
        if (!activity.getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            error = "Set up a screen lock in Android Settings first."
            return
        }
        val request = CancellationSignal()
        pending = request
        authenticating = true
        try {
            val prompt = BiometricPrompt.Builder(activity)
                .setTitle("Unlock Dayora")
                .setSubtitle("Use biometrics or your device PIN")
            if (Build.VERSION.SDK_INT >= 30) {
                prompt.setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
            } else prompt.setDeviceCredentialAllowed(true)
            prompt.build().authenticate(request, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (pending !== request) return
                    finishAuthentication()
                    onSuccess()
                }
                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    if (pending !== request) return
                    finishAuthentication()
                    if (code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED &&
                        !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    ) automaticAttemptedOwner = null
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) error = message.toString()
                }
            })
        } catch (_: Exception) {
            finishAuthentication()
            error = "Could not open Android authentication."
        }
    }
}

@Composable
internal fun LockedDayora(error: String, authenticating: Boolean, unlock: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 390.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PhotoHeader(R.drawable.dayora_morning, "Dayora is locked", "Unlock with biometrics or your device PIN.")
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                Button(unlock, Modifier.fillMaxWidth(), enabled = !authenticating) { Text("Unlock") }
            }
        }
    }
}
