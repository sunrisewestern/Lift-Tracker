package com.lifttracker.app.domain

import kotlin.math.abs
import kotlin.math.roundToInt

/** Chest strap and watch side by side, over the time both were recording. */
data class HeartRateComparison(
    /** Seconds from the workout's start to bpm, for the chart. */
    val strapPoints: List<Pair<Long, Int>>,
    val watchPoints: List<Pair<Long, Int>>,
    /** Watch samples with a strap sample within [HeartRateMerge.STRAP_COVER_MS]; the figures below use only these. */
    val pairedSamples: Int,
    val strapAverageBpm: Int,
    val watchAverageBpm: Int,
    val strapPeakBpm: Int,
    val watchPeakBpm: Int,
    /** Watch minus strap, averaged: negative when the watch reads low. */
    val meanDifferenceBpm: Int,
    /** How far apart they are on average, either way. */
    val meanAbsoluteDifferenceBpm: Int
)

/**
 * Combines heart rate from a Polar H10 chest strap and the watch. The strap is more accurate,
 * above all while you grip a bar, so its samples win; a watch sample is kept only where the strap
 * has nothing within [STRAP_COVER_MS] of it (strap off, out of range or without skin contact).
 */
object HeartRateMerge {
    /** A strap sample stands for this long either side of it. It sends one about every second. */
    const val STRAP_COVER_MS = 5_000L

    /**
     * [samples] with watch samples the strap covers removed, in time order. Without strap samples
     * they come back unchanged.
     */
    fun merge(samples: List<HeartRateSamplePoint>): List<HeartRateSamplePoint> {
        val strapTimes = strapTimes(samples)
        if (strapTimes.isEmpty()) return samples
        return samples
            .filter { it.source == HeartRateSampleSource.POLAR_H10 || nearestStrap(strapTimes, it.heartRateTimestampMs) == null }
            .sortedBy { it.heartRateTimestampMs }
    }

    /** The watch samples [merge] removes, in time order: kept to compare the two devices. */
    fun replacedWatchSamples(samples: List<HeartRateSamplePoint>): List<HeartRateSamplePoint> {
        val strapTimes = strapTimes(samples)
        if (strapTimes.isEmpty()) return emptyList()
        return samples
            .filter { it.source == HeartRateSampleSource.WATCH && nearestStrap(strapTimes, it.heartRateTimestampMs) != null }
            .sortedBy { it.heartRateTimestampMs }
    }

    /** What to show as the heart rate's source; null for the watch alone (the usual case, shown as before). */
    fun describeSource(samples: List<HeartRateSamplePoint>): String? {
        val strap = samples.count { it.source == HeartRateSampleSource.POLAR_H10 }
        return when {
            strap == 0 -> null
            strap == samples.size -> "Polar H10 chest strap"
            else -> "Polar H10 chest strap, watch where the strap dropped out"
        }
    }

    /**
     * Strap against watch for [session]; null unless the watch was recording while the strap was.
     * Each watch sample is paired with the strap sample nearest in time.
     */
    fun compare(session: WorkoutSession): HeartRateComparison? {
        val startMs = session.startTimeEpochSeconds * 1000L
        val endMs = session.endTimeEpochSeconds * 1000L
        fun valid(sample: HeartRateSamplePoint) = sample.heartRate in 1.0..300.0 && sample.heartRateTimestampMs in startMs..endMs
        val strap = session.heartRateSamples
            .filter { it.source == HeartRateSampleSource.POLAR_H10 && valid(it) }
            .sortedBy { it.heartRateTimestampMs }
        if (strap.isEmpty()) return null
        val watch = (session.heartRateSamples.filter { it.source == HeartRateSampleSource.WATCH } + session.watchComparisonSamples)
            .filter(::valid)
            .sortedBy { it.heartRateTimestampMs }
        val strapTimes = strap.map { it.heartRateTimestampMs }
        val pairs = watch.mapNotNull { sample ->
            nearestStrap(strapTimes, sample.heartRateTimestampMs)?.let { index -> strap[index].heartRate to sample.heartRate }
        }
        if (pairs.isEmpty()) return null
        fun points(samples: List<HeartRateSamplePoint>) =
            samples.map { (it.heartRateTimestampMs - startMs) / 1000L to it.heartRate.roundToInt() }
        return HeartRateComparison(
            strapPoints = points(strap),
            watchPoints = points(watch),
            pairedSamples = pairs.size,
            strapAverageBpm = pairs.map { it.first }.average().roundToInt(),
            watchAverageBpm = pairs.map { it.second }.average().roundToInt(),
            strapPeakBpm = pairs.maxOf { it.first }.roundToInt(),
            watchPeakBpm = pairs.maxOf { it.second }.roundToInt(),
            meanDifferenceBpm = pairs.map { it.second - it.first }.average().roundToInt(),
            meanAbsoluteDifferenceBpm = pairs.map { abs(it.second - it.first) }.average().roundToInt()
        )
    }

    private fun strapTimes(samples: List<HeartRateSamplePoint>): List<Long> =
        samples.filter { it.source == HeartRateSampleSource.POLAR_H10 }.map { it.heartRateTimestampMs }.sorted()

    /** Index in [sortedStrapTimes] of the strap sample nearest [atMs], if within [STRAP_COVER_MS]; else null. */
    private fun nearestStrap(sortedStrapTimes: List<Long>, atMs: Long): Int? {
        val found = sortedStrapTimes.binarySearch(atMs)
        if (found >= 0) return found
        val after = -found - 1
        return listOf(after - 1, after)
            .filter { it in sortedStrapTimes.indices }
            .minByOrNull { abs(sortedStrapTimes[it] - atMs) }
            ?.takeIf { abs(sortedStrapTimes[it] - atMs) <= STRAP_COVER_MS }
    }
}
