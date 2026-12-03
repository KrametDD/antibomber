package com.defense.antibomber.ui.lists

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.SmsDeliveryPolicy.ContactStatus
import com.defense.antibomber.data.AntiBomberDatabase
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.data.SenderImportResult
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SmsInboxRestorer
import com.defense.antibomber.data.UpdateSenderResult
import com.defense.antibomber.diagnostics.DiagnosticsErrorLog
import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.domain.SenderKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SenderListsViewModelTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var testDispatcher: TestDispatcher
    private lateinit var context: Context
    private lateinit var database: AntiBomberDatabase
    private lateinit var rawPrefs: SharedPreferences
    private lateinit var prefs: NoAllSharedPreferences
    private lateinit var viewModelStore: ViewModelStore

    private val fixedClock: Clock = Clock.fixed(Instant.parse("2026-12-02T19:46:44Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        DiagnosticsErrorLog.clear()
        database = Room.inMemoryDatabaseBuilder(context, AntiBomberDatabase::class.java)
            .setQueryCoroutineContext(testDispatcher)
            .allowMainThreadQueries()
            .build()
        rawPrefs = context.getSharedPreferences(TEST_PREFS_NAME, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        prefs = NoAllSharedPreferences(rawPrefs)
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        testDispatcher.scheduler.advanceUntilIdle()
        database.close()
        rawPrefs.edit().clear().commit()
        DiagnosticsErrorLog.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun switchingTabsUpdatesCountsEntriesAndHasAnyFlagReactively() = runTest(testDispatcher) {
        val repository = createRepository()
        val viewModel = createViewModel(repository)
        advanceUntilIdle()

        assertEquals(SenderListType.ALLOW, viewModel.uiState.value.selectedTab)
        assertEquals(0, viewModel.uiState.value.allowCount)
        assertEquals(0, viewModel.uiState.value.blockCount)
        assertFalse(viewModel.uiState.value.hasAnyEntriesInActiveTab)
        assertTrue(viewModel.uiState.value.entries.isEmpty())

        repository.addSenders(SenderListType.ALLOW, "+79991112233\nSber")
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.allowCount)
        assertEquals(0, viewModel.uiState.value.blockCount)
        assertTrue(viewModel.uiState.value.hasAnyEntriesInActiveTab)
        assertEquals(setOf("+79991112233", "sber"), viewModel.uiState.value.entries.map { it.normalizedKey }.toSet())

        viewModel.selectTab(SenderListType.BLOCK)
        advanceUntilIdle()

        assertEquals(SenderListType.BLOCK, viewModel.uiState.value.selectedTab)
        assertEquals(2, viewModel.uiState.value.allowCount)
        assertEquals(0, viewModel.uiState.value.blockCount)
        assertFalse(viewModel.uiState.value.hasAnyEntriesInActiveTab)
        assertTrue(viewModel.uiState.value.entries.isEmpty())

        repository.addSenders(SenderListType.BLOCK, "SpamCorp")
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.allowCount)
        assertEquals(1, viewModel.uiState.value.blockCount)
        assertTrue(viewModel.uiState.value.hasAnyEntriesInActiveTab)
        assertEquals(listOf("spamcorp"), viewModel.uiState.value.entries.map { it.normalizedKey })

        viewModel.selectTab(SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.entries.size)
        assertTrue(viewModel.uiState.value.hasAnyEntriesInActiveTab)
    }

    @Test
    fun searchDebouncesCrossFormatPhoneAndAlphaQueriesAndPersistsAcrossTabSwitch() = runTest(testDispatcher) {
        val repository = createRepository()
        repository.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67\nSber")
        repository.addSenders(SenderListType.BLOCK, "+79991234567\nOzon")
        val viewModel = createViewModel(
            repository = repository,
            searchDebounceMs = SenderListsViewModel.DEFAULT_SEARCH_DEBOUNCE_MS,
        )
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.entries.size)

        // Search by +7... matches entry stored from 8 (...)
        viewModel.onSearchQueryChanged("+7999123")
        advanceTimeBy(BEFORE_DEBOUNCE_MS)
        runCurrent()
        assertEquals("+7999123", viewModel.uiState.value.searchQuery)
        assertEquals(2, viewModel.uiState.value.entries.size)

        advanceTimeBy(AFTER_DEBOUNCE_DELTA_MS)
        advanceUntilIdle()
        assertEquals(listOf("+79991234567"), viewModel.uiState.value.entries.map { it.normalizedKey })
        assertTrue(viewModel.uiState.value.hasAnyEntriesInActiveTab)

        // Switching tab preserves query and filters BLOCK tab
        viewModel.selectTab(SenderListType.BLOCK)
        advanceUntilIdle()
        assertEquals("+7999123", viewModel.uiState.value.searchQuery)
        assertEquals(listOf("+79991234567"), viewModel.uiState.value.entries.map { it.normalizedKey })

        // Search by 8... matches +7... entry
        viewModel.onSearchQueryChanged("8999123")
        advanceTimeBy(SenderListsViewModel.DEFAULT_SEARCH_DEBOUNCE_MS + 1L)
        advanceUntilIdle()
        assertEquals(listOf("+79991234567"), viewModel.uiState.value.entries.map { it.normalizedKey })

        // Search by alphanumeric name
        viewModel.onSearchQueryChanged("ozon")
        advanceTimeBy(SenderListsViewModel.DEFAULT_SEARCH_DEBOUNCE_MS + 1L)
        advanceUntilIdle()
        assertEquals(listOf("ozon"), viewModel.uiState.value.entries.map { it.normalizedKey })

        // Non-matching search keeps hasAnyEntriesInActiveTab true
        viewModel.onSearchQueryChanged("nonexistent")
        advanceTimeBy(SenderListsViewModel.DEFAULT_SEARCH_DEBOUNCE_MS + 1L)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.entries.isEmpty())
        assertTrue(viewModel.uiState.value.hasAnyEntriesInActiveTab)

        // Clearing search applies immediately (0ms debounce)
        viewModel.onSearchQueryChanged("")
        runCurrent()
        assertEquals(2, viewModel.uiState.value.entries.size)
    }

    @Test
    fun batchAddNormalizesDeduplicatesCountsInvalidAndClearsActiveSearch() = runTest(testDispatcher) {
        val repository = createRepository()
        val viewModel = createViewModel(repository)
        val events = mutableListOf<SenderListsEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }
        advanceUntilIdle()

        viewModel.onSearchQueryChanged("filter-me")
        advanceTimeBy(SenderListsViewModel.DEFAULT_SEARCH_DEBOUNCE_MS + 1L)
        advanceUntilIdle()
        assertEquals("filter-me", viewModel.uiState.value.searchQuery)

        val batchInput = listOf(
            "8 (999) 123-45-67",
            "+79991234567",
            "Sber",
            "+",
            "   ",
            "---",
        ).joinToString("\n")
        viewModel.addSenders(SenderListType.ALLOW, batchInput)
        advanceUntilIdle()

        assertEquals("", viewModel.uiState.value.searchQuery)
        assertEquals(2, viewModel.uiState.value.allowCount)
        assertEquals(setOf("+79991234567", "sber"), viewModel.uiState.value.entries.map { it.normalizedKey }.toSet())
        assertEquals(
            SenderListsEvent.AddCompleted(
                result = SenderImportResult(added = 2, duplicates = 1, invalid = 2),
                isFromContact = false,
            ),
            events.last(),
        )

        // Adding duplicate does not clear search query
        viewModel.onSearchQueryChanged("Sber")
        advanceTimeBy(SenderListsViewModel.DEFAULT_SEARCH_DEBOUNCE_MS + 1L)
        advanceUntilIdle()
        viewModel.addContactNumber(SenderListType.ALLOW, "+79991234567")
        advanceUntilIdle()
        assertEquals("Sber", viewModel.uiState.value.searchQuery)
        assertEquals(
            SenderListsEvent.AddCompleted(
                result = SenderImportResult(added = 0, duplicates = 1, invalid = 0),
                isFromContact = true,
            ),
            events.last(),
        )

        // Adding new entry to non-selected tab does not clear search query
        viewModel.addContactNumber(SenderListType.BLOCK, "8 (911) 222-33-44")
        advanceUntilIdle()
        assertEquals("Sber", viewModel.uiState.value.searchQuery)
        assertEquals(1, viewModel.uiState.value.blockCount)
        assertEquals(
            SenderListsEvent.AddCompleted(
                result = SenderImportResult(added = 1, duplicates = 0, invalid = 0),
                isFromContact = true,
            ),
            events.last(),
        )

        // Adding new contact to selected tab clears search query
        viewModel.addContactNumber(SenderListType.ALLOW, "8 (900) 555-66-77")
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.searchQuery)
        assertEquals(EXPECTED_THREE_ENTRIES, viewModel.uiState.value.allowCount)
        collector.cancel()
    }

    @Test
    fun updateSenderHandlesSuccessDuplicateInvalidAndNotFound() = runTest(testDispatcher) {
        val repository = createRepository()
        repository.addSenders(SenderListType.ALLOW, "+79991112233\nSber")
        val viewModel = createViewModel(repository)
        val events = mutableListOf<SenderListsEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }
        advanceUntilIdle()

        val sberRule = viewModel.uiState.value.entries.first { it.normalizedKey == "sber" }

        viewModel.updateSender(sberRule.id, "TBank")
        advanceUntilIdle()
        assertEquals(SenderListsEvent.EditSucceeded, events.last())
        assertTrue(viewModel.uiState.value.entries.any { it.id == sberRule.id && it.normalizedKey == "tbank" })

        viewModel.updateSender(sberRule.id, "8 (999) 111-22-33")
        advanceUntilIdle()
        assertEquals(SenderListsEvent.EditFailed(UpdateSenderResult.DUPLICATE), events.last())

        viewModel.updateSender(sberRule.id, "   ")
        advanceUntilIdle()
        assertEquals(SenderListsEvent.EditFailed(UpdateSenderResult.INVALID), events.last())

        viewModel.updateSender(MISSING_RULE_ID, "NewSender")
        advanceUntilIdle()
        assertEquals(SenderListsEvent.EditFailed(UpdateSenderResult.NOT_FOUND), events.last())

        collector.cancel()
    }

    @Test
    fun deleteSenderEmitsUndoEventAndUndoRestoresEntityAndCount() = runTest(testDispatcher) {
        val repository = createRepository()
        repository.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67\nSber")
        val viewModel = createViewModel(repository)
        val events = mutableListOf<SenderListsEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }
        advanceUntilIdle()

        val target = viewModel.uiState.value.entries.first { it.normalizedKey == "+79991234567" }
        viewModel.deleteSender(target.id)
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.allowCount)
        assertFalse(viewModel.uiState.value.entries.any { it.id == target.id })
        val undoEvent = events.filterIsInstance<SenderListsEvent.ShowUndoDelete>().single()
        assertEquals(target, undoEvent.deleted)

        // Deleting non-existent ID emits no event
        val eventsBeforeMissingDelete = events.size
        viewModel.deleteSender(MISSING_RULE_ID)
        advanceUntilIdle()
        assertEquals(eventsBeforeMissingDelete, events.size)

        viewModel.undoDelete(undoEvent.deleted)
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.allowCount)
        assertTrue(viewModel.uiState.value.entries.any { it == target })
        collector.cancel()
    }

    @Test
    fun phonebookSettingRefreshAndContactsPermissionUpdateState() = runTest(testDispatcher) {
        val repository = createRepository()
        val viewModel = createViewModel(repository)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.allowPhonebook)
        assertTrue(viewModel.uiState.value.hasContactsPermission)

        viewModel.setAllowPhonebook(false)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.allowPhonebook)
        assertFalse(repository.isAllowPhonebook())

        repository.setAllowPhonebook(true)
        viewModel.refreshSettings()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.allowPhonebook)

        viewModel.setHasContactsPermission(false)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.hasContactsPermission)
    }

    @Test
    fun previewParserNormalizesPhonesDeduplicatesCountsInvalidAndCapsPreview() {
        val emptyPreview = SenderInputPreviewParser.parse("   \n\t\r\n ")
        assertEquals(SenderInputPreview(), emptyPreview)

        val raw = listOf(
            "8 (999) 123-45-67",
            "+79991234567",
            "Sber",
            "sber",
            "+79990000001",
            "8 (999) 000-00-02",
            "Ozon",
            "Wildberries",
            "AlfaBank",
            "+",
            "---",
        ).joinToString("\r\n")

        val preview = SenderInputPreviewParser.parse(rawInput = raw, defaultRegion = PhoneNormalizer.DEFAULT_REGION)

        assertEquals(EXPECTED_TOTAL_VALID_PREVIEW, preview.totalValidCount)
        assertEquals(2, preview.duplicateInInputCount)
        assertEquals(2, preview.invalidCount)
        assertEquals(SenderInputPreviewParser.DEFAULT_MAX_PREVIEW_ITEMS, preview.items.size)
        assertEquals(EXPECTED_OVERFLOW_COUNT, preview.overflowCount)

        val firstPhone = preview.items[0]
        assertEquals("8 (999) 123-45-67", firstPhone.rawDisplay)
        assertEquals("+79991234567", firstPhone.normalizedKey)
        assertEquals(SenderKind.PHONE, firstPhone.kind)
        assertTrue(firstPhone.isTransformed)

        val alpha = preview.items[1]
        assertEquals("Sber", alpha.rawDisplay)
        assertEquals("sber", alpha.normalizedKey)
        assertEquals(SenderKind.ALPHANUMERIC, alpha.kind)
        assertFalse(alpha.isTransformed)

        val alreadyE164 = preview.items[2]
        assertEquals("+79990000001", alreadyE164.rawDisplay)
        assertEquals("+79990000001", alreadyE164.normalizedKey)
        assertEquals(SenderKind.PHONE, alreadyE164.kind)
        assertFalse(alreadyE164.isTransformed)
    }

    @Test
    fun exportAndImportJsonAndTxtRoundTripAndDeduplicate() = runTest(testDispatcher) {
        val repository = createRepository()
        val fakeIo = FakeSenderBackupIo()
        val viewModel = createViewModel(repository, backupIo = fakeIo)
        val events = mutableListOf<SenderListsEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }

        repository.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67\nSber")
        repository.addSenders(SenderListType.BLOCK, "SpamCorp")
        advanceUntilIdle()

        val jsonUri = Uri.parse("content://backup/all.json")
        viewModel.exportToUri(jsonUri, SenderBackupFormat.JSON_ALL, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(
            SenderListsEvent.ExportCompleted(SenderBackupFormat.JSON_ALL, SenderListType.ALLOW),
            events.last(),
        )
        assertFalse(viewModel.uiState.value.isBusy)

        val txtUri = Uri.parse("content://backup/block.txt")
        viewModel.exportToUri(txtUri, SenderBackupFormat.TXT_ACTIVE, SenderListType.BLOCK)
        advanceUntilIdle()
        assertEquals(
            SenderListsEvent.ExportCompleted(SenderBackupFormat.TXT_ACTIVE, SenderListType.BLOCK),
            events.last(),
        )
        assertEquals("SpamCorp", fakeIo.files[txtUri])

        // Re-import JSON when entries already exist -> all duplicates
        viewModel.importFromUri(jsonUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(
            SenderListsEvent.ImportCompleted(
                result = SenderImportResult(added = 0, duplicates = EXPECTED_THREE_ENTRIES, invalid = 0),
                wasEmptyFile = false,
            ),
            events.last(),
        )

        // Delete everything and restore from JSON backup
        viewModel.uiState.value.entries.forEach { repository.deleteSender(it.id) }
        viewModel.selectTab(SenderListType.BLOCK)
        advanceUntilIdle()
        viewModel.uiState.value.entries.forEach { repository.deleteSender(it.id) }
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.allowCount)
        assertEquals(0, viewModel.uiState.value.blockCount)

        viewModel.importFromUri(jsonUri, SenderListType.BLOCK)
        advanceUntilIdle()
        assertEquals(
            SenderListsEvent.ImportCompleted(
                result = SenderImportResult(added = EXPECTED_THREE_ENTRIES, duplicates = 0, invalid = 0),
                wasEmptyFile = false,
            ),
            events.last(),
        )
        assertEquals(2, viewModel.uiState.value.allowCount)
        assertEquals(1, viewModel.uiState.value.blockCount)

        // Import TXT into ALLOW adds SpamCorp into ALLOW
        viewModel.importFromUri(txtUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(
            SenderListsEvent.ImportCompleted(
                result = SenderImportResult(added = 1, duplicates = 0, invalid = 0),
                wasEmptyFile = false,
            ),
            events.last(),
        )
        assertEquals(EXPECTED_THREE_ENTRIES, viewModel.uiState.value.allowCount)
        collector.cancel()
    }

    @Test
    fun importAndExportErrorCasesPreserveExistingDataAndEmitTypedEvents() = runTest(testDispatcher) {
        val repository = createRepository()
        repository.addSenders(SenderListType.ALLOW, "Sber")
        val fakeIo = FakeSenderBackupIo()
        val viewModel = createViewModel(repository, backupIo = fakeIo)
        val events = mutableListOf<SenderListsEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }
        advanceUntilIdle()

        val corruptJsonUri = Uri.parse("content://backup/corrupt.json")
        fakeIo.readOverrides[corruptJsonUri] = BackupReadResult.Success("{invalid json")
        viewModel.importFromUri(corruptJsonUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(SenderListsEvent.ImportFailed(ImportFailureReason.FORMAT_ERROR), events.last())
        assertEquals(1, viewModel.uiState.value.allowCount)

        val emptyFileUri = Uri.parse("content://backup/empty.txt")
        fakeIo.readOverrides[emptyFileUri] = BackupReadResult.Success("   \n\t ")
        viewModel.importFromUri(emptyFileUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(
            SenderListsEvent.ImportCompleted(
                result = SenderImportResult(added = 0, duplicates = 0, invalid = 0),
                wasEmptyFile = true,
            ),
            events.last(),
        )

        val emptyJsonUri = Uri.parse("content://backup/empty.json")
        fakeIo.readOverrides[emptyJsonUri] = BackupReadResult.Success("""{"version":1,"allow":[],"block":[]}""")
        viewModel.importFromUri(emptyJsonUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(
            SenderListsEvent.ImportCompleted(
                result = SenderImportResult(added = 0, duplicates = 0, invalid = 0),
                wasEmptyFile = true,
            ),
            events.last(),
        )

        val tooLargeUri = Uri.parse("content://backup/large.json")
        fakeIo.readOverrides[tooLargeUri] = BackupReadResult.TooLarge
        viewModel.importFromUri(tooLargeUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(SenderListsEvent.ImportFailed(ImportFailureReason.FILE_TOO_LARGE), events.last())

        val binaryUri = Uri.parse("content://backup/binary.bin")
        fakeIo.readOverrides[binaryUri] = BackupReadResult.BinaryOrUnsupported
        viewModel.importFromUri(binaryUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(SenderListsEvent.ImportFailed(ImportFailureReason.FORMAT_ERROR), events.last())

        val readErrUri = Uri.parse("content://backup/unreadable.json")
        fakeIo.readOverrides[readErrUri] = BackupReadResult.ReadError
        viewModel.importFromUri(readErrUri, SenderListType.ALLOW)
        advanceUntilIdle()
        assertEquals(SenderListsEvent.ImportFailed(ImportFailureReason.READ_ERROR), events.last())

        fakeIo.failWrites = true
        viewModel.exportToUri(Uri.parse("content://backup/fail.json"), SenderBackupFormat.JSON_ALL)
        advanceUntilIdle()
        assertEquals(SenderListsEvent.ExportFailed, events.last())

        // Existing rule was never lost
        assertEquals(1, viewModel.uiState.value.allowCount)
        assertFalse(viewModel.uiState.value.isBusy)
        collector.cancel()
    }

    @Test
    fun backupBusyFlagBlocksParallelExportOrImportLaunch() = runTest(testDispatcher) {
        val pendingIoDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        val repository = createRepository(ioDispatcher = pendingIoDispatcher)
        val fakeIo = FakeSenderBackupIo()
        val viewModel = createViewModel(
            repository = repository,
            backupIo = fakeIo,
            ioDispatcher = pendingIoDispatcher,
        )
        pendingIoDispatcher.scheduler.advanceUntilIdle()
        advanceUntilIdle()

        val firstUri = Uri.parse("content://backup/first.json")
        val secondUri = Uri.parse("content://backup/second.json")
        viewModel.exportToUri(firstUri, SenderBackupFormat.JSON_ALL)
        runCurrent()
        assertTrue(viewModel.uiState.value.isBusy)

        // Second call while busy must be ignored
        viewModel.exportToUri(secondUri, SenderBackupFormat.JSON_ALL)
        viewModel.importFromUri(secondUri, SenderListType.ALLOW)

        pendingIoDispatcher.scheduler.advanceUntilIdle()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isBusy)
        assertTrue(fakeIo.files.containsKey(firstUri))
        assertFalse(fakeIo.files.containsKey(secondUri))
    }

    @Test
    fun backupStorageFormatsNamesReadsWritesEnforcesLimitAndRejectsBinary() {
        val epochMs = fixedClock.millis()
        assertEquals(
            "antibomber-senders-20261202-194644.json",
            SenderBackupStorage.suggestedFileName(SenderBackupFormat.JSON_ALL, SenderListType.ALLOW, epochMs),
        )
        assertEquals(
            "antibomber-allow-20261202-194644.txt",
            SenderBackupStorage.suggestedFileName(SenderBackupFormat.TXT_ACTIVE, SenderListType.ALLOW, epochMs),
        )
        assertEquals(
            "antibomber-block-20261202-194644.txt",
            SenderBackupStorage.suggestedFileName(SenderBackupFormat.TXT_ACTIVE, SenderListType.BLOCK, epochMs),
        )
        assertEquals("application/json", SenderBackupStorage.mimeType(SenderBackupFormat.JSON_ALL))
        assertEquals("text/plain", SenderBackupStorage.mimeType(SenderBackupFormat.TXT_ACTIVE))

        val io = AndroidSenderBackupIo(context)
        val validFile = File(tempFolder.root, "backup.txt")
        val validUri = Uri.fromFile(validFile)
        val payload = "+79991234567\nСбер\n"
        assertTrue(io.writeText(validUri, payload).isSuccess)
        assertEquals(BackupReadResult.Success(payload), io.readText(validUri))

        // Exact limit succeeds, limit + 1 returns TooLarge
        val exactLimitFile = File(tempFolder.root, "exact.txt").apply {
            writeBytes("a".repeat(TEST_MAX_BYTES).toByteArray(StandardCharsets.UTF_8))
        }
        assertEquals(
            BackupReadResult.Success("a".repeat(TEST_MAX_BYTES)),
            SenderBackupStorage.readFromUri(context, Uri.fromFile(exactLimitFile), maxBytes = TEST_MAX_BYTES),
        )
        val oversizedFile = File(tempFolder.root, "oversized.txt").apply {
            writeBytes("a".repeat(TEST_MAX_BYTES + 1).toByteArray(StandardCharsets.UTF_8))
        }
        assertEquals(
            BackupReadResult.TooLarge,
            SenderBackupStorage.readFromUri(context, Uri.fromFile(oversizedFile), maxBytes = TEST_MAX_BYTES),
        )

        // Binary file with NUL byte returns BinaryOrUnsupported
        val binaryFile = File(tempFolder.root, "binary.dat").apply {
            writeBytes(byteArrayOf('a'.code.toByte(), 0, 'b'.code.toByte()))
        }
        assertEquals(
            BackupReadResult.BinaryOrUnsupported,
            SenderBackupStorage.readFromUri(context, Uri.fromFile(binaryFile)),
        )

        // Missing file logs to DiagnosticsErrorLog and returns ReadError
        DiagnosticsErrorLog.clear()
        val missingUri = Uri.fromFile(File(tempFolder.root, "does-not-exist.json"))
        assertEquals(BackupReadResult.ReadError, SenderBackupStorage.readFromUri(context, missingUri))
        assertTrue(DiagnosticsErrorLog.snapshot().isNotEmpty())

        // Unwritable URI logs error and returns failure
        DiagnosticsErrorLog.clear()
        val invalidUri = Uri.parse("content://com.defense.antibomber.invalid/unwritable.json")
        assertTrue(SenderBackupStorage.writeToUri(context, invalidUri, "data").isFailure)
        assertTrue(DiagnosticsErrorLog.snapshot().isNotEmpty())
    }

    @Test
    fun factoryCreatesSenderListsViewModelAndRejectsUnknownClass() {
        val repository = createRepository()
        val factory = SenderListsViewModelFactory(repository, FakeSenderBackupIo())
        val created = factory.create(SenderListsViewModel::class.java)
        assertNotNull(created)

        val rejected = runCatching {
            factory.create(DummyViewModel::class.java)
        }.exceptionOrNull()
        assertTrue(rejected is IllegalArgumentException)
    }

    private fun createRepository(
        ioDispatcher: TestDispatcher = testDispatcher,
    ): AntiBomberRepository = AntiBomberRepository(
        context = context,
        database = database,
        prefs = prefs,
        inboxRestorer = NoOpSmsInboxRestorer(),
        defaultRegion = PhoneNormalizer.DEFAULT_REGION,
        clock = fixedClock,
        ioDispatcher = ioDispatcher,
        defaultContactLookup = { ContactStatus.NOT_FOUND },
    )

    private fun createViewModel(
        repository: AntiBomberRepository,
        backupIo: SenderBackupIo = FakeSenderBackupIo(),
        searchDebounceMs: Long = SenderListsViewModel.DEFAULT_SEARCH_DEBOUNCE_MS,
        ioDispatcher: TestDispatcher = testDispatcher,
    ): SenderListsViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SenderListsViewModel(
                repository = repository,
                backupIo = backupIo,
                searchDebounceMs = searchDebounceMs,
                ioDispatcher = ioDispatcher,
            ) as T
        }
        return ViewModelProvider(viewModelStore, factory)[SenderListsViewModel::class.java]
    }
}

private const val TEST_PREFS_NAME = "SenderListsViewModelTestPrefs"
private const val BEFORE_DEBOUNCE_MS = 200L
private const val AFTER_DEBOUNCE_DELTA_MS = 100L
private const val EXPECTED_THREE_ENTRIES = 3
private const val EXPECTED_TOTAL_VALID_PREVIEW = 7
private const val EXPECTED_OVERFLOW_COUNT = 2
private const val MISSING_RULE_ID = 99_999L
private const val TEST_MAX_BYTES = 32

private class DummyViewModel : ViewModel()

private class FakeSenderBackupIo : SenderBackupIo {
    val files: MutableMap<Uri, String> = LinkedHashMap()
    val readOverrides: MutableMap<Uri, BackupReadResult> = LinkedHashMap()
    var failWrites: Boolean = false

    override fun writeText(uri: Uri, content: String): Result<Unit> {
        if (failWrites) {
            return Result.failure(IOException("Simulated write failure"))
        }
        files[uri] = content
        return Result.success(Unit)
    }

    override fun readText(uri: Uri): BackupReadResult {
        readOverrides[uri]?.let { return it }
        val stored = files[uri] ?: return BackupReadResult.ReadError
        return BackupReadResult.Success(stored)
    }
}

private class NoOpSmsInboxRestorer : SmsInboxRestorer {
    override fun findExistingInboxSms(
        address: String,
        body: String,
        receivedAt: Long,
        afterSmsId: Long,
        excludedIds: Set<Long>,
    ): Long? = 0L

    override fun insertUnreadAndSyncInbox(
        address: String,
        body: String,
        subject: String,
        receivedAt: Long,
        subscriptionId: Int,
    ): Long? = null

    override fun syncExistingInboxSms(
        smsId: Long,
        address: String,
        body: String,
        receivedAt: Long,
        subscriptionId: Int,
    ) = Unit
}

private class NoAllSharedPreferences(
    private val delegate: SharedPreferences,
) : SharedPreferences by delegate {
    override fun getAll(): MutableMap<String, *> {
        throw AssertionError("SharedPreferences.all must never be called")
    }
}
