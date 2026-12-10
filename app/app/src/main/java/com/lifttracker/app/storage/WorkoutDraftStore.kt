package com.lifttracker.app.storage

import com.lifttracker.app.domain.WorkoutSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

/** A set that was ticked and then taken back, kept so a quick re-tick keeps its real time. */
data class DraftUndoneTick(
    val setId: String,
    val completedAtEpochMs: Long,
    val undoneAtEpochMs: Long,
    val restEndsAtEpochMs: Long? = null
)

/**
 * The running workout, saved while it runs so it survives Android killing the app.
 * [session] holds the exercises, title, notes, routine, events and heart rate; the rest is the
 * timer state around it. Times are wall-clock (epoch ms): elapsedRealtime doesn't survive a reboot.
 */
data class WorkoutDraft(
    val session: WorkoutSession,
    /** When the draft was saved; elapsed time and the rest timer are worked out from it on restore. */
    val savedAtEpochMs: Long,
    /** Wall-clock start of the workout; pausing doesn't move it. */
    val startedAtEpochMs: Long,
    val elapsedSeconds: Long,
    val paused: Boolean,
    /** Seconds of rest left when saved; used as is when the workout was paused. */
    val restRemainingSeconds: Int,
    /** When the running rest ends; 0 when no rest was running or the workout was paused. */
    val restEndsAtEpochMs: Long,
    val restTargetSeconds: Int,
    val restStartedBySetId: String?,
    val undoneTicks: List<DraftUndoneTick> = emptyList(),
    val exerciseIndex: Int = 0,
    val setIndex: Int = 0,
    /** Whether the workout screen was open (true) or minimized to its bar. */
    val layerOpen: Boolean = true
)

object WorkoutDraftCodec {
    private const val VERSION = 1

    fun encode(draft: WorkoutDraft): String {
        val workoutJson = SQLiteWorkoutStorage.workoutSessionToJson(draft.session)
        val ticks = JSONArray()
        draft.undoneTicks.forEach { tick ->
            ticks.put(
                JSONObject().apply {
                    put("setId", tick.setId)
                    put("completedAtEpochMs", tick.completedAtEpochMs)
                    put("undoneAtEpochMs", tick.undoneAtEpochMs)
                    tick.restEndsAtEpochMs?.let { put("restEndsAtEpochMs", it) }
                }
            )
        }
        return JSONObject().apply {
            put("version", VERSION)
            put("workout", workoutJson)
            put("savedAtEpochMs", draft.savedAtEpochMs)
            put("startedAtEpochMs", draft.startedAtEpochMs)
            put("elapsedSeconds", draft.elapsedSeconds)
            put("paused", draft.paused)
            put("restRemainingSeconds", draft.restRemainingSeconds)
            put("restEndsAtEpochMs", draft.restEndsAtEpochMs)
            put("restTargetSeconds", draft.restTargetSeconds)
            draft.restStartedBySetId?.let { put("restStartedBySetId", it) }
            put("undoneTicks", ticks)
            put("exerciseIndex", draft.exerciseIndex)
            put("setIndex", draft.setIndex)
            put("layerOpen", draft.layerOpen)
        }.toString()
    }

    private fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) optLong(key) else null

    /** null when [text] isn't a draft this version can read. */
    fun decode(text: String): WorkoutDraft? = runCatching {
        val root = JSONObject(text)
        if (root.optInt("version", 0) != VERSION) return null
        // Elapsed time and the rest timer are worked out from the save time; without it the draft is useless.
        val savedAtMs = root.optLong("savedAtEpochMs")
        if (savedAtMs <= 0L) return null
        val session = SQLiteWorkoutStorage.workoutSessionFromJson(root.getJSONObject("workout"), "active_workout_draft", 0L)
            ?: return null
        val tickArray = root.optJSONArray("undoneTicks") ?: JSONArray()
        val ticks = (0 until tickArray.length()).mapNotNull { i ->
            val tick = tickArray.optJSONObject(i) ?: return@mapNotNull null
            DraftUndoneTick(
                setId = tick.optString("setId"),
                completedAtEpochMs = tick.optLong("completedAtEpochMs"),
                undoneAtEpochMs = tick.optLong("undoneAtEpochMs"),
                restEndsAtEpochMs = tick.optLongOrNull("restEndsAtEpochMs")
            )
        }
        WorkoutDraft(
            session = session,
            savedAtEpochMs = savedAtMs,
            startedAtEpochMs = root.optLong("startedAtEpochMs"),
            elapsedSeconds = root.optLong("elapsedSeconds").coerceAtLeast(0L),
            paused = root.optBoolean("paused"),
            restRemainingSeconds = root.optInt("restRemainingSeconds").coerceAtLeast(0),
            restEndsAtEpochMs = root.optLong("restEndsAtEpochMs").coerceAtLeast(0L),
            restTargetSeconds = root.optInt("restTargetSeconds", 90),
            restStartedBySetId = if (root.has("restStartedBySetId") && !root.isNull("restStartedBySetId")) root.optString("restStartedBySetId") else null,
            undoneTicks = ticks,
            exerciseIndex = root.optInt("exerciseIndex"),
            setIndex = root.optInt("setIndex"),
            layerOpen = root.optBoolean("layerOpen", true)
        )
    }.getOrNull()
}

/**
 * Keeps the running workout's draft in one file of its own, apart from the finished-workout
 * database. Reads, writes and deletes run in order on [executor] (by default one thread for the
 * whole app, so a store from an earlier activity can't race a newer one); a write goes to a
 * temporary file first and is renamed over the draft, so a kill mid-write leaves the previous
 * draft intact.
 */
class WorkoutDraftStore(
    private val file: File,
    private val executor: Executor = SHARED_EXECUTOR
) {
    private val tempFile = File(file.parentFile, "${file.name}.tmp")

    /**
     * The saved draft, or null when there is none or it can't be read. Waits for writes and deletes
     * already queued, so it sees the latest draft.
     */
    fun load(): WorkoutDraft? {
        val task = FutureTask {
            runCatching { if (file.exists()) WorkoutDraftCodec.decode(file.readText()) else null }.getOrNull()
        }
        executor.execute(task)
        return runCatching { task.get() }.getOrNull()
    }

    fun save(draft: WorkoutDraft) {
        executor.execute {
            runCatching {
                file.parentFile?.mkdirs()
                tempFile.writeText(WorkoutDraftCodec.encode(draft))
                // Replaces the old draft in one step; if it fails, the old draft stays.
                tempFile.renameTo(file)
            }
        }
    }

    fun clear() {
        executor.execute {
            tempFile.delete()
            file.delete()
        }
    }

    companion object {
        const val FILE_NAME = "active_workout_draft.json"

        private val SHARED_EXECUTOR: Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "workout-draft").apply { isDaemon = true }
        }
    }
}
