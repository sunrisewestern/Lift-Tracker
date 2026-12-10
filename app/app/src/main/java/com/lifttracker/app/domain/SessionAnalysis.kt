package com.lifttracker.app.domain

import kotlin.math.roundToInt

/** One heart rate zone, as a share of the reference maximum heart rate. */
data class HeartRateZoneTime(
    /** 1 to 5; 0 is below zone 1 (under 50% of the maximum). */
    val zone: Int,
    val label: String,
    val lowerPercent: Int,
    val seconds: Long
)

data class HeartRateSummary(
    val averageBpm: Int,
    val minBpm: Int,
    val maxBpm: Int,
    /** Seconds since the workout started, paired with bpm, in time order. */
    val points: List<Pair<Long, Int>>,
    val zones: List<HeartRateZoneTime>,
    /** The maximum heart rate the zones are measured against. */
    val referenceMaxBpm: Int,
    /** Average drop in bpm from the end of a set to the lowest point of the rest after it; null without enough data. */
    val averageRecoveryBpm: Int?
)

data class ExerciseAnalysis(
    val entryId: String,
    val title: String,
    val measure: ExerciseMeasure,
    val completedSets: Int,
    val totalSets: Int,
    val volumeKg: Double,
    /** Best estimated one-rep max of a completed weighted set; 0 when none. */
    val bestOneRepMaxKg: Double,
    /** Seconds from the end of the set before its first set to its last set; null without set times. */
    val activeSeconds: Long?,
    val averageRestSeconds: Int?,
    val averageBpm: Int?,
    val peakBpm: Int?
)

/** How this workout compares with the previous one of the same routine. */
data class SessionComparison(
    val previousSessionId: String,
    val previousEndEpochSeconds: Long,
    val volumeChangeKg: Double,
    val completedSetsChange: Int,
    val durationChangeSeconds: Long,
    /** Null when either workout has no heart rate. */
    val averageBpmChange: Int?
)

data class SessionAnalysis(
    val durationSeconds: Long,
    val completedSets: Int,
    val totalSets: Int,
    val totalVolumeKg: Double,
    /** Working volume per minute of the workout. */
    val volumePerMinuteKg: Double,
    /** Average gap between ticked-off sets, ignoring breaks over [SessionAnalyzer.MAX_REST_SECONDS]; null without set times. */
    val averageRestSeconds: Int?,
    val heartRate: HeartRateSummary?,
    val exercises: List<ExerciseAnalysis>,
    val comparison: SessionComparison?
) {
    val hasSetTimes: Boolean get() = averageRestSeconds != null || exercises.any { it.activeSeconds != null }
}

/** Turns one logged workout, its heart rate and set times into the numbers on the workout analysis card. */
object SessionAnalyzer {
    /** A gap between sets longer than this is treated as a break, not rest. */
    const val MAX_REST_SECONDS = 600L

    /** A heart rate sample counts for at most this long when timing the zones (covers dropped samples). */
    private const val MAX_SAMPLE_SPAN_MS = 30_000L

    /** Zones start at these shares of the maximum heart rate. */
    private val ZONE_FLOORS = listOf(
        Triple(5, "Max", 90),
        Triple(4, "Hard", 80),
        Triple(3, "Moderate", 70),
        Triple(2, "Light", 60),
        Triple(1, "Very light", 50)
    )

    private data class TimedSet(val exerciseIndex: Int, val set: WorkoutSetEntry, val atMs: Long)

    /**
     * @param history every logged workout, used for the comparison with the previous workout of the
     *   same routine and, when [maxHeartRateBpm] is null, for the highest heart rate ever recorded.
     * @param maxHeartRateBpm the maximum the zones are measured against; null to use the highest
     *   heart rate recorded in [history] and [session].
     */
    fun analyze(
        session: WorkoutSession,
        history: List<WorkoutSession> = emptyList(),
        maxHeartRateBpm: Int? = null
    ): SessionAnalysis {
        val startMs = session.startTimeEpochSeconds * 1000L
        val endMs = session.endTimeEpochSeconds * 1000L
        val samples = session.heartRateSamples
            .filter { it.heartRate in 1.0..300.0 && it.heartRateTimestampMs in startMs..endMs }
            .sortedBy { it.heartRateTimestampMs }

        val timedSets = session.exercises.flatMapIndexed { idx, ex ->
            // Any recorded time counts: pausing moves the saved start later than the real one.
            ex.sets.filter { it.completed && it.completedAtEpochMs > 0L }
                .map { TimedSet(idx, it, it.completedAtEpochMs) }
        }.sortedBy { it.atMs }

        // Gaps between consecutive ticked-off sets; the first set's lead-in is not rest.
        val gaps = timedSets.zipWithNext { before, after -> Triple(before, after, (after.atMs - before.atMs) / 1000L) }
        val rests = gaps.filter { it.third in 1..MAX_REST_SECONDS }

        val referenceMax = maxHeartRateBpm?.takeIf { it > 0 }
            ?: (history + session).maxOfOrNull { s ->
                s.heartRateSamples.filter { it.heartRate in 1.0..300.0 }.maxOfOrNull { it.heartRate } ?: 0.0
            }
                ?.roundToInt()?.takeIf { it > 0 }
            ?: 0

        val heartRate = if (samples.isEmpty()) null else heartRateSummary(samples, startMs, endMs, referenceMax, timedSets)

        val exercises = session.exercises.mapIndexed { idx, ex ->
            val mine = timedSets.filter { it.exerciseIndex == idx }
            val window = if (mine.isEmpty()) {
                null
            } else {
                val firstPos = timedSets.indexOf(mine.first())
                val before = timedSets.getOrNull(firstPos - 1)?.atMs ?: startMs
                // A long break before the exercise is not part of it.
                val from = maxOf(before, mine.first().atMs - MAX_REST_SECONDS * 1000L)
                from.coerceAtMost(mine.first().atMs) to mine.last().atMs
            }
            val windowBpm = window?.let { (from, to) ->
                samples.filter { it.heartRateTimestampMs in from..to }.map { it.heartRate }
            }.orEmpty()
            val ownRests = rests.filter { it.first.exerciseIndex == idx && it.second.exerciseIndex == idx }
            ExerciseAnalysis(
                entryId = ex.id,
                title = ex.exerciseTitle,
                measure = ex.measure,
                completedSets = ex.sets.count { it.completed },
                totalSets = ex.sets.size,
                volumeKg = ex.sets.sumOf { WorkoutMechanics.calculateSetVolume(it.weightKg, it.reps, it.setType, it.completed) },
                bestOneRepMaxKg = if (ex.measure.usesWeight) {
                    ex.sets.filter {
                        it.completed && it.setType != SetType.WARMUP && it.repType != RepType.SECONDS &&
                            it.weightKg > 0.0 && it.reps > 0
                    }
                        .maxOfOrNull { WorkoutMechanics.estimateOneRepMax(it.weightKg, it.reps) } ?: 0.0
                } else {
                    0.0
                },
                activeSeconds = window?.let { (from, to) -> ((to - from) / 1000L).coerceAtLeast(0L) },
                averageRestSeconds = ownRests.takeIf { it.isNotEmpty() }?.map { it.third }?.average()?.roundToInt(),
                averageBpm = windowBpm.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
                peakBpm = windowBpm.maxOrNull()?.roundToInt()
            )
        }

        val durationMinutes = session.durationSeconds / 60.0
        return SessionAnalysis(
            durationSeconds = session.durationSeconds,
            completedSets = session.completedSetsCount,
            totalSets = session.exercises.sumOf { it.sets.size },
            totalVolumeKg = session.totalVolumeKg,
            volumePerMinuteKg = if (durationMinutes > 0.0) session.totalVolumeKg / durationMinutes else 0.0,
            averageRestSeconds = rests.takeIf { it.isNotEmpty() }?.map { it.third }?.average()?.roundToInt(),
            heartRate = heartRate,
            exercises = exercises,
            comparison = previousOf(session, history)?.let { compare(session, it) }
        )
    }

    /** The latest workout before [session] from the same routine (by id, else by title). */
    fun previousOf(session: WorkoutSession, history: List<WorkoutSession>): WorkoutSession? =
        history
            .filter { it.id != session.id && it.endTimeEpochSeconds < session.endTimeEpochSeconds }
            .filter {
                if (session.routineId.isNotBlank() && it.routineId.isNotBlank()) {
                    it.routineId == session.routineId
                } else {
                    it.title == session.title
                }
            }
            .maxByOrNull { it.endTimeEpochSeconds }

    private fun compare(current: WorkoutSession, previous: WorkoutSession): SessionComparison {
        val currentBpm = averageBpmOf(current)
        val previousBpm = averageBpmOf(previous)
        return SessionComparison(
            previousSessionId = previous.id,
            previousEndEpochSeconds = previous.endTimeEpochSeconds,
            volumeChangeKg = current.totalVolumeKg - previous.totalVolumeKg,
            completedSetsChange = current.completedSetsCount - previous.completedSetsCount,
            durationChangeSeconds = current.durationSeconds - previous.durationSeconds,
            averageBpmChange = if (currentBpm > 0 && previousBpm > 0) currentBpm - previousBpm else null
        )
    }

    private fun averageBpmOf(session: WorkoutSession): Int =
        session.averageHeartRateBpm.takeIf { it > 0 }
            ?: session.heartRateSamples.takeIf { it.isNotEmpty() }?.map { it.heartRate }?.average()?.roundToInt()
            ?: 0

    private fun heartRateSummary(
        samples: List<HeartRateSamplePoint>,
        startMs: Long,
        endMs: Long,
        referenceMax: Int,
        timedSets: List<TimedSet>
    ): HeartRateSummary {
        val bpm = samples.map { it.heartRate }
        val zoneSeconds = LongArray(6)
        samples.forEachIndexed { i, sample ->
            val nextMs = samples.getOrNull(i + 1)?.heartRateTimestampMs ?: endMs
            val spanMs = (nextMs - sample.heartRateTimestampMs).coerceIn(0L, MAX_SAMPLE_SPAN_MS)
            zoneSeconds[zoneOf(sample.heartRate, referenceMax)] += spanMs
        }
        val zones = listOf(HeartRateZoneTime(0, "Below zones", 0, zoneSeconds[0] / 1000L)) +
            ZONE_FLOORS.reversed().map { (zone, label, floor) ->
                HeartRateZoneTime(zone, label, floor, zoneSeconds[zone] / 1000L)
            }

        // Recovery: highest bpm within 20 s of ticking off a set, minus the lowest bpm before the next set.
        val recoveries = timedSets.zipWithNext().mapNotNull { (done, next) ->
            if ((next.atMs - done.atMs) / 1000L !in 30..MAX_REST_SECONDS) return@mapNotNull null
            val peak = samples.filter { it.heartRateTimestampMs in (done.atMs - 20_000L)..(done.atMs + 20_000L) }
                .maxByOrNull { it.heartRate } ?: return@mapNotNull null
            // The low point must come after the peak, or a still-rising heart rate would count as recovery.
            val low = samples.filter { it.heartRateTimestampMs in peak.heartRateTimestampMs..next.atMs }
                .minOfOrNull { it.heartRate } ?: return@mapNotNull null
            (peak.heartRate - low).coerceAtLeast(0.0)
        }

        return HeartRateSummary(
            averageBpm = bpm.average().roundToInt(),
            minBpm = bpm.min().roundToInt(),
            maxBpm = bpm.max().roundToInt(),
            points = samples.map { (it.heartRateTimestampMs - startMs) / 1000L to it.heartRate.roundToInt() },
            zones = zones,
            referenceMaxBpm = referenceMax,
            averageRecoveryBpm = recoveries.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        )
    }

    /** 0 below zone 1, else 1 to 5. */
    fun zoneOf(bpm: Double, referenceMax: Int): Int {
        if (referenceMax <= 0) return 0
        val percent = bpm * 100.0 / referenceMax
        return ZONE_FLOORS.firstOrNull { percent >= it.third }?.first ?: 0
    }
}
