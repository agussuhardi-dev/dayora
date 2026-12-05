package dev.agussuhardi.dayora

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

class DayoraDeviceAdminReceiver : DeviceAdminReceiver()

class FocusPolicyReceiver : BroadcastReceiver() {
 override fun onReceive(context:Context,intent:Intent) {
  when(intent.action) {
   ACTION_RELEASE -> if(intent.component==ComponentName(context,FocusPolicyReceiver::class.java))DeviceOwnerEngine.onAlarm(context)
   Intent.ACTION_LOCKED_BOOT_COMPLETED,Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_TIME_CHANGED,
   Intent.ACTION_TIMEZONE_CHANGED,Intent.ACTION_MY_PACKAGE_REPLACED -> DeviceOwnerFocus.restoreAfterBoot(context)
  }
 }
 companion object { const val ACTION_RELEASE=DeviceOwnerEngine.ACTION_RELEASE }
}

object DeviceOwnerFocus {
 fun apply(context: Context, requested: Set<String>, until: Long) = DeviceOwnerEngine.apply(context, requested, until)
 fun release(context: Context, reason: String) = DeviceOwnerEngine.release(context, reason)

 fun recover(context: Context) {
  if (DeviceOwnerEngine.suspendedPackages(context).isNotEmpty()) restoreAfterBoot(context)
 }

 fun restoreAfterBoot(context: Context) {
  DeviceOwnerEngine.restoreAfterBoot(context)?.let { FocusForegroundService.start(context, it) }
 }
}
