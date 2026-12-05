package dev.agussuhardi.dayora

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager

fun suspensionDuration(until:Long,now:Long):Long? = (until-now).takeIf{it in 1..86_400_000L}
fun safeSuspendTargets(requested:Set<String>,own:String,critical:Set<String>) = requested.filterTo(sortedSetOf()){it.isNotBlank()&&it!=own&&it !in critical}

/** All policy mutations share one monitor; receivers/services run in the default process. */
object DeviceOwnerEngine {
 const val ACTION_RELEASE = "dev.agussuhardi.dayora.RELEASE_SUSPENDED_PACKAGES"
 private const val ADMIN = "dev.agussuhardi.dayora.DayoraDeviceAdminReceiver"
 private const val RECEIVER = "dev.agussuhardi.dayora.FocusPolicyReceiver"
 private const val TRACKED="tracked"
 private const val DEADLINE="deadlineElapsed"
 private const val FOCUS_UNTIL="focusUntil"
 private const val FOCUS_PACKAGES="focusPackages"
 private const val MESSAGE="message"
 // Device-protected journal permits release before first unlock after reboot.
 private fun prefs(c:Context)=c.createDeviceProtectedStorageContext().getSharedPreferences("device-owner-focus",Context.MODE_PRIVATE)
 private fun admin(c:Context)=ComponentName(c, ADMIN)
 private fun dpm(c:Context)=c.getSystemService(DevicePolicyManager::class.java)
 fun isOwner(c:Context)=dpm(c)?.isDeviceOwnerApp(c.packageName) == true
 fun exactAlarmsAllowed(c:Context)=Build.VERSION.SDK_INT<31||c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
 fun suspendedPackages(c:Context)=tracked(c)
 fun status(c:Context)=if(isOwner(c))"Device owner · system suspension mode" else "Standard mode · Accessibility fallback"
 fun details(c:Context)=prefs(c).getString(MESSAGE,"").orEmpty()
 private fun message(c:Context,text:String){prefs(c).edit().putString(MESSAGE,text).commit()}
 private fun tracked(c:Context)=prefs(c).getStringSet(TRACKED,emptySet()).orEmpty().toSet()

 @Synchronized fun apply(c:Context,requested:Set<String>,until:Long):Boolean {
  if(!isOwner(c))return false // Profile owners deliberately excluded.
  if (requested.isEmpty()) {
   release(c, "No apps selected")
   return false
  }
  if(!prefs(c).edit().putLong(FOCUS_UNTIL,until).putStringSet(FOCUS_PACKAGES,requested.toSet()).commit()){
   release(c,"Cannot persist focus snapshot");return false
  }
  val duration=suspensionDuration(until,System.currentTimeMillis())
  if(duration==null){release(c,"Invalid or expired focus deadline (maximum 24 hours)");return false}
  val targets: Set<String>
  try{targets=safeSuspendTargets(requested,c.packageName,criticalPackages(c))}
  catch(e:Exception){release(c,"Cannot resolve critical apps: ${e.javaClass.simpleName}");return false}
  val p=prefs(c)
  val previous=tracked(c)
  val journal=previous+targets
  // Write-ahead union includes uncertain outcomes from interrupted Binder calls.
  if(!p.edit().putStringSet(TRACKED,journal).commit()){
   release(c,"Cannot persist suspension journal");return false
  }
  val deadline=SystemClock.elapsedRealtime()+duration
  // Existing release alarms remain valid until replacement is accepted by Android.
  if(!schedule(c,deadline) || !scheduleBackup(c,deadline)){
   release(c,"System suspension disabled: exact release alarm unavailable");return false
  }
  if(!p.edit().putLong(DEADLINE,deadline).commit()){
   release(c,"Cannot persist release deadline");return false
  }
  val removed=previous-targets
  val releaseFailed=change(c,removed,false)
  if(releaseFailed.isNotEmpty()){
   release(c,"Could not reconcile removed packages; releasing all");return false
  }
  val refused=change(c,targets,true)
  // Refused/exception packages remain journaled: release them too on expiry.
  val accepted=targets-refused
  val excluded=requested-targets
  message(c,buildString{
   append("Android accepted ${accepted.size} suspension(s).")
   if(excluded.isNotEmpty())append(" Safety excluded: ${excluded.sorted().joinToString()}.")
   if(refused.isNotEmpty())append(" Refused or failed (not confirmed suspended): ${refused.sorted().joinToString()}.")
  })
  return accepted.isNotEmpty()
 }

 /** Failed releases retain their journal and retry; never pretend an exception succeeded. */
 @Synchronized fun release(c:Context,reason:String="Emergency release") {
  val p=prefs(c);val packages=tracked(c)
  // Invalidate resumable intent before release, including failed-release retries.
  if(!p.edit().remove(FOCUS_UNTIL).remove(FOCUS_PACKAGES).commit()){
   android.util.Log.e("DayoraFocus","Cannot clear focus snapshot")
  }
  val remaining=if(packages.isEmpty())emptySet() else if(isOwner(c))change(c,packages,false) else packages
  if(remaining.isEmpty()){
   if(p.edit().remove(TRACKED).remove(DEADLINE).putString(MESSAGE,reason).commit())cancelAlarm(c)
   else scheduleRetry(c)
  }else{
   p.edit().putStringSet(TRACKED,remaining).remove(DEADLINE).putString(MESSAGE,"$reason. RELEASE FAILED; reopen Dayora/reboot and retry: ${remaining.sorted().joinToString()}").commit()
   scheduleRetry(c)
  }
 }

 @Synchronized fun onAlarm(c:Context) {
  val deadline=prefs(c).getLong(DEADLINE,0)
  // An already-delivered old alarm must not release a newer session early.
  if(deadline>SystemClock.elapsedRealtime() && prefs(c).getLong(FOCUS_UNTIL, 0) > System.currentTimeMillis()) {
   if(!schedule(c,deadline))release(c,"Release alarm unavailable")
  }else release(c,"Focus expired")
 }

 @Synchronized fun isCurrent(c: Context, requested: Set<String>, until: Long): Boolean {
  val journal = prefs(c)
  val old = journal.getLong(FOCUS_UNTIL, 0)
  val now = System.currentTimeMillis()
  return old > now && kotlin.math.abs(until - old) < 2_000 &&
   journal.getLong(DEADLINE, 0) > SystemClock.elapsedRealtime() &&
   journal.getStringSet(FOCUS_PACKAGES, emptySet()) == requested
 }

 @Synchronized fun restoreAfterBoot(c: Context): Long? {
  val journal = prefs(c)
  val until = journal.getLong(FOCUS_UNTIL, 0)
  val packages = journal.getStringSet(FOCUS_PACKAGES, emptySet()).orEmpty()
  if (until <= System.currentTimeMillis() || packages.isEmpty()) {
   if (tracked(c).isNotEmpty()) release(c, "Focus expired")
   return null
  }
  if (!isOwner(c)) return null
  apply(c, packages, until)
  return until
 }

 @Synchronized fun releaseIfTracked(c: Context, reason: String) {
  if (tracked(c).isNotEmpty()) release(c, reason)
 }

 private fun change(c:Context,packages:Set<String>,suspend:Boolean):Set<String> {
  if(packages.isEmpty())return emptySet()
  return try{checkNotNull(dpm(c)).setPackagesSuspended(admin(c),packages.toTypedArray(),suspend).toSet()}
  catch(e:Exception){android.util.Log.e("DayoraFocus","Package policy failed; suspend=$suspend",e);packages}
 }
 private fun alarmIntent(c:Context, requestCode: Int = 7)=PendingIntent.getBroadcast(c,requestCode,Intent(ACTION_RELEASE).setClassName(c, RECEIVER),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
 private fun schedule(c:Context,elapsed:Long):Boolean = try{
  val alarm=c.getSystemService(AlarmManager::class.java)
  if(Build.VERSION.SDK_INT>=31&&!alarm.canScheduleExactAlarms())false
  else {alarm.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,elapsed,alarmIntent(c));true}
 }catch(e:Exception){false}
 // Android cancels exact alarms if the user revokes their grant. Keep a second,
 // inexact release request so the device can recover without reopening Dayora.
 private fun scheduleBackup(c: Context, elapsed: Long): Boolean = try {
  c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
   AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, alarmIntent(c, 8),
  )
  true
 } catch (error: Exception) {
  android.util.Log.e("DayoraFocus", "Backup release alarm unavailable", error)
  false
 }
 private fun scheduleRetry(c:Context){
  val next=SystemClock.elapsedRealtime()+60_000
  if(!schedule(c,next))try{c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,next,alarmIntent(c))}catch(e:Exception){android.util.Log.e("DayoraFocus","Release retry unavailable",e)}
 }
 private fun cancelAlarm(c: Context) {
  val alarm = c.getSystemService(AlarmManager::class.java)
  alarm.cancel(alarmIntent(c))
  alarm.cancel(alarmIntent(c, 8))
 }

 private fun criticalPackages(c:Context):Set<String> {
  val pm=c.packageManager
  val result=mutableSetOf(c.packageName,"android","com.android.settings","com.android.systemui","com.android.phone","com.android.providers.telephony","com.google.android.permissioncontroller","com.android.permissioncontroller")
  // Conservative ceiling: no preinstalled/system apps, including OEM emergency components.
  // ponytail: system apps excluded; relax only with an audited device-specific allowlist.
  pm.getInstalledApplications(0).filter{it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0}.forEach{result.add(it.packageName)}
  listOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),Intent(Intent.ACTION_DIAL,android.net.Uri.parse("tel:911")),Intent(Settings.ACTION_SETTINGS)).forEach{intent->
   pm.queryIntentActivities(intent,PackageManager.MATCH_DEFAULT_ONLY).forEach{result.add(it.activityInfo.packageName)}
   pm.resolveActivity(intent,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.let(result::add)
  }
  c.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(result::add)
  (dpm(c)?.activeAdmins?:emptyList()).forEach{result.add(it.packageName)}
  // Unknown/uninstalled/invisible packages are not eligible.
  prefs(c) // Ensure journal storage is available before package operations.
  return result
 }
}
