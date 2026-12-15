package dev.agussuhardi.dayora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchActivityMapperTest {
    @Test
    fun mapsExerciseTypesToCleanTargetsAndLabels() {
        assertEquals(MappedWatchActivity("running", "Running", "EXERCISE"), mapExerciseActivity("RUNNING"))
        assertEquals(MappedWatchActivity("running", "Running", "EXERCISE"), mapExerciseActivity("RUNNING_TREADMILL"))
        assertEquals(MappedWatchActivity("walking", "Walking", "EXERCISE"), mapExerciseActivity("WALKING"))
        assertEquals(MappedWatchActivity("cycling", "Cycling", "EXERCISE"), mapExerciseActivity("BIKING"))
        assertEquals(MappedWatchActivity("swimming", "Swimming", "EXERCISE"), mapExerciseActivity("SWIMMING_POOL"))
        assertEquals(MappedWatchActivity("yoga", "Yoga", "EXERCISE"), mapExerciseActivity("YOGA"))
        assertEquals(MappedWatchActivity("hiking", "Hiking", "EXERCISE"), mapExerciseActivity("HIKING"))
        assertEquals(MappedWatchActivity("workout", "Workout", "EXERCISE"), mapExerciseActivity("UNKNOWN"))
        assertEquals(MappedWatchActivity("workout", "Workout", "EXERCISE"), mapExerciseActivity(null))
    }

    @Test
    fun enforcesDurationBoundsForSleepAndExercise() {
        val t0 = 1_000_000L
        assertNull(resolveCompletedWatchActivity("ASLEEP", null, t0, t0 + MIN_WATCH_SLEEP_MS - 1))
        assertEquals(
            MappedWatchActivity("sleep", "Sleep", "REST"),
            resolveCompletedWatchActivity("ASLEEP", null, t0, t0 + MIN_WATCH_SLEEP_MS),
        )
        assertNull(resolveCompletedWatchActivity("ASLEEP", null, t0, t0 + MAX_WATCH_ACTIVITY_MS + 1))

        assertNull(resolveCompletedWatchActivity("EXERCISE", "RUNNING", t0, t0 + MIN_WATCH_EXERCISE_MS - 1))
        assertEquals(
            MappedWatchActivity("running", "Running", "EXERCISE"),
            resolveCompletedWatchActivity("EXERCISE", "RUNNING", t0, t0 + MIN_WATCH_EXERCISE_MS),
        )
        assertNull(resolveCompletedWatchActivity("PASSIVE", null, t0, t0 + MIN_WATCH_SLEEP_MS))
    }
}
