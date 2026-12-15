package dev.agussuhardi.dayora

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private data class ScreenTimeReport(val summary: JSONObject, val timeline: JSONObject)
private val activityTime = DateTimeFormatter.ofPattern("d MMM · HH:mm")
private val blockModes = listOf(
    "BLOCK_NOW" to "Block now", "SCHEDULE" to "Schedule", "DAILY_LIMIT" to "Daily limit",
    "SESSION_LIMIT" to "Session limit", "FOCUS" to "During Focus"
)

internal fun activitySyncMessage(error: Exception, syncing: Boolean): String = when ((error as? HttpFailure)?.status) {
    404, 405 -> if (syncing) "Activity is unavailable on this server. New activity stays on this device until the server is updated."
                else "This server does not support Activity yet. Local recording is available."
    401, 403 -> "Sign in again to sync Activity. This device keeps its local history."
    409 -> "Sync settings changed on the server. Refresh Activity to try again."
    else -> if (syncing) "Could not sync Activity. Check your connection and try again. Local history is kept."
            else "Could not load account Activity settings. Local recording is available."
}

internal fun rankActivityUsage(entries: List<Pair<String, Long>>): List<Pair<String, Long>> = entries
    .filter { it.second > 0 }
    .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })

private fun wearActivityIcon(target: String) = when (target.lowercase()) {
    "sleep" -> Icons.Filled.Bedtime
    "running" -> Icons.AutoMirrored.Filled.DirectionsRun
    "walking" -> Icons.AutoMirrored.Filled.DirectionsWalk
    "cycling" -> Icons.AutoMirrored.Filled.DirectionsBike
    "swimming" -> Icons.Filled.Pool
    "hiking" -> Icons.Filled.Terrain
    "yoga" -> Icons.Filled.SelfImprovement
    else -> Icons.Filled.FitnessCenter
}

private fun activityDuration(ms: Long): String {
    val seconds = ms.coerceAtLeast(0)/1000
    return buildList {
        if(seconds>=3600)add("${seconds/3600}h")
        if(seconds%3600>=60)add("${seconds%3600/60}m")
        if(seconds%60>0||isEmpty())add("${seconds%60}s")
    }.joinToString(" ")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ActivityScreen(r: Repository) {
    val usage=r.activityUsage
    val action=rememberPageAction()
    val changes by usage.changes.collectAsState()
    val policyChanges by usage.policyChanges.collectAsState()
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var searchLimits by rememberSaveable { mutableStateOf("") }
    var editingLimit by remember { mutableStateOf<InstalledApp?>(null) }
    var days by rememberSaveable { mutableIntStateOf(1) }
    var permission by remember { mutableStateOf(usage.hasPermission()) }
    var refreshError by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmSyncExisting by remember { mutableStateOf(false) }
    var syncExistingMessage by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var removing by remember { mutableStateOf<JSONObject?>(null) }
    var local by remember { mutableStateOf(emptyList<JSONObject>()) }
    var moreRows by rememberSaveable(tab,days) { mutableIntStateOf(25) }
    var accountExtra by remember(days) { mutableStateOf(emptyList<JSONObject>()) }
    var accountNext by remember(days) { mutableStateOf("") }
    val apps=remember { r.installedApps().associateBy { it.packageName } }
    val zone=ZoneId.systemDefault()
    val to=LocalDate.now(zone)
    val from=to.minusDays(days-1L)
    val fromInstant=from.atStartOfDay(zone).toInstant()
    val toInstant=to.plusDays(1).atStartOfDay(zone).toInstant()
    val dateRange="from=$from&to=$to&timezone=${queryValue(zone.id)}"
    val timelinePath="/api/activity/timeline?from=${queryValue(fromInstant.toString())}&to=${queryValue(toInstant.toString())}&respectPrivacy=true"
    val cloud=workspaceResult(r,days to (tab==1)) {
        if(tab!=1) null else ScreenTimeReport(r.getRecord("/api/activity/report?$dateRange&respectPrivacy=true"),r.getRecord(timelinePath))
    }
    val cloudReport=cloud.data
    val rules=remember(policyChanges) { usage.rules() }
    val deviceId=remember(r.owner) { usage.deviceId() }
    val home=remember { r.context.homeAppPackage() }
    val dailyLimits=remember(rules) { rules
        .filter { it.optBoolean("enabled") && it.field("targetType")=="APP" && it.field("mode")=="DAILY_LIMIT" }
        .groupBy { it.field("target").lowercase() } }
    val syncing=remember(changes) { usage.syncing() }
    val reportsVisible=tab==0||tab==1

    fun configuredLimit(app: InstalledApp, device: String): Int? = dailyLimits[app.packageName.lowercase()]
        ?.filter { it.field("deviceId")==device }?.minOfOrNull { it.getInt("limitSeconds") }

    fun refresh() {
        scope.launch {
            permission=usage.hasPermission()
            refreshError=""
            try { usage.refresh() }
            catch(e:CancellationException){throw e}
            catch(e:Exception){refreshError=activitySyncMessage(e,usage.syncing())}
            if(tab==1)cloud.refresh++
        }
    }
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_RESUME)refresh() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(changes,policyChanges) { local=usage.localHistory() }
    LaunchedEffect(cloudReport?.timeline) {
        accountExtra=emptyList()
        accountNext=cloudReport?.timeline?.field("nextCursor").orEmpty()
    }

    val localRows=remember(local,fromInstant,toInstant){
        local.filter { row ->
            val start=Instant.parse(row.getString("startedAt"))
            val end=row.field("endedAt").takeIf(String::isNotEmpty)?.let(Instant::parse)
            start<toInstant && (if(end==null) start>=fromInstant else end>fromInstant)
        }
    }
    fun duration(row:JSONObject):Long {
        val end=row.field("endedAt").takeIf(String::isNotEmpty)?.let(Instant::parse) ?: return 0
        val start=Instant.parse(row.getString("startedAt"))
        return (minOf(end,toInstant).toEpochMilli()-maxOf(start,fromInstant).toEpochMilli()).coerceAtLeast(0)
    }
    val totals=remember(localRows){rankActivityUsage(localRows.filter { it.field("kind")=="USAGE" }
        .groupBy { it.field("target") }.map { (target,rows)->target to rows.sumOf(::duration) })}
    val weekStart=to.minusDays(6).atStartOfDay(zone).toInstant()
    val weekUsage=remember(local,weekStart){local.asSequence()
        .filter { it.field("kind")=="USAGE" && it.field("targetType")=="APP" }
        .groupBy { it.field("target") }.mapValues { (_,rows) ->
            rows.sumOf { row ->
                val end=Instant.parse(row.getString("endedAt"))
                val start=Instant.parse(row.getString("startedAt"))
                (end.toEpochMilli()-maxOf(start,weekStart).toEpochMilli()).coerceAtLeast(0)
            }
        }}
    val summary=cloudReport?.summary?.optJSONObject("total")
    val accountTargets=cloudReport?.summary?.optJSONArray("targets")?.records().orEmpty()
    val accountTypes=accountTargets.associate { it.field("key") to it.field("type") }
    val accountLabels=accountTargets.associate { it.field("key") to it.field("label") }.filterValues { it.isNotBlank() }
    val accountUsage=remember(cloudReport){rankActivityUsage(accountTargets
        .map { row->row.field("key") to (row.optJSONObject("time")?.optLong("totalMillis")?:0) })}
    val accountRows=cloudReport?.timeline?.optJSONArray("items")?.records().orEmpty()+accountExtra
    val cloudApps = when (tab) {
        1 -> accountRows.mapNotNull { activityAppTarget(it.field("targetType"), it.field("target"), it.field("application")) } +
            accountUsage.take(5).mapNotNull { activityAppTarget(accountTypes[it.first].orEmpty(), it.first) }
        2 -> rules.mapNotNull { activityAppTarget(it.field("targetType"), it.field("target")) }
        else -> emptyList()
    }.filterNot(apps::containsKey).distinct()
    val owner = r.owner
    val cloudIcons by produceState(emptyMap<String, String>(), owner, cloudApps, cloudReport) {
        value = emptyMap()
        for (batch in cloudApps.chunked(20)) {
            try {
                val icons = r.getRecords("/api/activity/icons?targets=${queryValue(batch.joinToString(","))}")
                if (r.owner == owner) value = value + icons.associate { it.field("target") to it.field("png") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_workspace,"Activity","See where your screen time goes.") {
                FilledTonalIconButton(::refresh){Icon(Icons.Filled.Refresh,"Refresh Activity")}
            }
        }
        item {
            PrimaryTabRow(tab) {
                listOf("This device","Account","Rules","Limits").forEachIndexed { index,label ->
                    Tab(selected=tab==index,onClick={tab=index},text={Text(label)})
                }
            }
        }
        if(reportsVisible) item {
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(days==1,{days=1},{Text("Today")})
                FilterChip(days==7,{days=7},{Text("Last 7 days")})
            }
        }
        if(tab==0) {
            item {
                GlassCard(Modifier.fillMaxWidth()){
                    Text("App usage recording", style=MaterialTheme.typography.titleSmall)
                    Text("App usage syncs to your account by default when recording starts.",style=MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    LabelSwitch("Sync to account","Share future records with Dayora to view them on the web.",syncing,!action.busy) { enabled ->
                        action.run {
                            refreshError=""
                            syncExistingMessage=""
                            try { usage.setSync(enabled);refresh() }
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){refreshError=activitySyncMessage(e,usage.syncing())}
                        }
                    }
                    if (syncing && local.isNotEmpty()) {
                        TextButton({confirmSyncExisting=true},enabled=!action.busy){Text("Sync existing activity")}
                    }
                    if (syncExistingMessage.isNotBlank()) Text(syncExistingMessage,style=MaterialTheme.typography.bodySmall)
                    TextButton({confirmClear=true},enabled=local.isNotEmpty()){Text("Clear local activity")}
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth(),hero=true){
                    Text("Screen time",style=MaterialTheme.typography.titleMedium)
                    AnimatedContent(activityDuration(totals.sumOf { it.second }),label="screen time") { value ->
                        Text(value,style=MaterialTheme.typography.displaySmall)
                    }
                    if(totals.isEmpty())Text("No app usage in this range.")
                    UsageRanking(totals,"Most used apps", { apps[it]?.label?:it }) { id ->
                        ActivityTargetIcon(apps[id]?.icon, null, null, Icons.Filled.Apps)
                    }
                }
            }
        }
        if(tab==1) {
            item{ WorkspaceStatus(cloud) }
            if(summary!=null)item{
                GlassCard(Modifier.fillMaxWidth(),hero=true){
                    Text("Account screen time",style=MaterialTheme.typography.titleMedium)
                    AnimatedContent(activityDuration(summary.optLong("totalMillis")),label="account screen time"){
                        Text(it,style=MaterialTheme.typography.displaySmall)
                    }
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        Text("Focus ${activityDuration(summary.optLong("focusMillis"))}")
                        Text("Habit ${activityDuration(summary.optLong("habitMillis"))}")
                        Text("Outside timers ${activityDuration(summary.optLong("outsideTimerMillis"))}")
                    }
                    Text("${summary.optLong("blockedAttempts")} blocked attempts")
                    if(accountRows.isEmpty())Text("Sync device activity to see it here.")
                    UsageRanking(accountUsage,"Most used apps and sites",
                        { BlockableFeature.fromTarget(it)?.label ?: accountLabels[it] ?: apps[it]?.label ?: it }) { id ->
                        val type = accountTypes[id].orEmpty()
                        val app = activityAppTarget(type, id)
                        ActivityTargetIcon(apps[app]?.icon, cloudIcons[app], activityFaviconHost(type, id, app),
                            when (type) {
                                "DOMAIN" -> Icons.Filled.Language
                                "ACTIVITY" -> wearActivityIcon(id)
                                else -> Icons.Filled.Apps
                            })
                    }
                }
            }
        }
        if(reportsVisible){
            item{Text("Timeline",style=MaterialTheme.typography.titleLarge)}
            val rows=if(tab==0)localRows.take(moreRows) else accountRows
            items(rows,key={it.field("deviceId")+"|"+it.getString("id")}){ row ->
                val kind=row.field("kind")
                val id=row.field("target")
                val type=row.field("targetType")
                val app=activityAppTarget(type,id,row.field("application"))
                val stamp=activityTime.format(Instant.parse(row.getString("startedAt")).atZone(zone))
                val time=if(tab==0)duration(row) else row.optJSONObject("time")?.optLong("totalMillis")?:0
                val icon=when {
                    kind=="BLOCKED" -> Icons.Filled.Block
                    kind=="STATE" -> Icons.Filled.Lock
                    type=="DOMAIN" -> Icons.Filled.Language
                    type=="ACTIVITY" -> wearActivityIcon(id)
                    else -> Icons.Filled.Apps
                }
                Card(Modifier.fillMaxWidth()){
                    val label=BlockableFeature.fromTarget(id)?.label ?: row.field("appName").takeIf { (type=="APP" || type=="ACTIVITY") && it.isNotBlank() } ?: apps[id]?.label ?: id
                    val title=row.field("pageTitle")
                    ListItem(headlineContent={Text(title.ifBlank { label })},
                        supportingContent={Text(if(title.isBlank())stamp else "$label · $stamp")},
                        leadingContent={ActivityTargetIcon(apps[app]?.icon,cloudIcons[app],activityFaviconHost(type,id,app),icon)},
                        trailingContent={Text(if(kind=="BLOCKED")"Blocked" else if(kind=="STATE")"Device state" else activityDuration(time))})
                }
            }
            if(tab==0&&localRows.size>moreRows)item{OutlinedButton({moreRows+=25}){Text("Load more")}}
            if(tab==1&&accountNext.isNotBlank())item{
                OutlinedButton({ action.run {
                    val page=r.getRecord("$timelinePath&after=${queryValue(accountNext)}")
                    accountExtra+=page.optJSONArray("items")?.records().orEmpty()
                    accountNext=page.field("nextCursor")
                } },enabled=!action.busy){Text("Load more")}
            }
        } else if(tab==2) {
            item{
                GlassCard(Modifier.fillMaxWidth()){
                    Text("App blocking",style=MaterialTheme.typography.titleLarge)
                    FilledTonalButton({editing=JSONObject()}){Icon(Icons.Filled.Add,null);Text("Add app rule")}
                    FilledTonalButton({editing=JSONObject().put("targetType","FEATURE")}){
                        Icon(Icons.Filled.Add,null);Text("Block Shorts, Reels or Stories")
                    }
                    val suggested=weekUsage.entries.sortedByDescending { it.value }.firstOrNull { top ->
                        top.value>0 && BlockableFeature.entries.any { it.app==top.key } && top.key in apps
                    }
                    suggested?.let { top ->
                        Text("Most used in the last 7 days · ${apps[top.key]?.label} · ${activityDuration(top.value)}",
                            style=MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                    BlockingPermissionSettings(r)
                }
            }
            items(rules,key={it.getString("id")}){ rule ->
                val id=rule.field("target")
                val feature=BlockableFeature.fromTarget(id)
                val editable=rule.field("targetType")=="APP" || feature!=null
                val mode=blockModes.find { it.first==rule.field("mode") }?.second?:rule.field("mode")
                val quota=FeatureQuota.fromRule(rule)?.let { " · ${activityDuration(it.limitMillis)}" }.orEmpty()
                Card(Modifier.fillMaxWidth()){
                    ListItem(headlineContent={Text(feature?.label?:apps[id]?.label?:id)},
                        supportingContent={Text(mode+quota+
                            if(!editable) " · Requires a compatible client" else if(rule.optBoolean("enabled"))" · Enabled" else " · Disabled")},
                        leadingContent={
                            val app=activityAppTarget(rule.field("targetType"),id)
                            ActivityTargetIcon(apps[app]?.icon,cloudIcons[app],activityFaviconHost(rule.field("targetType"),id,app),Icons.Filled.Block)
                        },
                        trailingContent={
                            Row {
                                if(editable)IconButton({editing=rule}){Icon(Icons.Filled.Edit,"Edit rule")}
                                IconButton({removing=rule}){Icon(Icons.Filled.DeleteOutline,"Delete rule")}
                            }
                        })
                }
            }
        } else {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("Daily app limits", style=MaterialTheme.typography.titleLarge)
                    Text("Set how long each app can be used on this device. Limits apply outside Focus and reset at midnight in the time zone saved with the limit.",
                        style=MaterialTheme.typography.bodySmall)
                    OutlinedTextField(searchLimits,{searchLimits=it},Modifier.fillMaxWidth(),singleLine=true,
                        leadingIcon={Icon(Icons.Filled.Search,null)},label={Text("Find an app")})
                }
            }
            val matchingApps=apps.values.filter {
                blockableApp(it.packageName,r.context.packageName,home) &&
                    (it.label.contains(searchLimits.trim(),true)||it.packageName.contains(searchLimits.trim(),true))
            }.sortedWith(compareByDescending<InstalledApp> { it.packageName.lowercase() in dailyLimits }.thenBy { it.label.lowercase() })
            if(matchingApps.isEmpty())item { Text("No matching apps.") }
            items(matchingApps,key={it.packageName}) { app ->
                val limit=configuredLimit(app,deviceId)
                val accountLimit=configuredLimit(app,"")
                Card(onClick={editingLimit=app},modifier=Modifier.fillMaxWidth()) {
                    ListItem(headlineContent={Text(app.label)}, supportingContent={
                        Text(listOfNotNull(limit?.let { "On this device · ${activityDuration(it * 1000L)}" },
                            accountLimit?.let { "Account · ${activityDuration(it * 1000L)}" }).joinToString("  •  ")
                            .ifEmpty { "No daily limit" })
                    }, leadingContent={ActivityTargetIcon(app.icon,null,null,Icons.Filled.Timer)}, trailingContent={Icon(Icons.Filled.ChevronRight,null)})
                }
            }
        }
        if(refreshError.isNotBlank())item{Text(refreshError,color=MaterialTheme.colorScheme.error)}
        if(action.error.isNotBlank())item{Text(action.error,color=MaterialTheme.colorScheme.error)}
    }
    editingLimit?.let { app ->
        DailyAppLimitEditor(app,configuredLimit(app,deviceId),configuredLimit(app,""),usage) { editingLimit=null }
    }
    if(confirmSyncExisting) AlertDialog(
        onDismissRequest={ if(!action.busy) confirmSyncExisting=false },
        title={ Text("Sync existing activity?") },
        text={ Text("Send Activity already recorded on this device to your Dayora account. Privacy exclusions apply.") },
        dismissButton={ TextButton({confirmSyncExisting=false},enabled=!action.busy){Text("Cancel")} },
        confirmButton={
            TextButton({
                action.run {
                    refreshError=""
                    syncExistingMessage=""
                    try {
                        usage.syncExisting()
                        syncExistingMessage="Existing Activity synced."
                        cloud.refresh++
                    } catch(e:CancellationException){throw e}
                    catch(e:Exception){refreshError=activitySyncMessage(e,usage.syncing())}
                    finally{confirmSyncExisting=false}
                }
            },enabled=!action.busy){Text("Sync activity")}
        }
    )
    if(confirmClear) DeleteConfirmation("Local Activity history",action.busy,{confirmClear=false}){
        action.run { usage.clearLocal();confirmClear=false }
    }
    removing?.let { rule ->
        DeleteConfirmation(rule.field("target"),action.busy,{removing=null}){
            action.run {
                r.workspaceMutation("DELETE","/api/activity/rules/${rule.getString("id")}?baseRevision=${rule.getLong("revision")}")
                usage.refreshPolicy()
                removing=null
            }
        }
    }
    editing?.let { rule -> ActivityRuleEditor(r,rule,weekUsage,{editing=null}) }
}

@Composable
private fun DailyAppLimitEditor(app: InstalledApp, current: Int?, accountLimit: Int?, usage: ActivityUsage, close: () -> Unit) {
    val action=rememberPageAction()
    var minutes by rememberSaveable(app.packageName) { mutableStateOf(current?.let { ((it+59)/60).toString() }.orEmpty()) }
    val parsed=minutes.toIntOrNull()
    val valid=minutes.isBlank()||parsed in 1..1440
    AlertDialog(
        onDismissRequest={if(!action.busy)close()},
        title={Text(app.label)},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(minutes,{minutes=it.filter(Char::isDigit).take(4)},Modifier.fillMaxWidth(),
                    label={Text("Daily limit in minutes")},singleLine=true,enabled=!action.busy,isError=!valid,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                    supportingText={Text("1–1440 minutes. Leave blank for no device limit.")})
                if(accountLimit!=null)Text("The account rule of ${activityDuration(accountLimit * 1000L)} also applies on this device.")
                if(action.error.isNotEmpty())Text(action.error,color=MaterialTheme.colorScheme.error)
            }
        },
        dismissButton={TextButton(close,enabled=!action.busy){Text("Cancel")}},
        confirmButton={Button({action.run { usage.setDailyAppLimit(app.packageName,parsed);close() }},
            enabled=valid&&!action.busy){Text(if(action.busy)"Saving…" else "Save limit")}},
    )
}

@Composable private fun UsageRanking(totals:List<Pair<String,Long>>,title:String,label:(String)->String,
                                     icon:@Composable (String)->Unit){
    val max=totals.firstOrNull()?.second?:return
    Text(title,style=MaterialTheme.typography.titleSmall)
    totals.take(5).forEach { (id,time) ->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
            icon(id)
            Text(label(id),Modifier.weight(1f));Text(activityDuration(time))
        }
        val progress by animateFloatAsState((time.toFloat()/max).coerceIn(0f,1f),label="app usage")
        LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth())
    }
}

@Composable private fun LabelSwitch(title:String,subtitle:String,on:Boolean,enabled:Boolean,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Column(Modifier.weight(1f)){
            Text(title,style=MaterialTheme.typography.titleSmall)
            Text(subtitle,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on,change,modifier=Modifier.semantics { contentDescription=title },enabled=enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ActivityRuleEditor(r:Repository,rule:JSONObject,weekUsage:Map<String,Long>,close:()->Unit){
    val action=rememberPageAction()
    val existing=rule.has("id")
    val featureRule=rule.field("targetType")=="FEATURE"
    val ruleLabel=if(featureRule)"feature" else "app"
    val schedule=rule.optJSONObject("schedule")
    val apps=remember{r.installedApps()}
    var target by rememberSaveable { mutableStateOf(rule.field("target")) }
    var search by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(rule.field("mode").ifBlank {if(featureRule)"BLOCK_NOW" else "FOCUS"}) }
    var enabled by rememberSaveable { mutableStateOf(!existing||rule.optBoolean("enabled")) }
    var minutes by rememberSaveable { mutableStateOf((rule.optLong("limitSeconds",1800)/60).toString()) }
    var starts by rememberSaveable { mutableStateOf(schedule?.field("startsAt")?.take(5)?:"22:00") }
    var ends by rememberSaveable { mutableStateOf(schedule?.field("endsAt")?.take(5)?:"07:00") }
    var weekdays by rememberSaveable { mutableStateOf(schedule?.optJSONArray("weekdays")?.toString()?:"[1,2,3,4,5]") }
    val selected=JSONArray(weekdays).let { array->(0 until array.length()).map(array::getInt).toSet() }
    val scheduleValid=starts.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))&&
        ends.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))&&starts!=ends&&selected.isNotEmpty()
    val limit=mode in listOf("DAILY_LIMIT","SESSION_LIMIT")
    val valid=target.isNotBlank()&&(mode!="SCHEDULE"||scheduleValid)&&(!limit||minutes.toIntOrNull() in 1..1440)
    FeatureSheet(if(existing)"Edit $ruleLabel rule" else "Add $ruleLabel rule",action,close){
        if(featureRule){
            Text("Choose what to block", style=MaterialTheme.typography.titleMedium)
            val installed=apps.associateBy { it.packageName }
            val groups=BlockableFeature.entries.groupBy { it.app }.entries
                .sortedWith(compareByDescending<Map.Entry<String,List<BlockableFeature>>> { it.key in installed }
                    .thenByDescending { weekUsage[it.key] ?: 0 })
            for ((app,features) in groups) {
                val label=installed[app]?.label ?: "${features.first().label.substringBefore(' ')} · Install to use here"
                val recent=weekUsage[app]?.takeIf { it>0 }?.let { " · ${activityDuration(it)} in 7 days" }.orEmpty()
                Text(label+recent,style=MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    features.forEach { feature ->
                        FilterChip(target==feature.target,{target=feature.target},{Text(feature.label)})
                    }
                }
            }
            Text("Detection depends on the app version. Facebook Reels and TikTok For You are experimental.",
                style=MaterialTheme.typography.bodySmall)
        }else{
            if(target.isNotBlank()) Text("App · ${apps.firstOrNull { it.packageName==target }?.label?:target}")
            OutlinedTextField(search,{search=it},Modifier.fillMaxWidth(),label={Text("Find an installed app")},singleLine=true)
            val matches=apps.filter { it.label.contains(search,true)||it.packageName.contains(search,true) }.take(6)
            matches.forEach { app -> FilterChip(target==app.packageName,{target=app.packageName},{Text(app.label)}) }
            if(matches.isEmpty())Text("No matching apps.")
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            blockModes.forEach { (value,label)->FilterChip(mode==value,{mode=value},{Text(label)}) }
        }
        if(mode=="SCHEDULE"){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(starts,{starts=it.take(5)},Modifier.weight(1f),label={Text("Starts (HH:mm)")},singleLine=true)
                OutlinedTextField(ends,{ends=it.take(5)},Modifier.weight(1f),label={Text("Ends (HH:mm)")},singleLine=true)
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf("Mon","Tue","Wed","Thu","Fri","Sat","Sun").forEachIndexed { index,label ->
                    val day=index+1
                    FilterChip(day in selected,{weekdays=JSONArray((if(day in selected)selected-day else selected+day).sorted()).toString()},{Text(label)})
                }
            }
        }
        if(limit)OutlinedTextField(minutes,{minutes=it.filter(Char::isDigit).take(4)},Modifier.fillMaxWidth(),label={Text("Allowed minutes")},singleLine=true)
        if(featureRule&&limit) Text("Counts time in this feature on each device. Session time resets when you leave the app or lock the screen.",
            style=MaterialTheme.typography.bodySmall)
        LabelSwitch("Enabled","Apply on supported devices.",enabled,!action.busy){enabled=it}
        Button({action.run{
            val zone=ZoneId.systemDefault().id
            val value=JSONObject().put("targetType",if(featureRule)"FEATURE" else "APP")
                .put("target",target).put("mode",mode).put("enabled",enabled)
            if(existing&&!rule.isNull("deviceId"))value.put("deviceId",rule.getString("deviceId"))
            if(mode=="BLOCK_NOW"&&rule.field("until").isNotBlank())value.put("until",rule.getString("until"))
            if(mode=="SCHEDULE")value.put("schedule",JSONObject().put("timezone",schedule?.field("timezone")?:zone)
                .put("startsAt",starts).put("endsAt",ends).put("weekdays",JSONArray(weekdays)))
            if(limit)value.put("limitSeconds",minutes.toInt()*60)
            if(mode=="DAILY_LIMIT")value.put("limitTimezone",rule.field("limitTimezone").ifEmpty{zone})
            val path=if(existing)"/api/activity/rules/${rule.getString("id")}?baseRevision=${rule.getLong("revision")}" else "/api/activity/rules"
            r.workspaceMutation(if(existing)"PUT" else "POST",path,value)
            r.activityUsage.refreshPolicy()
            close()
        }},enabled=valid&&!action.busy,modifier=Modifier.fillMaxWidth()){Text("Save rule")}
    }
}
