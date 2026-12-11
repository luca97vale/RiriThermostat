package it.riri.thermostat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.riri.thermostat.R
import it.riri.thermostat.ui.common.errorMessage

@Composable
fun SettingsScreen(viewModel: SettingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.nav_settings), style = MaterialTheme.typography.headlineSmall)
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
}
