package it.riri.thermostat.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import it.riri.thermostat.R
import it.riri.thermostat.geofence.PermissionStep
import it.riri.thermostat.geofence.nextPermissionStep
import java.util.Locale

private fun Context.has(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** Geofence switch, permission flow (foreground, then background with rationale), home and last state. */
@Composable
fun GeofenceControls(state: SettingsUiState, vm: SettingsViewModel) {
    val context = LocalContext.current
    var showRationale by remember { mutableStateOf(false) }
    var locateAfterGrant by remember { mutableStateOf(false) }

    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.enableGeofence() else vm.onGeofencePermissionDenied()
    }
    val foregroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val locate = locateAfterGrant
        locateAfterGrant = false
        when {
            !fine -> vm.onGeofencePermissionDenied()
            locate -> vm.useCurrentLocationAsHome()
            context.has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> vm.enableGeofence()
            else -> showRationale = true
        }
    }
    val foregroundPermissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    SwitchRowPublic(
        label = stringResource(R.string.settings_geofence_enable),
        checked = state.geofenceEnabled,
        enabled = !state.updating,
        supporting = stringResource(R.string.settings_geofence_hint),
        onChange = { on ->
            if (!on) {
                vm.disableGeofence()
            } else {
                val step = nextPermissionStep(
                    context.has(Manifest.permission.ACCESS_FINE_LOCATION),
                    context.has(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                )
                when (step) {
                    PermissionStep.REQUEST_FOREGROUND -> foregroundLauncher.launch(foregroundPermissions)
                    PermissionStep.SHOW_BACKGROUND_RATIONALE -> showRationale = true
                    PermissionStep.READY -> vm.enableGeofence()
                }
            }
        },
    )

    state.geofenceMessage?.let { message ->
        Text(
            stringResource(
                when (message) {
                    GeofenceMessage.PermissionDenied -> R.string.geofence_msg_permission_denied
                    GeofenceMessage.NoHome -> R.string.geofence_msg_no_home
                    GeofenceMessage.NoMemberName -> R.string.geofence_msg_no_member
                    GeofenceMessage.ServerUnavailable -> R.string.geofence_msg_server_unavailable
                    GeofenceMessage.RegisterFailed -> R.string.geofence_msg_register_failed
                    GeofenceMessage.LocationUnavailable -> R.string.geofence_msg_location_unavailable
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        if (message == GeofenceMessage.PermissionDenied) {
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }) { Text(stringResource(R.string.geofence_open_app_settings)) }
        }
    }

    val home = state.home
    if (home != null) {
        Text(
            stringResource(
                R.string.geofence_home,
                String.format(Locale.ITALY, "%.5f", home.latitude),
                String.format(Locale.ITALY, "%.5f", home.longitude),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(if (state.homeIsLocal) R.string.geofence_home_source_local else R.string.geofence_home_source_server),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Text(stringResource(R.string.geofence_home_missing), style = MaterialTheme.typography.bodyMedium)
    }
    (state.remote as? it.riri.thermostat.ui.common.Loadable.Data)?.value?.presence?.let {
        Text(
            stringResource(R.string.geofence_radii, it.enterRadiusMeters, it.exitRadiusMeters),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (state.homeIsLocal) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                enabled = !state.locating,
                onClick = {
                    if (context.has(Manifest.permission.ACCESS_FINE_LOCATION)) {
                        vm.useCurrentLocationAsHome()
                    } else {
                        locateAfterGrant = true
                        foregroundLauncher.launch(foregroundPermissions)
                    }
                },
            ) { Text(stringResource(R.string.geofence_use_current_location)) }
            if (state.locating) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }

    Column {
        Text(stringResource(R.string.geofence_own_state), style = MaterialTheme.typography.labelLarge)
        val own = state.ownMember
        if (own != null) MemberRow(own) else Text(stringResource(R.string.geofence_own_state_none), style = MaterialTheme.typography.bodyMedium)
    }

    if (showRationale) {
        AlertDialog(
            onDismissRequest = {
                showRationale = false
                vm.onGeofencePermissionDenied()
            },
            title = { Text(stringResource(R.string.geofence_rationale_title)) },
            text = { Text(stringResource(R.string.geofence_rationale_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showRationale = false
                    backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }) { Text(stringResource(R.string.geofence_rationale_continue)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showRationale = false
                    vm.onGeofencePermissionDenied()
                }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}
