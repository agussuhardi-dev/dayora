package dev.agussuhardi.dayora

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusBlockRulesTest {
 @Test fun blocksOnlyActiveSelectedForegroundApps() {
  val youtube="com.google.android.youtube"
  val own="dev.agussuhardi.dayora"
  val blocked=setOf(youtube,own)
  assertTrue(shouldBlockPackage(true,youtube,own,blocked))
  assertFalse(shouldBlockPackage(false,youtube,own,blocked))
  assertFalse(shouldBlockPackage(true,own,own,blocked))
  assertFalse(shouldBlockPackage(true,"",own,blocked))
  assertFalse(shouldBlockPackage(true,"com.android.launcher",own,blocked))
 }

 @Test fun checksTheActualForegroundWhenFocusChangesWithoutAnAppSwitch() {
  val blocked="com.example.reader"
  val own="dev.agussuhardi.dayora"
  assertEquals(blocked,observedForegroundPackage(blocked,null,""))
  assertEquals(blocked,observedForegroundPackage(blocked,"com.android.systemui",own))
  assertEquals(own,observedForegroundPackage(own,blocked,blocked))
  assertEquals("",observedForegroundPackage("com.android.systemui",null,blocked))
  assertEquals(blocked,observedForegroundPackage(null,blocked,""))
  assertEquals(blocked,observedForegroundPackage(null,null,blocked))
 }
}

