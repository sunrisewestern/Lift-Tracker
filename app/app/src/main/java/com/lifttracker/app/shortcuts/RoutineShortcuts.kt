package com.lifttracker.app.shortcuts

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.lifttracker.app.MainActivity
import com.lifttracker.app.R
import com.lifttracker.app.domain.RoutineTemplate

/**
 * App actions: launcher shortcuts (long-press the app icon, or pin one to the home screen) that start
 * a workout straight away, from any of the user's routines or as an empty workout. They are also
 * offered to the system's assistant and search as app shortcuts.
 */
object RoutineShortcuts {
    const val ACTION_START_WORKOUT = "com.lifttracker.app.action.START_WORKOUT"
    /** The routine to start; absent for an empty workout. */
    const val EXTRA_ROUTINE_ID = "com.lifttracker.app.extra.ROUTINE_ID"

    private const val EMPTY_ID = "start_empty_workout"
    private const val ROUTINE_PREFIX = "start_routine_"

    fun intent(context: Context, routineId: String?): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_START_WORKOUT)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (routineId != null) putExtra(EXTRA_ROUTINE_ID, routineId) }

    /** The shortcuts for [routines]: as many routines as the launcher shows, in list order, plus an empty workout. */
    internal fun build(context: Context, routines: List<RoutineTemplate>, max: Int): List<ShortcutInfoCompat> {
        val icon = IconCompat.createWithResource(context, R.drawable.ic_shortcut_workout)
        val routineShortcuts = routines.filter { it.title.isNotBlank() }.take((max - 1).coerceAtLeast(0)).mapIndexed { rank, routine ->
            ShortcutInfoCompat.Builder(context, ROUTINE_PREFIX + routine.id)
                .setShortLabel(routine.title.take(25).trimEnd())
                .setLongLabel("Start ${routine.title}".take(45).trimEnd())
                .setIcon(icon)
                .setIntent(intent(context, routine.id))
                .setRank(rank)
                .build()
        }
        val empty = ShortcutInfoCompat.Builder(context, EMPTY_ID)
            .setShortLabel("Empty workout")
            .setLongLabel("Start an empty workout")
            .setIcon(icon)
            .setIntent(intent(context, null))
            .setRank(routineShortcuts.size)
            .build()
        return routineShortcuts + empty
    }

    /** Replaces the app's shortcuts with ones for [routines]; call when routines change. */
    fun publish(context: Context, routines: List<RoutineTemplate>) {
        runCatching {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceIn(1, 5)
            val shortcuts = build(context, routines, max)
            val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .map { it.id }.toHashSet()
            // A pinned shortcut disabled earlier (its routine was deleted, then imported again) works again.
            val revived = shortcuts.filter { it.id in pinned }
            if (revived.isNotEmpty()) ShortcutManagerCompat.enableShortcuts(context, revived)
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            // Pinned shortcuts of deleted routines show a message instead of doing nothing.
            val live = routines.map { ROUTINE_PREFIX + it.id }.toHashSet()
            val gone = pinned.filter { it.startsWith(ROUTINE_PREFIX) && it !in live }
            if (gone.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, gone, "This routine was deleted")
        }
    }

    /** Tells the launcher a routine was started, so it can rank its shortcut higher. */
    fun reportUsed(context: Context, routineId: String?) {
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, routineId?.let { ROUTINE_PREFIX + it } ?: EMPTY_ID) }
    }
}
