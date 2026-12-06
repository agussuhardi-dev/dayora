package dev.agussuhardi.dayora

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.util.Base64
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await

@Entity(primaryKeys=["owner","kind","id"])
data class Record(val owner:String,val kind:String,val id:String,val json:String,val pending:Boolean=false,val deleted:Boolean=false,@ColumnInfo(defaultValue="0") val uploaded:Boolean=false)
@Entity data class Operation(@PrimaryKey val id:String=UUID.randomUUID().toString(),val owner:String,val kind:String,val recordId:String,val method:String,val path:String,val body:String,val state:String="pending")
@Dao interface Store {
 @Query("SELECT * FROM Record WHERE owner=:owner AND kind=:kind AND deleted=0") suspend fun list(owner:String,kind:String):List<Record>
 @Query("SELECT * FROM Record WHERE owner=:owner AND kind=:kind AND pending=1") suspend fun pending(owner:String,kind:String):List<Record>
 @Query("UPDATE Record SET pending=1 WHERE owner=:owner AND kind=:kind AND deleted=0") suspend fun markPending(owner:String,kind:String)
 @Query("UPDATE Record SET pending=1 WHERE owner=:owner AND kind=:kind AND uploaded=1 AND deleted=0") suspend fun markUploadedPending(owner:String,kind:String)
 @Query("SELECT * FROM Record WHERE owner=:owner AND kind=:kind AND id=:id") suspend fun get(owner:String,kind:String,id:String):Record?
 @Query("DELETE FROM Record WHERE owner=:owner AND kind=:kind") suspend fun deleteKind(owner:String,kind:String)
 @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(record:Record)
 @Insert suspend fun enqueue(operation:Operation)
 @Query("SELECT * FROM Operation WHERE owner=:owner ORDER BY rowid") suspend fun queue(owner:String):List<Operation>
 @Query("DELETE FROM Operation WHERE id=:id") suspend fun remove(id:String)
 @Query("UPDATE Operation SET state=:state WHERE id=:id") suspend fun state(id:String,state:String)
 @Query("DELETE FROM Record WHERE owner=:owner AND kind IN ('activity-browser','activity-foreground') AND CAST(id AS INTEGER) <= :through")
 suspend fun deleteActivitySamplesBefore(owner:String,through:Long)
 @Query("DELETE FROM Record WHERE owner=:owner AND kind=:kind AND id=:id") suspend fun delete(owner:String,kind:String,id:String)
}
private val DATABASE_MIGRATION_1_2=object:Migration(1,2){
 override fun migrate(db:SupportSQLiteDatabase){db.execSQL("ALTER TABLE Record ADD COLUMN uploaded INTEGER NOT NULL DEFAULT 0")}
}
private val DATABASE_MIGRATION_2_3=object:Migration(2,3){
 override fun migrate(db:SupportSQLiteDatabase){}
}
@androidx.room.Database(entities=[Record::class,Operation::class],version=3,exportSchema=false) abstract class Database:RoomDatabase(){abstract fun store():Store}

class Vault(context:Context) {
 private val prefs=context.getSharedPreferences("session",Context.MODE_PRIVATE)
 private fun key():SecretKey { val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}; return (ks.getKey("dayora",null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{init(KeyGenParameterSpec.Builder("dayora",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())}.generateKey() }
 fun save(value:String){val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());prefs.edit().putString("value",Base64.encodeToString(cipher.iv+cipher.doFinal(value.toByteArray()),Base64.NO_WRAP)).commit()}
 fun load():String = try {val bytes=Base64.decode(prefs.getString("value","")!!,Base64.NO_WRAP);val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)));String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)))}catch(_:Exception){"{}"}
}
class HttpFailure(val status:Int,message:String):Exception(message)
class Repository private constructor(val context:Context) {
 companion object { @Volatile private var instance:Repository?=null; fun get(context:Context)=instance?:synchronized(this){instance?:Repository(context.applicationContext).also{instance=it}} }
 private val vault=Vault(context)
 @Volatile private var session=JSONObject(vault.load())
 val owner get()=session.optString("owner")
 val origin get()=session.optString("origin")
 val authenticated=MutableStateFlow(owner.isNotEmpty()&&!sessionExpired(session))
 val message=MutableStateFlow("")
 val pushStatus=MutableStateFlow("")
 val changed=MutableStateFlow(0)
 val workspaceChanges=MutableStateFlow(0)
 val runningCounter=MutableStateFlow<String?>(null)
 val appearance=MutableStateFlow("system" to "#7561d8")
 val db=Room.databaseBuilder(context,Database::class.java,"dayora.db").addMigrations(DATABASE_MIGRATION_1_2,DATABASE_MIGRATION_2_3).build()
 internal val activityUsage by lazy { ActivityUsage(this) }
 internal val sleepDetection by lazy { SleepDetection(this) }
 private val client=OkHttpClient.Builder().followRedirects(false).build()
 private val syncMutex=Mutex()
 @Volatile var focusClockOffsetMs=0L
  private set
 fun focusNowMs()=System.currentTimeMillis()+focusClockOffsetMs
 private val focusMutex=Mutex()
 private var lastFocusFetchSession:JSONObject?=null
 private var lastFocusFetchElapsed=0L
 private val focusScope=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+Dispatchers.IO)
 @Volatile var isForeground=false
  private set
 private var foregroundRefresh:kotlinx.coroutines.Job?=null
 @Volatile private var appliedFocusState:String?=null
 private val activityMutex=Mutex()
 private var lastActivitySession:JSONObject?=null
 private var lastActivityElapsed=0L

 fun setForeground(value:Boolean){
  isForeground=value
  foregroundRefresh?.cancel()
  if(value){
   recordSessionActivity()
   sleepDetection.schedule()
   if (authenticated.value && (activityUsage.tracking() || activityUsage.syncing())) {
    focusScope.launch {
     try { activityUsage.refresh() }
     catch (e: CancellationException) { throw e }
     catch (e: Exception) { android.util.Log.w("DayoraActivity", "Foreground Activity refresh will retry", e) }
    }
   }
   foregroundRefresh=focusScope.launch {
    var restoredService=false
    while(isActive){
     try{withTimeoutOrNull(8_000){
      refreshFocus()
      if(!restoredService&&authenticated.value){FocusForegroundService.refresh(context);restoredService=true}
     }}
     catch(e:CancellationException){throw e}
     catch(e:Exception){android.util.Log.w("DayoraFocus","Foreground refresh failed",e)}
     delay(10_000)
    }
   }
   schedule()
  }
 }
 fun recordSessionActivity(){
  if(!isForeground)return
  val current=session
  if(sessionExpired(current)){
   expireSession(current)
   return
  }
  if(!authenticated.value)return
  focusScope.launch {
   if(!activityMutex.tryLock())return@launch
   try{
    if(session!==current||!authenticated.value)return@launch
    val now=SystemClock.elapsedRealtime()
    if(lastActivitySession===current&&now-lastActivityElapsed<15_000)return@launch
    try{request("POST","/api/auth/activity",focused=true)}
    catch(e:HttpFailure){
     if(e.status!=403||session!==current)throw e
     csrf()
     if(session!==current)return@launch
     request("POST","/api/auth/activity",focused=true)
    }
    lastActivitySession=current
    lastActivityElapsed=now
   }catch(e:CancellationException){throw e}
   catch(e:Exception){android.util.Log.d("DayoraAuth","Could not confirm foreground session activity")}
   finally{activityMutex.unlock()}
  }
 }
 private fun sessionExpired(value:JSONObject):Boolean {
  val expiresAt=value.optLong("sessionExpiresAt",0)
  return expiresAt>0&&System.currentTimeMillis()>=expiresAt
 }
 private fun clearSession(current:JSONObject):Boolean=synchronized(current){
  if(session!==current)return@synchronized false
  session=JSONObject().put("origin",current.optString("origin"))
  persist()
  authenticated.value=false
  runningCounter.value=null
  appliedFocusState=null
  pushPrefs.edit().remove("registeredToken").remove("registeredOwner").apply()
  FocusForegroundService.stop(context)
  true
 }
 private fun expireSession(current:JSONObject){
  if(clearSession(current))message.value="Session expired. Sign in to resume this account’s pending edits."
 }
 private fun persist(){vault.save(session.toString())}
 suspend fun request(method:String,path:String,body:String?=null,key:String?=null,focused:Boolean=false):String=withContext(Dispatchers.IO){
  require(path.startsWith("/api/"))
  val requestSession=session
  val request=Request.Builder().url(requestSession.optString("origin")+path).header("Cookie",requestSession.optString("cookies"))
  if(path=="/api/auth/login" || path=="/api/auth/android-qr/exchange"){
   val model=listOf(Build.MANUFACTURER,Build.MODEL).distinctBy{it.lowercase()}.joinToString(" ")
    .replace(Regex("[^ -~]")," ").trim().take(72).trim()
   if(model.isNotBlank())request.header("X-Dayora-Android-Model",model)
  }
  if(method!="GET"){request.header(requestSession.optString("csrfHeader","X-CSRF-TOKEN"),requestSession.optString("csrf"));if(key!=null)request.header("Idempotency-Key",key)}
  request.method(method,if(method=="GET")null else (body?:"{}").toRequestBody((if(path.endsWith("/login"))"application/x-www-form-urlencoded" else "application/json").toMediaType()))
  val call=client.newCall(request.build());if(focused)call.timeout().timeout(6,java.util.concurrent.TimeUnit.SECONDS)
  call.execute().use{response ->
   val headers=response.headers.values("Set-Cookie")
   if(headers.isNotEmpty())synchronized(requestSession){
    if(session===requestSession){
     val cookies=requestSession.optString("cookies").split("; ").filter{it.contains("=")}.associate{it.substringBefore("=") to it.substringAfter("=")}.toMutableMap()
     headers.mapNotNull{Cookie.parse(response.request.url,it)}.forEach{cookie->
      if(cookie.expiresAt<=System.currentTimeMillis())cookies.remove(cookie.name)
      else cookies[cookie.name]=cookie.value
      if(cookie.name=="SESSION")requestSession.put("sessionExpiresAt",cookie.expiresAt)
     }
     requestSession.put("cookies",cookies.entries.joinToString("; "){"${it.key}=${it.value}"})
     persist()
    }
   }
   val text=response.body.string()
   if(!response.isSuccessful){
    if(response.code==401&&authenticated.value)expireSession(requestSession)
    throw HttpFailure(response.code,"HTTP ${response.code}: ${text.take(200)}")
   }
   text
  }
 }
 suspend fun csrf(){
  val current=session
  val token=JSONObject(request("GET","/api/auth/csrf"))
  synchronized(current){
   check(session===current){"The signed-in account changed."}
   current.put("csrfHeader",token.getString("headerName")).put("csrf",token.getString("token"))
   persist()
  }
 }
 fun invalidateWorkspace(){workspaceChanges.update{it+1}}
 suspend fun workspaceMutation(method:String,path:String,body:JSONObject?=null){
  val account=owner
  check(account.isNotBlank()&&authenticated.value){"Sign in to continue."}
  csrf()
  check(account==owner&&authenticated.value){"The signed-in account changed."}
  request(method,path,body?.toString())
  if(account==owner)invalidateWorkspace()
 }
 suspend fun login(url:String,user:String,password:String,register:Boolean){
  require(url.startsWith("https://") && java.net.URI(url).host!=null){"Use an HTTPS backend URL"}
  val normalized=url.trimEnd('/')
  session=JSONObject().put("origin",normalized)
  csrf();if(register)request("POST","/api/auth/register",JSONObject().put("username",user).put("password",password).put("timezone",java.time.ZoneId.systemDefault().id).toString())
  request("POST","/api/auth/login","username=${java.net.URLEncoder.encode(user,"UTF-8")}&password=${java.net.URLEncoder.encode(password,"UTF-8")}")
  finishSignIn(normalized)
 }
 internal suspend fun loginByQr(code: AndroidSignInCode, onConfirmation: (String) -> Unit) {
  check(!authenticated.value) { "You are already signed in." }
  val verifier = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
  val body = JSONObject().put("challenge", code.challenge)
   .put("verifier", java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(verifier)).toString()
  session = JSONObject().put("origin", code.origin)
  val signedIn = withTimeoutOrNull(180_000) {
   csrf()
   var response = request("POST", "/api/auth/android-qr/exchange", body, focused = true)
   while (response.isNotEmpty()) {
    onConfirmation(JSONObject(response).getString("confirmation"))
    delay(3_000)
    response = request("POST", "/api/auth/android-qr/exchange", body, focused = true)
   }
   true
  } ?: false
  check(signedIn) { "The QR code expired. Open a new code on the web." }
  finishSignIn(code.origin)
 }
 private suspend fun finishSignIn(normalized: String) {
  csrf()
  // Origin is part of the account namespace: identical UUIDs on distinct servers never share records.
  val account=JSONObject(request("GET","/api/auth/me"))
  session.put("owner",normalized+"|"+account.getString("id")).put("sessionKey",account.optString("sessionKey"))
  persist();message.value="";authenticated.value=true;sleepDetection.resumeAfterSignIn();schedule()
 }
 suspend fun confirmRevokedSession(sessionKey:String){
  if(sessionKey.isBlank()||!authenticated.value)return
  val currentKey=session.optString("sessionKey")
  if(currentKey.isNotBlank()&&currentKey!=sessionKey)return
  try{request("GET","/api/auth/me",focused=true)}
  catch(e:HttpFailure){if(e.status!=401)throw e}
 }
 private val pushPrefs=context.getSharedPreferences("push",Context.MODE_PRIVATE)
 fun cachePushToken(token:String){pushPrefs.edit().putString("token",token).apply()}
 suspend fun registerPushToken(token:String=pushPrefs.getString("token",null).orEmpty()){
  val actual=token.ifBlank{
   runCatching{kotlinx.coroutines.withTimeoutOrNull(3_000){FirebaseMessaging.getInstance().token.await()}.orEmpty()}.onFailure{
    if(it is kotlinx.coroutines.CancellationException)throw it
    android.util.Log.w("DayoraPush","FCM token unavailable: ${it.javaClass.simpleName}");pushStatus.value="Push unavailable: could not obtain FCM token"
   }.getOrDefault("")
  }
  if(actual.isBlank()){if(pushStatus.value.isBlank())pushStatus.value="Push unavailable: no FCM token";return}
  cachePushToken(actual)
  if(!authenticated.value)return
  // ponytail: PUT on each sync repairs server-side token loss; add acknowledgement caching only if this becomes measurable.
  request("PUT","/api/push/token",JSONObject().put("token",actual).toString())
  pushPrefs.edit().putString("registeredToken",actual).putString("registeredOwner",owner).apply();pushStatus.value="Push enabled"
 }
 suspend fun refreshFocus(minimumIntervalMillis:Long=0){
  val updated=focusMutex.withLock {
   val current=session
   if(current===lastFocusFetchSession&&SystemClock.elapsedRealtime()-lastFocusFetchElapsed<minimumIntervalMillis)return@withLock false
   refreshFocusLocked().also {
    if(session===current&&authenticated.value){
     lastFocusFetchSession=current
     lastFocusFetchElapsed=SystemClock.elapsedRealtime()
    }
   }
  }
  if(updated)focusScope.launch{syncWear()}
 }
 private suspend fun refreshFocusLocked():Boolean{
  if(!authenticated.value)return false
  val account=owner
  val sent=System.currentTimeMillis()
  val snapshot=JSONObject(request("GET","/api/focus/status",focused=true))
  val now=System.currentTimeMillis()
  if(!authenticated.value||owner!=account)return false
  if(now>=sent)focusClockOffsetMs=focusClockOffset(snapshot.getLong("epochMillis"),sent,now)
  val current = snapshot.optJSONObject("current")
  val updated = applyFocusState(account,current,snapshot.optJSONObject("latest"))
  if (authenticated.value && owner == account) runningCounter.value = when {
   snapshot.optBoolean("habitCounterRunning") -> "habit"
   current?.optString("state") == "RUNNING" -> "focus"
   else -> null
  }
  return updated
 }
 private suspend fun applyFocusState(account:String,current:JSONObject?,latest:JSONObject?):Boolean{
  if(!authenticated.value||owner!=account)return false
  val state="$account|${current?.toString().orEmpty()}"
  val firstOrChanged=appliedFocusState!=state
  if(firstOrChanged){
   if(current==null)FocusForegroundService.stop(context) else updateFocusService(current)
   appliedFocusState=state
  }else if(current?.optString("state")=="RUNNING"){
   val end=focusDeadlineOnDevice(current)
   if(kotlin.math.abs(FocusForegroundService.deadline(context)-end)>1_000)updateFocusService(current)
  }
  val removedOrUpdated=db.withTransaction {
   val stale=db.store().list(account,"focus").filter{
    JSONObject(it.json).optString("state") in listOf("RUNNING","PAUSED") && it.id!=current?.optString("id")
   }
   stale.forEach{db.store().delete(account,"focus",it.id)}
   val value=current?:latest
   if(value==null)return@withTransaction stale.isNotEmpty()
   val id=value.getString("id")
   val json=value.toString()
   if(db.store().get(account,"focus",id)?.json==json)return@withTransaction stale.isNotEmpty()
   db.store().put(Record(account,"focus",id,json))
   true
  }
  if(removedOrUpdated)changed.value++
  return removedOrUpdated||firstOrChanged
 }
 suspend fun logout(){
  val current=session
  csrf()
  val token=pushPrefs.getString("token",null)
  if(token!=null){
   try{request("DELETE","/api/push/token",JSONObject().put("token",token).toString())}
   catch(e:CancellationException){throw e}
   catch(_:Exception){android.util.Log.d("DayoraAuth","Could not unregister push token before sign-out")}
  }
  if(session!==current)return
  request("POST","/api/auth/logout")
  if(clearSession(current))message.value=""
 }
 suspend fun list(kind:String)=db.store().list(owner,kind).map{JSONObject(it.json).put("_pending",it.pending)}
 suspend fun edit(kind:String,value:JSONObject,delete:Boolean=false){
  val account=owner;require(account.isNotEmpty());val id=value.optString("id").ifEmpty{UUID.randomUUID().toString()};val existing=db.store().get(account,kind,id)
  require(existing?.pending!=true){"Wait for this item’s pending edit to sync before editing again."}
  value.put("id",id)
  val create=existing==null&&!value.has("revision")&&!delete
  val route=if(kind=="settings")"/api/settings" else "/api/${if(kind=="focus")"focus" else kind}"+(if(create)"" else "/$id?baseRevision=${value.optLong("revision")}")
  val method=if(delete)"DELETE" else if(create&&kind!="settings")"POST" else "PUT"
  db.withTransaction{db.store().put(Record(account,kind,id,value.toString(),true,delete));db.store().enqueue(Operation(owner=account,kind=kind,recordId=id,method=method,path=route,body=value.toString()))};changed.value++;schedule()
 }
 fun schedule(){WorkManager.getInstance(context).enqueueUniqueWork("dayora-sync",ExistingWorkPolicy.APPEND_OR_REPLACE,OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())}
 suspend fun sync()=syncMutex.withLock{
  if(!authenticated.value)return@withLock;val account=owner
  refreshFocus()
  csrf();val actual=JSONObject(request("GET","/api/auth/me")).getString("id");check(account==origin+"|"+actual){"Account changed; refusing queued writes"}
  for(op in db.store().queue(account)){
   if(op.state!="pending")continue
   // Non-idempotent creates/actions cannot be replayed after an ambiguous network failure.
   val unsafe=op.method=="POST"&&op.kind!="tasks"
   if(unsafe)db.store().state(op.id,"uncertain")
   try{val response=request(op.method,op.path,op.body,if(op.kind=="tasks"&&op.method=="POST")op.recordId else null)
    db.withTransaction{db.store().delete(account,op.kind,op.recordId);if(response.isNotBlank()){val value=JSONObject(response);db.store().put(Record(account,op.kind,value.optString("id",op.recordId),value.toString()))};db.store().remove(op.id)}
   }catch(e:HttpFailure){if(e.status==401){if(unsafe)db.store().state(op.id,"pending");throw e};db.store().state(op.id,if(e.status==409)"conflict" else "error");message.value="${op.kind}: ${e.message}. Local edit retained; review Sync issues."}catch(e:Exception){if(unsafe)message.value="Uncertain ${op.kind} request retained. Review server before retrying.";throw e}
  }
  for(kind in listOf("workspaces","tasks","calendar","focus/history","settings")){
   val path=when(kind){"calendar"->"/api/calendar?from=${java.time.Instant.now()}&to=${java.time.Instant.now().plusSeconds(6*86400)}";"focus/history"->"/api/focus/history?since=${java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()}";else->"/api/$kind"}
   val values=mutableListOf<JSONObject>()
   if(kind=="tasks")values.addAll(taskPages())
   else {val raw=request("GET",path);if(kind=="settings")values.add(JSONObject(raw).put("id","settings")) else {val array=JSONArray(raw);for(i in 0 until array.length())values.add(array.getJSONObject(i))}}
   if(kind=="focus/history"){
    focusMutex.withLock {
     if(owner==account)db.withTransaction{
      for(value in values){
       if(value.optString("state") !in listOf("RUNNING","PAUSED")){
        val id=value.getString("id")
        val saved=db.store().get(account,"focus",id)
        if(saved==null||JSONObject(saved.json).optString("state") !in listOf("RUNNING","PAUSED"))
         db.store().put(Record(account,"focus",id,value.toString()))
       }
      }
     }
    }
   }else db.withTransaction {
    val ids=values.map{it.getString("id")}.toSet()
    db.store().list(account,kind).filter{!it.pending&&it.id !in ids}.forEach{db.store().delete(account,kind,it.id)}
    values.forEach{v->if(db.store().get(account,kind,v.getString("id"))?.pending!=true)db.store().put(Record(account,kind,v.getString("id"),v.toString()))}
   }
   if(kind=="settings")values.firstOrNull()?.optJSONObject("settings")?.optJSONObject("appearance")?.let{appearance.value=it.optString("theme","system") to it.optString("accent","#7561d8")}
  }
  changed.value++
  invalidateWorkspace()
  syncWear()
  runCatching{kotlinx.coroutines.withTimeoutOrNull(5_000){registerPushToken()}}.onFailure{if(it is kotlinx.coroutines.CancellationException)throw it;android.util.Log.w("DayoraPush","Token registration failed",it)}
 }
 suspend fun issues()=db.store().queue(owner).filter{it.state!="pending"}
 suspend fun discard(op:Operation){require(op.owner==owner);db.withTransaction{db.store().delete(owner,op.kind,op.recordId);db.store().remove(op.id)};sync()}
 private suspend fun syncWear(){
  try{kotlinx.coroutines.withTimeoutOrNull(5_000){WearBridge(context).syncConnected()}}
  catch(e:kotlinx.coroutines.CancellationException){throw e}
  catch(e:Exception){android.util.Log.w("DayoraWear","Watch sync failed",e)}
 }
 suspend fun focusAction(path:String,body:JSONObject=JSONObject()){
  focusMutex.withLock {
   val account=owner
   if(!authenticated.value)return@withLock
   try{
    csrf()
    val response=JSONObject(request("POST",path,body.toString(),focused=true))
    if(owner==account&&authenticated.value){
     val active=response.takeIf{it.optString("state") in listOf("RUNNING","PAUSED")}
     applyFocusState(account,active,response)
     if (runningCounter.value != "habit") runningCounter.value =
      if (active?.optString("state") == "RUNNING") "focus" else null
    }
   }catch(e:CancellationException){throw e}
   catch(e:Exception){
    // A failed response may have arrived after the server saved the action.
    focusScope.launch{try{refreshFocus()}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){}}
    throw e
   }
  }
  focusScope.launch{syncWear()}
  schedule()
 }
 private fun focusDeadlineOnDevice(value:JSONObject):Long {
  val since=java.time.Instant.parse(value.getString("runningSince")).toEpochMilli()
  return localFocusDeadline(since,value.optLong("durationSeconds"),value.optLong("activeDurationSeconds"),focusClockOffsetMs)
 }
 private fun updateFocusService(value:JSONObject){
  val state=value.optString("state")
  val phase=value.optString("phase")
  val duration=value.optLong("durationSeconds")
  val countUp=value.optString("mode")=="NORMAL"
  if(state=="PAUSED"){
   val timer=focusTimer(duration,value.optLong("activeDurationSeconds"),null,focusNowMs())
   val counter=formatFocusCounter(if(countUp)timer.elapsed else timer.remaining,countUp)
   FocusForegroundService.track(context,"Focus paused",0,duration*1000,countUp,false,counter)
  }else{
   val title=when(phase){"SHORT_BREAK"->"Short break";"LONG_BREAK"->"Long break";else->"Focus in progress"}
   FocusForegroundService.track(context,title,focusDeadlineOnDevice(value),duration*1000,countUp,phase=="FOCUS")
   val count=value.optInt("completedFocusCount",0)
   notifyFocusPhase(context,value.optString("id"),phase,if(phase=="FOCUS")count+1 else count)
  }
 }

}
class SyncWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params){override suspend fun doWork():Result=try{Repository.get(applicationContext).sync();Result.success()}catch(e:HttpFailure){if(e.status==401)Result.success() else Result.retry()}catch(_:Exception){Result.retry()}}
