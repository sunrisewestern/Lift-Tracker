package com.lifttracker.app.polar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.polar.androidcommunications.api.ble.model.DisInfo
import com.polar.sdk.api.PolarBleApi
import com.polar.sdk.api.PolarBleApiCallback
import com.polar.sdk.api.PolarBleApiDefaultImpl
import com.polar.sdk.api.model.PolarHealthThermometerData
import com.polar.sdk.api.model.PolarHrData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How the phone's link to the strap stands. */
enum class StrapLink { OFF, CONNECTING, STREAMING }

/** Why the strap is streaming; it streams while at least one of these wants it. */
enum class StrapUse {
    /** A workout is running, even with the app in the background. */
    WORKOUT,
    /** The app is on screen, so its header can say the strap is ready. */
    APP_OPEN,
}

/** What the Polar H10 settings show. */
data class PolarH10State(
    /** Strap the app talks to; null until one is found. */
    val deviceId: String? = null,
    val deviceName: String? = null,
    val link: StrapLink = StrapLink.OFF,
    /** Latest reading; null before the first one, or while the strap has no skin contact. */
    val liveBpm: Int? = null,
    /** Skin contact; null when the strap doesn't say or nothing has come yet. */
    val contact: Boolean? = null,
    val batteryPercent: Int? = null,
    val searching: Boolean = false,
    val bluetoothOff: Boolean = false,
    val message: String? = null,
)

/** One heart-rate reading from the strap, timed when the phone received it. */
data class StrapReading(val epochMs: Long, val bpm: Int)

/**
 * Streams live heart rate from a Polar H10 chest strap over Bluetooth. The strap is found once
 * and remembered; it then streams while a workout runs ([StrapUse.WORKOUT]) or while the app is
 * on screen ([StrapUse.APP_OPEN]). If the link drops, the SDK reconnects and streaming
 * resumes on its own. Readings go to [readings]; nothing is stored here.
 *
 * Call it from the main thread: [state] changes and the stream's lifecycle are confined to it.
 */
class PolarH10 private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(
        PolarH10State(
            deviceId = prefs.getString(KEY_DEVICE_ID, null),
            deviceName = prefs.getString(KEY_DEVICE_NAME, null),
        ),
    )
    val state: StateFlow<PolarH10State> = _state.asStateFlow()

    private val _readings = MutableSharedFlow<StrapReading>(extraBufferCapacity = 64)
    val readings: SharedFlow<StrapReading> = _readings.asSharedFlow()

    private val uses = mutableSetOf<StrapUse>()
    private var streamJob: Job? = null
    private var searchJob: Job? = null

    private val api: PolarBleApi by lazy {
        PolarBleApiDefaultImpl.defaultImplementation(
            appContext,
            setOf(PolarBleApi.PolarBleSdkFeature.FEATURE_HR, PolarBleApi.PolarBleSdkFeature.FEATURE_BATTERY_INFO),
        ).also {
            it.setApiCallback(callback)
            it.setAutomaticReconnection(true)
        }
    }

    private val callback = object : PolarBleApiCallback() {
        override fun batteryLevelReceived(identifier: String, level: Int) {
            if (identifier == _state.value.deviceId) _state.update { it.copy(batteryPercent = level) }
        }

        override fun blePowerStateChanged(powered: Boolean) {
            _state.update { it.copy(bluetoothOff = !powered) }
        }

        // Not used, but abstract in PolarBleApiCallback.
        override fun disInformationReceived(identifier: String, disInfo: DisInfo) = Unit

        override fun htsNotificationReceived(identifier: String, data: PolarHealthThermometerData) = Unit
    }

    /** Looks for a Polar H10 nearby (it wakes when worn) and remembers it. */
    fun findStrap() {
        if (searchJob?.isActive == true || streamJob?.isActive == true) return
        if (!hasBluetoothPermission(appContext)) {
            _state.update { it.copy(message = BLUETOOTH_PERMISSION_MESSAGE) }
            return
        }
        _state.update { it.copy(searching = true, message = null) }
        searchJob = scope.launch {
            val outcome = try {
                val found = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                    api.searchForDevice().first { it.name.contains("H10", ignoreCase = true) }
                }
                if (found == null) {
                    "No Polar H10 found. Wear the strap (moisten the electrodes) and try again."
                } else {
                    prefs.edit().putString(KEY_DEVICE_ID, found.deviceId).putString(KEY_DEVICE_NAME, found.name).apply()
                    _state.update { it.copy(deviceId = found.deviceId, deviceName = found.name, batteryPercent = null) }
                    // A workout already running starts using it now.
                    updateStream()
                    "Found ${found.name}. Connecting to it now."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't search for the strap: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                _state.update { it.copy(searching = false) }
            }
            _state.update { it.copy(message = outcome) }
        }
    }

    /** Streams for [use] until [stop] is called for it. */
    fun start(use: StrapUse) {
        uses += use
        updateStream()
    }

    fun stop(use: StrapUse) {
        uses -= use
        updateStream()
    }

    /** Forgets the strap so another one can be found. Workouts already saved keep its heart rate. */
    fun forgetStrap() {
        searchJob?.cancel()
        streamJob?.cancel()
        prefs.edit().clear().apply()
        _state.update { PolarH10State(bluetoothOff = it.bluetoothOff) }
    }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    /** Bluetooth may have just been allowed: a workout already running then starts using the strap. */
    fun refreshPermission() {
        if (!hasBluetoothPermission(appContext)) return
        _state.update { if (it.message == BLUETOOTH_PERMISSION_MESSAGE) it.copy(message = null) else it }
        updateStream()
    }

    /** Starts or stops the stream to match who wants it. */
    private fun updateStream() {
        val deviceId = _state.value.deviceId
        val wanted = uses.isNotEmpty() && deviceId != null && hasBluetoothPermission(appContext)
        if (wanted && streamJob?.isActive != true) {
            // A stream just cancelled may still be disconnecting: let it finish so it can't cut off this one.
            val previous = streamJob
            streamJob = scope.launch {
                // Waits even if this job is cancelled meanwhile, so a chain of quick stops and
                // starts still runs one stream at a time.
                withContext(NonCancellable) { previous?.join() }
                currentCoroutineContext().ensureActive()
                stream(deviceId!!)
            }
        } else if (!wanted) {
            // Kept (cancelled), so the next start waits for it to finish.
            streamJob?.cancel()
        }
    }

    /**
     * Connects and streams until cancelled. A dropped link (strap taken off, out of range) ends
     * the HR stream; the SDK reconnects when the strap is back and the stream starts again.
     */
    private suspend fun stream(deviceId: String) {
        val hr = PolarBleApi.PolarBleSdkFeature.FEATURE_HR
        _state.update { it.copy(link = StrapLink.CONNECTING, liveBpm = null, contact = null) }
        try {
            while (true) {
                if (!api.isFeatureReady(deviceId, hr)) {
                    // Harmless when the SDK is already connecting; asked again in case it gave up.
                    runCatching { api.connectToDevice(deviceId) }
                    if (!awaitReady(deviceId, hr, RECONNECT_ASK_MS)) continue
                }
                try {
                    api.startHrStreaming(deviceId).collect(::onHeartRate)
                } catch (e: CancellationException) {
                    // The SDK ends the stream on a dropped link with a CancellationException too;
                    // only a cancellation of this job itself stops streaming.
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    // The link dropped; wait for the reconnect below.
                }
                _state.update { it.copy(link = StrapLink.CONNECTING, liveBpm = null, contact = null) }
                delay(RETRY_MS)
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { api.disconnectFromDevice(deviceId) }
                _state.update { it.copy(link = StrapLink.OFF, liveBpm = null, contact = null) }
            }
        }
    }

    private fun onHeartRate(data: PolarHrData) {
        val sample = data.samples.lastOrNull() ?: return
        val contact = sample.contactStatus.takeIf { sample.contactStatusSupported }
        // Without skin contact the strap repeats a stale or zero value: not a reading.
        val bpm = sample.hr.takeIf { it in MIN_BPM..MAX_BPM && contact != false }
        _state.update { it.copy(link = StrapLink.STREAMING, liveBpm = bpm, contact = contact) }
        if (bpm != null) _readings.tryEmit(StrapReading(System.currentTimeMillis(), bpm))
    }

    /** Waits until the SDK reports [feature] ready on the strap; false after [timeoutMs]. */
    private suspend fun awaitReady(deviceId: String, feature: PolarBleApi.PolarBleSdkFeature, timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (!api.isFeatureReady(deviceId, feature)) delay(READY_POLL_MS)
            true
        } ?: false

    companion object {
        private const val PREFS = "polar_h10"
        private const val KEY_DEVICE_ID = "deviceId"
        private const val KEY_DEVICE_NAME = "deviceName"
        private const val SEARCH_TIMEOUT_MS = 20_000L
        private const val RECONNECT_ASK_MS = 30_000L
        private const val READY_POLL_MS = 500L
        private const val RETRY_MS = 2_000L
        private const val MIN_BPM = 25
        private const val MAX_BPM = 250
        const val BLUETOOTH_PERMISSION_MESSAGE = "Bluetooth permission is needed to talk to the strap. " +
            "If no prompt appears, allow Nearby devices for LiftTracker in Android Settings › Apps."

        @Volatile
        private var instance: PolarH10? = null

        fun get(context: Context): PolarH10 =
            instance ?: synchronized(this) { instance ?: PolarH10(context).also { instance = it } }

        /** Runtime permissions Bluetooth needs on this Android version. */
        val permissions: Array<String>
            get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }

        fun hasBluetoothPermission(context: Context): Boolean =
            permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }
}
