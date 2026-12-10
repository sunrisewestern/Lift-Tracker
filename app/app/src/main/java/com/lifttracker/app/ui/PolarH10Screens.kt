package com.lifttracker.app.ui

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lifttracker.app.polar.PolarH10
import com.lifttracker.app.polar.PolarH10State
import com.lifttracker.app.polar.StrapLink
import com.lifttracker.app.ui.theme.PulseCoral

private val CardDark: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainer
private val CardOutline: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
private val TextPrimary: Color @Composable get() = MaterialTheme.colorScheme.onSurface
private val TextSecondary: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** The settings hub tile's badge: the strap and, while it streams, its reading. */
@Composable
internal fun polarH10Badge(): String {
    val state by PolarH10.get(LocalContext.current).state.collectAsState()
    val name = state.deviceName ?: return "Not set up"
    if (state.bluetoothOff) return "$name · Bluetooth off"
    return when (state.link) {
        StrapLink.STREAMING -> state.liveBpm?.let { "$name · $it bpm" } ?: "$name · No skin contact"
        StrapLink.CONNECTING -> "$name · Connecting"
        StrapLink.OFF -> name
    }
}

/**
 * The header's strap chip, beside the watch's: a chest-strap icon and "Ready" while readings come in, dimmed without
 * skin contact. During a workout it also shows connecting and Bluetooth off; outside one it stays
 * hidden until the strap answers, so a strap left in a drawer doesn't leave a chip behind.
 */
@Composable
internal fun StrapStatusChip(state: PolarH10State, workoutActive: Boolean, onClick: () -> Unit) {
    if (state.link == StrapLink.OFF) return
    if (!workoutActive && (state.link != StrapLink.STREAMING || state.bluetoothOff)) return
    val ready = state.link == StrapLink.STREAMING && state.liveBpm != null && !state.bluetoothOff
    // No brand in the labels: the icon says it's the strap, whichever strap it is.
    val label = when {
        ready -> "Ready"
        state.bluetoothOff -> "BT off"
        state.link == StrapLink.STREAMING -> "No contact"
        else -> "Strap…"
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (ready) PulseCoral.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, if (ready) PulseCoral.copy(alpha = 0.5f) else CardOutline),
        modifier = Modifier
            .testTag("header_strap_chip")
            .semantics {
                contentDescription = "${state.deviceName ?: "Chest strap"}: " + when {
                    ready -> "connected"
                    state.bluetoothOff -> "Bluetooth is off"
                    state.link == StrapLink.STREAMING -> "no skin contact"
                    else -> "connecting"
                }
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AppIcons.ChestStrap(modifier = Modifier.size(14.dp), tint = if (ready) PulseCoral else TextSecondary)
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (ready) PulseCoral else TextSecondary,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** Settings › Polar H10 Chest Strap, wired to the app's [PolarH10]. */
@Composable
internal fun PolarH10SettingsSubScreen(workoutActive: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val strap = remember(context) { PolarH10.get(context) }
    val state by strap.state.collectAsState()
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var denied by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(PolarH10.hasBluetoothPermission(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // A dismissed prompt returns no results: what counts is whether it's allowed now.
        allowed = PolarH10.hasBluetoothPermission(context)
        denied = !allowed
        if (!denied) {
            strap.refreshPermission()
            pending?.invoke()
        }
        pending = null
    }
    // Bluetooth may be allowed in Android's settings while this screen is in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = PolarH10.hasBluetoothPermission(context)
                if (allowed) denied = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    fun withBluetooth(action: () -> Unit) {
        val missing = PolarH10.permissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            denied = false
            action()
        } else {
            pending = action
            launcher.launch(missing.toTypedArray())
        }
    }

    LazyColumn(
        state = rememberLazyListState(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SubScreenHeader(
                title = "Polar H10 Chest Strap",
                subtitle = "Live chest-strap heart rate in your workouts.",
                onBack = onBack,
            )
        }
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = CardDark),
                border = BorderStroke(1.dp, CardOutline),
            ) {
                Column(Modifier.padding(14.dp)) {
                    PolarH10Section(
                        state = state,
                        workoutActive = workoutActive,
                        bluetoothAllowed = allowed,
                        bluetoothDenied = denied,
                        onFind = { withBluetooth(strap::findStrap) },
                        onAllowBluetooth = { withBluetooth {} },
                        onForget = strap::forgetStrap,
                        onDismiss = {
                            denied = false
                            strap.dismissMessage()
                        },
                    )
                }
            }
        }
    }
}

/** The strap's settings; stateless so it can be tested with any [state]. */
@Composable
internal fun PolarH10Section(
    state: PolarH10State,
    workoutActive: Boolean,
    bluetoothAllowed: Boolean,
    bluetoothDenied: Boolean,
    onFind: () -> Unit,
    onAllowBluetooth: () -> Unit,
    onForget: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Wear the strap: while the app is open it connects and shows H10 Ready at the top. During a " +
                "workout its heart rate is used for your sets, zones and calories instead of the watch's, and " +
                "where the strap drops out the watch fills in. Keep the phone within Bluetooth range.",
            color = TextSecondary,
            fontSize = 12.sp,
        )
        if (state.deviceId == null) {
            Button(
                onClick = onFind,
                enabled = !state.searching,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PulseCoral, contentColor = Color.White),
                modifier = Modifier.testTag("polarH10Find"),
            ) { Text("Find my strap", fontWeight = FontWeight.Bold) }
            if (state.searching) {
                Text("Looking for the strap… wear it so it wakes up.", color = TextSecondary, fontSize = 12.sp)
            }
            if (state.bluetoothOff) {
                Text("Bluetooth is off. Turn it on to find the strap.", color = TextPrimary, fontSize = 12.sp)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = RoundedCornerShape(8.dp), color = PulseCoral.copy(alpha = 0.15f)) {
                    Text(
                        state.deviceName ?: "Polar H10",
                        color = PulseCoral,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).testTag("polarH10Name"),
                    )
                }
                state.batteryPercent?.let { Text("Battery $it%", color = TextSecondary, fontSize = 12.sp) }
            }
            Text(
                statusText(state, workoutActive, bluetoothAllowed),
                color = TextPrimary,
                fontSize = 13.sp,
                modifier = Modifier.testTag("polarH10Status"),
            )
            if (state.link != StrapLink.OFF && !state.bluetoothOff) LiveReading(state)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!bluetoothAllowed) {
                    Button(
                        onClick = onAllowBluetooth,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("polarH10Allow"),
                    ) { Text("Allow Bluetooth") }
                }
                // Forgetting it mid-workout would end the stream; it can wait until the workout is saved.
                if (!workoutActive) {
                    TextButton(onClick = onForget, modifier = Modifier.testTag("polarH10Forget")) {
                        Text("Forget", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        val message = if (bluetoothDenied) PolarH10.BLUETOOTH_PERMISSION_MESSAGE else state.message
        message?.let { text ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text,
                    color = TextPrimary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f).testTag("polarH10Message"),
                )
                TextButton(onClick = onDismiss) { Text("OK") }
            }
        }
    }
}

private fun statusText(state: PolarH10State, workoutActive: Boolean, bluetoothAllowed: Boolean): String = when {
    !bluetoothAllowed -> "Allow Bluetooth so the app can connect to the strap."
    state.bluetoothOff -> "Bluetooth is off. Turn it on to use the strap."
    state.link == StrapLink.CONNECTING -> "Connecting… wear the strap so it wakes up, and keep it near the phone."
    state.link == StrapLink.STREAMING && workoutActive -> "Streaming heart rate to your workout."
    state.link == StrapLink.STREAMING -> "Connected. Its heart rate goes into your next workout."
    else -> "Not connected."
}

/** The strap's latest reading and skin contact. */
@Composable
private fun LiveReading(state: PolarH10State) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AppIcons.HeartPulse(modifier = Modifier.size(22.dp), tint = PulseCoral)
        Text(
            state.liveBpm?.let { "$it bpm" } ?: "– bpm",
            style = MaterialTheme.typography.headlineSmall,
            color = PulseCoral,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("polarH10LiveBpm"),
        )
        Text(
            when (state.contact) {
                true -> "Good skin contact"
                false -> "No skin contact: moisten the electrodes"
                null -> if (state.liveBpm == null) "Waiting for a reading…" else ""
            },
            color = TextSecondary,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f).testTag("polarH10Contact"),
        )
    }
}
