package app.dayora.android

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

// Preserve the class names used by enrolled devices and previously scheduled alarms.
class DayoraDeviceAdminReceiver : DeviceAdminReceiver()

class FocusPolicyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            DeviceOwnerEngine.ACTION_RELEASE -> {
                if (intent.component == ComponentName(context, FocusPolicyReceiver::class.java)) {
                    DeviceOwnerEngine.onAlarm(context)
                }
            }
            Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> DeviceOwnerEngine.releaseIfTracked(context, "Device or clock restarted")
        }
    }
}
