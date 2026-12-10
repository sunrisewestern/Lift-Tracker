package com.lifttracker.app.domain

import java.time.Instant
import java.time.ZoneId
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
    val averageRecoveryBpm: Int?,
    val referenceSource: MaxHeartRateSource = MaxHeartRateSource.HIGHEST_RECORDED,
    /** Set when zones are shares of the heart rate reserve (max − resting) instead of the maximum. */
    val restingBpm: Int? = null,
    /** Energy from heart rate, age, weight and sex; null when body data is missing. */
    val caloriesKcal: Int? = null
)

/** How a set's start was found. */
enum class SetStartSource {
    /** The rest before it was skipped: the user said they were starting. */
    SKIPPED_REST,
    /** Heart rate started climbing from the rest's low point. */
    HEART_RATE
}

/** One ticked-off set matched against heart rate. */
data class SetAnalysis(
    val setId: String,
    val setNumber: Int,
    val setType: SetType,
    val completedAtEpochMs: Long,
    /**
     * When the set started: a skipped rest before it, else where heart rate began to climb; null when
     * neither shows it. The rest timer running out is not used, as the next set often starts later.
     */
    val startedAtEpochMs: Long?,
    val startSource: SetStartSource? = null,
    /** Seconds from [startedAtEpochMs] to the tick; null when the start is not known. */
    val workSeconds: Long?,
    /** Seconds from the previous set's tick to this set's start; null when either is not known. */
    val restBeforeSeconds: Long?,
    /** Average heart rate while the set was done; null without a known start or samples. */
    val averageBpm: Int?,
    /** Highest heart rate from the set's start (or the previous tick) to shortly after its tick. */
    val peakBpm: Int?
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
    /** [bestOneRepMaxKg] divided by body weight; null without body weight or a weighted set. */
    val oneRepMaxPerBodyWeight: Double?,
    /** Seconds from the end of the set before its first set to its last set; null without set times. */
    val activeSeconds: Long?,
    val averageRestSeconds: Int?,
    val averageBpm: Int?,
    val peakBpm: Int?,
    /** Ticked-off sets in the order they were done. */
    val sets: List<SetAnalysis> = emptyList()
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
    val comparison: SessionComparison?,
    /** Average time per set, for sets whose start is known (a skipped rest or the heart rate climb). */
    val averageWorkSeconds: Int? = null,
    /** Ticks taken back during the workout (mis-presses); the set times already account for them. */
    val undoneTicks: Int = 0
) {
    val hasSetTimes: Boolean get() = averageRestSeconds != null || exercises.any { it.activeSeconds != null }
}

/** Turns one logged workout, its heart rate and set times into the numbers on the workout analysis card. */
object SessionAnalyzer {
    /** A gap between sets longer than this is treated as a break, not rest. */
    const val MAX_REST_SECONDS = 600L

    /** Heart rate keeps rising for a little while after a set ends; the set's peak looks this far past the tick. */
    private const val PEAK_AFTER_TICK_MS = 20_000L

    /** A start this close to a tick is not taken as the set's start (a set takes longer). */
    private const val MIN_WORK_MS = 5_000L

    /** Samples within this of the rest's lowest heart rate still count as the low point. */
    private const val RISE_TOLERANCE_BPM = 3.0

    /** Heart rate must climb at least this much from the rest's low to the tick to mark a start. */
    private const val MIN_RISE_BPM = 8.0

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
     *   same routine and, without a max heart rate or age in [body], for the highest heart rate recorded.
     * @param body the user's body data: max heart rate (entered, else estimated from age), resting
     *   heart rate for heart rate reserve zones, and age, sex and weight for calories.
     * @param bodyWeightKg the weight to use; defaults to the entered one.
     */
    fun analyze(
        session: WorkoutSession,
        history: List<WorkoutSession> = emptyList(),
        body: BodyProfile = BodyProfile(),
        bodyWeightKg: Double? = body.weightKg
    ): SessionAnalysis {
        val sessionYear = Instant.ofEpochSecond(session.startTimeEpochSeconds).atZone(ZoneId.systemDefault()).year
        val age = body.ageIn(sessionYear)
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

        // Matching sets may look before the saved start (pausing moves it later), so use every sample.
        val setSamples = session.heartRateSamples
            .filter { it.heartRate in 1.0..300.0 && it.heartRateTimestampMs <= endMs }
            .sortedBy { it.heartRateTimestampMs }

        // Ticks mark when sets ended. A set's start: a skipped rest after the previous tick, else where
        // heart rate began to climb toward the tick. The rest timer running out is not a start.
        val skips = session.events
            .filter { it.type == WorkoutEventType.REST_SKIPPED }
            .map { it.atEpochMs }
            .sorted()
        val startsWithSource = timedSets.mapIndexed { i, timed ->
            // The first set may come before the saved start (see above); then look back the longest rest.
            val previousTick = timedSets.getOrNull(i - 1)?.atMs
                ?: if (startMs < timed.atMs) startMs else timed.atMs - MAX_REST_SECONDS * 1000L
            val earliest = maxOf(previousTick, timed.atMs - MAX_REST_SECONDS * 1000L)
            skips.lastOrNull { it > earliest && it <= timed.atMs - MIN_WORK_MS }
                ?.let { it to SetStartSource.SKIPPED_REST }
                ?: heartRateRiseStart(setSamples, earliest, timed.atMs)?.let { it to SetStartSource.HEART_RATE }
        }
        val setStarts = startsWithSource.map { it?.first }

        // Rest between sets runs from a tick to the next set's start. When any start is known only those
        // rests count; tick-to-tick gaps (rest plus the next set's work) are used only when none is.
        val tickGaps = timedSets.indices.drop(1).map { i ->
            Triple(timedSets[i - 1], timedSets[i], (timedSets[i].atMs - timedSets[i - 1].atMs) / 1000L)
        }
        val knownRests = timedSets.indices.drop(1).mapNotNull { i ->
            setStarts[i]?.let { Triple(timedSets[i - 1], timedSets[i], (it - timedSets[i - 1].atMs) / 1000L) }
        }
        val rests = (knownRests.ifEmpty { tickGaps }).filter { it.third in 1..MAX_REST_SECONDS }

        val setAnalyses = timedSets.mapIndexed { i, timed ->
            val start = setStarts[i]
            val previousTick = timedSets.getOrNull(i - 1)?.atMs
            // After the start sample, which is the rest's low point.
            val during = start?.let { from -> setSamples.filter { it.heartRateTimestampMs in (from + 1)..timed.atMs } }.orEmpty()
            // Not the previous set's own peak just after its tick, nor the next set's.
            val peakFrom = start ?: previousTick?.let { minOf(it + PEAK_AFTER_TICK_MS, timed.atMs) }
                ?: (timed.atMs - MAX_REST_SECONDS * 1000L)
            val peakTo = minOf(
                timed.atMs + PEAK_AFTER_TICK_MS,
                timedSets.getOrNull(i + 1)?.let { next -> (setStarts[i + 1] ?: next.atMs) - 1 } ?: Long.MAX_VALUE
            ).coerceAtLeast(timed.atMs)
            val peak = setSamples
                .filter { it.heartRateTimestampMs in peakFrom..peakTo }
                .maxOfOrNull { it.heartRate }
            timed.exerciseIndex to SetAnalysis(
                setId = timed.set.id,
                setNumber = timed.set.setNumber,
                setType = timed.set.setType,
                completedAtEpochMs = timed.atMs,
                startedAtEpochMs = start,
                startSource = startsWithSource[i]?.second,
                workSeconds = start?.let { (timed.atMs - it) / 1000L },
                restBeforeSeconds = if (start != null && previousTick != null) {
                    ((start - previousTick) / 1000L).takeIf { it in 0..MAX_REST_SECONDS }
                } else {
                    null
                },
                averageBpm = during.takeIf { it.isNotEmpty() }?.map { it.heartRate }?.average()?.roundToInt(),
                peakBpm = peak?.roundToInt()
            )
        }

        val (referenceMax, referenceSource) = referenceMaxOf(body, sessionYear, history + session)
        val resting = body.restingHeartRateBpm?.takeIf { it in 1 until referenceMax }

        val heartRate = if (samples.isEmpty()) {
            null
        } else {
            heartRateSummary(samples, startMs, endMs, referenceMax, resting, timedSets, setStarts).let { summary ->
                summary.copy(
                    referenceSource = referenceSource,
                    caloriesKcal = BodyMetrics.heartRateCalories(
                        averageBpm = samples.map { it.heartRate }.average(),
                        minutes = session.durationSeconds / 60.0,
                        ageYears = age,
                        weightKg = bodyWeightKg,
                        sex = body.sex
                    )?.roundToInt()
                )
            }
        }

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
                oneRepMaxPerBodyWeight = null,
                activeSeconds = window?.let { (from, to) -> ((to - from) / 1000L).coerceAtLeast(0L) },
                averageRestSeconds = ownRests.takeIf { it.isNotEmpty() }?.map { it.third }?.average()?.roundToInt(),
                averageBpm = windowBpm.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
                peakBpm = windowBpm.maxOrNull()?.roundToInt(),
                sets = setAnalyses.filter { it.first == idx }.map { it.second }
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
            exercises = exercises.map { ex ->
                val ratio = bodyWeightKg?.takeIf { it > 0.0 && ex.bestOneRepMaxKg > 0.0 }?.let { ex.bestOneRepMaxKg / it }
                ex.copy(oneRepMaxPerBodyWeight = ratio)
            },
            comparison = previousOf(session, history)?.let { compare(session, it) },
            averageWorkSeconds = setAnalyses.mapNotNull { it.second.workSeconds }.takeIf { it.isNotEmpty() }
                ?.average()?.roundToInt(),
            undoneTicks = session.exercises.flatMap { ex -> ex.sets.map { it.id } }.toSet().let { setIds ->
                // Ticks taken back on sets that were later deleted don't count.
                session.events.count { it.type == WorkoutEventType.SET_UNCOMPLETED && it.setId in setIds }
            }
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

    /**
     * Where heart rate began climbing toward a set that ended at [tickMs]: the last moment it was
     * at the low point of the time since [fromMs]. Null without a clear climb.
     */
    private fun heartRateRiseStart(samples: List<HeartRateSamplePoint>, fromMs: Long, tickMs: Long): Long? {
        val window = samples.filter { it.heartRateTimestampMs in fromMs..tickMs }
        if (window.size < 3) return null
        val low = window.minOf { it.heartRate }
        val lastLow = window.last { it.heartRate <= low + RISE_TOLERANCE_BPM }
        if (tickMs - lastLow.heartRateTimestampMs < MIN_WORK_MS) return null
        // Only samples after the low point: a higher reading before it means heart rate was falling.
        val nearTick = samples
            .filter {
                it.heartRateTimestampMs > lastLow.heartRateTimestampMs &&
                    it.heartRateTimestampMs in (tickMs - 10_000L)..(tickMs + PEAK_AFTER_TICK_MS)
            }
            .maxOfOrNull { it.heartRate } ?: return null
        return lastLow.heartRateTimestampMs.takeIf { nearTick - low >= MIN_RISE_BPM }
    }

    /** Entered max heart rate, else one estimated from age, else the highest recorded in [sessions]. */
    fun referenceMaxOf(body: BodyProfile, year: Int, sessions: List<WorkoutSession>): Pair<Int, MaxHeartRateSource> {
        body.maxHeartRateBpm?.takeIf { it > 0 }?.let { return it to MaxHeartRateSource.ENTERED }
        body.estimatedMaxHeartRate(year)?.let { return it to MaxHeartRateSource.AGE_ESTIMATE }
        val recorded = sessions.maxOfOrNull { s ->
            s.heartRateSamples.filter { it.heartRate in 1.0..300.0 }.maxOfOrNull { it.heartRate } ?: 0.0
        }?.roundToInt() ?: 0
        return recorded to MaxHeartRateSource.HIGHEST_RECORDED
    }

    private fun heartRateSummary(
        samples: List<HeartRateSamplePoint>,
        startMs: Long,
        endMs: Long,
        referenceMax: Int,
        resting: Int?,
        timedSets: List<TimedSet>,
        setStarts: List<Long?>
    ): HeartRateSummary {
        val bpm = samples.map { it.heartRate }
        val zoneSeconds = LongArray(6)
        samples.forEachIndexed { i, sample ->
            val nextMs = samples.getOrNull(i + 1)?.heartRateTimestampMs ?: endMs
            val spanMs = (nextMs - sample.heartRateTimestampMs).coerceIn(0L, MAX_SAMPLE_SPAN_MS)
            zoneSeconds[zoneOf(sample.heartRate, referenceMax, resting)] += spanMs
        }
        val zones = listOf(HeartRateZoneTime(0, "Below zones", 0, zoneSeconds[0] / 1000L)) +
            ZONE_FLOORS.reversed().map { (zone, label, floor) ->
                HeartRateZoneTime(zone, label, floor, zoneSeconds[zone] / 1000L)
            }

        // Recovery: highest bpm within 20 s of ticking off a set, minus the lowest bpm before the next set.
        val recoveries = timedSets.indices.drop(1).mapNotNull { i ->
            val done = timedSets[i - 1]
            // The rest ends where the next set starts, when that is known.
            val restEnd = setStarts[i] ?: timedSets[i].atMs
            if ((restEnd - done.atMs) / 1000L !in 30..MAX_REST_SECONDS) return@mapNotNull null
            val peak = samples.filter { it.heartRateTimestampMs in (done.atMs - 20_000L)..(done.atMs + 20_000L) }
                .maxByOrNull { it.heartRate } ?: return@mapNotNull null
            // The low point must come after the peak, or a still-rising heart rate would count as recovery.
            val low = samples.filter { it.heartRateTimestampMs in peak.heartRateTimestampMs..restEnd }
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
            averageRecoveryBpm = recoveries.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
            restingBpm = resting
        )
    }

    /**
     * 0 below zone 1, else 1 to 5. With [resting], zones are shares of the heart rate reserve
     * (Karvonen): (bpm − resting) / (max − resting).
     */
    fun zoneOf(bpm: Double, referenceMax: Int, resting: Int? = null): Int {
        if (referenceMax <= 0) return 0
        val percent = if (resting != null && resting in 1 until referenceMax) {
            (bpm - resting) * 100.0 / (referenceMax - resting)
        } else {
            bpm * 100.0 / referenceMax
        }
        return ZONE_FLOORS.firstOrNull { percent >= it.third }?.first ?: 0
    }
}
