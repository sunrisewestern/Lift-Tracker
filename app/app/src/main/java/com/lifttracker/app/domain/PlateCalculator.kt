package com.lifttracker.app.domain

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The plates to load on each side of a barbell for a target weight.
 *
 * [perSide] is heaviest first. [total] is what the bar weighs once loaded: the target when
 * [exact], otherwise the nearest weight the available plates can make.
 */
data class PlateLoad(
    val perSide: List<Double>,
    val total: Double,
    val exact: Boolean,
    val bar: Double,
) {
    val emptyBar: Boolean get() = perSide.isEmpty()
}

/** Works in the weight unit the user sees (kg or lb); plates come in pairs, one per side. */
object PlateCalculator {
    val DEFAULT_PLATES_KG = listOf(25.0, 20.0, 15.0, 10.0, 5.0, 2.5, 1.25)
    val DEFAULT_PLATES_LBS = listOf(45.0, 35.0, 25.0, 10.0, 5.0, 2.5)
    val PLATE_OPTIONS_KG = listOf(25.0, 20.0, 15.0, 10.0, 5.0, 2.5, 2.0, 1.25, 1.0, 0.5, 0.25)
    val PLATE_OPTIONS_LBS = listOf(55.0, 45.0, 35.0, 25.0, 15.0, 10.0, 5.0, 2.5, 1.25)
    val BAR_OPTIONS_KG = listOf(10.0, 15.0, 20.0)
    val BAR_OPTIONS_LBS = listOf(25.0, 35.0, 45.0)
    const val DEFAULT_BAR_KG = 20.0
    const val DEFAULT_BAR_LBS = 45.0

    /** Weights are compared in steps of 1/100 of a unit, which covers every plate above. */
    private const val SCALE = 100

    private fun units(w: Double) = (w * SCALE).roundToInt()

    /**
     * Loads [target] onto a [bar] using any number of pairs of [plates]. When no combination
     * makes the target exactly, picks the nearest reachable total (the lighter one on a tie).
     * Among loads of the same total, uses the fewest plates. Returns null when [target] is below
     * the bar or no plates are given and the target isn't the bar itself.
     */
    fun load(target: Double, bar: Double, plates: List<Double>): PlateLoad? {
        if (!target.isFinite() || !bar.isFinite() || target <= 0.0 || bar < 0.0 || target > MAX_TARGET) return null
        // Both sides together, so a target halfway between two loads stays exactly halfway.
        val excess = units(target - bar)
        if (excess < 0) return null
        if (excess == 0) return PlateLoad(emptyList(), bar, exact = true, bar = bar)
        val sizes = plates.filter { it.isFinite() }.map(::units).filter { it > 0 }.distinct().sortedDescending()
        if (sizes.isEmpty()) return null

        // Every load is a multiple of the plates' common divisor (1.25 kg for the default set), so
        // the search runs in those steps: per side, up to one heavy plate past the target, so a
        // nearest load just above the target can be found too.
        val step = sizes.reduce(::gcd)
        val steps = sizes.map { it / step }
        val limit = excess / (2 * step) + steps.first() + 1
        val count = IntArray(limit + 1) { Int.MAX_VALUE }
        val lastPlate = IntArray(limit + 1)
        count[0] = 0
        for (w in 1..limit) {
            for (p in steps) {
                if (p <= w && count[w - p] != Int.MAX_VALUE && count[w - p] + 1 < count[w]) {
                    count[w] = count[w - p] + 1
                    lastPlate[w] = p
                }
            }
        }
        // Distance compared on both sides' weight in hundredths; ties go to the lighter load.
        val best = (0..limit)
            .filter { count[it] != Int.MAX_VALUE }
            .minWithOrNull(compareBy<Int>({ abs(2L * it * step - excess) }, { it }))
            ?: 0
        val perSide = mutableListOf<Double>()
        var w = best
        while (w > 0) {
            perSide += lastPlate[w].toDouble() * step / SCALE
            w -= lastPlate[w]
        }
        perSide.sortDescending()
        val total = bar + 2.0 * best * step / SCALE
        return PlateLoad(perSide, total, exact = 2L * best * step == excess.toLong(), bar = bar)
    }

    /** Heavier targets (a typo like 10000) get no hint rather than a long search. */
    private const val MAX_TARGET = 2000.0

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    fun formatWeight(w: Double): String =
        if (w % 1.0 == 0.0) String.format(Locale.US, "%.0f", w)
        else String.format(Locale.US, "%.2f", w).trimEnd('0').trimEnd('.')

    /** "20 · 10 · 2.5", with repeats folded as "20×2". */
    fun describePerSide(perSide: List<Double>): String =
        perSide.groupBy { it }.entries
            .sortedByDescending { it.key }
            .joinToString(" · ") { (w, list) -> if (list.size > 1) "${formatWeight(w)}×${list.size}" else formatWeight(w) }

    /** Parses a stored plate list ("25,20,15"); falls back to [default] when empty or unreadable. */
    fun parsePlates(stored: String?, default: List<Double>): List<Double> =
        stored?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }?.filter { it > 0.0 }
            ?.takeIf { it.isNotEmpty() }?.distinct()?.sortedDescending() ?: default

    fun encodePlates(plates: List<Double>): String = plates.sortedDescending().joinToString(",") { formatWeight(it) }
}
