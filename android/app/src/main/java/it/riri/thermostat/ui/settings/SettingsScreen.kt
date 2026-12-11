package it.riri.thermostat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.riri.thermostat.R
import it.riri.thermostat.domain.Member
import it.riri.thermostat.domain.SmartStartInfo
import it.riri.thermostat.graphql.type.ControlStrategy
import it.riri.thermostat.graphql.type.PresenceState
import it.riri.thermostat.ui.common.LoadableView
import it.riri.thermostat.ui.common.errorMessage
import it.riri.thermostat.util.formatMinutes
import it.riri.thermostat.util.formatTemp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun SettingsScreen(viewModel: SettingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    state.actionError?.let { error ->
        val text = errorMessage(context, error)
        LaunchedEffect(error) {
            snackbar.showSnackbar(text)
            viewModel.consumeActionError()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.nav_settings), style = MaterialTheme.typography.headlineSmall)
            ServerSection(state, viewModel)

            LoadableView(state.remote, onRetry = viewModel::retryRemote) { remote ->
                PresenceSection(remote.presence.members, remote.settings.presenceEnabled, state, viewModel, remote.settings.awayTemp)
                SmartStartSection(remote.settings.smartStartEnabled, remote.settings.smartStartMaxMinutes, remote.smartStart, state, viewModel)
                ControlSection(remote.settings.strategy, remote.settings.pollIntervalSeconds)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun ServerSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    val context = LocalContext.current
    Text(stringResource(R.string.settings_server_section), style = MaterialTheme.typography.titleMedium)

    OutlinedTextField(
        value = state.serverUrl,
        onValueChange = viewModel::onServerUrlChange,
        label = { Text(stringResource(R.string.settings_server_url)) },
        supportingText = { Text(stringResource(R.string.settings_server_url_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = state.apiToken,
        onValueChange = viewModel::onTokenChange,
        label = { Text(stringResource(R.string.settings_token)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = state.memberName,
        onValueChange = viewModel::onMemberNameChange,
        label = { Text(stringResource(R.string.settings_member_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = viewModel::save) { Text(stringResource(R.string.action_save)) }
        OutlinedButton(
            onClick = viewModel::testConnection,
            enabled = state.serverUrl.isNotBlank() && state.connectionTest != ConnectionTest.Running,
        ) { Text(stringResource(R.string.settings_test_connection)) }
        if (state.connectionTest == ConnectionTest.Running) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        }
    }

    if (state.saved) {
        Text(stringResource(R.string.settings_saved), color = MaterialTheme.colorScheme.primary)
    }
    when (val test = state.connectionTest) {
        ConnectionTest.Success ->
            Text(stringResource(R.string.settings_connection_ok), color = MaterialTheme.colorScheme.primary)
        is ConnectionTest.Failure ->
            Text(errorMessage(context, test.error), color = MaterialTheme.colorScheme.error)
        else -> Unit
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, supporting: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (supporting != null) {
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun PresenceSection(
    members: List<Member>,
    presenceEnabled: Boolean,
    state: SettingsUiState,
    vm: SettingsViewModel,
    serverAwayTemp: Double,
) {
    SectionCard(stringResource(R.string.settings_presence_section)) {
        SwitchRow(
            label = stringResource(R.string.settings_presence_enable),
            checked = presenceEnabled,
            enabled = !state.updating,
            supporting = stringResource(R.string.settings_presence_enable_hint),
            onChange = vm::setPresenceEnabled,
        )
        // Geofence: implemented in batch A-3.
        SwitchRow(
            label = stringResource(R.string.settings_geofence_enable),
            checked = false,
            enabled = false,
            supporting = stringResource(R.string.settings_coming_soon),
            onChange = {},
        )
        HorizontalDivider()
        Text(stringResource(R.string.settings_members), style = MaterialTheme.typography.labelLarge)
        if (members.isEmpty()) {
            Text(stringResource(R.string.settings_no_members), style = MaterialTheme.typography.bodyMedium)
        }
        members.forEach { MemberRow(it) }
        HorizontalDivider()

        val awayTemp = state.awayTempDraft ?: serverAwayTemp
        Text(stringResource(R.string.settings_away_temp), style = MaterialTheme.typography.labelLarge)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            FilledIconButton(onClick = { vm.onAwayTempStep(-SettingsViewModel.AWAY_STEP) }, enabled = !state.updating) {
                Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.home_setpoint_decrease))
            }
            Text(formatTemp(awayTemp), style = MaterialTheme.typography.headlineSmall)
            FilledIconButton(onClick = { vm.onAwayTempStep(SettingsViewModel.AWAY_STEP) }, enabled = !state.updating) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.home_setpoint_increase))
            }
            if (state.awayTempDraft != null && state.awayTempDraft != serverAwayTemp) {
                Button(onClick = vm::applyAwayTemp, enabled = !state.updating) { Text(stringResource(R.string.home_setpoint_apply)) }
            }
        }
    }
}

@Composable
private fun MemberRow(member: Member) {
    val stateRes = when (member.state) {
        PresenceState.HOME -> R.string.settings_member_home
        PresenceState.AWAY -> R.string.settings_member_away
        else -> R.string.settings_member_unknown
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(member.name, style = MaterialTheme.typography.bodyLarge)
            member.updatedAt?.let {
                Text(
                    stringResource(R.string.settings_member_updated, UPDATED_FORMAT.format(it.atZoneSameInstant(ZoneId.systemDefault()))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            stringResource(stateRes),
            style = MaterialTheme.typography.labelLarge,
            color = if (member.state == PresenceState.HOME) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val UPDATED_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM HH:mm")
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@Composable
private fun SmartStartSection(
    enabled: Boolean,
    serverMaxMinutes: Int,
    info: SmartStartInfo,
    state: SettingsUiState,
    vm: SettingsViewModel,
) {
    SectionCard(stringResource(R.string.settings_smart_section)) {
        SwitchRow(
            label = stringResource(R.string.settings_smart_enable),
            checked = enabled,
            enabled = !state.updating,
            supporting = stringResource(R.string.settings_smart_enable_hint),
            onChange = vm::setSmartStartEnabled,
        )
        val minutes = state.maxMinutesDraft ?: serverMaxMinutes
        Text(
            stringResource(R.string.settings_smart_max_minutes, formatMinutes(minutes)),
            style = MaterialTheme.typography.labelLarge,
        )
        Slider(
            value = minutes.toFloat(),
            onValueChange = { vm.onMaxMinutesChange(it.toInt()) },
            onValueChangeFinished = vm::commitMaxMinutes,
            valueRange = SettingsViewModel.MIN_LEAD_MINUTES.toFloat()..SettingsViewModel.MAX_LEAD_MINUTES.toFloat(),
            steps = (SettingsViewModel.MAX_LEAD_MINUTES - SettingsViewModel.MIN_LEAD_MINUTES) / SettingsViewModel.LEAD_STEP - 1,
            enabled = !state.updating,
        )
        HorizontalDivider()
        Text(stringResource(R.string.settings_smart_learned), style = MaterialTheme.typography.labelLarge)
        Text(stringResource(R.string.settings_smart_observations, info.observations), style = MaterialTheme.typography.bodyMedium)
        if (info.observations < MIN_OBSERVATIONS) {
            Text(
                stringResource(R.string.settings_smart_insufficient, MIN_OBSERVATIONS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        info.rateIntercept?.let {
            Text(stringResource(R.string.settings_smart_rate, formatRate(it)), style = MaterialTheme.typography.bodyMedium)
        }
        info.rateSlope?.let {
            Text(stringResource(R.string.settings_smart_slope, formatRate(it)), style = MaterialTheme.typography.bodyMedium)
        }
        info.outdoorTemp?.let {
            Text(stringResource(R.string.settings_smart_outdoor, formatTemp(it)), style = MaterialTheme.typography.bodyMedium)
        }
        val at = info.nextPreheatAt
        Text(
            if (at != null) {
                stringResource(
                    R.string.settings_smart_next,
                    TIME_FORMAT.format(at.atZoneSameInstant(ZoneId.systemDefault())),
                    formatTemp(info.nextPreheatTarget),
                )
            } else {
                stringResource(R.string.settings_smart_next_none)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private const val MIN_OBSERVATIONS = 3

private fun formatRate(value: Double): String = String.format(Locale.ITALY, "%.2f", value)

@Composable
private fun ControlSection(strategy: ControlStrategy, pollSeconds: Int) {
    SectionCard(stringResource(R.string.settings_control_section)) {
        Text(
            stringResource(
                R.string.settings_control_strategy,
                stringResource(if (strategy == ControlStrategy.MANUAL) R.string.settings_strategy_manual else R.string.settings_strategy_program_hold),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(stringResource(R.string.settings_control_poll, pollSeconds), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.settings_control_readonly),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
