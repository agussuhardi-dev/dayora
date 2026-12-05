package dev.agussuhardi.dayora

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

class FocusBlockActivity : ComponentActivity() {
    private var blockedPackage by mutableStateOf("")
    private var activityRule by mutableStateOf<String?>(null)
    private var activityStarted by mutableLongStateOf(0)
    override fun onCreate(state: Bundle?) { super.onCreate(state); window.clearFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED); blockedPackage=intent.getStringExtra("blockedPackage").orEmpty(); activityRule=intent.getStringExtra("activityRule");activityStarted=intent.getLongExtra("activityStarted",0);setContent { DayoraTheme { BlockedScreen() } } }
    @Composable private fun BlockedScreen() {
        var remaining by remember { mutableLongStateOf(focusRemaining(this)) }
        val totalDuration=remember { focusDuration(this@FocusBlockActivity).takeIf { it > 0 } ?: remaining.coerceAtLeast(1) }
        LaunchedEffect(activityRule) {
            if (activityRule == null || activityRule == BLOCKED_DURING_FOCUS) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    Repository.get(applicationContext).watchFocusForBlocking()
                }
            }
        }
        LaunchedEffect(blockedPackage,activityRule) {
            if(activityRule==null){
                while (activeFocus(this@FocusBlockActivity)) { remaining=focusRemaining(this@FocusBlockActivity); delay(1000) }
                finish()
            }else{
                val repository=Repository.get(applicationContext)
                val blocker=ActivityBlocking(this@FocusBlockActivity,repository.activityUsage)
                while (blocker.reason(blockedPackage,activityStarted) != null) delay(2000)
                finish()
            }
        }
        val app=remember(blockedPackage){runCatching{packageManager.getApplicationInfo(blockedPackage,0)}.getOrNull()}; val name=remember(app){app?.let{packageManager.getApplicationLabel(it).toString()}?:"This app"}; val icon=remember(app){app?.loadIcon(packageManager)}; val seconds=(remaining+999)/1000; BackHandler{goHome()}
        Box(Modifier.fillMaxSize().background(Color(0xFF21164D)), contentAlignment = Alignment.Center) {
            if (!LocalSolidSurfaces.current) {
                Image(painterResource(R.drawable.session_hourglass_poster), null, Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop, alpha = .26f)
            }
            Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(0xC721164D), Color(0xA47561D8)))))
            Card(Modifier.safeDrawingPadding().padding(24.dp).widthIn(max = 460.dp).fillMaxWidth().dayoraEntrance(slide = true),shape=RoundedCornerShape(32.dp),colors=CardDefaults.cardColors(containerColor=Color.White.copy(alpha=.12f))) { Column(Modifier.padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Text(if(activityRule==DAILY_USAGE_LIMIT_REACHED)"Daily limit reached" else "Stay focused",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold,color=Color.White,modifier=Modifier.semantics{heading()}); Spacer(Modifier.height(22.dp))
                Card(shape=RoundedCornerShape(20.dp),colors=CardDefaults.cardColors(containerColor=Color.White.copy(alpha=.14f))) { Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically){AppIcon(icon);Spacer(Modifier.width(14.dp));Column{Text(name,fontWeight=FontWeight.Bold,color=Color.White);Text(activityRule?:BLOCKED_DURING_FOCUS,color=Color.White.copy(alpha=.75f))}} }
                Spacer(Modifier.height(24.dp))
                if(activityRule==null){
                    CountdownRing(remaining,totalDuration)
                    Text("${seconds/60}:${(seconds%60).toString().padStart(2,'0')}",style=MaterialTheme.typography.displayMedium,fontWeight=FontWeight.Bold,color=Color.White)
                    Text("remaining",color=Color.White.copy(alpha=.75f))
                    Spacer(Modifier.height(24.dp))
                }
                Button(onClick={startActivity(Intent(this@FocusBlockActivity,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP));finish()},Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(16.dp)){Text("Back to Dayora")}; TextButton(onClick={goHome()}){Text("Home screen",color=Color.White)}
            }}
        }
    }
    @Composable private fun CountdownRing(value:Long,total:Long){ val progress by animateFloatAsState((value.toFloat()/total.coerceAtLeast(1)).coerceIn(0f,1f),label="countdown"); Canvas(Modifier.size(92.dp)){drawArc(Color.White.copy(alpha=.2f),0f,360f,false,style=Stroke(8f));drawArc(Color.White, -90f,360f*progress,false,style=Stroke(8f,cap=StrokeCap.Round))} }
    @Composable private fun AppIcon(icon:Drawable?){val d=LocalDensity.current;val p=remember(icon,d){icon?.let{BitmapPainter(it.toBitmap((48*d.density).toInt(),(48*d.density).toInt()).asImageBitmap())}};if(p!=null)Icon(p,null,Modifier.size(48.dp),tint=Color.Unspecified)else Icon(Icons.Filled.Lock,null,tint=Color.White)}
    override fun onNewIntent(i:Intent){super.onNewIntent(i);setIntent(i);blockedPackage=i.getStringExtra("blockedPackage").orEmpty();activityRule=i.getStringExtra("activityRule");activityStarted=i.getLongExtra("activityStarted",0)}
    private fun goHome(){startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));finish()}
}
