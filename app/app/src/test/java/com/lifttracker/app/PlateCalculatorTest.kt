package com.lifttracker.app

import com.lifttracker.app.domain.PlateCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateCalculatorTest {
    private val kg = PlateCalculator.DEFAULT_PLATES_KG
    private val lb = PlateCalculator.DEFAULT_PLATES_LBS

    @Test
    fun exactKgLoadUsesHeaviestPlatesFirst() {
        val load = PlateCalculator.load(102.5, 20.0, kg)!!
        assertTrue(load.exact)
        assertEquals(listOf(25.0, 15.0, 1.25), load.perSide)
        assertEquals(102.5, load.total, 1e-9)
        assertEquals("25 · 15 · 1.25", PlateCalculator.describePerSide(load.perSide))
    }

    @Test
    fun repeatedPlatesAreFolded() {
        val load = PlateCalculator.load(140.0, 20.0, kg)!!
        assertEquals(listOf(25.0, 25.0, 10.0), load.perSide)
        assertEquals("25×2 · 10", PlateCalculator.describePerSide(load.perSide))
    }

    @Test
    fun poundsWithStandardBar() {
        val load = PlateCalculator.load(225.0, 45.0, lb)!!
        assertEquals(listOf(45.0, 45.0), load.perSide)
        val odd = PlateCalculator.load(185.0, 45.0, lb)!!
        assertEquals(listOf(45.0, 25.0), odd.perSide)
    }

    @Test
    fun findsBestLoadWhenGreedyWouldFail() {
        // No 5s: 20 per side is 10 + 10, which taking 15 first would miss.
        val load = PlateCalculator.load(60.0, 20.0, listOf(15.0, 10.0))!!
        assertTrue(load.exact)
        assertEquals(listOf(10.0, 10.0), load.perSide)
    }

    @Test
    fun unreachableWeightGivesNearestLighterOnTie() {
        val load = PlateCalculator.load(102.5, 20.0, listOf(25.0, 20.0, 15.0, 10.0, 5.0, 2.5))!!
        assertFalse(load.exact)
        assertEquals(100.0, load.total, 1e-9)
        val above = PlateCalculator.load(104.0, 20.0, listOf(25.0, 20.0, 15.0, 10.0, 5.0, 2.5))!!
        assertEquals(105.0, above.total, 1e-9)
    }

    @Test
    fun exactHalfwayTieGoesLighter() {
        // 101.25 is exactly halfway between 100 and 102.5 with the default kg plates.
        val load = PlateCalculator.load(101.25, 20.0, kg)!!
        assertFalse(load.exact)
        assertEquals(100.0, load.total, 1e-9)
        assertEquals(20.0, PlateCalculator.load(20.25, 20.0, listOf(0.25))!!.total, 1e-9)
        assertTrue(PlateCalculator.load(20.5, 20.0, listOf(0.25))!!.exact)
    }

    @Test
    fun absurdOrInvalidTargetsGiveNoHint() {
        assertNull(PlateCalculator.load(10_000_000.0, 20.0, kg))
        assertNull(PlateCalculator.load(Double.NaN, 20.0, kg))
        assertNull(PlateCalculator.load(Double.POSITIVE_INFINITY, 20.0, kg))
        assertTrue(PlateCalculator.load(500.0, 20.0, kg)!!.exact)
    }

    @Test
    fun barOnlyAndBelowBar() {
        assertTrue(PlateCalculator.load(20.0, 20.0, kg)!!.emptyBar)
        assertNull(PlateCalculator.load(15.0, 20.0, kg))
        assertNull(PlateCalculator.load(0.0, 20.0, kg))
    }

    @Test
    fun storedPlateListRoundTrips() {
        val encoded = PlateCalculator.encodePlates(listOf(1.25, 25.0, 2.5))
        assertEquals("25,2.5,1.25", encoded)
        assertEquals(listOf(25.0, 2.5, 1.25), PlateCalculator.parsePlates(encoded, kg))
        assertEquals(kg, PlateCalculator.parsePlates("", kg))
        assertEquals(kg, PlateCalculator.parsePlates("junk", kg))
    }
}

class CalendarShortTitleTest {
    @Test
    fun keepsTheNameBeforeTheDash() {
        assertEquals("Pull Day A", com.lifttracker.app.ui.calendarShortTitle("Pull Day A — Posterior Chain & Lats"))
        assertEquals("Upper", com.lifttracker.app.ui.calendarShortTitle("Upper - heavy"))
        assertEquals("Legs", com.lifttracker.app.ui.calendarShortTitle("Legs: squat focus"))
        assertEquals("Full Body Strength", com.lifttracker.app.ui.calendarShortTitle("  Full Body Strength "))
        assertEquals("— Odd", com.lifttracker.app.ui.calendarShortTitle("— Odd"))
    }
}
