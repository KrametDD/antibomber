package com.defense.antibomber.ui.dashboard

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.SmsDeliveryPolicy.ContactStatus
import com.defense.antibomber.SmsDeliveryPolicy.Delivery
import com.defense.antibomber.SmsDeliveryPolicy.Mode
import com.defense.antibomber.SmsDeliveryPolicy.Reason
import com.defense.antibomber.data.AntiBomberDatabase
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.data.LogFilter
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SmsInboxRestorer
import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.ui.theme.AntiBomberThemeMode
import com.defense.antibomber.updater.GitHubReleaseClient
import com.defense.antibomber.updater.HttpDownloadStream
import com.defense.antibomber.updater.HttpTextResponse
import com.defense.antibomber.updater.UpdateErrorCode
import com.defense.antibomber.updater.UpdateHttpClient
import com.defense.antibomber.updater.UpdateManager
import com.defense.antibomber.updater.UpdateState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DashboardViewModelTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var testDispatcher: TestDispatcher
    private lateinit var context: Context
    private lateinit var database: AntiBomberDatabase
    private lateinit var rawPrefs: SharedPreferences
    private lateinit var prefs: NoAllSharedPreferences
    private lateinit var fakeRestorer: FakeSmsInboxRestorer
    private lateinit var viewModelStore: ViewModelStore

    private val fixedClock: Clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AntiBomberDatabase::class.java)
            .setQueryCoroutineContext(testDispatcher)
            .allowMainThreadQueries()
            .build()
        rawPrefs = context.getSharedPreferences(TEST_PREFS_NAME, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        prefs = NoAllSharedPreferences(rawPrefs)
        fakeRestorer = FakeSmsInboxRestorer()
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        testDispatcher.scheduler.advanceUntilIdle()
        database.close()
        rawPrefs.edit().clear().commit()
        Dispatchers.resetMain()
    }

    @Test
    fun onboardingChecklistTracksProgressAllowPhonebookAndReappearsOnRegression() = runTest(testDispatcher) {
        val repository = createRepository()
        val viewModel = createViewModel(repository)
        advanceUntilIdle()

        val initial = viewModel.uiState.value.checklist
        assertTrue(initial.isVisible)
        assertEquals(0, initial.completedCount)
        assertEquals(CHECKLIST_TOTAL_STEPS, initial.totalCount)
        assertTrue(initial.steps.all { !it.isDone })

        // 1 -> 2 -> 3 (API 33+ requires POST_NOTIFICATIONS) -> 4 (hides checklist)
        viewModel.refreshEnvironment(env(role = true))
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.checklist.completedCount)
        assertTrue(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.DEFAULT_SMS_APP))

        viewModel.refreshEnvironment(env(role = true, contacts = true))
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.checklist.completedCount)
        assertTrue(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.CONTACTS_PERMISSION))

        viewModel.refreshEnvironment(env(role = true, contacts = true, notify = true, postNotify = false))
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.checklist.completedCount)
        assertFalse(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.NOTIFICATIONS))

        viewModel.refreshEnvironment(env(role = true, contacts = true, notify = true, postNotify = true))
        advanceUntilIdle()
        assertEquals(STEP_COUNT_THREE, viewModel.uiState.value.checklist.completedCount)
        assertTrue(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.NOTIFICATIONS))
        assertTrue(viewModel.uiState.value.checklist.isVisible)

        viewModel.setShieldEnabled(true)
        advanceUntilIdle()
        assertEquals(CHECKLIST_TOTAL_STEPS, viewModel.uiState.value.checklist.completedCount)
        assertTrue(viewModel.uiState.value.checklist.steps.all { it.isDone })
        assertFalse(viewModel.uiState.value.checklist.isVisible)

        // Turning shield off or revoking SMS role makes checklist visible again
        viewModel.setShieldEnabled(false)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.checklist.isVisible)
        assertFalse(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.ENABLE_SHIELD))

        viewModel.setShieldEnabled(true)
        viewModel.refreshEnvironment(env(role = false, contacts = true, notify = true, postNotify = true))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.checklist.isVisible)
        assertFalse(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.DEFAULT_SMS_APP))

        // allowPhonebook = false marks contacts done without READ_CONTACTS; API < 33 ignores POST_NOTIFICATIONS
        repository.setAllowPhonebook(false)
        viewModel.refreshEnvironment(
            env(role = true, contacts = false, notify = true, postNotify = false, sdk = Build.VERSION_CODES.S_V2),
        )
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.CONTACTS_PERMISSION))
        assertTrue(viewModel.uiState.value.checklist.stepDone(OnboardingStepId.NOTIFICATIONS))
        assertEquals(CHECKLIST_TOTAL_STEPS, viewModel.uiState.value.checklist.completedCount)
        assertFalse(viewModel.uiState.value.checklist.isVisible)
    }

    @Test
    fun permissionPromptPolicyHandlesContactsAndNotificationsWithoutSticking() {
        val policy = PermissionPromptPolicy(prefs)

        assertEquals(
            PermissionPromptAction.REQUEST_RUNTIME,
            policy.decideContactsAction(isGranted = false, shouldShowRationale = false),
        )
        policy.onPermissionResult(ManagedPermission.READ_CONTACTS, granted = false, shouldShowRationale = true)
        assertEquals(
            PermissionPromptAction.REQUEST_RUNTIME,
            policy.decideContactsAction(isGranted = false, shouldShowRationale = false),
        )
        policy.onPermissionResult(ManagedPermission.READ_CONTACTS, granted = false, shouldShowRationale = false)
        assertEquals(
            PermissionPromptAction.OPEN_APP_SETTINGS,
            policy.decideContactsAction(isGranted = false, shouldShowRationale = false),
        )

        val reloaded = PermissionPromptPolicy(prefs)
        assertEquals(
            PermissionPromptAction.OPEN_APP_SETTINGS,
            reloaded.decideContactsAction(isGranted = false, shouldShowRationale = false),
        )
        reloaded.syncGranted(ManagedPermission.READ_CONTACTS, isGranted = true)
        assertEquals(
            PermissionPromptAction.REQUEST_RUNTIME,
            reloaded.decideContactsAction(isGranted = false, shouldShowRationale = false),
        )

        // POST_NOTIFICATIONS on API 33+
        assertEquals(
            PermissionPromptAction.REQUEST_RUNTIME,
            reloaded.decideNotificationsAction(Build.VERSION_CODES.TIRAMISU, false, false, false),
        )
        reloaded.onPermissionResult(ManagedPermission.POST_NOTIFICATIONS, granted = false, shouldShowRationale = false)
        assertEquals(
            PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS,
            reloaded.decideNotificationsAction(Build.VERSION_CODES.TIRAMISU, false, false, false),
        )
        reloaded.syncEnvironment(env(contacts = true, postNotify = true, sdk = Build.VERSION_CODES.TIRAMISU))
        assertEquals(
            PermissionPromptAction.REQUEST_RUNTIME,
            reloaded.decideNotificationsAction(Build.VERSION_CODES.TIRAMISU, false, false, false),
        )
        assertEquals(
            PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS,
            reloaded.decideNotificationsAction(Build.VERSION_CODES.TIRAMISU, false, true, false),
        )
        assertEquals(
            PermissionPromptAction.ALREADY_GRANTED,
            reloaded.decideNotificationsAction(Build.VERSION_CODES.TIRAMISU, true, true, false),
        )

        // API < 33 uses notification settings directly
        val inMemory = PermissionPromptPolicy(InMemoryPermissionDenialStore())
        assertEquals(
            PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS,
            inMemory.decideNotificationsAction(Build.VERSION_CODES.S_V2, false, false, false),
        )
        assertEquals(
            PermissionPromptAction.ALREADY_GRANTED,
            inMemory.decideNotificationsAction(Build.VERSION_CODES.S_V2, true, false, false),
        )
    }

    @Test
    fun heroShieldStateCoversAllDescriptionBranchesAndEmitsTileSync() = runTest(testDispatcher) {
        val repository = createRepository()
        val viewModel = createViewModel(repository)
        val events = mutableListOf<DashboardEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }
        advanceUntilIdle()

        assertEquals(HeroStatusTone.ATTENTION, viewModel.uiState.value.hero.statusTone)
        assertEquals(HeroDescriptionKind.ROLE_REQUIRED, viewModel.uiState.value.hero.descriptionKind)
        assertFalse(viewModel.uiState.value.hero.showChangeDefaultSmsAction)

        viewModel.refreshEnvironment(env(role = true))
        advanceUntilIdle()
        assertEquals(HeroStatusTone.INACTIVE, viewModel.uiState.value.hero.statusTone)
        assertEquals(HeroDescriptionKind.SHIELD_INACTIVE, viewModel.uiState.value.hero.descriptionKind)
        assertTrue(viewModel.uiState.value.hero.showChangeDefaultSmsAction)

        viewModel.setShieldEnabled(true)
        advanceUntilIdle()
        assertEquals(HeroStatusTone.ACTIVE, viewModel.uiState.value.hero.statusTone)
        assertEquals(HeroDescriptionKind.CONTACTS_UNAVAILABLE, viewModel.uiState.value.hero.descriptionKind)
        assertEquals(listOf(DashboardEvent.RequestTileSync), events)

        viewModel.selectDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        viewModel.setKeepIntercepted(true)
        advanceUntilIdle()
        assertEquals(HeroDescriptionKind.CONTACTS_UNAVAILABLE_HISTORY, viewModel.uiState.value.hero.descriptionKind)

        viewModel.refreshEnvironment(env(role = true, contacts = true, notify = false, postNotify = false))
        advanceUntilIdle()
        assertEquals(HeroDescriptionKind.NOTIFICATIONS_DISABLED, viewModel.uiState.value.hero.descriptionKind)

        viewModel.refreshEnvironment(env(role = true, contacts = true, notify = true, postNotify = true))
        advanceUntilIdle()
        assertEquals(HeroDescriptionKind.ACTIVE_WITH_CONTACTS, viewModel.uiState.value.hero.descriptionKind)

        repository.setAllowPhonebook(false)
        viewModel.refreshSettings()
        advanceUntilIdle()
        assertEquals(HeroDescriptionKind.EMPTY_ALLOW_LIST, viewModel.uiState.value.hero.descriptionKind)

        repository.addSenders(SenderListType.ALLOW, "+79991234567")
        advanceUntilIdle()
        assertEquals(HeroDescriptionKind.ACTIVE_ALLOW_LIST_ONLY, viewModel.uiState.value.hero.descriptionKind)

        viewModel.setShieldEnabled(false)
        advanceUntilIdle()
        assertEquals(listOf(DashboardEvent.RequestTileSync, DashboardEvent.RequestTileSync), events)
        collector.cancel()
    }

    @Test
    fun deliveryModeOptionsMapExplicitlyWithoutOrdinalAndControlKeepIntercepted() = runTest(testDispatcher) {
        assertEquals(
            listOf(Mode.SILENT, Mode.DISCARD_BLOCKED, Mode.DISCARD_OUTSIDE_ALLOWLIST),
            DeliveryModeOption.ALL.map { it.mode },
        )
        assertEquals(DeliveryModeOption.SILENT, DeliveryModeOption.forMode(Mode.SILENT))
        assertEquals(DeliveryModeOption.DISCARD_BLOCKED, DeliveryModeOption.forMode(Mode.DISCARD_BLOCKED))
        assertEquals(
            DeliveryModeOption.DISCARD_OUTSIDE_ALLOWLIST,
            DeliveryModeOption.forMode(Mode.DISCARD_OUTSIDE_ALLOWLIST),
        )
        assertEquals(DeliveryModeOption.SILENT, DeliveryModeOption.fromModeName(Mode.SILENT.name))
        assertEquals(DeliveryModeOption.DISCARD_BLOCKED, DeliveryModeOption.fromModeName(Mode.DISCARD_BLOCKED.name))
        assertEquals(
            DeliveryModeOption.DISCARD_OUTSIDE_ALLOWLIST,
            DeliveryModeOption.fromModeName(Mode.DISCARD_OUTSIDE_ALLOWLIST.name),
        )
        assertEquals(DeliveryModeOption.DISCARD_OUTSIDE_ALLOWLIST, DeliveryModeOption.fromModeName("KEEP_IN_HISTORY"))
        assertEquals(DeliveryModeOption.SILENT, DeliveryModeOption.fromModeName(null))
        assertNotEquals(DeliveryModeOption.SILENT.titleRes, DeliveryModeOption.DISCARD_BLOCKED.titleRes)
        assertNotEquals(
            DeliveryModeOption.DISCARD_BLOCKED.titleRes,
            DeliveryModeOption.DISCARD_OUTSIDE_ALLOWLIST.titleRes,
        )

        val repository = createRepository()
        val viewModel = createViewModel(repository)
        advanceUntilIdle()

        assertEquals(DeliveryModeOption.SILENT, viewModel.uiState.value.deliveryMode)
        assertFalse(viewModel.uiState.value.showKeepIntercepted)

        viewModel.selectDeliveryMode(Mode.DISCARD_BLOCKED)
        advanceUntilIdle()
        assertEquals(DeliveryModeOption.DISCARD_BLOCKED, viewModel.uiState.value.deliveryMode)
        assertFalse(viewModel.uiState.value.showKeepIntercepted)
        assertEquals(Mode.DISCARD_BLOCKED, repository.getDeliveryMode())

        viewModel.selectDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        advanceUntilIdle()
        assertEquals(DeliveryModeOption.DISCARD_OUTSIDE_ALLOWLIST, viewModel.uiState.value.deliveryMode)
        assertTrue(viewModel.uiState.value.showKeepIntercepted)
        assertFalse(viewModel.uiState.value.keepIntercepted)

        viewModel.setKeepIntercepted(true)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.keepIntercepted)
        assertTrue(repository.isKeepIntercepted())

        viewModel.selectDeliveryMode(Mode.SILENT)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showKeepIntercepted)
        assertTrue(viewModel.uiState.value.keepIntercepted)
        assertTrue(repository.isKeepIntercepted())

        viewModel.selectDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        viewModel.setKeepIntercepted(false)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.keepIntercepted)
        assertFalse(repository.isKeepIntercepted())
    }

    @Test
    fun logFilterChipsReturnMatchingEntriesWithExpectedStatusesAndStats() = runTest(testDispatcher) {
        val repository = createRepository()
        seedFourLogTypes(repository)
        val viewModel = createViewModel(repository)
        advanceUntilIdle()

        val allState = viewModel.uiState.value
        assertEquals(LogFilter.ALL, allState.selectedFilter)
        assertTrue(allState.hasAnyLogEntries)
        assertTrue(allState.canClearLog)
        assertEquals(
            listOf(
                LogEntryStatus.INTERCEPTED,
                LogEntryStatus.RESTORED,
                LogEntryStatus.SILENCED,
                LogEntryStatus.DISCARDED,
            ),
            allState.logItems.map { it.status },
        )
        assertEquals(EXPECTED_TODAY_COUNT, allState.stats.todayCount)
        assertEquals(EXPECTED_ALL_LOG_COUNT, allState.stats.totalCount)
        assertEquals(1, allState.stats.interceptedCount)

        viewModel.selectFilter(LogFilter.INTERCEPTED)
        advanceUntilIdle()
        val intercepted = viewModel.uiState.value.logItems.single()
        assertEquals(LogEntryStatus.INTERCEPTED, intercepted.status)
        assertEquals("Bank code 9090", intercepted.previewText)
        assertTrue(intercepted.hasBody && intercepted.canRestore)

        viewModel.selectFilter(LogFilter.SILENCED)
        advanceUntilIdle()
        val silenced = viewModel.uiState.value.logItems.single()
        assertEquals(LogEntryStatus.SILENCED, silenced.status)
        assertEquals("Ozon", silenced.displaySender)
        assertNull(silenced.previewText)
        assertFalse(silenced.hasBody || silenced.canRestore)

        viewModel.selectFilter(LogFilter.DISCARDED)
        advanceUntilIdle()
        val discarded = viewModel.uiState.value.logItems.single()
        assertEquals(LogEntryStatus.DISCARDED, discarded.status)
        assertEquals("OldSpam", discarded.displaySender)

        viewModel.selectFilter(LogFilter.RESTORED)
        advanceUntilIdle()
        val restored = viewModel.uiState.value.logItems.single()
        assertEquals(LogEntryStatus.RESTORED, restored.status)
        assertTrue(restored.hasBody)
        assertFalse(restored.canRestore)
    }

    @Test
    fun searchDebouncesCrossFormatQueriesAndKeepsHasAnyLogEntries() = runTest(testDispatcher) {
        val repository = createRepository()
        seedTwoLogEntries(repository)
        val viewModel = createViewModel(repository, searchDebounceMs = DashboardViewModel.DEFAULT_SEARCH_DEBOUNCE_MS)
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.logItems.size)

        viewModel.onSearchQueryChanged("8 (999) 123-45-67")
        advanceTimeBy(BEFORE_DEBOUNCE_MS)
        runCurrent()
        assertEquals("8 (999) 123-45-67", viewModel.uiState.value.searchQuery)
        assertEquals(2, viewModel.uiState.value.logItems.size)

        advanceTimeBy(AFTER_DEBOUNCE_DELTA_MS)
        advanceUntilIdle()
        assertEquals("+79991234567", viewModel.uiState.value.logItems.single().entity.senderRaw)
        assertTrue(viewModel.uiState.value.hasAnyLogEntries)

        viewModel.onSearchQueryChanged("no-such-sender")
        advanceTimeBy(DashboardViewModel.DEFAULT_SEARCH_DEBOUNCE_MS + 1L)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.logItems.isEmpty())
        assertTrue(viewModel.uiState.value.hasAnyLogEntries)
        assertTrue(viewModel.uiState.value.canClearLog)

        viewModel.onSearchQueryChanged("")
        runCurrent()
        assertEquals(2, viewModel.uiState.value.logItems.size)
    }

    @Test
    fun senderMaskingUndoDeleteAndClearLogUpdateStateAndRepository() = runTest(testDispatcher) {
        val repository = createRepository()
        seedTwoLogEntries(repository)
        val viewModel = createViewModel(repository)
        val events = mutableListOf<DashboardEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.maskSendersInLog)
        assertEquals("+7 ••• •• 67", viewModel.uiState.value.logItems.first().displaySender)

        viewModel.toggleMaskSenders()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.maskSendersInLog)
        assertFalse(repository.isMaskSendersInLog())
        assertEquals("+79991234567", viewModel.uiState.value.logItems.first().displaySender)

        viewModel.toggleMaskSenders()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.maskSendersInLog)
        assertTrue(repository.isMaskSendersInLog())
        assertEquals("+7 ••• •• 67", viewModel.uiState.value.logItems.first().displaySender)

        val target = viewModel.uiState.value.logItems.first { it.entity.senderRaw == "Ozon" }.entity
        viewModel.deleteLogItem(target.id)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.logItems.size)
        val undoEvent = events.filterIsInstance<DashboardEvent.ShowUndoDelete>().single()
        assertEquals(target.id, undoEvent.deleted.id)

        viewModel.undoDelete(undoEvent.deleted)
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.logItems.size)
        assertTrue(viewModel.uiState.value.logItems.any { it.entity.id == target.id })

        viewModel.clearLog()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.logItems.isEmpty())
        assertFalse(viewModel.uiState.value.hasAnyLogEntries)
        assertFalse(viewModel.uiState.value.canClearLog)
        assertEquals(0, viewModel.uiState.value.stats.todayCount)
        assertEquals(0, viewModel.uiState.value.stats.totalCount)
        assertEquals(0, viewModel.uiState.value.stats.interceptedCount)
        assertTrue(events.contains(DashboardEvent.LogCleared))
        collector.cancel()
    }

    @Test
    fun restoreSmsAllowListAndThemeModeUpdateRepositoryStateAndEvents() = runTest(testDispatcher) {
        val repository = createRepository()
        repository.setAllowPhonebook(false)
        assertTrue(
            repository.storeIntercepted(
                senderRaw = "+79991234567",
                body = "Code 4321",
                subject = "Bank",
                receivedAt = FIXED_NOW_MS - TEN_MINUTES_MS,
                subscriptionId = 1,
                reason = Reason.OUTSIDE_ALLOW_LIST,
            ),
        )
        val appliedThemes = mutableListOf<AntiBomberThemeMode>()
        val viewModel = createViewModel(repository, themeApplier = { appliedThemes.add(it) })
        viewModel.refreshEnvironment(env(role = true, contacts = true, notify = true, postNotify = true))
        viewModel.setShieldEnabled(true)

        val events = mutableListOf<DashboardEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events.add(it) }
        }
        advanceUntilIdle()

        val interceptedItem = viewModel.uiState.value.logItems.single()
        assertEquals(HeroDescriptionKind.EMPTY_ALLOW_LIST, viewModel.uiState.value.hero.descriptionKind)

        viewModel.restoreSms(interceptedItem.entity.entryUuid, isDefaultSmsApp = false)
        advanceUntilIdle()
        assertEquals(0, fakeRestorer.insertCalls)
        assertEquals(DashboardEvent.SmsRestoreResult(restored = false, missingSmsRole = true), events.last())
        assertEquals(LogEntryStatus.INTERCEPTED, viewModel.uiState.value.logItems.single().status)

        viewModel.restoreSms(interceptedItem.entity.entryUuid, isDefaultSmsApp = true)
        advanceUntilIdle()
        assertEquals(1, fakeRestorer.insertCalls)
        assertEquals(DashboardEvent.SmsRestoreResult(restored = true, missingSmsRole = false), events.last())
        assertFalse(viewModel.uiState.value.isRestoringSms)
        assertEquals(LogEntryStatus.RESTORED, viewModel.uiState.value.logItems.single().status)
        assertFalse(viewModel.uiState.value.logItems.single().canRestore)
        assertEquals(0, viewModel.uiState.value.stats.interceptedCount)

        viewModel.addSenderToAllowList("+79991234567")
        advanceUntilIdle()
        assertEquals(DashboardEvent.SenderAllowResult(added = true), events.last())
        assertEquals(
            listOf("+79991234567"),
            repository.observeSenders(SenderListType.ALLOW).first().map { it.normalizedKey },
        )
        assertEquals(HeroDescriptionKind.ACTIVE_ALLOW_LIST_ONLY, viewModel.uiState.value.hero.descriptionKind)

        viewModel.addSenderToAllowList("8 (999) 123-45-67")
        advanceUntilIdle()
        assertEquals(DashboardEvent.SenderAllowResult(added = false), events.last())

        viewModel.selectThemeMode(AntiBomberThemeMode.DARK)
        advanceUntilIdle()
        assertEquals(AntiBomberThemeMode.DARK, viewModel.uiState.value.themeMode)
        assertEquals(AntiBomberRepository.THEME_MODE_DARK, repository.getThemeMode())
        assertEquals(listOf(AntiBomberThemeMode.DARK), appliedThemes)
        collector.cancel()
    }

    @Test
    fun updateStateMirrorsUpdateManagerFullLifecycleCancelAndErrorDismiss() = runTest(testDispatcher) {
        val apkBytes = "antibomber-v2.9.0-apk-bytes".toByteArray(StandardCharsets.UTF_8)
        val releaseJson = buildReleaseJson(sha256Hex(apkBytes))
        var canInstall = false
        var suspendStreamGate: CompletableDeferred<Unit>? = null

        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ -> HttpTextResponse(HTTP_STATUS_OK, url, releaseJson) },
            onOpenStream = { url ->
                suspendStreamGate?.await()
                FakeDownloadStream(url, apkBytes.size.toLong(), ByteArrayInputStream(apkBytes))
            },
        )
        val viewModel = createViewModel(
            repository = createRepository(),
            updateManager = createUpdateManager(fakeHttp) { canInstall },
        )
        val states = mutableListOf<UpdateState>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.updateState.collect { states.add(it) }
        }

        assertEquals(UpdateState.Idle, viewModel.updateState.value)
        viewModel.checkForUpdates()
        assertEquals(UpdateState.Checking, viewModel.updateState.value)
        advanceUntilIdle()

        val available = viewModel.updateState.value as UpdateState.Available
        assertEquals("2.9.0", available.release.version)

        viewModel.downloadUpdate(available.release)
        assertTrue(viewModel.updateState.value is UpdateState.Downloading)
        advanceUntilIdle()

        val waiting = viewModel.updateState.value as UpdateState.WaitingInstallPermission
        assertTrue(waiting.apkFile.exists())
        viewModel.onInstallPermissionReturned()
        assertTrue(viewModel.updateState.value is UpdateState.WaitingInstallPermission)

        canInstall = true
        viewModel.onInstallPermissionReturned()
        val ready = viewModel.updateState.value as UpdateState.ReadyToInstall
        assertEquals(waiting.apkFile, ready.apkFile)
        assertNotNull(viewModel.consumeReadyToInstall())
        assertEquals(UpdateState.Idle, viewModel.updateState.value)

        suspendStreamGate = CompletableDeferred()
        viewModel.downloadUpdate(available.release)
        runCurrent()
        assertTrue(viewModel.updateState.value is UpdateState.Downloading)
        viewModel.cancelUpdate()
        advanceUntilIdle()
        assertEquals(UpdateState.Idle, viewModel.updateState.value)
        suspendStreamGate = null

        viewModel.downloadUpdate(available.release.copy(sha256 = null, sha256AssetUrl = null))
        advanceUntilIdle()
        assertEquals(UpdateErrorCode.CHECKSUM_MISSING, (viewModel.updateState.value as UpdateState.Error).code)
        viewModel.dismissUpdateState()
        assertEquals(UpdateState.Idle, viewModel.updateState.value)

        assertTrue(states.any { it is UpdateState.Checking })
        assertTrue(states.any { it is UpdateState.Available })
        assertTrue(states.any { it is UpdateState.Downloading })
        assertTrue(states.any { it is UpdateState.WaitingInstallPermission })
        assertTrue(states.any { it is UpdateState.ReadyToInstall })
        assertTrue(states.any { it is UpdateState.Error })
        collector.cancel()
    }

    private fun createRepository(): AntiBomberRepository = AntiBomberRepository(
        context = context,
        database = database,
        prefs = prefs,
        inboxRestorer = fakeRestorer,
        defaultRegion = PhoneNormalizer.DEFAULT_REGION,
        clock = fixedClock,
        ioDispatcher = testDispatcher,
        defaultContactLookup = { ContactStatus.NOT_FOUND },
    )

    private fun createUpdateManager(
        httpClient: UpdateHttpClient = FakeUpdateHttpClient(),
        canRequestPackageInstalls: () -> Boolean = { true },
    ): UpdateManager = UpdateManager(
        releaseClient = GitHubReleaseClient(httpClient = httpClient),
        httpClient = httpClient,
        updatesDir = tempFolder.newFolder("updates-${System.nanoTime()}"),
        currentVersionProvider = { "2.8.0" },
        canRequestPackageInstallsProvider = canRequestPackageInstalls,
        ioDispatcher = testDispatcher,
        errorLogger = { _, _ -> },
    )

    private fun createViewModel(
        repository: AntiBomberRepository,
        updateManager: UpdateManager = createUpdateManager(),
        searchDebounceMs: Long = DashboardViewModel.DEFAULT_SEARCH_DEBOUNCE_MS,
        themeApplier: (AntiBomberThemeMode) -> Unit = {},
    ): DashboardViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = DashboardViewModel(
                repository = repository,
                updateManager = updateManager,
                searchDebounceMs = searchDebounceMs,
                ioDispatcher = testDispatcher,
                themeApplier = themeApplier,
            ) as T
        }
        return ViewModelProvider(viewModelStore, factory)[DashboardViewModel::class.java]
    }
}

private const val TEST_PREFS_NAME = "DashboardViewModelTestPrefs"
private const val CHECKLIST_TOTAL_STEPS = 4
private const val STEP_COUNT_THREE = 3
private const val EXPECTED_TODAY_COUNT = 3
private const val EXPECTED_ALL_LOG_COUNT = 4
private const val BEFORE_DEBOUNCE_MS = 200L
private const val AFTER_DEBOUNCE_DELTA_MS = 100L
private const val FIXED_NOW_MS = 1_781_524_800_000L
private const val TEN_MINUTES_MS = 600_000L
private const val TWENTY_MINUTES_MS = 1_200_000L
private const val ONE_HOUR_MS = 3_600_000L
private const val ONE_DAY_MS = 86_400_000L
private const val FIRST_RESTORED_ID = 301L
private const val HTTP_STATUS_OK = 200
private const val HTTP_NOT_FOUND = 404
private const val BYTE_MASK = 0xFF
private const val HEX_PAD_THRESHOLD = 0x10

private fun env(
    role: Boolean = false,
    contacts: Boolean = false,
    notify: Boolean = false,
    postNotify: Boolean = false,
    sdk: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
): SystemEnvironment = SystemEnvironment(
    isDefaultSmsApp = role,
    hasContactsPermission = contacts,
    notificationsEnabled = notify,
    hasPostNotificationsPermission = postNotify,
    sdkInt = sdk,
)

private fun OnboardingChecklistState.stepDone(id: OnboardingStepId): Boolean =
    steps.first { it.id == id }.isDone

private suspend fun seedFourLogTypes(repository: AntiBomberRepository) {
    assertTrue(
        repository.storeIntercepted(
            senderRaw = "+79991234567",
            body = "Bank code 9090",
            subject = "OTP",
            receivedAt = FIXED_NOW_MS - TEN_MINUTES_MS,
            subscriptionId = 1,
            reason = Reason.OUTSIDE_ALLOW_LIST,
        ),
    )
    assertTrue(
        repository.storeIntercepted(
            senderRaw = "8 (999) 222-33-44",
            body = "Restore me soon",
            subject = "",
            receivedAt = FIXED_NOW_MS - TWENTY_MINUTES_MS,
            subscriptionId = 1,
            reason = Reason.OUTSIDE_ALLOW_LIST,
        ),
    )
    assertTrue(
        repository.recordEvent(
            senderRaw = "Ozon",
            decision = Delivery.STORE_WITHOUT_ALERT,
            reason = Reason.OUTSIDE_ALLOW_LIST,
            receivedAt = FIXED_NOW_MS - ONE_HOUR_MS,
        ),
    )
    assertTrue(
        repository.recordEvent(
            senderRaw = "OldSpam",
            decision = Delivery.DISCARD,
            reason = Reason.BLOCK_LIST,
            receivedAt = FIXED_NOW_MS - ONE_DAY_MS,
        ),
    )
    val toRestore = repository.observeLog(LogFilter.INTERCEPTED).first()
        .first { it.body == "Restore me soon" }
    assertTrue(repository.restoreToInbox(toRestore.entryUuid))
}

private fun seedTwoLogEntries(repository: AntiBomberRepository) {
    assertTrue(
        repository.storeIntercepted(
            senderRaw = "+79991234567",
            body = "Bank OTP 7788",
            subject = "OTP",
            receivedAt = FIXED_NOW_MS - TEN_MINUTES_MS,
            subscriptionId = 1,
            reason = Reason.OUTSIDE_ALLOW_LIST,
        ),
    )
    assertTrue(
        repository.recordEvent(
            senderRaw = "Ozon",
            decision = Delivery.STORE_WITHOUT_ALERT,
            reason = Reason.OUTSIDE_ALLOW_LIST,
            receivedAt = FIXED_NOW_MS - TWENTY_MINUTES_MS,
        ),
    )
}

private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and BYTE_MASK
        if (v < HEX_PAD_THRESHOLD) sb.append('0')
        sb.append(Integer.toHexString(v))
    }
    return sb.toString()
}

private fun buildReleaseJson(sha256: String): String = """
    {
      "tag_name": "v2.9.0",
      "html_url": "https://github.com/KrametDD/antibomber/releases/tag/v2.9.0",
      "body": "Release notes",
      "assets": [
        {
          "name": "antibomber-v2.9.0-foss-release.apk",
          "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-foss-release.apk",
          "size": 12345678,
          "digest": "sha256:$sha256"
        }
      ]
    }
""".trimIndent()

private class FakeSmsInboxRestorer : SmsInboxRestorer {
    var failInsert: Boolean = false
    var nextInsertedId: Long = FIRST_RESTORED_ID
    var insertCalls: Int = 0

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
    ): Long? {
        insertCalls++
        if (failInsert) return null
        return nextInsertedId++
    }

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

private class FakeUpdateHttpClient(
    private val onGetText: suspend (String, Map<String, String>, Int) -> HttpTextResponse = { url, _, _ ->
        HttpTextResponse(statusCode = HTTP_NOT_FOUND, finalUrl = url, body = "")
    },
    private val onOpenStream: suspend (String) -> HttpDownloadStream = {
        error("openStream not stubbed")
    },
    private val onResolveFinalUrl: suspend (String) -> String = { it },
) : UpdateHttpClient {
    override suspend fun getText(
        url: String,
        headers: Map<String, String>,
        maxBytes: Int,
    ): HttpTextResponse = onGetText(url, headers, maxBytes)

    override suspend fun openStream(
        url: String,
        headers: Map<String, String>,
    ): HttpDownloadStream = onOpenStream(url)

    override suspend fun resolveFinalUrl(
        url: String,
        headers: Map<String, String>,
    ): String = onResolveFinalUrl(url)
}

private class FakeDownloadStream(
    override val finalUrl: String,
    override val contentLength: Long,
    override val inputStream: InputStream,
    override val statusCode: Int = HTTP_STATUS_OK,
) : HttpDownloadStream {
    override fun close() {
        inputStream.close()
    }
}
