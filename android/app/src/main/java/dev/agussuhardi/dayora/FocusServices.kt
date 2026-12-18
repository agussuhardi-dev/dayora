package dev.agussuhardi.dayora

import android.accessibilityservice.AccessibilityService
import android.app.*
import android.content.*
import android.os.IBinder
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import android.widget.Toast
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

const val FOCUS_NOTIFICATION_CHANNEL="focus"
private const val PHASE_NOTIFICATION_CHANNEL="focus_phase"
private const val NOTIFICATION=42
private const val PHASE_NOTIFICATION=43
private fun focusPrefs(c:Context)=c.getSharedPreferences("focus",Context.MODE_PRIVATE)
private fun hasFocusTimer(c:Context)=focusPrefs(c).contains("timerTitle")
private const val BLOCK_REFRESH_INTERVAL_MS=5_000L

internal suspend fun Repository.watchFocusForBlocking(stillVisible:()->Boolean = {true}) {
 while(authenticated.value&&stillVisible()) {
  try{withTimeoutOrNull(8_000){refreshFocus(minimumIntervalMillis=BLOCK_REFRESH_INTERVAL_MS)}}
  catch(e:CancellationException){throw e}
  catch(e:Exception){android.util.Log.d("DayoraFocus","Blocking focus refresh unavailable",e)}
  delay(BLOCK_REFRESH_INTERVAL_MS)
 }
}

@Suppress("DEPRECATION") // Own-app services remain queryable on Android O+.
fun focusNotificationStatus(c:Context):String {
 val manager=c.getSystemService(NotificationManager::class.java)
 val channel=if(Build.VERSION.SDK_INT>=26) manager.getNotificationChannel(FOCUS_NOTIFICATION_CHANNEL) else null
 val permission=Build.VERSION.SDK_INT<33||c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED
 val active=c.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE).any{it.service.className==FocusForegroundService::class.java.name&&it.foreground}
 val importance=when(channel?.importance){NotificationManager.IMPORTANCE_NONE->"Blocked";NotificationManager.IMPORTANCE_MIN->"Minimum";NotificationManager.IMPORTANCE_LOW->"Low (silent)";NotificationManager.IMPORTANCE_DEFAULT->"Default";NotificationManager.IMPORTANCE_HIGH->"High";else->"Not created"}
 val visibility=when(channel?.lockscreenVisibility){NotificationCompat.VISIBILITY_PUBLIC->"Public";NotificationCompat.VISIBILITY_PRIVATE->"Content hidden";NotificationCompat.VISIBILITY_SECRET->"Hidden";else->"System default / unknown"}
 return "Notification permission: ${if(permission)"Granted / not required" else "Denied"}\nApp notifications: ${if(manager.areNotificationsEnabled())"Enabled" else "Disabled"}\nFocus channel: $importance\nChannel lock-screen visibility: $visibility\nForeground service: ${if(active)"Active" else "Inactive"}"
}
fun focusNotificationSettingsIntent(c:Context)=if(Build.VERSION.SDK_INT>=26) Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,c.packageName).putExtra(Settings.EXTRA_CHANNEL_ID,FOCUS_NOTIFICATION_CHANNEL) else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:${c.packageName}"))
private const val CHANNEL=FOCUS_NOTIFICATION_CHANNEL
fun ensureFocusNotificationChannel(c:Context){
 if(Build.VERSION.SDK_INT>=26){
  val manager=c.getSystemService(NotificationManager::class.java)
  // Existing channels belong to the user; never recreate to evade their settings.
  if(manager.getNotificationChannel(PHASE_NOTIFICATION_CHANNEL)==null)manager.createNotificationChannel(NotificationChannel(PHASE_NOTIFICATION_CHANNEL,"Focus phase changes",NotificationManager.IMPORTANCE_DEFAULT).apply{description="Sound when focus or break phases change";lockscreenVisibility=Notification.VISIBILITY_PUBLIC})
  if(manager.getNotificationChannel(CHANNEL)==null)manager.createNotificationChannel(NotificationChannel(CHANNEL,"Focus timer",NotificationManager.IMPORTANCE_LOW).apply{description="Ongoing focus countdown";lockscreenVisibility=Notification.VISIBILITY_PUBLIC})
 }
}
fun activeFocus(c:Context)=focusPrefs(c).getBoolean("blockedEnabled",false)&&focusPrefs(c).getLong("blockedUntil",0)>System.currentTimeMillis()
fun focusRemaining(c:Context)=(focusPrefs(c).getLong("blockedUntil",0)-System.currentTimeMillis()).coerceAtLeast(0)
fun focusDuration(c:Context)=focusPrefs(c).getLong("blockedDuration",0)
fun setFocusBlock(c:Context,enabled:Boolean,until:Long=0,duration:Long=0){focusPrefs(c).edit().putBoolean("blockedEnabled",enabled).putLong("blockedUntil",if(enabled)until else 0).putLong("blockedDuration",if(enabled)duration.coerceAtLeast(0) else 0).commit();if(!enabled)DeviceOwnerFocus.release(c,"focus disabled")}
fun notifyFocusPhase(c:Context,sessionId:String,phase:String,count:Int){
 val prefs=focusPrefs(c);val key="$sessionId:$phase:$count";if(prefs.getString("lastPhaseNotification",null)==key)return
 val title=when(phase){"FOCUS"->"Focus started";"SHORT_BREAK"->"Short break started";"LONG_BREAK"->"Long break started";else->return}
 val open=PendingIntent.getActivity(c,0,Intent(c,MainActivity::class.java).putExtra("openToday",true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
 ensureFocusNotificationChannel(c)
 val notification=NotificationCompat.Builder(c,PHASE_NOTIFICATION_CHANNEL).setSmallIcon(R.drawable.ic_notification).setColor(0xFF7561D8.toInt()).setContentIntent(open).setAutoCancel(true).setContentTitle(title).setContentText(if(phase=="FOCUS")"Focus session $count" else "Time to take a break").build()
 c.getSystemService(NotificationManager::class.java).notify(PHASE_NOTIFICATION,notification);prefs.edit().putString("lastPhaseNotification",key).apply()
}

class FocusForegroundService:Service(){
 private val focusScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
 override fun onBind(intent:Intent?):IBinder?=null
 override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
  if(keepBackgroundService(hasFocusTimer(this),focusPrefs(this).getBoolean("alwaysBackground",false))){startForeground(NOTIFICATION,notification());return START_STICKY}
  stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY
 }
 private fun notification():Notification {
  val prefs=focusPrefs(this)
  val title=prefs.getString("timerTitle",null)
  val detail=prefs.getString("timerDetail",null)
  val end=prefs.getLong("timerEnd",0)
  val duration=prefs.getLong("timerDuration",0)
  val countUp=prefs.getBoolean("timerCountUp",false)
  val running=end>System.currentTimeMillis()
  val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).putExtra("openToday",true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  return NotificationCompat.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notification).setColor(0xFF7561D8.toInt()).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true).setShowWhen(running)
   .setContentTitle(title?:"Dayora running in background")
   .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setCategory(NotificationCompat.CATEGORY_STATUS)
   .setContentText(detail?:if(title!=null)"Tap to open Dayora" else "Change background mode in Settings")
   .apply{if(running){setWhen(if(countUp)end-duration else end).setUsesChronometer(true).setChronometerCountDown(!countUp)}}.build()
 }
 override fun onCreate(){
  super.onCreate()
  ensureFocusNotificationChannel(this)
  focusScope.launch {
   val repository=Repository.get(applicationContext)
   while(isActive){
    delay(10_000)
    if(repository.isForeground||!repository.authenticated.value)continue
    try{withTimeoutOrNull(8_000){repository.refreshFocus()}}
    catch(e:CancellationException){throw e}
    catch(e:Exception){android.util.Log.w("DayoraFocus","Background focus refresh failed",e)}
   }
  }
 }
 override fun onDestroy(){focusScope.cancel();super.onDestroy()}
 companion object {
  fun configureBackground(c:Context,enabled:Boolean){
   val prefs=focusPrefs(c);val previous=prefs.getBoolean("alwaysBackground",false)
   prefs.edit().putBoolean("alwaysBackground",enabled).apply()
   try{if(enabled||hasFocusTimer(c))c.startForegroundService(Intent(c,FocusForegroundService::class.java)) else c.stopService(Intent(c,FocusForegroundService::class.java))}
   catch(e:Exception){prefs.edit().putBoolean("alwaysBackground",previous).apply();throw e}
  }
  fun refresh(c:Context){
   try{if(keepBackgroundService(hasFocusTimer(c),focusPrefs(c).getBoolean("alwaysBackground",false)))c.startForegroundService(Intent(c,FocusForegroundService::class.java)) else c.stopService(Intent(c,FocusForegroundService::class.java))}
   catch(e:IllegalStateException){android.util.Log.w("DayoraFocus","Background service start restricted",e)}
   catch(e:SecurityException){android.util.Log.w("DayoraFocus","Foreground service unavailable",e)}
  }
  fun start(c:Context,end:Long){track(c,"Focus in progress",end,(end-System.currentTimeMillis()).coerceAtLeast(0),false,true)}
  fun deadline(c:Context)=focusPrefs(c).getLong("timerEnd",0)
  fun track(c:Context,title:String,end:Long,duration:Long,countUp:Boolean,blocking:Boolean,detail:String?=null){
   val prefs=focusPrefs(c)
   prefs.edit().putString("timerTitle",title).putString("timerDetail",detail).putLong("timerEnd",end)
    .putLong("timerDuration",duration).putBoolean("timerCountUp",countUp).apply()
   val block=blocking&&end>System.currentTimeMillis()
   setFocusBlock(c,block,end,duration)
   if(block)DeviceOwnerFocus.apply(c,prefs.getStringSet("blocked",emptySet()).orEmpty(),end)
   refresh(c)
  }
  fun stop(c:Context){
   focusPrefs(c).edit().remove("timerTitle").remove("timerDetail").remove("timerEnd").remove("timerDuration").remove("timerCountUp").apply()
   setFocusBlock(c,false)
   refresh(c)
  }
 }
}
class FocusBlockerService:AccessibilityService(){
 private var lastFeatureBlockAt:Long?=null
 private var featurePackage=""
 private var lastBlockedPackage=""
 private var lastBlockAt=0L
 private var foregroundPackage=""
 private var sessionPackage=""
 private var sessionStarted=0L
 private val handler=Handler(Looper.getMainLooper())
 private val policyScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
 private lateinit var repository:Repository
 private lateinit var usage:ActivityUsage
 private lateinit var blocking:ActivityBlocking
 private lateinit var featureUsage:FeatureUsageQuota
 private var policyJob:Job?=null
 private var focusWatch:Job?=null
 private var watchedPackage:String?=null
 private var lastBrowserPackage: String? = null
 private var lastPackageIsBrowser = false

 private fun handlesWebAddresses(app: String): Boolean {
  if (lastBrowserPackage != app) {
   val browserIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https:"))
    .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app)
   lastPackageIsBrowser = packageManager.queryIntentActivities(browserIntent, 0).isNotEmpty()
   lastBrowserPackage = app
  }
  return lastPackageIsBrowser
 }

 @Suppress("DEPRECATION")
 private val browserSample = object : Runnable {
  override fun run() {
   val screenIsAvailable = screenAvailable()
   val root = if (screenIsAvailable && usage.tracking()) rootInActiveWindow else null
   val rootApp = root?.packageName?.toString()
   val window = root?.window
   val applicationWindow = try {
    window?.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
   } finally { window?.recycle() }
   val app = when {
    applicationWindow -> rootApp
    root == null && screenIsAvailable -> foregroundPackage.takeIf(String::isNotBlank)
    else -> null
   }
   val confirmedWindow = applicationWindow || (root == null && screenIsAvailable && !app.isNullOrBlank())
   val page = try { if (root != null && app != null && handlesWebAddresses(app)) root.browserPage(app) else null }
   finally { root?.recycle() }
   val now = System.currentTimeMillis()
   policyScope.launch { usage.observeForeground(app, page, now, confirmedWindow) }
   handler.postDelayed(this, 5_000)
  }
 }
 private val recheck=Runnable{checkForeground()}
 private val checkFeature=Runnable{checkForegroundFeature()}
 private val checkFeatureSchedule=Runnable{checkForeground()}
 private val preferenceListener=SharedPreferences.OnSharedPreferenceChangeListener{_,key->
  if(key=="blockedEnabled"||key=="blockedUntil"||key=="blocked")scheduleForegroundCheck()
 }
 private val screenListener=object:BroadcastReceiver(){
  override fun onReceive(context:Context,intent:Intent) {
   if (::usage.isInitialized) {
    handler.removeCallbacks(browserSample)
    handler.post(browserSample)
   }
   scheduleForegroundCheck()
  }
 }
 override fun onServiceConnected(){
  super.onServiceConnected()
  isConnected = true
  if(::repository.isInitialized)return
  repository=Repository.get(applicationContext)
  usage=repository.activityUsage
  handler.post(browserSample)
  blocking=ActivityBlocking(this,usage)
  featureUsage=FeatureUsageQuota(getSharedPreferences("feature-usage",Context.MODE_PRIVATE))
  focusPrefs(this).registerOnSharedPreferenceChangeListener(preferenceListener)
  ContextCompat.registerReceiver(this,screenListener,IntentFilter().apply {
   addAction(Intent.ACTION_SCREEN_ON)
   addAction(Intent.ACTION_SCREEN_OFF)
   addAction(Intent.ACTION_USER_PRESENT)
  },ContextCompat.RECEIVER_NOT_EXPORTED)
  policyScope.launch { usage.policyChanges.collect { scheduleForegroundCheck() } }
  policyScope.launch { repository.authenticated.collect { scheduleForegroundCheck() } }
  try{PushSyncWorker.enqueue(this,false)}catch(e:Exception){android.util.Log.w("DayoraFocus","Initial sync enqueue failed",e)}
 }
 override fun onUnbind(intent: Intent?): Boolean {
  isConnected = false
  return super.onUnbind(intent)
 }
 override fun onDestroy(){
  focusPrefs(this).unregisterOnSharedPreferenceChangeListener(preferenceListener)
  if(::repository.isInitialized){
   featureUsage.foreground("","",SystemClock.elapsedRealtime(),System.currentTimeMillis())
   unregisterReceiver(screenListener)
  }
  isConnected = false
  handler.removeCallbacksAndMessages(null);policyScope.cancel();super.onDestroy()
 }
 override fun onAccessibilityEvent(event:AccessibilityEvent){
  val eventPackage=event.packageName?.toString()
  if (::usage.isInitialized && (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
    event.eventType == AccessibilityEvent.TYPE_VIEW_SELECTED)) {
   handler.removeCallbacks(browserSample)
   handler.postDelayed(browserSample, 250)
  }
  when(event.eventType){
   AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> checkForeground(eventPackage)
   AccessibilityEvent.TYPE_WINDOWS_CHANGED -> scheduleForegroundCheck()
   AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
    if(!eventPackage.isNullOrBlank()&&eventPackage!=foregroundPackage)checkForeground(eventPackage)
    if(eventPackage==featurePackage)scheduleFeatureCheck()
   }
   AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SELECTED ->
    if(eventPackage==featurePackage)scheduleFeatureCheck()
  }
 }
 private fun scheduleForegroundCheck(){
  handler.removeCallbacks(recheck)
  handler.post(recheck)
 }
 @Suppress("DEPRECATION")
 private fun activeWindowPackage():String? {
  val root=rootInActiveWindow?:return null
  return try{root.packageName?.toString()}finally{root.recycle()}
 }
 private fun screenAvailable()=getSystemService(PowerManager::class.java).isInteractive&&
  !getSystemService(KeyguardManager::class.java).isKeyguardLocked

 private fun scheduleFeatureCheck(){
  if(featurePackage.isNotEmpty()&&!handler.hasCallbacks(checkFeature))handler.postDelayed(checkFeature,180)
 }

 private fun checkForegroundFeature(){
  handler.removeCallbacks(checkFeature)
  val elapsed=SystemClock.elapsedRealtime()
  val now=System.currentTimeMillis()
  if(!repository.authenticated.value||!screenAvailable()||featurePackage.isEmpty()){
   featureUsage.foreground("","",elapsed,now)
   return
  }
  val app=featurePackage
  featureUsage.foreground(repository.owner,app,elapsed,now)
  val rules=blocking.featureRulesFor(app)
  val timestamp=java.time.Instant.ofEpochMilli(now)
  val timedBlocks=rules.mapNotNull { (feature,rule) -> blocking.timeRuleReason(rule,timestamp)?.let { feature } }.toSet()
  val limits=rules.mapNotNull { (feature,rule) -> FeatureQuota.fromRule(rule)?.let { feature to it } }.groupBy({it.first},{it.second})
  if(timedBlocks.isEmpty()&&limits.isEmpty()){
   featureUsage.observe(null,emptyList(),elapsed,now)
   return
  }
  val root=rootInActiveWindow
  val feature=root?.let { visibleBlockedFeature(it,app,BlockableFeature.entries.filter { entry -> entry.app==app }) }
  val blocked=feature in timedBlocks
  val remaining=featureUsage.observe(feature,if(blocked)emptyList() else limits[feature].orEmpty(),elapsed,now)
  if(feature==null||!blocked&&(remaining==null||remaining>0)){
   if(remaining!=null)handler.postDelayed(checkFeature,remaining.coerceIn(150,5_000))
   return
  }
  if(lastFeatureBlockAt?.let{elapsed-it<650}==true){
   handler.postDelayed(checkFeature,650)
   return
  }
  lastFeatureBlockAt=elapsed
  if(performGlobalAction(GLOBAL_ACTION_BACK)||performGlobalAction(GLOBAL_ACTION_HOME)){
   policyScope.launch { usage.logBlocked(app,feature) }
   val message=if(blocked)"${feature.label} is blocked" else "${feature.label} · Time limit reached"
   Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
  }
 }

 private fun checkForeground(eventPackage:String?=null){
  if(!::blocking.isInitialized)return
  handler.removeCallbacks(recheck)
  handler.removeCallbacks(checkFeatureSchedule)
  policyJob?.cancel()
  if(!repository.authenticated.value||!screenAvailable()){
   foregroundPackage=""
   featurePackage=""
   handler.removeCallbacks(checkFeature)
   featureUsage.foreground("","",SystemClock.elapsedRealtime(),System.currentTimeMillis())
   watchFocus(null)
   return
  }
  val pkg=observedForegroundPackage(activeWindowPackage(),eventPackage,foregroundPackage)
  foregroundPackage=pkg
  if(pkg.isNotBlank()&&pkg!=packageName&&sessionPackage!=pkg){
   sessionPackage=pkg
   sessionStarted=System.currentTimeMillis()
  }
  val selected=shouldBlockPackage(true,pkg,packageName,repository.blockedPackages())
  val rules=blocking.rulesFor(pkg)
  val featureRules=blocking.featureRulesFor(pkg)
  featurePackage=pkg.takeIf{featureRules.isNotEmpty()}.orEmpty()
  featureUsage.foreground(repository.owner,pkg,SystemClock.elapsedRealtime(),System.currentTimeMillis())
  if(featurePackage.isEmpty()){
   handler.removeCallbacks(checkFeature)
   featureUsage.observe(null,emptyList(),SystemClock.elapsedRealtime(),System.currentTimeMillis())
  }
  if(featureRules.any{it.second.field("mode")=="SCHEDULE"}){
   handler.postDelayed(checkFeatureSchedule,60_000-System.currentTimeMillis()%60_000)
  }
  watchFocus(pkg.takeIf{selected||rules.any{it.field("mode")=="FOCUS"}||featureRules.any{it.second.field("mode")=="FOCUS"}})
  if(selected&&activeFocus(this)){
   handler.removeCallbacks(checkFeature)
   featureUsage.observe(null,emptyList(),SystemClock.elapsedRealtime(),System.currentTimeMillis())
   showBlockPage(pkg,null)
   return
  }
  scheduleFeatureCheck()
  if(rules.isEmpty())return
  val started=sessionStarted
  policyJob=policyScope.launch {
   val reason=try{blocking.reason(pkg,started)}catch(e:CancellationException){throw e}catch(e:Exception){
    android.util.Log.w("DayoraFocus","Activity rule could not be evaluated",e);null
   }
   if(pkg!=foregroundPackage)return@launch
   if(reason!=null)showBlockPage(pkg,reason)
   else handler.postDelayed(recheck,1000)
  }
 }
 private fun watchFocus(target:String?){
  if(target==watchedPackage&&(target==null||focusWatch?.isActive==true))return
  focusWatch?.cancel()
  watchedPackage=target
  focusWatch=target?.let { expected ->
   policyScope.launch {
    repository.watchFocusForBlocking {
     val sameWindow=screenAvailable()&&observedForegroundPackage(activeWindowPackage(),null,foregroundPackage)==expected
     // Retry the local block if Android left the same app visible after the previous launch.
     if(!sameWindow||activeFocus(this@FocusBlockerService))scheduleForegroundCheck()
     sameWindow
    }
   }
  }
 }
 private fun showBlockPage(expected:String,reason:String?){
  if(!screenAvailable())return
  if((reason==null||reason==BLOCKED_DURING_FOCUS)&&!activeFocus(this))return
  val pkg=observedForegroundPackage(activeWindowPackage(),null,foregroundPackage)
  if(pkg!=expected)return
  val now=SystemClock.elapsedRealtime()
  if(pkg==lastBlockedPackage&&now-lastBlockAt<500)return
  lastBlockedPackage=pkg;lastBlockAt=now
  policyScope.launch { usage.logBlocked(pkg) }
  android.util.Log.i("DayoraFocus","Block activation package=$pkg")
  try{startActivity(Intent(this,FocusBlockActivity::class.java).putExtra("blockedPackage",pkg).putExtra("activityRule",reason).putExtra("activityStarted",sessionStarted)
   .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))}
  catch(_:Exception){performGlobalAction(GLOBAL_ACTION_HOME);Toast.makeText(this,reason?:"This app is blocked while Dayora focus is active.",Toast.LENGTH_LONG).show()}
 }
 override fun onInterrupt(){}
 companion object {
  @Volatile
  var isConnected: Boolean = false
   private set

  fun enabled(c: Context): Boolean {
   if (isConnected) return true
   val am = c.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
   if (am != null) {
    val active = am.getEnabledAccessibilityServiceList(
     android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
    ).any {
     val si = it.resolveInfo?.serviceInfo
     si != null && si.packageName == c.packageName && si.name == FocusBlockerService::class.java.name
    }
    if (active) return true
   }
   val component = ComponentName(c, FocusBlockerService::class.java)
   return Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    .orEmpty()
    .split(':')
    .any { ComponentName.unflattenFromString(it) == component }
  }
 }
}
