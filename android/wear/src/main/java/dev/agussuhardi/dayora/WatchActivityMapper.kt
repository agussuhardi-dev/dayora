package dev.agussuhardi.dayora

internal const val MIN_WATCH_SLEEP_MS = 3 * 60 * 60 * 1000L
internal const val MIN_WATCH_EXERCISE_MS = 5 * 60 * 1000L
internal const val MAX_WATCH_ACTIVITY_MS = 24 * 60 * 60 * 1000L

internal data class MappedWatchActivity(
    val target: String,
    val label: String,
    val category: String,
)

internal fun mapExerciseActivity(exerciseTypeName: String?): MappedWatchActivity =
    when (exerciseTypeName?.uppercase()) {
        "RUNNING", "RUNNING_TREADMILL" -> MappedWatchActivity("running", "Running", "EXERCISE")
        "WALKING" -> MappedWatchActivity("walking", "Walking", "EXERCISE")
        "BIKING", "BIKING_STATIONARY", "MOUNTAIN_BIKING" -> MappedWatchActivity("cycling", "Cycling", "EXERCISE")
        "SWIMMING_POOL", "SWIMMING_OPEN_WATER" -> MappedWatchActivity("swimming", "Swimming", "EXERCISE")
        "HIKING", "BACKPACKING" -> MappedWatchActivity("hiking", "Hiking", "EXERCISE")
        "YOGA", "PILATES", "MEDITATION", "GUIDED_BREATHING" -> MappedWatchActivity("yoga", "Yoga", "EXERCISE")
        "ELLIPTICAL", "ROWING_MACHINE", "STAIR_CLIMBING_MACHINE" -> MappedWatchActivity("cardio", "Cardio", "EXERCISE")
        else -> MappedWatchActivity("workout", "Workout", "EXERCISE")
    }

internal fun resolveCompletedWatchActivity(
    activeKind: String,
    exerciseTypeName: String?,
    startedAtMs: Long,
    endedAtMs: Long,
): MappedWatchActivity? {
    if (startedAtMs <= 0L || endedAtMs <= startedAtMs) return null
    val duration = endedAtMs - startedAtMs
    return when (activeKind) {
        "ASLEEP" -> if (duration in MIN_WATCH_SLEEP_MS..MAX_WATCH_ACTIVITY_MS) {
            MappedWatchActivity("sleep", "Sleep", "REST")
        } else {
            null
        }
        "EXERCISE" -> if (duration in MIN_WATCH_EXERCISE_MS..MAX_WATCH_ACTIVITY_MS) {
            mapExerciseActivity(exerciseTypeName)
        } else {
            null
        }
        else -> null
    }
}
