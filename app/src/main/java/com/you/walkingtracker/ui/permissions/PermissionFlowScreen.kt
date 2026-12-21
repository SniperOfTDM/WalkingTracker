package com.you.walkingtracker.ui.permissions

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.location.LocationServices
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.util.Permissions
import kotlinx.coroutines.launch

private enum class PermStep(val title: String, val rationale: String) {
    PRECISE(
        "Precise location",
        "WalkingTracker uses your precise location to draw your route and measure how far you walked. " +
            "Please keep \"Precise\" switched on. Your location is stored only on this phone and is never sent anywhere.",
    ),
    BACKGROUND(
        "Allow all the time",
        "So recording keeps going when the screen is off or you switch apps, choose \"Allow all the time\" on the next screen. " +
            "WalkingTracker only uses location while a walk is being recorded or to check Home geofences.",
    ),
    NOTIFICATIONS(
        "Notifications",
        "A quiet notification shows your speed, distance and time while you walk, with Pause and Stop buttons. " +
            "It never makes a sound.",
    ),
    ACTIVITY(
        "Physical activity",
        "Lets WalkingTracker read the phone's step sensor to count steps and keep your speed accurate when GPS is weak, " +
            "for example between tall buildings or under trees.",
    ),
}

private fun isGranted(context: Context, step: PermStep): Boolean = when (step) {
    PermStep.PRECISE -> Permissions.hasFineLocation(context)
    PermStep.BACKGROUND -> Permissions.hasBackgroundLocation(context)
    PermStep.NOTIFICATIONS -> Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || Permissions.hasNotifications(context)
    PermStep.ACTIVITY -> Permissions.hasActivityRecognition(context)
}

@SuppressLint("MissingPermission")
@Composable
fun PermissionFlowScreen(
    container: AppContainer? = null,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var skipped by rememberSaveable { mutableStateOf(setOf<String>()) }
    var deniedOnce by rememberSaveable { mutableStateOf(setOf<String>()) }

    val places by (container?.placeRepository?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val hasHome = places.any { it.placeType == PlaceType.Home }

    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }

    val steps = PermStep.entries.filter {
        it != PermStep.NOTIFICATIONS || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
    @Suppress("UNUSED_EXPRESSION") refresh
    val granted = steps.associateWith { isGranted(context, it) }
    val current = steps.firstOrNull { granted[it] != true && it.name !in skipped }

    val multiLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        refresh++
        if (result.values.any { !it }) current?.let { deniedOnce = deniedOnce + it.name }
    }
    val singleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refresh++
        if (!ok) current?.let { deniedOnce = deniedOnce + it.name }
    }

    fun request(step: PermStep) {
        when (step) {
            PermStep.PRECISE -> multiLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
            PermStep.BACKGROUND -> singleLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            PermStep.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                singleLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            PermStep.ACTIVITY -> singleLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    fun openAppSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Welcome to WalkingTracker", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "Everything stays on your phone: no account, no internet, no analytics. A few permissions make recording work:",
            style = MaterialTheme.typography.bodyMedium,
        )

        steps.forEachIndexed { index, step ->
            val isCurrent = step == current
            val ok = granted[step] == true
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}. ${step.title}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(
                            when {
                                ok -> "✓ Allowed"
                                step.name in skipped -> "Skipped"
                                else -> ""
                            },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    if (isCurrent) {
                        Spacer(Modifier.height(8.dp))
                        Text(step.rationale, style = MaterialTheme.typography.bodyMedium)
                        if (step == PermStep.BACKGROUND && !Permissions.hasFineLocation(context)) {
                            Text("Allow precise location first.", style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.height(12.dp))
                        Row {
                            Button(
                                onClick = { request(step) },
                                enabled = step != PermStep.BACKGROUND || Permissions.hasFineLocation(context),
                            ) { Text("Allow") }
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { skipped = skipped + step.name }) { Text("Not now") }
                        }
                        if (step.name in deniedOnce) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "If no dialog appears, Android needs you to change this in Settings.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            OutlinedButton(onClick = { openAppSettings() }) { Text("Open app settings") }
                        }
                    }
                }
            }
        }

        // Task 1: Onboarding step to set Home
        if (container != null) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (!hasHome && current == null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${steps.size + 1}. Set Home place", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (hasHome) Text("✓ Saved", style = MaterialTheme.typography.labelLarge)
                    }
                    Text(
                        "Save your current location as Home (100 m radius) so walks start automatically when you leave Home and stop when you return. You can also edit or move it on the Places tab.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!hasHome && Permissions.hasFineLocation(context)) {
                        Button(
                            onClick = {
                                LocationServices.getFusedLocationProviderClient(context).lastLocation.addOnSuccessListener { loc ->
                                    val lat = loc?.latitude ?: 39.9255
                                    val lon = loc?.longitude ?: 32.8662
                                    scope.launch {
                                        container.placeRepository.save(
                                            Place(
                                                name = "Home",
                                                lat = lat,
                                                lon = lon,
                                                radiusM = 100f,
                                                type = PlaceType.Home.name,
                                            ),
                                        )
                                        container.geofenceManager.syncGeofencesAndActivityTriggers()
                                    }
                                }
                            },
                        ) { Text("Set current location as Home") }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text(if (current == null) "Continue" else "Continue without the rest")
        }
    }
}
