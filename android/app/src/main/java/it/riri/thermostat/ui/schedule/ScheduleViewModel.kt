package it.riri.thermostat.ui.schedule

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.riri.thermostat.data.ApiException
import it.riri.thermostat.data.ThermostatRepository
import it.riri.thermostat.domain.DaySchedule
import it.riri.thermostat.domain.FallbackPreview
import it.riri.thermostat.domain.Profile
import it.riri.thermostat.domain.Slot
import it.riri.thermostat.ui.common.Loadable
import it.riri.thermostat.ui.common.toApiException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileEditorState(
    /** Profile as loaded (or the initial template for a new one); used for the unsaved-changes check. */
    val baseline: Profile,
    val draft: Profile,
    val selectedDay: Int? = null,
    val issues: List<ValidationIssue> = emptyList(),
    val saving: Boolean = false,
    val confirmDiscard: Boolean = false,
) {
    val isDirty: Boolean get() = draft != baseline
    val isNew: Boolean get() = baseline.id.isBlank()
}

data class ScheduleUiState(
    val profiles: Loadable<List<Profile>> = Loadable.Loading,
    val fallback: Loadable<FallbackPreview> = Loadable.Loading,
    val editor: ProfileEditorState? = null,
    val busy: Boolean = false,
    val actionError: ApiException? = null,
)

class ScheduleViewModel(private val repository: ThermostatRepository) : ViewModel() {

    private val _state = MutableStateFlow(ScheduleUiState())
    val state: StateFlow<ScheduleUiState> = _state.asStateFlow()

    // ---- loading -------------------------------------------------------------------------

    /** (Re)loads profiles and the fallback preview. Existing data stays visible while reloading. */
    fun load() {
        viewModelScope.launch {
            loadProfiles()
            loadFallback()
        }
    }

    fun retryProfiles() {
        _state.update { it.copy(profiles = Loadable.Loading) }
        viewModelScope.launch { loadProfiles() }
    }

    fun retryFallback() {
        _state.update { it.copy(fallback = Loadable.Loading) }
        viewModelScope.launch { loadFallback() }
    }

    private suspend fun loadProfiles() {
        repository.profiles().fold(
            onSuccess = { list -> _state.update { it.copy(profiles = Loadable.Data(list)) } },
            onFailure = { e ->
                val error = e.toApiException()
                _state.update { s ->
                    // Keep previously loaded profiles on a failed reload; report a transient error instead.
                    if (s.profiles is Loadable.Data) s.copy(actionError = error) else s.copy(profiles = Loadable.Error(error))
                }
            },
        )
    }

    private suspend fun loadFallback() {
        repository.fallbackPreview().fold(
            onSuccess = { p -> _state.update { it.copy(fallback = Loadable.Data(p)) } },
            onFailure = { e -> _state.update { it.copy(fallback = Loadable.Error(e.toApiException())) } },
        )
    }

    fun consumeActionError() = _state.update { it.copy(actionError = null) }

    // ---- profile list actions ------------------------------------------------------------

    fun activate(id: String) = command({ repository.activateProfile(id) })

    fun rename(profile: Profile, newName: String) {
        val name = newName.trim()
        if (name.isEmpty() || name == profile.name) return
        command({ repository.saveProfile(profile.copy(name = name)) })
    }

    fun duplicate(profile: Profile) =
        command({ repository.saveProfile(profile.copy(id = "", name = copyName(profile.name), active = false)) })

    fun delete(profile: Profile) {
        if (profile.active) return
        command({ repository.deleteProfile(profile.id) })
    }

    private fun copyName(name: String): String =
        "$name (copia)".take(ScheduleEditor.MAX_NAME_LENGTH)

    private fun <T> command(call: suspend () -> Result<T>) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            call().fold(
                onSuccess = {
                    loadProfiles()
                    loadFallback()
                    _state.update { it.copy(busy = false) }
                },
                onFailure = { e -> _state.update { it.copy(busy = false, actionError = e.toApiException()) } },
            )
        }
    }

    // ---- editor --------------------------------------------------------------------------

    fun openEditor(profile: Profile) {
        val normalized = profile.copy(days = ScheduleEditor.normalizeDays(profile.days))
        _state.update { it.copy(editor = ProfileEditorState(baseline = normalized, draft = normalized)) }
    }

    fun newProfile(name: String) {
        val template = ScheduleEditor.newProfile(name)
        _state.update { it.copy(editor = ProfileEditorState(baseline = template, draft = template)) }
    }

    private fun editDraft(transform: (Profile) -> Profile) = _state.update { s ->
        val e = s.editor ?: return@update s
        s.copy(editor = e.copy(draft = transform(e.draft), issues = emptyList()))
    }

    private fun editDay(transform: (DaySchedule) -> DaySchedule) {
        val weekday = _state.value.editor?.selectedDay ?: return
        editDraft { p ->
            val day = p.days.firstOrNull { it.weekday == weekday } ?: return@editDraft p
            p.copy(days = ScheduleEditor.replaceDay(p.days, transform(day)))
        }
    }

    fun setName(name: String) = editDraft { it.copy(name = name.take(ScheduleEditor.MAX_NAME_LENGTH)) }

    fun setSmartStart(on: Boolean) = editDraft { it.copy(smartStart = on) }

    fun selectDay(weekday: Int?) = _state.update { s -> s.editor?.let { s.copy(editor = it.copy(selectedDay = weekday)) } ?: s }

    fun addSlot() = editDay { ScheduleEditor.addSlot(it, ScheduleEditor.suggestSlot(it)) }

    fun removeSlot(index: Int) = editDay { ScheduleEditor.removeSlot(it, index) }

    fun updateSlot(index: Int, slot: Slot) = editDay { ScheduleEditor.updateSlot(it, index, slot) }

    fun copySelectedDayTo(targets: Set<Int>) {
        val weekday = _state.value.editor?.selectedDay ?: return
        editDraft { it.copy(days = ScheduleEditor.copyDay(it.days, weekday, targets)) }
    }

    /** Back press / close: day editor -> week, week -> list (asking first when there are unsaved changes). */
    fun requestClose() = _state.update { s ->
        val e = s.editor ?: return@update s
        when {
            e.selectedDay != null -> s.copy(editor = e.copy(selectedDay = null))
            e.isDirty -> s.copy(editor = e.copy(confirmDiscard = true))
            else -> s.copy(editor = null)
        }
    }

    fun cancelDiscard() = _state.update { s -> s.editor?.let { s.copy(editor = it.copy(confirmDiscard = false)) } ?: s }

    fun discardChanges() = _state.update { it.copy(editor = null) }

    fun save() {
        val e = _state.value.editor ?: return
        if (e.saving) return
        val draft = e.draft.copy(name = e.draft.name.trim())
        val issues = ScheduleEditor.validate(draft)
        if (issues.isNotEmpty()) {
            _state.update { s -> s.editor?.let { s.copy(editor = it.copy(issues = issues)) } ?: s }
            return
        }
        _state.update { s -> s.editor?.let { s.copy(editor = it.copy(saving = true, issues = emptyList())) } ?: s }
        viewModelScope.launch {
            repository.saveProfile(draft).fold(
                onSuccess = {
                    _state.update { s -> s.copy(editor = null) }
                    loadProfiles()
                    loadFallback()
                },
                onFailure = { err ->
                    _state.update { s ->
                        s.copy(
                            editor = s.editor?.copy(saving = false),
                            actionError = err.toApiException(),
                        )
                    }
                },
            )
        }
    }
}
