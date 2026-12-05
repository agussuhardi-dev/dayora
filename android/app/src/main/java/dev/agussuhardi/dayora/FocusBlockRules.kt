package dev.agussuhardi.dayora

fun shouldBlockPackage(active:Boolean,pkg:String,ownPackage:String,blocked:Set<String>)=active&&pkg.isNotBlank()&&pkg!=ownPackage&&pkg in blocked

internal fun observedForegroundPackage(windowPackage:String?,eventPackage:String?,previous:String):String {
 val observed=windowPackage?.takeIf{it.isNotBlank()} ?: eventPackage?.takeIf{it.isNotBlank()} ?: previous
 return if(observed=="com.android.systemui")"" else observed
}
