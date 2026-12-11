package it.riri.thermostat.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import it.riri.thermostat.R
import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.domain.OverrideDuration
import it.riri.thermostat.ui.common.errorMessage
import it.riri.thermostat.ui.theme.HeatingOrange
import it.riri.thermostat.util.formatMinutes
import it.riri.thermostat.util.formatTemp
import it.riri.thermostat.util.formatTime
import kotlinx.coroutines.delay
import java.time.LocalTime

private const val AUTO_REFRESH_MS = 30_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(viewModel: HomeViewModel, onOpenSettings: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    // Refresh immediately and then every 30 s, only while the screen is visible (STARTED).
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                viewModel.refresh()
                delay(AUTO_REFRESH_MS)
            }
        }
    }

    state.actionError?.let { error ->
        val text = errorMessage(context, error)
        LaunchedEffect(error) {
            snackbar.showSnackbar(text)
            viewModel.consumeActionError()
        }
    }

    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { viewModel.refresh(userInitiated = true) },
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.refreshError?.let { ErrorBanner(it, onRetry = { viewModel.refresh(true) }, onOpenSettings = onOpenSettings) }
                val content = state.content
                when {
                    content != null -> HomeContentView(content, state, viewModel)
                    state.isLoading -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (state.showOverrideSheet) {
        OverrideSheet(
            temp = state.pendingSetpoint,
            onDismiss = viewModel::onDismissSheet,
            onChoose = viewModel::applyOverride,
            onChooseTime = viewModel::applyOverrideUntil,
        )
    }
}

@Composable
private fun HomeContentView(content: HomeContent, state: HomeUiState, vm: HomeViewModel) {
    if (!content.online) {
        Banner(Icons.Filled.CloudOff, stringResource(R.string.home_offline_banner), MaterialTheme.colorScheme.errorContainer)
    }
    if (content.batteryLow) {
        Banner(Icons.Filled.BatteryAlert, stringResource(R.string.home_battery_low), MaterialTheme.colorScheme.tertiaryContainer)
    }

    // Current temperature + heating indicator
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.home_current_temp), style = MaterialTheme.typography.labelLarge)
        Text(formatTemp(content.currentTemp), style = MaterialTheme.typography.displayLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.LocalFireDepartment,
                contentDescription = null,
                tint = if (content.heating) HeatingOrange else MaterialTheme.colorScheme.outline,
            )
            Text(
                stringResource(if (content.heating) R.string.home_heating_on else R.string.home_heating_off),
                color = if (content.heating) HeatingOrange else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }

    SetpointCard(content, state, vm)
    TargetSourceCard(content, vm)
    TodayCard(content)

    Card {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            SwitchRow(stringResource(R.string.home_power), content.power, enabled = !state.busy, onChange = vm::setPower)
            SwitchRow(stringResource(R.string.home_child_lock), content.childLock, enabled = !state.busy, onChange = vm::setChildLock)
        }
    }
}

@Composable
private fun SetpointCard(content: HomeContent, state: HomeUiState, vm: HomeViewModel) {
    val pending = state.pendingSetpoint
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.home_setpoint), style = MaterialTheme.typography.labelLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                FilledIconButton(onClick = { vm.onSetpointStep(-HomeViewModel.STEP) }, enabled = !state.busy) {
                    Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.home_setpoint_decrease))
                }
                Text(
                    formatTemp(pending ?: content.setpoint),
                    style = MaterialTheme.typography.displayMedium,
                    color = if (pending != null) HeatingOrange else MaterialTheme.colorScheme.onSurface,
                )
                FilledIconButton(onClick = { vm.onSetpointStep(HomeViewModel.STEP) }, enabled = !state.busy) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.home_setpoint_increase))
                }
            }
            if (pending != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedButton(onClick = vm::onCancelSetpoint) { Text(stringResource(R.string.action_cancel)) }
                    Button(onClick = vm::onConfirmSetpoint) { Text(stringResource(R.string.home_setpoint_apply)) }
                }
            }
        }
    }
}

@Composable
private fun TargetSourceCard(content: HomeContent, vm: HomeViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val source = content.targetSource
            Text(
                when (source) {
                    TargetSourceInfo.Schedule -> stringResource(R.string.home_source_schedule)
                    is TargetSourceInfo.TemporaryOverride ->
                        if (source.until != null) {
                            stringResource(R.string.home_source_override_until, formatTime(source.until))
                        } else {
                            stringResource(R.string.home_source_override)
                        }
                    TargetSourceInfo.SmartStart -> stringResource(R.string.home_source_smart_start)
                    TargetSourceInfo.Away -> stringResource(R.string.home_source_away)
                    TargetSourceInfo.Suspended -> stringResource(R.string.home_source_suspended)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            content.nextSlot?.let {
                Text(
                    stringResource(R.string.home_next_slot, formatTime(it.at), formatTemp(it.temp)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when (source) {
                TargetSourceInfo.Suspended ->
                    TextButton(onClick = vm::resumeControl) { Text(stringResource(R.string.home_resume)) }
                is TargetSourceInfo.TemporaryOverride ->
                    TextButton(onClick = vm::clearOverride) { Text(stringResource(R.string.home_clear_override)) }
                else -> Unit
            }
        }
    }
}

@Composable
private fun TodayCard(content: HomeContent) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_today), style = MaterialTheme.typography.labelLarge)
            Text(
                stringResource(R.string.home_today_hours, formatMinutes(content.todayMinutes)),
                style = MaterialTheme.typography.headlineSmall,
            )
            DayBar(content.segments, content.nowFraction)
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
    )
}

@Composable
private fun Banner(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, container: androidx.compose.ui.graphics.Color) {
    Card(colors = CardDefaults.cardColors(containerColor = container), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ErrorBanner(error: ApiException, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(errorMessage(context, error), style = MaterialTheme.typography.bodyMedium)
            Row {
                if (error.kind == ApiErrorKind.NOT_CONFIGURED || error.kind == ApiErrorKind.UNAUTHORIZED) {
                    TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.home_open_settings)) }
                }
                TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OverrideSheet(
    temp: Double?,
    onDismiss: () -> Unit,
    onChoose: (OverrideDuration) -> Unit,
    onChooseTime: (LocalTime) -> Unit,
) {
    var showTimePicker by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(
                stringResource(R.string.sheet_title, formatTemp(temp)),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            SheetOption(stringResource(R.string.sheet_until_next_slot)) { onChoose(OverrideDuration.UntilNextSlot) }
            SheetOption(stringResource(R.string.sheet_one_hour)) { onChoose(OverrideDuration.ForMinutes(60)) }
            SheetOption(stringResource(R.string.sheet_two_hours)) { onChoose(OverrideDuration.ForMinutes(120)) }
            SheetOption(stringResource(R.string.sheet_until_time)) { showTimePicker = true }
        }
    }
    if (showTimePicker) {
        val pickerState = rememberTimePickerState(is24Hour = true)
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    showTimePicker = false
                    onChooseTime(LocalTime.of(pickerState.hour, pickerState.minute))
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) { Text(stringResource(R.string.action_cancel)) }
            },
            text = { TimePicker(state = pickerState) },
        )
    }
}

@Composable
private fun SheetOption(label: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    )
}
