package com.defense.antibomber.core

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.fossify.messages.extensions.config
import org.fossify.messages.helpers.AntiBomberSettings
import org.fossify.messages.models.Events
import org.fossify.messages.models.Message
import org.fossify.messages.receivers.MmsReceiver
import org.fossify.messages.receivers.SmsReceiver
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ReceiverIntegrationTest {

    private lateinit var appContext: Context
    private lateinit var noAllContext: Context
    private lateinit var database: AntiBomberDatabase
    private lateinit var rawPrefs: SharedPreferences
    private lateinit var noAllPrefs: NoAllSharedPreferences
    private lateinit var fakeRestorer: FakeSmsInboxRestorer
    private lateinit var repository: AntiBomberRepository

    private val fixedClock: Clock = Clock.fixed(
        Instant.parse("2026-06-15T12:00:00Z"),
        ZoneOffset.UTC,
    )

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(appContext, AntiBomberDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        rawPrefs = appContext.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        noAllPrefs = NoAllSharedPreferences(rawPrefs)
        noAllContext = NoAllContextWrapper(appContext, noAllPrefs)
        fakeRestorer = FakeSmsInboxRestorer()
        repository = AntiBomberRepository(
            context = noAllContext,
            database = database,
            prefs = noAllPrefs,
            inboxRestorer = fakeRestorer,
            defaultRegion = PhoneNormalizer.DEFAULT_REGION,
            clock = fixedClock,
            ioDispatcher = Dispatchers.Unconfined,
            defaultContactLookup = { ContactStatus.NOT_FOUND },
        )
        setRepositorySingleton(repository)
        appContext.config.blockedKeywords = HashSet()
    }

    @After
    fun tearDown() {
        setRepositorySingleton(null)
        database.close()
        rawPrefs.edit().clear().commit()
        appContext.config.blockedKeywords = HashSet()
    }

    @Test
    fun inspectSenderMatchesPhoneVariantsFromRoomWithoutUsingPrefsAll() = runTest {
        repository.setShieldEnabled(true)
        repository.setDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        repository.setKeepIntercepted(false)
        repository.setAllowPhonebook(false)
        repository.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67")
        repository.addSenders(SenderListType.BLOCK, "8 (900) 555-44-33")

        val plus7 = AntiBomberSettings.inspectSender(noAllContext, "+79991234567")
        assertEquals(Delivery.ALWAYS_ALLOW, plus7.delivery())
        assertEquals(Reason.ALLOW_LIST, plus7.reason())

        val digit7 = AntiBomberSettings.inspectSender(noAllContext, "79991234567")
        assertEquals(Delivery.ALWAYS_ALLOW, digit7.delivery())
        assertEquals(Reason.ALLOW_LIST, digit7.reason())

        val digit8 = AntiBomberSettings.inspectSender(noAllContext, "8 (999) 123-45-67")
        assertEquals(Delivery.ALWAYS_ALLOW, digit8.delivery())
        assertEquals(Reason.ALLOW_LIST, digit8.reason())

        val unicodeDash = AntiBomberSettings.inspectSender(noAllContext, "+7–999–123–45–67")
        assertEquals(Delivery.ALWAYS_ALLOW, unicodeDash.delivery())
        assertEquals(Reason.ALLOW_LIST, unicodeDash.reason())

        assertEquals(Delivery.DISCARD, AntiBomberSettings.onSms(noAllContext, "+79990001122"))

        repository.setDeliveryMode(Mode.DISCARD_BLOCKED)
        val blocked = AntiBomberSettings.inspectSender(noAllContext, "+79005554433")
        assertEquals(Delivery.DISCARD, blocked.delivery())
        assertEquals(Reason.BLOCK_LIST, blocked.reason())

        // Blank address with phonebook enabled must not fail with CONTACTS_UNAVAILABLE.
        repository.setDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        repository.setAllowPhonebook(true)
        val emptyDecision = AntiBomberSettings.inspectSender(noAllContext, "   ")
        assertEquals(Delivery.DISCARD, emptyDecision.delivery())
        assertEquals(Reason.OUTSIDE_ALLOW_LIST, emptyDecision.reason())
    }

    @Test
    fun mmsReceiverFiltersByShieldModeAllowListAndOverridesFossifyKeywords() = runTest {
        val receiver = MmsReceiver()
        appContext.config.addBlockedKeyword("promo")

        // 1. Shield OFF: ordinary sender is not blocked, nothing logged, Fossify keywords active.
        repository.setShieldEnabled(false)
        assertFalse(receiver.isAddressBlocked(noAllContext, "+79990001122"))
        assertTrue(repository.observeLog().first().isEmpty())
        assertTrue(receiver.isContentBlocked(noAllContext, "Hot promo offer"))

        // 2. Shield ON + DISCARD_OUTSIDE_ALLOWLIST without quarantine.
        repository.setShieldEnabled(true)
        repository.setDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        repository.setKeepIntercepted(false)
        repository.setAllowPhonebook(false)
        repository.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67")

        assertTrue(receiver.isAddressBlocked(noAllContext, "+79990001122"))
        val discardEntries = repository.observeLog().first()
        assertEquals(1, discardEntries.size)
        assertEquals(Delivery.DISCARD.name, discardEntries[0].decision)
        assertEquals(Reason.OUTSIDE_ALLOW_LIST.name, discardEntries[0].reason)
        assertEquals("+79990001122", discardEntries[0].senderRaw)

        // Allow-listed sender in different format (+7 vs 8) passes and does not add a log entry.
        assertFalse(receiver.isAddressBlocked(noAllContext, "+79991234567"))
        assertFalse(receiver.isAddressBlocked(noAllContext, "79991234567"))
        assertEquals(1, repository.observeLog().first().size)

        // Shield ON overrides Fossify blocked keywords.
        assertFalse(receiver.isContentBlocked(noAllContext, "Hot promo offer"))

        // 3. Shield ON + DISCARD_OUTSIDE_ALLOWLIST with quarantine (keepIntercepted = true).
        repository.setKeepIntercepted(true)
        assertTrue(receiver.isAddressBlocked(noAllContext, "+79998887766"))
        val quarantineEntries = repository.observeLog().first()
        assertEquals(2, quarantineEntries.size)
        assertEquals(Delivery.STORE_IN_HISTORY.name, quarantineEntries[0].decision)
        assertEquals(Reason.OUTSIDE_ALLOW_LIST.name, quarantineEntries[0].reason)
        assertEquals("+79998887766", quarantineEntries[0].senderRaw)

        // 4. Shield ON + SILENT mode allows MMS download for silent delivery.
        repository.setDeliveryMode(Mode.SILENT)
        assertFalse(receiver.isAddressBlocked(noAllContext, "+79990001122"))
        assertFalse(receiver.isContentBlocked(noAllContext, "Hot promo offer"))
    }

    @Test
    fun mmsReceiverHandleMmsMessageSilencesNotificationAndRecordsEventInSilentMode() = runTest {
        val receiver = MmsReceiver()
        repository.setShieldEnabled(true)
        repository.setDeliveryMode(Mode.SILENT)
        repository.setAllowPhonebook(false)

        val mms = Message(
            id = TEST_MMS_ID,
            body = "Silent MMS body",
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            status = Telephony.Sms.STATUS_NONE,
            participants = arrayListOf(),
            date = (FIXED_NOW_MS / MILLIS_PER_SECOND).toInt(),
            read = false,
            threadId = TEST_THREAD_ID,
            isMMS = true,
            attachment = null,
            senderPhoneNumber = "+79990001122",
            senderName = "",
            senderPhotoUri = "",
            subscriptionId = 1,
        )

        val eventRecorder = RefreshEventRecorder()
        EventBus.getDefault().register(eventRecorder)
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit {
                receiver.handleMmsMessage(noAllContext, mms, NOTIFICATION_ICON_SIZE, "+79990001122")
            }.get()
        } finally {
            EventBus.getDefault().unregister(eventRecorder)
            executor.shutdownNow()
        }

        val entries = repository.observeLog().first()
        assertEquals(1, entries.size)
        assertEquals(Delivery.STORE_WITHOUT_ALERT.name, entries[0].decision)
        assertEquals(Reason.OUTSIDE_ALLOW_LIST.name, entries[0].reason)
        assertEquals("+79990001122", entries[0].senderRaw)
        assertTrue(eventRecorder.refreshedMessages)
        assertTrue(eventRecorder.refreshedConversations)

        val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun filterLogFacadeDelegatesRecordStoreRestoreClearAndKeepsMigrateNoOp() = runTest {
        val rawLegacyJson = """[{"sender":"Legacy","reason":"DISCARD","time":"15.06 10:00"}]"""
        rawPrefs.edit()
            .putBoolean(AntiBomberRepository.KEY_MIGRATED_TO_ROOM_V1, true)
            .putString(AntiBomberRepository.KEY_BLOCKED_LOG, rawLegacyJson)
            .commit()

        FilterLog.migrateLog(rawPrefs)
        assertEquals(rawLegacyJson, rawPrefs.getString(AntiBomberRepository.KEY_BLOCKED_LOG, null))

        FilterLog.record(noAllContext, "+79990001122", Delivery.DISCARD, Reason.BLOCK_LIST)
        val stored = FilterLog.storeInHistory(
            noAllContext,
            "8 (999) 123-45-67",
            "Verification 4321",
            "Auth",
            FIXED_NOW_MS,
            TEST_SUB_ID,
            Reason.OUTSIDE_ALLOW_LIST,
        )
        assertTrue(stored)

        val allEntries = repository.observeLog().first()
        assertEquals(2, allEntries.size)

        val intercepted = repository.observeLog(LogFilter.INTERCEPTED).first().single()
        assertEquals("Verification 4321", intercepted.body)
        assertEquals("Auth", intercepted.subject)
        assertEquals(TEST_SUB_ID, intercepted.subscriptionId)
        assertEquals(Reason.OUTSIDE_ALLOW_LIST.name, intercepted.reason)
        assertEquals("+7 ••• •• 67", intercepted.senderDisplay)

        val discarded = repository.observeLog(LogFilter.DISCARDED).first().single()
        assertEquals(Reason.BLOCK_LIST.name, discarded.reason)
        assertEquals("+7 ••• •• 22", discarded.senderDisplay)

        assertTrue(FilterLog.restoreToInbox(noAllContext, intercepted.entryUuid))
        assertEquals(1, fakeRestorer.insertCalls)
        val restored = repository.observeLog(LogFilter.RESTORED).first().single()
        assertTrue(restored.isRestored)
        assertEquals(FIRST_RESTORED_ID, restored.restoredSmsId)

        FilterLog.clear(rawPrefs)
        assertEquals(0, rawPrefs.getInt(AntiBomberRepository.KEY_BLOCKED_COUNT, -1))
        assertEquals("[]", rawPrefs.getString(AntiBomberRepository.KEY_BLOCKED_LOG, null))
        assertTrue(repository.observeLog().first().isEmpty())
    }

    @Test
    fun smsReceiverHandlesBlankOriginatingAddressAccordingToShieldState() = runTest {
        val receiver = SmsReceiver()

        // 1. Shield OFF: blank address is silently ignored, nothing logged.
        repository.setShieldEnabled(false)
        receiver.processIncomingSms(noAllContext, address = "", body = "Ignored while shield off")
        assertTrue(repository.observeLog().first().isEmpty())

        // 2. Shield ON + DISCARD_OUTSIDE_ALLOWLIST (no quarantine): blank address is discarded and logged.
        repository.setShieldEnabled(true)
        repository.setDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        repository.setKeepIntercepted(false)
        repository.setAllowPhonebook(true)

        val emptySenderIntent = buildSmsDeliverIntent(EMPTY_ADDRESS_PDU_HEX)
        receiver.handleSmsIntent(noAllContext, emptySenderIntent)

        val discardedEntries = repository.observeLog(LogFilter.DISCARDED).first()
        assertEquals(1, discardedEntries.size)
        assertEquals("", discardedEntries[0].senderRaw)
        assertEquals(Delivery.DISCARD.name, discardedEntries[0].decision)
        assertEquals(Reason.OUTSIDE_ALLOW_LIST.name, discardedEntries[0].reason)

        // 3. Shield ON + DISCARD_OUTSIDE_ALLOWLIST (with quarantine): blank address saved with body.
        repository.setKeepIntercepted(true)
        receiver.processIncomingSms(
            appContext = noAllContext,
            address = "",
            body = "Quarantined without sender",
            subject = "Notice",
            date = FIXED_NOW_MS,
            subscriptionId = TEST_SUB_ID,
        )
        val quarantined = repository.observeLog(LogFilter.INTERCEPTED).first()
        assertEquals(1, quarantined.size)
        assertEquals("", quarantined[0].senderRaw)
        assertEquals("Quarantined without sender", quarantined[0].body)
        assertEquals("Notice", quarantined[0].subject)
        assertEquals(Reason.OUTSIDE_ALLOW_LIST.name, quarantined[0].reason)

        // 4. Shield ON + SILENT: blank address cannot get valid threadId -> saved in quarantine instead of lost.
        repository.setDeliveryMode(Mode.SILENT)
        receiver.processIncomingSms(
            appContext = noAllContext,
            address = "",
            body = "Silent without sender",
            date = FIXED_NOW_MS + ONE_SECOND_MS,
            subscriptionId = 1,
        )
        val afterSilent = repository.observeLog(LogFilter.INTERCEPTED).first()
        assertEquals(2, afterSilent.size)
        assertEquals("Silent without sender", afterSilent[0].body)
        assertEquals(Delivery.STORE_IN_HISTORY.name, afterSilent[0].decision)
        assertEquals(Reason.OUTSIDE_ALLOW_LIST.name, afterSilent[0].reason)
    }

    private fun buildSmsDeliverIntent(pduHex: String): Intent {
        val pdu = hexToBytes(pduHex)
        return Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
            putExtra("pdus", arrayOf<Any>(pdu))
            putExtra("format", "3gpp")
            putExtra("subscription", TEST_SUB_ID)
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(" ", "")
        return ByteArray(clean.length / HEX_RADIX_CHARS) { index ->
            clean.substring(index * HEX_RADIX_CHARS, index * HEX_RADIX_CHARS + HEX_RADIX_CHARS)
                .toInt(HEX_RADIX)
                .toByte()
        }
    }

    private fun setRepositorySingleton(repo: AntiBomberRepository?) {
        val field = AntiBomberRepository::class.java.getDeclaredField("instance")
        field.isAccessible = true
        field.set(null, repo)
    }

    class RefreshEventRecorder {
        @Volatile
        var refreshedMessages: Boolean = false

        @Volatile
        var refreshedConversations: Boolean = false

        @Subscribe
        fun onRefreshMessages(@Suppress("UNUSED_PARAMETER") event: Events.RefreshMessages) {
            refreshedMessages = true
        }

        @Subscribe
        fun onRefreshConversations(@Suppress("UNUSED_PARAMETER") event: Events.RefreshConversations) {
            refreshedConversations = true
        }
    }

    private class FakeSmsInboxRestorer : SmsInboxRestorer {
        var insertCalls: Int = 0

        override fun findExistingInboxSms(
            address: String,
            body: String,
            receivedAt: Long,
            afterSmsId: Long,
            excludedIds: Set<Long>,
        ): Long = 0L

        override fun insertUnreadAndSyncInbox(
            address: String,
            body: String,
            subject: String,
            receivedAt: Long,
            subscriptionId: Int,
        ): Long {
            insertCalls++
            return FIRST_RESTORED_ID
        }

        override fun syncExistingInboxSms(
            smsId: Long,
            address: String,
            body: String,
            receivedAt: Long,
            subscriptionId: Int,
        ) {
            // No-op in fake restorer.
        }
    }

    private class NoAllSharedPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        override fun getAll(): MutableMap<String, *> {
            throw AssertionError("SharedPreferences.all must never be called")
        }
    }

    private class NoAllContextWrapper(
        base: Context,
        private val guardedAntiBomberPrefs: SharedPreferences,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            return if (name == FilterLog.PREFS_NAME) {
                guardedAntiBomberPrefs
            } else {
                super.getSharedPreferences(name, mode)
            }
        }
    }

    companion object {
        private const val FIXED_NOW_MS = 1_781_524_800_000L
        private const val ONE_SECOND_MS = 1_000L
        private const val MILLIS_PER_SECOND = 1_000L
        private const val TEST_SUB_ID = 2
        private const val TEST_MMS_ID = 101L
        private const val TEST_THREAD_ID = 77L
        private const val NOTIFICATION_ICON_SIZE = 128
        private const val FIRST_RESTORED_ID = 301L
        private const val HEX_RADIX = 16
        private const val HEX_RADIX_CHARS = 2

        // 3GPP SMS-DELIVER PDU with 0-length Originating Address and body "Test".
        private const val EMPTY_ADDRESS_PDU_HEX = "0004008100009930925161958004D4F29C0E"
    }
}
