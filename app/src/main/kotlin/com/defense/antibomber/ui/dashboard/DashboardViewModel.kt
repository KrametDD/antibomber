package com.defense.antibomber.ui.dashboard

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.data.FilterLogEntity
import com.defense.antibomber.data.LogFilter
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.ui.theme.AntiBomberTheme
import com.defense.antibomber.ui.theme.AntiBomberThemeMode
import com.defense.antibomber.updater.ReleaseInfo
import com.defense.antibomber.updater.UpdateManager
import com.defense.antibomber.updater.UpdateState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class DashboardViewModel(
    private val repository: AntiBomberRepository,
    private val updateManager: UpdateManager,
    private val searchDebounceMs: Long = DEFAULT_SEARCH_DEBOUNCE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val themeApplier: (AntiBomberThemeMode) -> Unit = AntiBomberTheme::apply,
) : ViewModel() {

    private val environmentFlow = MutableStateFlow(SystemEnvironment())
    private val settingsFlow = MutableStateFlow(readSettingsSnapshot())
    private val selectedFilterFlow = MutableStateFlow(LogFilter.ALL)
    private val searchQueryFlow = MutableStateFlow("")
    private val isRestoringSmsFlow = MutableStateFlow(false)

    private val _events = MutableSharedFlow<DashboardEvent>(
        replay = 0,
        extraBufferCapacity = EVENTS_BUFFER_CAPACITY,
    )
    val events: SharedFlow<DashboardEvent> = _events.asSharedFlow()

    val updateState: StateFlow<UpdateState> = updateManager.state

    private val debouncedQueryFlow: Flow<String> = searchQueryFlow
        .map { it.trim() }
        .distinctUntilChanged()
        .debounce { query ->
            if (query.isEmpty() || searchDebounceMs <= 0L) 0L else searchDebounceMs
        }

    private val logEntriesFlow: Flow<List<FilterLogEntity>> = combine(
        selectedFilterFlow,
        debouncedQueryFlow,
    ) { filter, query ->
        filter to query
    }.flatMapLatest { (filter, query) ->
        repository.observeLog(filter, query)
    }

    private val hasAnyEntriesFlow: Flow<Boolean> = repository
        .observeLog(LogFilter.ALL, "")
        .map { it.isNotEmpty() }
        .distinctUntilChanged()

    private val hasAllowListEntriesFlow: Flow<Boolean> = repository
        .observeSenderCounts()
        .map { it.allowCount > 0 }
        .distinctUntilChanged()

    private val inputsFlow: Flow<DashboardInputSnapshot> = combine(
        environmentFlow,
        settingsFlow,
        selectedFilterFlow,
        searchQueryFlow,
        isRestoringSmsFlow,
    ) { environment, settings, selectedFilter, searchQuery, isRestoringSms ->
        DashboardInputSnapshot(
            environment = environment,
            settings = settings,
            selectedFilter = selectedFilter,
            searchQuery = searchQuery,
            isRestoringSms = isRestoringSms,
        )
    }

    private val repoDataFlow: Flow<DashboardRepoSnapshot> = combine(
        logEntriesFlow,
        hasAnyEntriesFlow,
        repository.observeStats(),
        hasAllowListEntriesFlow,
    ) { logEntries, hasAnyEntries, stats, hasAllowListEntries ->
        DashboardRepoSnapshot(
            logEntries = logEntries,
            hasAnyLogEntries = hasAnyEntries,
            stats = stats,
            hasAllowListEntries = hasAllowListEntries,
        )
    }.onStart {
        emit(DashboardRepoSnapshot())
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        inputsFlow,
        repoDataFlow,
    ) { inputs, repo ->
        DashboardStateReducer.reduce(inputs = inputs, repo = repo)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = DashboardStateReducer.reduce(
            inputs = DashboardInputSnapshot(
                environment = environmentFlow.value,
                settings = settingsFlow.value,
                selectedFilter = selectedFilterFlow.value,
                searchQuery = searchQueryFlow.value,
                isRestoringSms = isRestoringSmsFlow.value,
            ),
            repo = DashboardRepoSnapshot(),
        ),
    )

    fun refreshEnvironment(environment: SystemEnvironment) {
        environmentFlow.value = environment
        settingsFlow.value = readSettingsSnapshot()
    }

    fun refreshSettings() {
        settingsFlow.value = readSettingsSnapshot()
    }

    fun setShieldEnabled(enabled: Boolean) {
        repository.setShieldEnabled(enabled)
        settingsFlow.update { it.copy(isShieldEnabled = enabled) }
        _events.tryEmit(DashboardEvent.RequestTileSync)
    }

    fun selectDeliveryMode(mode: SmsDeliveryPolicy.Mode) {
        val keep = repository.isKeepIntercepted()
        repository.setDeliveryMode(mode)
        repository.setKeepIntercepted(keep)
        settingsFlow.update {
            it.copy(
                deliveryMode = mode,
                keepIntercepted = keep,
            )
        }
    }

    fun setKeepIntercepted(keep: Boolean) {
        repository.setKeepIntercepted(keep)
        settingsFlow.update { it.copy(keepIntercepted = keep) }
    }

    fun selectFilter(filter: LogFilter) {
        selectedFilterFlow.value = filter
    }

    fun onSearchQueryChanged(query: String) {
        searchQueryFlow.value = query
    }

    fun toggleMaskSenders() {
        setMaskSenders(!settingsFlow.value.maskSendersInLog)
    }

    fun setMaskSenders(mask: Boolean) {
        repository.setMaskSendersInLog(mask)
        settingsFlow.update { it.copy(maskSendersInLog = mask) }
    }

    fun selectThemeMode(mode: AntiBomberThemeMode) {
        repository.setThemeMode(mode.storageValue)
        settingsFlow.update { it.copy(themeMode = mode) }
        themeApplier(mode)
    }

    fun deleteLogItem(id: Long) {
        viewModelScope.launch {
            val removed = withContext(ioDispatcher) {
                repository.deleteLogItem(id)
            }
            if (removed != null) {
                _events.tryEmit(DashboardEvent.ShowUndoDelete(removed))
            }
        }
    }

    fun undoDelete(item: FilterLogEntity) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                repository.restoreDeletedLogItem(item)
            }
        }
    }

    fun clearLog() {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                repository.clearLog()
            }
            _events.tryEmit(DashboardEvent.LogCleared)
        }
    }

    fun restoreSms(entryUuid: String, isDefaultSmsApp: Boolean) {
        if (!isDefaultSmsApp) {
            _events.tryEmit(DashboardEvent.SmsRestoreResult(restored = false, missingSmsRole = true))
            return
        }
        if (!isRestoringSmsFlow.compareAndSet(expect = false, update = true)) {
            return
        }
        viewModelScope.launch {
            try {
                val restored = withContext(ioDispatcher) {
                    repository.restoreToInboxSuspend(entryUuid)
                }
                _events.tryEmit(DashboardEvent.SmsRestoreResult(restored = restored, missingSmsRole = false))
            } finally {
                isRestoringSmsFlow.value = false
            }
        }
    }

    fun addSenderToAllowList(rawSender: String) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                repository.addSenders(SenderListType.ALLOW, rawSender)
            }
            _events.tryEmit(DashboardEvent.SenderAllowResult(added = result.added > 0))
        }
    }

    fun checkForUpdates() {
        updateManager.checkForUpdates()
    }

    fun downloadUpdate(release: ReleaseInfo) {
        updateManager.downloadAndVerify(release)
    }

    fun cancelUpdate() {
        updateManager.cancel()
    }

    fun onInstallPermissionReturned() {
        updateManager.onInstallPermissionResult()
    }

    fun consumeReadyToInstall(): UpdateState.ReadyToInstall? = updateManager.consumeReadyToInstall()

    fun dismissUpdateState() {
        updateManager.dismissState()
    }

    private fun readSettingsSnapshot(): DashboardSettingsSnapshot {
        return DashboardSettingsSnapshot(
            isShieldEnabled = repository.isShieldEnabled(),
            deliveryMode = repository.getDeliveryMode(),
            keepIntercepted = repository.isKeepIntercepted(),
            allowPhonebook = repository.isAllowPhonebook(),
            maskSendersInLog = repository.isMaskSendersInLog(),
            themeMode = AntiBomberThemeMode.fromStorageValue(repository.getThemeMode()),
        )
    }

    companion object {
        const val DEFAULT_SEARCH_DEBOUNCE_MS: Long = 250L
        private const val EVENTS_BUFFER_CAPACITY: Int = 16
    }
}

class DashboardViewModelFactory(
    private val repository: AntiBomberRepository,
    private val updateManager: UpdateManager,
) : ViewModelProvider.Factory {
    constructor(context: Context) : this(
        repository = AntiBomberRepository.getInstance(context.applicationContext),
        updateManager = UpdateManager.getInstance(context.applicationContext),
    )

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(DashboardViewModel::class.java)) {
            "Unknown ViewModel class: ${modelClass.name}"
        }
        return DashboardViewModel(
            repository = repository,
            updateManager = updateManager,
        ) as T
    }
}
