package com.lifttracker.app.notify

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Plays the "rest is over" sound and vibration directly instead of through the notification channel.
 *
 * It uses the alarm stream ([AudioAttributes.USAGE_ALARM]), which keeps playing with the screen off
 * and is not subject to notification sound cooldown, and holds a partial wake lock until the sound
 * has finished, so the CPU does not go back to sleep halfway through it. Long sounds (a picked
 * ringtone) are cut off after [MAX_PLAY_MS].
 */
object RestAlertPlayer {
    private const val MAX_PLAY_MS = 6_000L
    private const val WAKE_LOCK_TAG = "LiftTracker:restAlert"
    private val VIBRATION = longArrayOf(0, 350, 150, 350)

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val stopRunnable = Runnable { stop() }

    private val alarmAudio: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    /** Plays [sound] (null = silent) at [volume] (0..1) and vibrates when [vibrate]. */
    @Synchronized
    fun play(context: Context, sound: Uri?, volume: Float, vibrate: Boolean) {
        val appCtx = context.applicationContext
        stop()
        if (sound == null && !vibrate) return
        acquireWakeLock(appCtx)
        if (vibrate) runCatching { vibrate(appCtx) }
        if (sound != null) {
            val level = volume.coerceIn(0f, 1f)
            // A picked sound the app cannot read (e.g. a file whose permission was lost) falls back to
            // the system notification sound rather than staying silent.
            player = startPlayer(appCtx, sound, level)
                ?: startPlayer(appCtx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), level)
        }
        handler.postDelayed(stopRunnable, MAX_PLAY_MS)
    }

    private fun startPlayer(context: Context, sound: Uri?, level: Float): MediaPlayer? {
        sound ?: return null
        val mp = MediaPlayer()
        return runCatching {
            mp.setAudioAttributes(alarmAudio)
            mp.setDataSource(context, sound)
            mp.setVolume(level, level)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener { stop() }
            mp.setOnErrorListener { _, _, _ -> stop(); true }
            mp.prepareAsync()
            mp
        }.getOrElse {
            runCatching { mp.release() }
            null
        }
    }

    /** Stops a sound still playing, e.g. because the next rest started. */
    @Synchronized
    fun stop() {
        handler.removeCallbacks(stopRunnable)
        player?.let { p ->
            runCatching { if (p.isPlaying) p.stop() }
            runCatching { p.release() }
        }
        player = null
        wakeLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        wakeLock = null
    }

    private fun acquireWakeLock(context: Context) {
        val power = context.getSystemService(PowerManager::class.java) ?: return
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            // Safety net: released by stop() well before this.
            acquire(MAX_PLAY_MS + 2_000L)
        }
    }

    private fun vibrate(context: Context) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        } ?: return
        if (!vibrator.hasVibrator()) return
        val effect = VibrationEffect.createWaveform(VIBRATION, -1)
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, alarmAudio)
        }
    }
}
