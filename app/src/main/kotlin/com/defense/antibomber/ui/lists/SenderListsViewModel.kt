package com.defense.antibomber.ui.lists

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.data.SenderImportResult
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SenderRuleEntity
import com.defense.antibomber.data.UpdateSenderResult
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class SenderListsViewModel(
    private val repository: AntiBomberRepository,
    private val backupIo: SenderBackupIo,
    private val searchDebounceMs: Long = DEFAULT_SEARCH_DEBOUNCE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val selectedTabFlow = MutableStateFlow(SenderListType.ALLOW)
    private val searchQueryFlow = MutableStateFlow("")
    private val allowPhonebookFlow = MutableStateFlow(repository.isAllowPhonebook())
    private val hasContactsPermissionFlow = MutableStateFlow(true)
    private val isBusyFlow = MutableStateFlow(false)

    private val _events = MutableSharedFlow<SenderListsEvent>(
        replay = 0,
        extraBufferCapacity = EVENTS_BUFFER_CAPACITY,
    )
    val events: SharedFlow<SenderListsEvent> = _events.asSharedFlow()

    private val debouncedQueryFlow: Flow<String> = searchQueryFlow
        .map { it.trim() }
        .distinctUntilChanged()
        .debounce { query ->
            if (query.isEmpty() || searchDebounceMs <= 0L) 0L else searchDebounceMs
        }

    private val entriesFlow: Flow<List<SenderRuleEntity>> = combine(
        selectedTabFlow,
        debouncedQueryFlow,
    ) { tab, query ->
        tab to query
    }.flatMapLatest { (tab, query) ->
        repository.observeSenders(tab, query)
    }

    private val inputsFlow: Flow<SenderListsInputSnapshot> = combine(
        selectedTabFlow,
        searchQueryFlow,
        allowPhonebookFlow,
        hasContactsPermissionFlow,
        isBusyFlow,
    ) { selectedTab, searchQuery, allowPhonebook, hasContactsPermission, isBusy ->
        SenderListsInputSnapshot(
            selectedTab = selectedTab,
            searchQuery = searchQuery,
            allowPhonebook = allowPhonebook,
            hasContactsPermission = hasContactsPermission,
            isBusy = isBusy,
        )
    }

    private val repoFlow: Flow<SenderListsRepoSnapshot> = combine(
        repository.observeSenderCounts(),
        entriesFlow,
    ) { counts, entries ->
        SenderListsRepoSnapshot(
            counts = counts,
            entries = entries,
        )
    }.onStart {
        emit(SenderListsRepoSnapshot())
    }

    val uiState: StateFlow<SenderListsUiState> = combine(
        inputsFlow,
        repoFlow,
    ) { inputs, repo ->
        val hasAnyInActiveTab = when (inputs.selectedTab) {
            SenderListType.ALLOW -> repo.counts.allowCount > 0
            SenderListType.BLOCK -> repo.counts.blockCount > 0
        }
        SenderListsUiState(
            selectedTab = inputs.selectedTab,
            allowCount = repo.counts.allowCount,
            blockCount = repo.counts.blockCount,
            searchQuery = inputs.searchQuery,
            allowPhonebook = inputs.allowPhonebook,
            hasContactsPermission = inputs.hasContactsPermission,
            entries = repo.entries,
            hasAnyEntriesInActiveTab = hasAnyInActiveTab,
            isBusy = inputs.isBusy,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SenderListsUiState(
            selectedTab = selectedTabFlow.value,
            searchQuery = searchQueryFlow.value,
            allowPhonebook = allowPhonebookFlow.value,
            hasContactsPermission = hasContactsPermissionFlow.value,
            isBusy = isBusyFlow.value,
        ),
    )

    fun selectTab(tab: SenderListType) {
        selectedTabFlow.value = tab
    }

    fun onSearchQueryChanged(query: String) {
        searchQueryFlow.value = query
    }

    fun setAllowPhonebook(allow: Boolean) {
        repository.setAllowPhonebook(allow)
        allowPhonebookFlow.value = allow
    }

    fun refreshSettings() {
        allowPhonebookFlow.value = repository.isAllowPhonebook()
    }

    fun setHasContactsPermission(granted: Boolean) {
        hasContactsPermissionFlow.value = granted
    }

    fun addSenders(listType: SenderListType, rawInput: String) {
        addSendersInternal(listType = listType, rawInput = rawInput, isFromContact = false)
    }

    fun addContactNumber(listType: SenderListType, rawNumber: String) {
        addSendersInternal(listType = listType, rawInput = rawNumber, isFromContact = true)
    }

    fun updateSender(id: Long, newRawValue: String) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                repository.updateSender(id, newRawValue)
            }
            if (result == UpdateSenderResult.UPDATED) {
                _events.tryEmit(SenderListsEvent.EditSucceeded)
            } else {
                _events.tryEmit(SenderListsEvent.EditFailed(result))
            }
        }
    }

    fun deleteSender(id: Long) {
        viewModelScope.launch {
            val removed = withContext(ioDispatcher) {
                repository.deleteSender(id)
            }
            if (removed != null) {
                _events.tryEmit(SenderListsEvent.ShowUndoDelete(removed))
            }
        }
    }

    fun undoDelete(rule: SenderRuleEntity) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                repository.addSenderRule(rule)
            }
        }
    }

    fun exportToUri(
        uri: Uri,
        format: SenderBackupFormat,
        listType: SenderListType = selectedTabFlow.value,
    ) {
        if (!isBusyFlow.compareAndSet(expect = false, update = true)) {
            return
        }
        viewModelScope.launch {
            try {
                val writeResult = withContext(ioDispatcher) {
                    val payload = when (format) {
                        SenderBackupFormat.JSON_ALL -> repository.exportSendersJson()
                        SenderBackupFormat.TXT_ACTIVE -> repository.exportSendersTxt(listType)
                    }
                    backupIo.writeText(uri, payload)
                }
                if (writeResult.isSuccess) {
                    _events.tryEmit(SenderListsEvent.ExportCompleted(format = format, listType = listType))
                } else {
                    _events.tryEmit(SenderListsEvent.ExportFailed)
                }
            } finally {
                isBusyFlow.value = false
            }
        }
    }

    fun importFromUri(
        uri: Uri,
        targetList: SenderListType = selectedTabFlow.value,
    ) {
        if (!isBusyFlow.compareAndSet(expect = false, update = true)) {
            return
        }
        viewModelScope.launch {
            try {
                val event = withContext(ioDispatcher) {
                    performImport(uri = uri, targetList = targetList)
                }
                _events.tryEmit(event)
            } finally {
                isBusyFlow.value = false
            }
        }
    }

    private fun addSendersInternal(
        listType: SenderListType,
        rawInput: String,
        isFromContact: Boolean,
    ) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                repository.addSenders(listType, rawInput)
            }
            if (result.added > 0 && listType == selectedTabFlow.value) {
                searchQueryFlow.value = ""
            }
            _events.tryEmit(
                SenderListsEvent.AddCompleted(
                    result = result,
                    isFromContact = isFromContact,
                ),
            )
        }
    }

    private suspend fun performImport(
        uri: Uri,
        targetList: SenderListType,
    ): SenderListsEvent {
        return when (val readResult = backupIo.readText(uri)) {
            BackupReadResult.TooLarge -> SenderListsEvent.ImportFailed(ImportFailureReason.FILE_TOO_LARGE)
            BackupReadResult.BinaryOrUnsupported -> SenderListsEvent.ImportFailed(ImportFailureReason.FORMAT_ERROR)
            BackupReadResult.ReadError -> SenderListsEvent.ImportFailed(ImportFailureReason.READ_ERROR)
            is BackupReadResult.Success -> processImportedContent(readResult.content, targetList)
        }
    }

    private suspend fun processImportedContent(
        content: String,
        targetList: SenderListType,
    ): SenderListsEvent {
        if (content.isBlank()) {
            return SenderListsEvent.ImportCompleted(
                result = SenderImportResult(added = 0, duplicates = 0, invalid = 0),
                wasEmptyFile = true,
            )
        }
        val result = repository.importSenders(content, targetList)
        return when {
            result.formatError -> SenderListsEvent.ImportFailed(ImportFailureReason.FORMAT_ERROR)
            result.added == 0 && result.duplicates == 0 && result.invalid == 0 -> {
                SenderListsEvent.ImportCompleted(result = result, wasEmptyFile = true)
            }
            else -> SenderListsEvent.ImportCompleted(result = result, wasEmptyFile = false)
        }
    }

    companion object {
        const val DEFAULT_SEARCH_DEBOUNCE_MS: Long = 250L
        private const val EVENTS_BUFFER_CAPACITY: Int = 16
    }
}

class SenderListsViewModelFactory(
    private val repository: AntiBomberRepository,
    private val backupIo: SenderBackupIo,
) : ViewModelProvider.Factory {
    constructor(context: Context) : this(
        repository = AntiBomberRepository.getInstance(context.applicationContext ?: context),
        backupIo = AndroidSenderBackupIo(context.applicationContext ?: context),
    )

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(SenderListsViewModel::class.java)) {
            "Unknown ViewModel class: ${modelClass.name}"
        }
        return SenderListsViewModel(
            repository = repository,
            backupIo = backupIo,
        ) as T
    }
}
