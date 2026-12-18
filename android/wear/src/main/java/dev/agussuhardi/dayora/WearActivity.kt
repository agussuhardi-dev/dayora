package dev.agussuhardi.dayora

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class WearActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), 42)
        }
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { SleepHealth.register(this@WearActivity) }
                .onFailure { Log.w("DayoraWear", "Sleep health registration failed", it) }
        }
        setContent { WatchApp() }
    }
}

