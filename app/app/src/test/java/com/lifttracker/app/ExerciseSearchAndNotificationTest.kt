package com.lifttracker.app

import com.lifttracker.app.domain.EquipmentType
import com.lifttracker.app.domain.ExerciseDefinition
import com.lifttracker.app.domain.ExerciseSearch
import com.lifttracker.app.domain.MuscleGroup
import com.lifttracker.app.notify.WorkoutSessionNotification
import com.lifttracker.shared.WearExerciseSummary
import com.lifttracker.shared.WearWorkoutState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExerciseSearchAndNotificationTest {
    private fun def(id: String, title: String, equipment: EquipmentType = EquipmentType.BARBELL) = ExerciseDefinition(
        id = id, title = title, primaryMuscle = MuscleGroup.CHEST, secondaryMuscles = emptyList(),
        equipment = equipment, targetMuscle = "pectorals", bodyPart = "chest",
        summaryNotes = "", instructions = emptyList(), coachingCues = emptyList()
    )

    @Test
    fun pastedLineBreaksBecomeSpaces() {
        assertEquals("Incline Bench Press", ExerciseSearch.singleLine("Incline\nBench \r\n Press"))
    }

    @Test
    fun everyWordMustMatchInAnyOrderAndAliasesCount() {
        val bench = def("a", "Bench Press")
        val incline = def("b", "Incline Bench Press")
        val fly = def("c", "Cable Fly", EquipmentType.CABLE)
        val all = listOf(fly, incline, bench)
        assertEquals(setOf(bench, incline), ExerciseSearch.filter(all, "press bench").toSet())
        assertEquals(listOf(fly), ExerciseSearch.filter(all, "cable"))
        // Found by an alias name.
        assertEquals(listOf(bench), ExerciseSearch.filter(all, "flat bp") { if (it.id == "a") listOf("Flat BP") else emptyList() })
        // Names starting with the query come first.
        assertEquals(listOf(bench, incline), ExerciseSearch.filter(all, "bench"))
        assertEquals(all, ExerciseSearch.filter(all, "  "))
    }

    @Test
    fun noLimitOnNumberOfHits() {
        val many = (1..150).map { def("e$it", "Press variation $it") }
        assertEquals(150, ExerciseSearch.filter(many, "press").size)
    }

    @Test
    fun notificationShowsCurrentExerciseCellsWithoutWorkoutSetTotal() {
        val state = WearWorkoutState(
            active = true, title = "Push A", exerciseTitle = "Bench Press", exerciseIndex = 1, setIndex = 2,
            setLabel = "Set 3/4 · 80kg × 8", completedSets = 9, totalSets = 20,
            exercises = listOf(WearExerciseSummary("Squat", 5, 5), WearExerciseSummary("Bench Press", 2, 4))
        )
        val content = WorkoutSessionNotification.content(state)
        assertEquals("Push A", content.workoutTitle)
        assertEquals("Bench Press", content.title)
        assertEquals("Set 3/4 · 80kg × 8", content.text)
        assertEquals(2 to 4, content.setCells)
        assertFalse(content.title.contains("20") || content.text.contains("/20"))

        val resting = WorkoutSessionNotification.content(state.copy(restRemainingSeconds = 60))
        assertTrue(resting.text.startsWith("Next: Bench Press"))
        assertFalse(resting.text.contains("Rest"))

        val done = WorkoutSessionNotification.content(state.copy(setIndex = -1))
        assertEquals("All sets done", done.title)
        assertNull(done.setCells)
    }
}
