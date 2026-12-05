package dev.agussuhardi.dayora

import org.junit.Assert.*
import org.junit.Test

class DeviceOwnerFocusRulesTest {
 @Test fun durationRejectsExpiredAndUnboundedSessions() {
  assertEquals(1L,suspensionDuration(101,100))
  assertNull(suspensionDuration(100,100))
  assertNull(suspensionDuration(86_400_101,100))
 }
 @Test fun targetsExcludeOwnCriticalAndBlankPackages() {
  assertEquals(setOf("third.party"),safeSuspendTargets(setOf("","own","home","third.party"),"own",setOf("home")))
 }
}
