package it.riri.thermostat.ui.schedule

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.riri.thermostat.R
import it.riri.thermostat.domain.DaySchedule
import it.riri.thermostat.domain.FallbackPreview
import it.riri.thermostat.domain.Profile
import it.riri.thermostat.domain.Slot
import it.riri.thermostat.ui.common.ErrorView
import it.riri.thermostat.ui.common.Loadable
import it.riri.thermostat.ui.common.LoadableView
import it.riri.thermostat.ui.common.errorMessage
import it.riri.thermostat.util.formatTemp
import it.riri.thermostat.util.formatTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
fun ScheduleScreen(viewModel: ScheduleViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { viewModel.load() }

    state.actionError?.let { error ->
        val text = errorMessage(context, error)
        LaunchedEffect(error) {
            snackbar.showSnackbar(text)
            viewModel.consumeActionError()
        }
    }

    val editor = state.editor
    BackHandler(enabled = editor != null) { viewModel.requestClose() }

    Box(Modifier.fillMaxSize()) {
        if (editor == null) {
            ProfileListScreen(state, viewModel)
        } else if (editor.selectedDay == null) {
            ProfileEditorScreen(editor, viewModel)
        } else {
            DayEditorScreen(editor, editor.selectedDay, viewModel)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

// ---- shared pieces ---------------------------------------------------------------------------

/** 24 h bar coloured by temperature (cool blue to warm orange). */
@Composable
fun TemperatureBar(segments: List<BarSegment>, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 24.dp) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(height)) {
        val radius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
        drawRoundRect(track, size = size, cornerRadius = radius)
        segments.forEach {
            val x = it.startFraction * size.width
            val w = ((it.endFraction - it.startFraction) * size.width).coerceAtLeast(1f)
            drawRect(Color(ScheduleEditor.temperatureColor(it.temp)), topLeft = Offset(x, 0f), size = Size(w, size.height))
        }
    }
}

@Composable
private fun HourScale() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("0", "6", "12", "18", "24").forEach {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Header(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
            }
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        actions()
    }
}

// ---- profile list ----------------------------------------------------------------------------

@Composable
private fun ProfileListScreen(state: ScheduleUiState, vm: ScheduleViewModel) {
    var renaming by remember { mutableStateOf<Profile?>(null) }
    var deleting by remember { mutableStateOf<Profile?>(null) }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header(stringResource(R.string.nav_schedule)) {
            Button(onClick = { vm.newProfile(NEW_PROFILE_NAME) }, enabled = state.profiles is Loadable.Data) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.schedule_new_profile), modifier = Modifier.padding(start = 4.dp))
            }
        }
        LoadableView(state.profiles, onRetry = vm::retryProfiles) { profiles ->
            profiles.forEach { profile ->
                ProfileCard(
                    profile = profile,
                    enabled = !state.busy,
                    onEdit = { vm.openEditor(profile) },
                    onActivate = { vm.activate(profile.id) },
                    onRename = { renaming = profile },
                    onDuplicate = { vm.duplicate(profile) },
                    onDelete = { deleting = profile },
                )
            }
        }
        FallbackSection(state.fallback, vm::retryFallback)
    }

    renaming?.let { profile ->
        RenameDialog(
            initial = profile.name,
            onDismiss = { renaming = null },
            onConfirm = { vm.rename(profile, it); renaming = null },
        )
    }
    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.schedule_delete_title)) },
            text = { Text(stringResource(R.string.schedule_delete_message, profile.name)) },
            confirmButton = {
                TextButton(onClick = { vm.delete(profile); deleting = null }) {
                    Text(stringResource(R.string.schedule_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private const val NEW_PROFILE_NAME = "Nuovo profilo"

@Composable
private fun ProfileCard(
    profile: Profile,
    enabled: Boolean,
    onEdit: () -> Unit,
    onActivate: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable(onClick = onEdit)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(profile.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (profile.active) {
                    AssistChip(onClick = {}, label = { Text(stringResource(R.string.schedule_active)) })
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, enabled = enabled) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.schedule_more_actions))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.schedule_rename)) },
                            onClick = { menuOpen = false; onRename() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.schedule_duplicate)) },
                            onClick = { menuOpen = false; onDuplicate() },
                        )
                        if (!profile.active) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.schedule_delete)) },
                                onClick = { menuOpen = false; onDelete() },
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit) { Text(stringResource(R.string.schedule_edit)) }
                if (!profile.active) {
                    Button(onClick = onActivate, enabled = enabled) { Text(stringResource(R.string.schedule_activate)) }
                }
            }
        }
    }
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schedule_rename)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(ScheduleEditor.MAX_NAME_LENGTH) },
                label = { Text(stringResource(R.string.schedule_profile_name)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// ---- fallback preview ------------------------------------------------------------------------

@Composable
private fun FallbackSection(fallback: Loadable<FallbackPreview>, onRetry: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.schedule_fallback_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.schedule_fallback_info),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LoadableView(fallback, onRetry) { preview -> FallbackContent(preview) }
        }
    }
}

@Composable
private fun FallbackContent(preview: FallbackPreview) {
    val shortNames = stringArrayResource(R.array.weekdays_short)
    val days = preview.days.map { DaySchedule(it.weekday, it.slots) }
    Text(
        stringResource(R.string.schedule_fallback_summary, preview.slotsPerDay, preview.dayGrouping),
        style = MaterialTheme.typography.labelMedium,
    )
    preview.writtenAt?.let {
        Text(
            stringResource(R.string.schedule_fallback_written, WRITTEN_AT_FORMAT.format(it.atZoneSameInstant(java.time.ZoneId.systemDefault()))),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    (0 until 7).forEach { weekday ->
        val day = preview.days.firstOrNull { it.weekday == weekday } ?: return@forEach
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(shortNames[weekday], modifier = Modifier.width(32.dp), style = MaterialTheme.typography.labelLarge)
            Column(Modifier.weight(1f)) { TemperatureBar(ScheduleEditor.segments(days, weekday), height = 14.dp) }
            Text(
                stringResource(R.string.schedule_fallback_error, formatTemp(day.maxErrorDegrees)),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.width(88.dp),
                textAlign = TextAlign.End,
            )
        }
    }
    HourScale()
}

private val WRITTEN_AT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")

// ---- profile editor --------------------------------------------------------------------------

@Composable
private fun ProfileEditorScreen(editor: ProfileEditorState, vm: ScheduleViewModel) {
    val shortNames = stringArrayResource(R.array.weekdays_short)
    val draft = editor.draft

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header(
            stringResource(if (editor.isNew) R.string.schedule_new_profile_title else R.string.schedule_edit_profile_title),
            onBack = vm::requestClose,
        )
        OutlinedTextField(
            value = draft.name,
            onValueChange = vm::setName,
            label = { Text(stringResource(R.string.schedule_profile_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.schedule_smart_start), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.schedule_smart_start_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = draft.smartStart, onCheckedChange = vm::setSmartStart)
        }
        Text(stringResource(R.string.schedule_week), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.schedule_tap_day),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        (0 until 7).forEach { weekday ->
            Row(
                Modifier.fillMaxWidth().clickable { vm.selectDay(weekday) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(shortNames[weekday], modifier = Modifier.width(36.dp), style = MaterialTheme.typography.labelLarge)
                Column(Modifier.weight(1f)) { TemperatureBar(ScheduleEditor.segments(draft.days, weekday)) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 44.dp)) { Column { HourScale() } }
        Text(
            stringResource(R.string.schedule_legend),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (editor.issues.isNotEmpty()) {
            Card(colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    editor.issues.forEach {
                        Text(it.message, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        Button(onClick = vm::save, enabled = !editor.saving, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (editor.saving) R.string.schedule_saving else R.string.action_save))
        }
    }

    if (editor.confirmDiscard) {
        AlertDialog(
            onDismissRequest = vm::cancelDiscard,
            title = { Text(stringResource(R.string.schedule_unsaved_title)) },
            text = { Text(stringResource(R.string.schedule_unsaved_message)) },
            confirmButton = {
                TextButton(onClick = vm::discardChanges) {
                    Text(stringResource(R.string.schedule_discard), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = vm::cancelDiscard) { Text(stringResource(R.string.schedule_keep_editing)) } },
        )
    }
}

// ---- day editor ------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayEditorScreen(editor: ProfileEditorState, weekday: Int, vm: ScheduleViewModel) {
    val longNames = stringArrayResource(R.array.weekdays_long)
    val day = editor.draft.days.firstOrNull { it.weekday == weekday } ?: return
    val slots = ScheduleEditor.sortedSlots(day.slots)
    var editingTimeOf by remember { mutableStateOf<Int?>(null) }
    var copyOpen by remember { mutableStateOf(false) }
    val dayIssues = ScheduleEditor.validate(editor.draft).filter { it.weekday == weekday }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header(longNames[weekday], onBack = vm::requestClose)
        Column { TemperatureBar(ScheduleEditor.segments(editor.draft.days, weekday)); HourScale() }

        slots.forEachIndexed { index, slot ->
            SlotRow(
                slot = slot,
                canDelete = slots.size > 1,
                onTimeClick = { editingTimeOf = index },
                onTempStep = { steps -> vm.updateSlot(index, slot.copy(temp = ScheduleEditor.stepTemp(slot.temp, steps))) },
                onDelete = { vm.removeSlot(index) },
            )
        }
        dayIssues.forEach { Text(it.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::addSlot) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.schedule_add_slot), modifier = Modifier.padding(start = 4.dp))
            }
            OutlinedButton(onClick = { copyOpen = true }) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.schedule_copy_to), modifier = Modifier.padding(start = 4.dp))
            }
        }
        Text(
            stringResource(R.string.schedule_day_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    editingTimeOf?.let { index ->
        slots.getOrNull(index)?.let { slot ->
            TimeDialog(
                initial = slot.start,
                onDismiss = { editingTimeOf = null },
                onConfirm = { time -> vm.updateSlot(index, slot.copy(start = time)); editingTimeOf = null },
            )
        }
    }
    if (copyOpen) {
        CopyDayDialog(
            sourceWeekday = weekday,
            names = longNames.toList(),
            onDismiss = { copyOpen = false },
            onConfirm = { vm.copySelectedDayTo(it); copyOpen = false },
        )
    }
}

@Composable
private fun SlotRow(
    slot: Slot,
    canDelete: Boolean,
    onTimeClick: () -> Unit,
    onTempStep: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedButton(onClick = onTimeClick) { Text(formatTime(slot.start), style = MaterialTheme.typography.titleMedium) }
            Box(Modifier.weight(1f))
            FilledIconButton(onClick = { onTempStep(-1) }, modifier = Modifier.size(36.dp), enabled = slot.temp > ScheduleEditor.MIN_TEMP) {
                Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.home_setpoint_decrease))
            }
            Text(formatTemp(slot.temp), style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(64.dp), textAlign = TextAlign.Center)
            FilledIconButton(onClick = { onTempStep(1) }, modifier = Modifier.size(36.dp), enabled = slot.temp < ScheduleEditor.MAX_TEMP) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.home_setpoint_increase))
            }
            IconButton(onClick = onDelete, enabled = canDelete) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.schedule_delete_slot))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(initial: LocalTime, onDismiss: () -> Unit, onConfirm: (LocalTime) -> Unit) {
    val picker = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onConfirm(ScheduleEditor.snapTime(LocalTime.of(picker.hour, picker.minute))) }) {
                Text(stringResource(R.string.action_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TimePicker(picker)
                Text(
                    stringResource(R.string.schedule_time_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun CopyDayDialog(sourceWeekday: Int, names: List<String>, onDismiss: () -> Unit, onConfirm: (Set<Int>) -> Unit) {
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schedule_copy_title, names[sourceWeekday])) },
        text = {
            Column {
                names.forEachIndexed { weekday, name ->
                    if (weekday == sourceWeekday) return@forEachIndexed
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            selected = if (weekday in selected) selected - weekday else selected + weekday
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = weekday in selected, onCheckedChange = null, modifier = Modifier.padding(end = 8.dp))
                        Text(name, modifier = Modifier.padding(vertical = 10.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selected) }, enabled = selected.isNotEmpty()) {
                Text(stringResource(R.string.schedule_copy_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
