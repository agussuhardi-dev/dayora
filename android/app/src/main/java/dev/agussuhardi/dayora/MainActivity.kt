package dev.agussuhardi.dayora

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter

val DayoraPurple=Color(0xFF7561D8)
private val DayoraInk=Color(0xFF29243A)
private val DayoraBackground=Color(0xFFF8F6FC)
private val DayoraMint=Color(0xFFDDF2EC)
private val DayoraLilac=Color(0xFFE7E0FA)
private val DayoraPeach=Color(0xFFFFE7DA)
private val GlassBorder=Color.White.copy(alpha=.42f)
private val DefaultBackend=BuildConfig.DAYORA_API_URL

class MainActivity : ComponentActivity() {
 internal val appLock by lazy { DeviceAppLock(this) }
 private val repository by lazy { Repository.get(applicationContext) }
 private var foregroundToken by mutableIntStateOf(0)
 private var focusEvent by mutableIntStateOf(0)
 private var habitEvent by mutableIntStateOf(0)
 private var blockerEnabled by mutableStateOf(false)
 private var usageAccess by mutableStateOf(false)
 private var windowFocused by mutableStateOf(false)
 private fun refreshDevicePermissions() {
  blockerEnabled = FocusBlockerService.enabled(this)
  usageAccess = repository.activityUsage.hasPermission()
 }
 private fun consumeNotification(intent: Intent) {
  if (intent.getBooleanExtra("openToday", false)) focusEvent++
  if (intent.getBooleanExtra("openHabits", false) || intent.getStringExtra("type") == "habit_reminder") habitEvent++
 }
 override fun onCreate(state: Bundle?) {
  super.onCreate(state)
  DeviceOwnerFocus.recover(this)
  refreshDevicePermissions()
  consumeNotification(intent)
  setContent {
   DayoraTheme {
    val signedIn by repository.authenticated.collectAsState()
    val owner = repository.owner
    val pages = rememberSaveableStateHolder()
    val protected = signedIn && appLock.enabled(owner)
    DisposableEffect(protected) {
     if (protected) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
     onDispose { if (protected) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    if (signedIn && appLock.locked(owner)) {
     val isCurrent = { repository.authenticated.value && repository.owner == owner }
     val onUnlocked = { repository.setForeground(true) }
     LaunchedEffect(owner, windowFocused, foregroundToken) {
      if (windowFocused) appLock.unlockAutomatically(owner, isCurrent, onUnlocked)
     }
     LockedDayora(appLock.error, appLock.authenticating) {
      appLock.unlock(owner, isCurrent, onUnlocked)
     }
    } else pages.SaveableStateProvider(owner) {
     DayoraEntry(repository, foregroundToken, focusEvent, habitEvent, blockerEnabled, usageAccess)
    }
   }
  }
 }
 override fun onWindowFocusChanged(hasFocus: Boolean) {
  super.onWindowFocusChanged(hasFocus)
  windowFocused = hasFocus
 }
 override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); consumeNotification(intent) }
 override fun onResume() { super.onResume(); refreshDevicePermissions(); applyKeepScreenOn() }
 override fun onStart() { super.onStart(); foregroundToken++; if (!appLock.locked(repository.owner)) repository.setForeground(true) }
 override fun onStop() { appLock.lock(); repository.setForeground(false); super.onStop() }
 override fun onDestroy() { appLock.close(); super.onDestroy() }
 override fun onUserInteraction() { super.onUserInteraction(); if (!appLock.locked(repository.owner)) repository.recordSessionActivity() }
 fun applyKeepScreenOn() {
  if (getSharedPreferences("visual-accessibility", 0).getBoolean("keepScreenOn", false)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
  else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
 }
}

@Composable fun DayoraTheme(content: @Composable () -> Unit){
 val r=Repository.get(LocalContext.current);val appearance by r.appearance.collectAsState();val dark=appearance.first=="dark"||(appearance.first=="system"&&androidx.compose.foundation.isSystemInDarkTheme());val accent=runCatching{Color(android.graphics.Color.parseColor(appearance.second))}.getOrDefault(DayoraPurple)
 val solid=LocalContext.current.getSharedPreferences("visual-accessibility",0).getBoolean("solid",false);val scheme=if(dark)darkColorScheme(primary=accent,secondary=Color(0xFF9DD8C4),surface=Color(0xFF191622),background=Color(0xFF100E16))else lightColorScheme(primary=accent,onPrimary=Color.White,background=DayoraBackground,surface=Color(0xFFFEFBFF),onSurface=DayoraInk,secondary=Color(0xFF408A72));CompositionLocalProvider(LocalSolidSurfaces provides solid){MaterialTheme(colorScheme=scheme,typography=Typography(headlineLarge=MaterialTheme.typography.headlineLarge.copy(fontWeight=FontWeight.Bold),headlineMedium=MaterialTheme.typography.headlineMedium.copy(fontWeight=FontWeight.Bold),titleLarge=MaterialTheme.typography.titleLarge.copy(fontWeight=FontWeight.Bold)),content=content)}
}

data class Destination(val label:String,val icon:ImageVector)
private val destinations = listOf(
 Destination("Today", Icons.Filled.SpaceDashboard), Destination("Tasks", Icons.Filled.Checklist),
 Destination("Planner", Icons.Filled.CalendarToday), Destination("Habits", Icons.Filled.Repeat),
 Destination("More", Icons.Filled.MoreHoriz)
)
private val workspacePages = setOf("Notes", "Projects", "Analytics", "Time entries", "Settings", "Workspace settings", "Habits", "Activity")
private val photoPages = setOf("Tasks", "Planner", "Notes", "Projects", "Analytics", "Time entries", "Workspace settings", "Sessions")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(r: Repository, foregroundToken: Int, focusEvent: Int = 0, habitEvent: Int = 0) {
 val tick by r.changed.collectAsState()
 val auth by r.authenticated.collectAsState()
 var workspaces by remember { mutableStateOf(emptyList<JSONObject>()) }
 var workspaceId by remember { mutableStateOf(r.context.getSharedPreferences("workspace", 0).getString("selectedId", "").orEmpty()) }
 var switching by remember { mutableStateOf(false) }
 var creating by remember { mutableStateOf(false) }
 var name by remember { mutableStateOf("") }
 val workspaceAction = rememberPageAction()
 var page by rememberSaveable { mutableStateOf("Today") }
 var lastForegroundToken by remember { mutableIntStateOf(0) }

 fun open(next: String) {
  if (page != next) playDayoraSound(r.context, R.raw.dayora_switch)
  page = next
 }

 LaunchedEffect(tick, auth) {
  if (!auth) { workspaces = emptyList(); return@LaunchedEffect }
  workspaces = r.list("workspaces")
  if (workspaces.isNotEmpty() && workspaces.none { it.field("id") == workspaceId }) {
   workspaceId = workspaces.first().field("id")
   r.context.getSharedPreferences("workspace", 0).edit().putString("selectedId", workspaceId).apply()
  }
 }
 LaunchedEffect(auth, focusEvent) { if (auth && focusEvent > 0) page = "Today" }
 LaunchedEffect(auth, habitEvent) { if (auth && habitEvent > 0) page = "Habits" }
 LaunchedEffect(auth) {
  if (!auth) FocusForegroundService.configureBackground(r.context, false)
  else if (r.context.getSharedPreferences("focus", 0).getBoolean("alwaysBackground", false)) {
   try { FocusForegroundService.configureBackground(r.context, true) }
   catch (e: Exception) { android.util.Log.w("Dayora", "Could not restore background service", e) }
  }
 }
 LaunchedEffect(auth, foregroundToken) {
  if (auth && foregroundToken > lastForegroundToken) {
   lastForegroundToken = foregroundToken
   if (page == "Today") r.invalidateWorkspace()
  }
 }
 androidx.activity.compose.BackHandler(auth && page != "Today") {
  page = when (page) { in workspacePages -> "More"; else -> "Today" }
 }

 if (auth && switching) ModalBottomSheet(onDismissRequest = { if (!workspaceAction.busy) switching = false }) {
  Text("Choose workspace", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleLarge)
  LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
   items(workspaces, key = { it.field("id") }) { workspace ->
    val selected = workspace.field("id") == workspaceId
    Surface(enabled = !workspace.optBoolean("_pending"), onClick = {
     workspaceId = workspace.field("id")
     r.context.getSharedPreferences("workspace", 0).edit().putString("selectedId", workspaceId).apply()
     r.changed.value++
     switching = false
    }, modifier = Modifier.fillMaxWidth()) {
     ListItem(headlineContent = { Text(workspace.field("name")) }, leadingContent = { Icon(Icons.Filled.Workspaces, null) },
         supportingContent = { if (workspace.optBoolean("_pending")) Text("Waiting to sync") },
         trailingContent = { if (selected) Icon(Icons.Filled.Check, "Selected") })
    }
   }
   item {
    TextButton({ switching = false; creating = true; name = ""; workspaceAction.error = "" }, Modifier.padding(horizontal = 16.dp)) {
     Icon(Icons.Filled.Add, null); Text("New workspace")
    }
   }
  }
  Spacer(Modifier.height(24.dp))
 }
 if (auth && creating) FeatureSheet("New workspace", workspaceAction, { creating = false }) {
  OutlinedTextField(name, { name = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Workspace name") }, singleLine = true)
  Button({
   workspaceAction.run {
    r.edit("workspaces", JSONObject().put("name", name.trim()))
    creating = false
   }
  }, enabled = !workspaceAction.busy && name.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Create workspace") }
 }

 Scaffold(
  containerColor = MaterialTheme.colorScheme.background,
  topBar = {
   val label = workspaces.firstOrNull { it.field("id") == workspaceId }?.field("name") ?: "Workspace"
   val title = if (page in photoPages) label else page
   CenterAlignedTopAppBar(
    title = { Text(title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge) },
    navigationIcon = {
     if (page in workspacePages || page == "Sessions") IconButton({ page = if (page == "Sessions") "Today" else "More" }) {
      Icon(Icons.Filled.ArrowBack, "Back")
     } else Icon(painterResource(R.drawable.ic_notification), "Dayora", Modifier.padding(start = 16.dp).size(26.dp), tint = MaterialTheme.colorScheme.primary)
    },
    actions = {
     IconButton({ switching = true }) { Icon(Icons.Filled.Workspaces, "Switch workspace · $label") }
    }
   )
  },
  bottomBar = { DayoraBottomBar(if (page in workspacePages) "More" else if (page == "Sessions") "Today" else page, ::open) }
 ) { padding ->
  Crossfade(page, modifier = Modifier.fillMaxSize().padding(padding), animationSpec = tween(200), label = "page") { selected ->
   key(if (selected == "Today" || selected == "Habits" || selected == "Activity") selected else workspaceId) {
    when (selected) {
     "Today" -> Today(r, ::open)
     "Habits" -> HabitsScreen(r)
     "Activity" -> ActivityScreen(r)
     "Settings" -> SettingsScreen(r)
     "More" -> MoreScreen(workspaces.firstOrNull { it.field("id") == workspaceId }?.field("name").orEmpty(), ::open)
     else -> if (workspaceId.isBlank()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      Button({ switching = true }) { Text("Choose workspace") }
     } else when (selected) {
      "Sessions" -> FocusSessionsScreen(r, workspaceId)
      "Tasks" -> Tasks(r, workspaceId)
      "Planner" -> PlannerScreen(r, workspaceId)
      "Notes" -> NotesScreen(r, workspaceId)
      "Projects" -> ProjectsScreen(r, workspaceId)
      "Analytics" -> AnalyticsScreen(r, workspaceId) { open("Time entries") }
      "Time entries" -> TimeEntriesScreen(r, workspaceId)
      "Workspace settings" -> WorkspaceSettingsScreen(r, workspaceId)
     }
    }
   }
  }
 }
}

@Composable
private fun DayoraBottomBar(selected: String, onSelect: (String) -> Unit) {
 NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp) {
  destinations.forEach { destination ->
   val active = selected == destination.label
   val scale by animateFloatAsState(if (active) 1.1f else 1f, tween(200), label = "selected destination")
   NavigationBarItem(
    selected = active, onClick = { onSelect(destination.label) },
    icon = { Icon(destination.icon, null, Modifier.graphicsLayer(scaleX = scale, scaleY = scale)) },
    label = { Text(destination.label) }
   )
  }
 }
}

@Composable
private fun MoreScreen(workspace: String, open: (String) -> Unit) {
 val pages = listOf(
  Triple("Notes", "Capture ideas and reference material", Icons.Filled.Description),
  Triple("Projects", "Organize work and see task progress", Icons.Filled.FolderOpen),
  Triple("Activity", "Screen time, app history, and blocking rules", Icons.Filled.BarChart),
  Triple("Analytics", "Review focus time and completed work", Icons.Filled.Insights),
  Triple("Time entries", "Review or add tracked time", Icons.Filled.EditCalendar),
  Triple("Workspace settings", "Manage labels and task statuses", Icons.Filled.Workspaces),
  Triple("Settings", "Customize Dayora, app blocking, and devices", Icons.Filled.Settings)
 )
 LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
  item { PhotoHeader(R.drawable.dayora_workspace, "More", workspace.ifBlank { null }) }
  items(pages) { (label, detail, icon) -> FeatureRow(icon, label, detail) { open(label) } }
 }
}

@Composable
fun Login(r: Repository) {
 val debug = LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
 var url by rememberSaveable { mutableStateOf(r.origin.ifBlank { DefaultBackend }) }
 var user by rememberSaveable { mutableStateOf("") }
 var password by remember { mutableStateOf("") }
 var register by rememberSaveable { mutableStateOf(false) }
 var manual by rememberSaveable { mutableStateOf(false) }
 var qrBusy by remember { mutableStateOf(false) }
 val action = rememberPageAction()
 val sessionMessage by r.message.collectAsState()

 LazyColumn(
  Modifier.fillMaxSize().imePadding().safeDrawingPadding(),
  contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.Center,
  horizontalAlignment = Alignment.CenterHorizontally
 ) {
  item {
   Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    PhotoHeader(R.drawable.dayora_morning, "Dayora", if (register) "Create your workspace" else "Personal productivity workspace")
    GlassCard(Modifier.fillMaxWidth().dayoraEntrance()) {
     Text(if (register) "Create account" else "Sign in to Dayora", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
     if (!manual) {
      AndroidQrSignIn(r, enabled = !action.busy) { qrBusy = it }
      TextButton(onClick = { manual = true }, enabled = !qrBusy) { Text("Sign in with password") }
     } else {
      if (debug) OutlinedTextField(url, { url = it }, label = { Text("Backend URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
      OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
      OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true,
          visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password))
      if (action.error.isNotBlank()) Text(action.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
      Button({
       action.run {
        try { r.login(if (debug) url else DefaultBackend, user.trim(), password, register) }
        catch (e: HttpFailure) {
         if (e.status == 401) throw IllegalArgumentException("Check your username and password.")
         if (e.status == 409) throw IllegalArgumentException("This username is already in use.")
         throw e
        }
        password = ""
       }
      }, enabled = !action.busy && user.isNotBlank() && password.isNotBlank(), modifier = Modifier.fillMaxWidth().height(50.dp)) {
       if (action.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
       else Text(if (register) "Create account" else "Sign in")
      }
      TextButton({ register = !register; action.error = "" }, modifier = Modifier.align(Alignment.CenterHorizontally), enabled = !action.busy) {
       Text(if (register) "Already have an account? Sign in" else "New to Dayora? Create account")
      }
      TextButton(onClick = { manual = false; register = false; password = ""; action.error = "" },
       enabled = !action.busy) { Text("Back to QR sign-in") }
     }
     if (sessionMessage.startsWith("Session expired")) Text(sessionMessage, style = MaterialTheme.typography.bodySmall)
    }
   }
  }
 }
}

@Composable fun PageHeader(eyebrow:String,title:String,subtitle:String){Column(verticalArrangement=Arrangement.spacedBy(7.dp)){Text(eyebrow.uppercase(),color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelSmall,fontWeight=FontWeight.ExtraBold);Text(title,style=MaterialTheme.typography.headlineLarge,modifier=Modifier.semantics{heading()});Text(subtitle,color=MaterialTheme.colorScheme.onSurfaceVariant)}}
@Composable private fun LegacyToday(r: Repository, navigate: (String) -> Unit) {
 val tick by r.changed.collectAsState()
 var tasks by remember { mutableStateOf(emptyList<JSONObject>()) }
 var events by remember { mutableStateOf(emptyList<JSONObject>()) }
 LaunchedEffect(tick) {
  tasks = r.list("tasks").filter { it.optString("status", "TODO") != "DONE" }
  events = r.list("calendar")
 }
 val greeting = when (LocalTime.now().hour) { in 0..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }
 LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 28.dp, 20.dp, 44.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
  item { PageHeader("$greeting · ${LocalDate.now().format(DateTimeFormatter.ofPattern("d MMMM yyyy"))}", "Make space for what matters.", "A calmer view of your day, one clear step at a time.") }
  item {
   Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    AssistChip({ navigate("Tasks") }, { Text("${tasks.size} tasks") }, leadingIcon = { Icon(Icons.Filled.Checklist, null) })
    AssistChip({ navigate("Planner") }, { Text("${events.size} events") }, leadingIcon = { Icon(Icons.Filled.CalendarMonth, null) })
   }
  }
  item {
   Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(30.dp), colors = CardDefaults.cardColors(containerColor = DayoraLilac)) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
     Icon(Icons.Filled.Spa, null, Modifier.size(42.dp), tint = DayoraPurple)
     Text("ONE THING AT A TIME", style = MaterialTheme.typography.labelSmall, color = DayoraPurple, fontWeight = FontWeight.Bold)
     Text("Ready for one clear thing?", style = MaterialTheme.typography.headlineMedium)
     Text("Choose one small step and give it your full attention.")
     Button({ navigate("Focus") }, shape = RoundedCornerShape(14.dp)) { Icon(Icons.Filled.Timer, null); Spacer(Modifier.width(8.dp)); Text("Start a focus session") }
    }
   }
  }
  item { Text("Your day, at a glance", style = MaterialTheme.typography.titleLarge) }
  item {
   GlassCard(Modifier.fillMaxWidth()) {
    Icon(Icons.Filled.Checklist, null, tint = Color(0xFFCB7249))
    Text("Your priorities", style = MaterialTheme.typography.titleLarge)
    if (tasks.isEmpty()) Text("Your list is clear. Add one meaningful task to begin.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    else tasks.take(3).forEach { Text("○  ${it.optString("title")}") }
    TextButton({ navigate("Tasks") }) { Text("Manage tasks"); Icon(Icons.Filled.ArrowForward, null) }
   }
  }
  item {
   GlassCard(Modifier.fillMaxWidth()) {
    Icon(Icons.Filled.CalendarMonth, null, tint = DayoraPurple)
    Text("Today’s schedule", style = MaterialTheme.typography.titleLarge)
    if (events.isEmpty()) Text("Your day has breathing room.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    else events.take(3).forEach { Text(it.optString("title")) }
    TextButton({ navigate("Planner") }) { Text("Open planner"); Icon(Icons.Filled.ArrowForward, null) }
   }
  }
 }
}

@Composable private fun LegacyTasks(r: Repository) {
 val tick by r.changed.collectAsState()
 var title by remember { mutableStateOf("") }
 var list by remember { mutableStateOf(emptyList<JSONObject>()) }
 var error by remember { mutableStateOf("") }
 val scope = rememberCoroutineScope()
 LaunchedEffect(tick) { list = r.list("tasks") }
 LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 28.dp, 20.dp, 44.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
  item { PageHeader("Tasks", "Make space for progress.", "Capture it, then take one clear step.") }
  item {
   GlassCard(Modifier.fillMaxWidth()) {
    OutlinedTextField(title, { title = it }, label = { Text("What needs doing?") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
    Button({ scope.launch { try { r.edit("tasks", JSONObject().put("title", title.trim()).put("notes", "").put("priority", "NONE").put("status", "TODO")); title = "" } catch (e: Exception) { error = e.message.orEmpty() } } }, enabled = title.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.AddTask, null); Spacer(Modifier.width(8.dp)); Text("Add task") }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
   }
  }
  items(list, key = { it.optString("id") }) { task ->
   Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
     Icon(if(task.optString("status")=="DONE") Icons.Filled.CheckCircle else if(task.optString("status")=="IN_PROGRESS") Icons.Filled.TrendingUp else Icons.Filled.RadioButtonUnchecked, task.optString("status", "TODO").lowercase().replace('_', ' '), Modifier.size(20.dp), tint = if(task.optString("status")=="DONE") MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary)
     Spacer(Modifier.width(12.dp))
     Text(task.optString("title"), Modifier.weight(1f))
     if (task.optBoolean("_pending")) Text("Syncing", style = MaterialTheme.typography.labelSmall)
    }
   }
  }
 }
}
