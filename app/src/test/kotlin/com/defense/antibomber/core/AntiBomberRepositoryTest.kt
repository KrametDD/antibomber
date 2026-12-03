package com.defense.antibomber.core

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.SmsDeliveryPolicy.ContactStatus
import com.defense.antibomber.SmsDeliveryPolicy.Delivery
import com.defense.antibomber.SmsDeliveryPolicy.Mode
import com.defense.antibomber.SmsDeliveryPolicy.Reason
import com.defense.antibomber.data.AntiBomberDatabase
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.data.LogFilter
import com.defense.antibomber.data.SenderCounts
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SmsInboxRestorer
import com.defense.antibomber.data.UpdateSenderResult
import com.defense.antibomber.domain.PhoneNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AntiBomberRepositoryTest {

    private lateinit var context: Context
    private lateinit var database: AntiBomberDatabase
    private lateinit var rawPrefs: SharedPreferences
    private lateinit var prefs: NoAllSharedPreferences
    private lateinit var fakeRestorer: FakeSmsInboxRestorer

    private val fixedClock: Clock = Clock.fixed(
        Instant.parse("2026-06-15T12:00:00Z"),
        ZoneOffset.UTC,
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AntiBomberDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        rawPrefs = context.getSharedPreferences(TEST_PREFS_NAME, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()
        prefs = NoAllSharedPreferences(rawPrefs)
        fakeRestorer = FakeSmsInboxRestorer()
    }

    @After
    fun tearDown() {
        database.close()
        rawPrefs.edit().clear().commit()
    }

    private fun createRepository(
        db: AntiBomberDatabase = database,
        sharedPrefs: SharedPreferences = prefs,
        restorer: SmsInboxRestorer = fakeRestorer,
        maxLogEntries: Int = AntiBomberRepository.DEFAULT_MAX_LOG_ENTRIES,
        clock: Clock = fixedClock,
        contactLookup: (String) -> ContactStatus = { ContactStatus.NOT_FOUND },
    ): AntiBomberRepository {
        return AntiBomberRepository(
            context = context,
            database = db,
            prefs = sharedPrefs,
            inboxRestorer = restorer,
            defaultRegion = PhoneNormalizer.DEFAULT_REGION,
            maxLogEntries = maxLogEntries,
            clock = clock,
            ioDispatcher = Dispatchers.Unconfined,
            defaultContactLookup = contactLookup,
        )
    }

    @Test
    fun migratesV28ListsLogAndLegacyModeWithDeduplication() = runTest {
        val legacyLog = JSONArray()
            .put(
                JSONObject()
                    .put("sender", "+••••")
                    .put("reason", Delivery.STORE_IN_HISTORY.name)
                    .put("time", "15.06.26 11:30")
                    .put(AntiBomberRepository.KEY_ENTRY_ID, "entry-intercepted-1")
                    .put(AntiBomberRepository.KEY_ENTRY_ADDRESS, "+79991234567")
                    .put("body", "Secret code 7788")
                    .put("subject", "Auth")
                    .put("received_at", FIXED_NOW_MS - ONE_HOUR_MS)
                    .put("subscription_id", TEST_SUB_ID),
            )
            .put(
                JSONObject()
                    .put("sender", "SpamBank")
                    .put("reason", Delivery.DISCARD.name)
                    .put("time", "15.06.26 11:00"),
            )
            .put(
                JSONObject()
                    .put("sender", "+••••")
                    .put("reason", Delivery.STORE_IN_HISTORY.name)
                    .put("time", "15.06.26 10:00")
                    .put(AntiBomberRepository.KEY_ENTRY_ID, "entry-restored-1")
                    .put(AntiBomberRepository.KEY_ENTRY_ADDRESS, "8 (999) 555-44-33")
                    .put("body", "Already restored")
                    .put(AntiBomberRepository.KEY_RESTORED_SMS_ID, RESTORED_ID_LEGACY),
            )

        rawPrefs.edit()
            .putString(
                FilterLog.KEY_ALLOW_LIST,
                "8 (999) 123-45-67\n79991234567\n+79991234567\nSber\nsber",
            )
            .putString(FilterLog.KEY_BLOCK_LIST, "8-900-111-22-33\n+79001112233\nSpamCo\nspamco")
            .putString(AntiBomberRepository.KEY_BLOCKED_LOG, legacyLog.toString())
            .putString(FilterLog.KEY_DELIVERY_MODE, "KEEP_IN_HISTORY")
            .commit()

        val repo = createRepository()
        val allowRules = repo.observeSenders(SenderListType.ALLOW).first()
        val blockRules = repo.observeSenders(SenderListType.BLOCK).first()
        val migratedLog = repo.observeLog().first()

        assertEquals(listOf("+79991234567", "sber"), allowRules.map { it.normalizedKey })
        assertEquals(listOf("+79001112233", "spamco"), blockRules.map { it.normalizedKey })

        assertEquals(3, migratedLog.size)

        val intercepted = migratedLog[0]
        assertEquals("entry-intercepted-1", intercepted.entryUuid)
        assertEquals(Delivery.STORE_IN_HISTORY.name, intercepted.decision)
        assertEquals("Secret code 7788", intercepted.body)
        assertEquals("Auth", intercepted.subject)
        assertEquals("+79991234567", intercepted.senderRaw)
        assertEquals("+7 ••• •• 67", intercepted.senderDisplay)
        assertEquals(TEST_SUB_ID, intercepted.subscriptionId)
        assertFalse(intercepted.isRestored)

        val discarded = migratedLog[1]
        assertEquals(Delivery.DISCARD.name, discarded.decision)
        assertNull(discarded.body)
        assertEquals("SpamBank", discarded.senderDisplay)
        assertEquals("SpamBank", discarded.senderRaw)
        assertFalse(discarded.isRestored)

        val restored = migratedLog[2]
        assertEquals("entry-restored-1", restored.entryUuid)
        assertEquals(Delivery.STORE_IN_HISTORY.name, restored.decision)
        assertEquals("Already restored", restored.body)
        assertEquals("+7 ••• •• 33", restored.senderDisplay)
        assertTrue(restored.isRestored)
        assertEquals(RESTORED_ID_LEGACY, restored.restoredSmsId)
        assertTrue(intercepted.receivedAt > discarded.receivedAt)
        assertTrue(discarded.receivedAt > restored.receivedAt)

        assertTrue(rawPrefs.getBoolean(AntiBomberRepository.KEY_MIGRATED_TO_ROOM_V1, false))
        assertEquals(Mode.DISCARD_OUTSIDE_ALLOWLIST, repo.getDeliveryMode())
        assertTrue(repo.isKeepIntercepted())
    }

    @Test
    fun migrationIsIdempotentOnRerunAndHandlesCorruptedJsonWithoutLosingLists() = runTest {
        val legacyLog = JSONArray()
            .put(
                JSONObject()
                    .put("sender", "Promo")
                    .put("reason", Delivery.DISCARD.name)
                    .put("time", "15.06.26 09:00"),
            )
            .put(
                JSONObject()
                    .put("sender", "+••••")
                    .put("reason", "UNKNOWN_REASON")
                    .put("time", "15.06.26 08:00")
                    .put(AntiBomberRepository.KEY_ENTRY_ADDRESS, "+79990001122")
                    .put("body", "Fallback decision"),
            )

        rawPrefs.edit()
            .putString(FilterLog.KEY_ALLOW_LIST, "+79991234567\nSber")
            .putString(AntiBomberRepository.KEY_BLOCKED_LOG, legacyLog.toString())
            .commit()

        val firstRepo = createRepository()
        firstRepo.ensureMigrated()

        // Simulate crash before migration flag was persisted and app restart with a fresh repository.
        rawPrefs.edit().putBoolean(AntiBomberRepository.KEY_MIGRATED_TO_ROOM_V1, false).commit()
        val restartedRepo = createRepository()
        restartedRepo.ensureMigrated()

        assertEquals(2, restartedRepo.observeSenders(SenderListType.ALLOW).first().size)
        val logEntries = restartedRepo.observeLog().first()
        assertEquals(2, logEntries.size)
        assertEquals(Delivery.DISCARD.name, logEntries[0].decision)
        assertEquals(Delivery.STORE_IN_HISTORY.name, logEntries[1].decision)

        // Broken JSON must not prevent sender lists from migrating into a fresh DB.
        val secondDb = Room.inMemoryDatabaseBuilder(context, AntiBomberDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            rawPrefs.edit()
                .clear()
                .putString(FilterLog.KEY_ALLOW_LIST, "8 (999) 777-88-99")
                .putString(AntiBomberRepository.KEY_BLOCKED_LOG, "{broken json")
                .commit()

            val brokenJsonRepo = createRepository(db = secondDb)
            val allow = brokenJsonRepo.observeSenders(SenderListType.ALLOW).first()
            assertEquals(listOf("+79997778899"), allow.map { it.normalizedKey })
            assertTrue(brokenJsonRepo.observeLog().first().isEmpty())
            assertTrue(rawPrefs.getBoolean(AntiBomberRepository.KEY_MIGRATED_TO_ROOM_V1, false))
        } finally {
            secondDb.close()
        }
    }

    @Test
    fun migrationDatabaseErrorRollsBackAndPreservesLegacyPrefs() = runTest {
        val legacyLog = JSONArray()
            .put(
                JSONObject()
                    .put("sender", "Spammer")
                    .put("reason", Delivery.DISCARD.name)
                    .put("time", "15.06.26 09:00"),
            )
            .toString()

        rawPrefs.edit()
            .putString(FilterLog.KEY_ALLOW_LIST, "+79991234567")
            .putString(FilterLog.KEY_BLOCK_LIST, "BadSender")
            .putString(AntiBomberRepository.KEY_BLOCKED_LOG, legacyLog)
            .putString(FilterLog.KEY_DELIVERY_MODE, "KEEP_IN_HISTORY")
            .commit()

        val sqlDb = database.openHelper.writableDatabase
        sqlDb.execSQL(
            """
            CREATE TRIGGER fail_log_insert
            BEFORE INSERT ON filter_log
            BEGIN
                SELECT RAISE(ABORT, 'simulated db failure');
            END;
            """.trimIndent(),
        )

        val repo = createRepository()
        repo.ensureMigrated()

        assertFalse(rawPrefs.getBoolean(AntiBomberRepository.KEY_MIGRATED_TO_ROOM_V1, false))
        assertEquals("+79991234567", rawPrefs.getString(FilterLog.KEY_ALLOW_LIST, null))
        assertEquals("BadSender", rawPrefs.getString(FilterLog.KEY_BLOCK_LIST, null))
        assertEquals(legacyLog, rawPrefs.getString(AntiBomberRepository.KEY_BLOCKED_LOG, null))
        assertEquals("KEEP_IN_HISTORY", rawPrefs.getString(FilterLog.KEY_DELIVERY_MODE, null))
        assertTrue(database.senderRuleDao().getAllByType(SenderListType.ALLOW).isEmpty())
        assertEquals(0, database.filterLogDao().countAll())

        sqlDb.execSQL("DROP TRIGGER fail_log_insert")
        repo.ensureMigrated()

        assertTrue(rawPrefs.getBoolean(AntiBomberRepository.KEY_MIGRATED_TO_ROOM_V1, false))
        assertEquals(1, repo.observeSenders(SenderListType.ALLOW).first().size)
        assertEquals(1, repo.observeLog().first().size)
    }

    @Test
    fun logTrimsToLimitFiltersSearchesComputesStatsSupportsUndoAndClears() = runTest {
        val repo = createRepository(maxLogEntries = TEST_MAX_LOG_ENTRIES)

        for (index in 1..OVER_LIMIT_INSERTS) {
            assertTrue(
                repo.recordEvent(
                    senderRaw = "+7999000%04d".format(index),
                    decision = Delivery.DISCARD,
                    reason = Reason.OUTSIDE_ALLOW_LIST,
                    receivedAt = FIXED_NOW_MS - ONE_DAY_MS + index * ONE_SECOND_MS,
                ),
            )
        }

        val trimmed = repo.observeLog().first()
        assertEquals(TEST_MAX_LOG_ENTRIES, trimmed.size)
        assertEquals("+79990000115", trimmed.first().senderRaw)
        assertEquals("+79990000016", trimmed.last().senderRaw)
        assertEquals(OVER_LIMIT_INSERTS, repo.observeStats().first().totalCount)

        // Reset and verify all 5 LogFilters, search variants, stats, Undo, and clearLog.
        repo.clearLog()
        assertEquals(0, repo.observeLog().first().size)
        assertEquals(0, rawPrefs.getInt(AntiBomberRepository.KEY_BLOCKED_COUNT, -1))
        assertEquals("[]", rawPrefs.getString(AntiBomberRepository.KEY_BLOCKED_LOG, null))

        assertTrue(
            repo.storeIntercepted(
                senderRaw = "+79991234567",
                body = "Bank code 9090",
                subject = "OTP",
                receivedAt = FIXED_NOW_MS - TEN_MINUTES_MS,
                subscriptionId = 1,
                reason = Reason.OUTSIDE_ALLOW_LIST,
            ),
        )
        assertTrue(
            repo.storeIntercepted(
                senderRaw = "8 (999) 222-33-44",
                body = "Restore me soon",
                subject = "",
                receivedAt = FIXED_NOW_MS - TWENTY_MINUTES_MS,
                subscriptionId = 1,
                reason = Reason.OUTSIDE_ALLOW_LIST,
            ),
        )
        assertTrue(
            repo.recordEvent(
                senderRaw = "Ozon",
                decision = Delivery.STORE_WITHOUT_ALERT,
                reason = Reason.OUTSIDE_ALLOW_LIST,
                receivedAt = FIXED_NOW_MS - ONE_HOUR_MS,
            ),
        )
        assertTrue(
            repo.recordEvent(
                senderRaw = "OldSpam",
                decision = Delivery.DISCARD,
                reason = Reason.BLOCK_LIST,
                receivedAt = FIXED_NOW_MS - ONE_DAY_MS,
            ),
        )

        val toRestore = repo.observeLog(LogFilter.INTERCEPTED).first()
            .first { it.body == "Restore me soon" }
        assertTrue(repo.restoreToInbox(toRestore.entryUuid))

        assertEquals(4, repo.observeLog(LogFilter.ALL).first().size)
        assertEquals(1, repo.observeLog(LogFilter.INTERCEPTED).first().size)
        assertEquals(1, repo.observeLog(LogFilter.SILENCED).first().size)
        assertEquals(1, repo.observeLog(LogFilter.DISCARDED).first().size)
        assertEquals(1, repo.observeLog(LogFilter.RESTORED).first().size)

        // Search by 8..., +7..., sender name, and SMS body.
        assertEquals(1, repo.observeLog(query = "8999123").first().size)
        assertEquals(1, repo.observeLog(query = "+7999222").first().size)
        assertEquals(1, repo.observeLog(query = "ozon").first().size)
        assertEquals(1, repo.observeLog(query = "code 9090").first().size)

        val stats = repo.observeStats().first()
        assertEquals(3, stats.todayCount)
        assertEquals(4, stats.totalCount)
        assertEquals(1, stats.interceptedCount)

        // Delete item and undo via restoreDeletedLogItem.
        val target = repo.observeLog(LogFilter.SILENCED).first().single()
        val deleted = repo.deleteLogItem(target.id)
        assertNotNull(deleted)
        assertTrue(repo.observeLog(LogFilter.SILENCED).first().isEmpty())

        repo.restoreDeletedLogItem(deleted!!)
        assertEquals(1, repo.observeLog(LogFilter.SILENCED).first().size)

        repo.clearLog()
        val clearedStats = repo.observeStats().first()
        assertEquals(0, clearedStats.todayCount)
        assertEquals(0, clearedStats.totalCount)
        assertEquals(0, clearedStats.interceptedCount)
    }

    @Test
    fun restoreToInboxIsIdempotentHandlesFailureAndRecoversAfterCrash() = runTest {
        val repo = createRepository()
        assertTrue(
            repo.storeIntercepted(
                senderRaw = "+79991234567",
                body = "Verification 5555",
                subject = "Subj",
                receivedAt = FIXED_NOW_MS,
                subscriptionId = TEST_SUB_ID,
                reason = Reason.OUTSIDE_ALLOW_LIST,
            ),
        )
        val entry = repo.observeLog(LogFilter.INTERCEPTED).first().single()

        // 1. Provider failure leaves entry unrestored.
        fakeRestorer.failInsert = true
        assertFalse(repo.restoreToInboxSuspend(entry.entryUuid))
        val afterFailure = database.filterLogDao().getByUuid(entry.entryUuid)
        assertNotNull(afterFailure)
        assertFalse(afterFailure!!.isRestored)
        assertNull(afterFailure.restoredSmsId)
        assertEquals(0L, afterFailure.restoreAfterSmsId)
        assertEquals(1, fakeRestorer.insertCalls)

        // 2. Successful restore marks entry restored; repeat call does not insert again.
        fakeRestorer.failInsert = false
        assertTrue(repo.restoreToInbox(entry.entryUuid))
        assertEquals(2, fakeRestorer.insertCalls)
        val restored = database.filterLogDao().getByUuid(entry.entryUuid)
        assertTrue(restored?.isRestored == true)
        assertEquals(FIRST_RESTORED_ID, restored?.restoredSmsId)
        assertNull(restored?.restoreAfterSmsId)

        assertTrue(repo.restoreToInbox(entry.entryUuid))
        assertEquals(2, fakeRestorer.insertCalls)

        // 3. Crash-recovery: SMS was already inserted after restoreAfterSmsId before crash.
        assertTrue(
            repo.storeIntercepted(
                senderRaw = "+79998887766",
                body = "Crash recovery message",
                subject = "",
                receivedAt = FIXED_NOW_MS + ONE_SECOND_MS,
                subscriptionId = 1,
                reason = Reason.OUTSIDE_ALLOW_LIST,
            ),
        )
        val crashEntry = repo.observeLog(LogFilter.INTERCEPTED).first().single()
        database.filterLogDao().setRestoreAfterSmsId(crashEntry.entryUuid, PREVIOUS_INBOX_ID)
        fakeRestorer.existingSmsIdToReturn = RECOVERED_INBOX_ID

        assertTrue(repo.restoreToInbox(crashEntry.entryUuid))
        assertEquals(2, fakeRestorer.insertCalls)
        assertEquals(listOf(RECOVERED_INBOX_ID), fakeRestorer.syncedExistingIds)
        val recovered = database.filterLogDao().getByUuid(crashEntry.entryUuid)
        assertTrue(recovered?.isRestored == true)
        assertEquals(RECOVERED_INBOX_ID, recovered?.restoredSmsId)
    }

    @Test
    fun cacheInvalidatesImmediatelyOnSenderMutationsAndRespectsFlags() = runTest {
        val repo = createRepository(contactLookup = { ContactStatus.NOT_FOUND })
        repo.setShieldEnabled(true)
        repo.setDeliveryMode(Mode.DISCARD_OUTSIDE_ALLOWLIST)
        repo.setKeepIntercepted(false)
        repo.setAllowPhonebook(false)
        repo.setThemeMode(AntiBomberRepository.THEME_MODE_DARK)
        repo.setMaskSendersInLog(false)

        assertTrue(repo.isShieldEnabled())
        assertEquals(Mode.DISCARD_OUTSIDE_ALLOWLIST, repo.getDeliveryMode())
        assertFalse(repo.isKeepIntercepted())
        assertFalse(repo.isAllowPhonebook())
        assertEquals(AntiBomberRepository.THEME_MODE_DARK, repo.getThemeMode())
        assertFalse(repo.isMaskSendersInLog())
        assertFalse(repo.hasAllowListEntries())

        assertEquals(Delivery.DISCARD, repo.evaluateIncoming("+79991234567").delivery())

        // addSenders immediately updates cache.
        val addResult = repo.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67\nSber\n+")
        assertEquals(2, addResult.added)
        assertEquals(0, addResult.duplicates)
        assertEquals(1, addResult.invalid)
        assertTrue(repo.hasAllowListEntries())
        assertEquals(Delivery.ALWAYS_ALLOW, repo.evaluateIncoming("+79991234567").delivery())
        assertEquals(Delivery.ALWAYS_ALLOW, repo.evaluateIncoming("79991234567").delivery())
        assertEquals(Delivery.ALWAYS_ALLOW, repo.evaluateIncoming("sber").delivery())
        assertEquals(SenderCounts(allowCount = 2, blockCount = 0), repo.observeSenderCounts().first())
        assertEquals(1, repo.observeSenders(SenderListType.ALLOW, "8999").first().size)

        // updateSender validates INVALID, DUPLICATE, NOT_FOUND, and UPDATED + invalidates cache.
        val phoneRule = repo.observeSenders(SenderListType.ALLOW).first()
            .first { it.normalizedKey == "+79991234567" }
        assertEquals(UpdateSenderResult.INVALID, repo.updateSender(phoneRule.id, "---"))
        assertEquals(UpdateSenderResult.DUPLICATE, repo.updateSender(phoneRule.id, "sber"))
        assertEquals(UpdateSenderResult.NOT_FOUND, repo.updateSender(MISSING_RULE_ID, "+79990000001"))
        assertEquals(UpdateSenderResult.UPDATED, repo.updateSender(phoneRule.id, "8 (999) 765-43-21"))

        assertEquals(Delivery.DISCARD, repo.evaluateIncoming("+79991234567").delivery())
        assertEquals(Delivery.ALWAYS_ALLOW, repo.evaluateIncoming("+79997654321").delivery())

        // deleteSender + addSenderRule (Undo) immediately update cache.
        val deleted = repo.deleteSender(phoneRule.id)
        assertNotNull(deleted)
        assertEquals(Delivery.DISCARD, repo.evaluateIncoming("+79997654321").delivery())

        assertTrue(repo.addSenderRule(deleted!!))
        assertEquals(Delivery.ALWAYS_ALLOW, repo.evaluateIncoming("+79997654321").delivery())

        // importSenders immediately updates cache as well.
        val imported = repo.importSenders("8 (999) 111-22-33", SenderListType.ALLOW)
        assertEquals(1, imported.added)
        assertEquals(Delivery.ALWAYS_ALLOW, repo.evaluateIncoming("+79991112233").delivery())
    }

    @Test
    fun exportAndImportJsonAndTxtHandleRoundTripsDuplicatesAndBrokenJson() = runTest {
        val repo = createRepository()
        repo.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67\nSber")
        repo.addSenders(SenderListType.BLOCK, "+79005556677\nSpamBot")

        val jsonBackup = repo.exportSendersJson()
        val allowTxt = repo.exportSendersTxt(SenderListType.ALLOW)

        // Restore JSON backup into a fresh database.
        val freshDb = Room.inMemoryDatabaseBuilder(context, AntiBomberDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val freshPrefs = context.getSharedPreferences(FRESH_PREFS_NAME, Context.MODE_PRIVATE)
        freshPrefs.edit().clear().commit()
        try {
            val freshRepo = createRepository(db = freshDb, sharedPrefs = NoAllSharedPreferences(freshPrefs))
            val jsonImport = freshRepo.importSenders(jsonBackup, SenderListType.ALLOW)
            assertFalse(jsonImport.formatError)
            assertEquals(4, jsonImport.added)
            assertEquals(0, jsonImport.duplicates)
            assertEquals(0, jsonImport.invalid)
            assertEquals(SenderCounts(allowCount = 2, blockCount = 2), freshRepo.observeSenderCounts().first())

            // Re-importing JSON produces only duplicates and does not drop existing entries.
            val repeatJson = freshRepo.importSenders(jsonBackup, SenderListType.ALLOW)
            assertFalse(repeatJson.formatError)
            assertEquals(0, repeatJson.added)
            assertEquals(4, repeatJson.duplicates)

            // Broken JSON returns formatError = true and keeps existing lists intact.
            val brokenResult = freshRepo.importSenders("{not-valid-json", SenderListType.ALLOW)
            assertTrue(brokenResult.formatError)
            assertEquals(0, brokenResult.added)
            assertEquals(SenderCounts(allowCount = 2, blockCount = 2), freshRepo.observeSenderCounts().first())

            val unknownObjectResult = freshRepo.importSenders("{\"foo\": \"bar\"}", SenderListType.ALLOW)
            assertTrue(unknownObjectResult.formatError)
            assertEquals(SenderCounts(allowCount = 2, blockCount = 2), freshRepo.observeSenderCounts().first())
        } finally {
            freshDb.close()
            freshPrefs.edit().clear().commit()
        }

        // Restore TXT export into another fresh database and verify repeat import duplicates.
        val txtDb = Room.inMemoryDatabaseBuilder(context, AntiBomberDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val txtPrefs = context.getSharedPreferences(TXT_PREFS_NAME, Context.MODE_PRIVATE)
        txtPrefs.edit().clear().commit()
        try {
            val txtRepo = createRepository(db = txtDb, sharedPrefs = NoAllSharedPreferences(txtPrefs))
            val firstTxtImport = txtRepo.importSenders(allowTxt, SenderListType.ALLOW)
            assertFalse(firstTxtImport.formatError)
            assertEquals(2, firstTxtImport.added)
            assertEquals(0, firstTxtImport.duplicates)

            val repeatTxtImport = txtRepo.importSenders(allowTxt, SenderListType.ALLOW)
            assertFalse(repeatTxtImport.formatError)
            assertEquals(0, repeatTxtImport.added)
            assertEquals(2, repeatTxtImport.duplicates)
        } finally {
            txtDb.close()
            txtPrefs.edit().clear().commit()
        }
    }

    private class FakeSmsInboxRestorer : SmsInboxRestorer {
        var failInsert: Boolean = false
        var existingSmsIdToReturn: Long? = 0L
        var nextInsertedId: Long = FIRST_RESTORED_ID
        var insertCalls: Int = 0
        val syncedExistingIds: MutableList<Long> = mutableListOf()

        override fun findExistingInboxSms(
            address: String,
            body: String,
            receivedAt: Long,
            afterSmsId: Long,
            excludedIds: Set<Long>,
        ): Long? = existingSmsIdToReturn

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
        ) {
            syncedExistingIds.add(smsId)
        }
    }

    private class NoAllSharedPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        override fun getAll(): MutableMap<String, *> {
            throw AssertionError("SharedPreferences.all must never be called by AntiBomberRepository")
        }
    }

    companion object {
        private const val TEST_PREFS_NAME = "AntiBomberRepositoryTestPrefs"
        private const val FRESH_PREFS_NAME = "AntiBomberRepositoryFreshPrefs"
        private const val TXT_PREFS_NAME = "AntiBomberRepositoryTxtPrefs"
        private const val FIXED_NOW_MS = 1_781_524_800_000L
        private const val ONE_SECOND_MS = 1_000L
        private const val TEN_MINUTES_MS = 600_000L
        private const val TWENTY_MINUTES_MS = 1_200_000L
        private const val ONE_HOUR_MS = 3_600_000L
        private const val ONE_DAY_MS = 86_400_000L
        private const val TEST_SUB_ID = 2
        private const val TEST_MAX_LOG_ENTRIES = 100
        private const val OVER_LIMIT_INSERTS = 115
        private const val RESTORED_ID_LEGACY = 55L
        private const val FIRST_RESTORED_ID = 301L
        private const val PREVIOUS_INBOX_ID = 200L
        private const val RECOVERED_INBOX_ID = 404L
        private const val MISSING_RULE_ID = 99_999L
    }
}
