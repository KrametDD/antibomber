package com.defense.antibomber.data

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.domain.SenderKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AntiBomberDatabaseTest {

    private lateinit var database: AntiBomberDatabase
    private lateinit var filterLogDao: FilterLogDao
    private lateinit var senderRuleDao: SenderRuleDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AntiBomberDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        filterLogDao = database.filterLogDao()
        senderRuleDao = database.senderRuleDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertAndTrimKeepsNewestEntriesOrderedByReceivedAtAndIdDesc() = runTest {
        val sameTimestamp = BASE_TIMESTAMP + SAME_TS_OFFSET
        for (index in 1..TOTAL_TRIM_INSERTS) {
            val timestamp = if (index in SAME_TS_RANGE) sameTimestamp else BASE_TIMESTAMP + index
            filterLogDao.insertAndTrim(
                entity = FilterLogEntity(
                    entryUuid = "uuid-$index",
                    senderDisplay = "+7 ••• •• 67",
                    senderRaw = "+79991234567",
                    decision = "DISCARD",
                    receivedAt = timestamp,
                ),
                maxEntries = MAX_TRIM_ENTRIES,
            )
        }

        val all = filterLogDao.observeAll().first()
        assertEquals(MAX_TRIM_ENTRIES, all.size)
        assertEquals(MAX_TRIM_ENTRIES, filterLogDao.countAll())
        // Entries 11 and 12 share sameTimestamp > all others; id DESC puts uuid-12 before uuid-11.
        assertEquals("uuid-12", all[0].entryUuid)
        assertEquals("uuid-11", all[1].entryUuid)
        assertEquals("uuid-15", all[2].entryUuid)
        assertEquals("uuid-6", all.last().entryUuid)
    }

    @Test
    fun insertIgnoreSkipsDuplicateUuidAndMarkRestoredClearsCrashMarker() {
        val insertedId = filterLogDao.insertIgnore(
            FilterLogEntity(
                entryUuid = "uuid-restore",
                senderDisplay = "+7 ••• •• 67",
                senderRaw = "+79991234567",
                decision = "STORE_IN_HISTORY",
                body = "Code 1234",
                receivedAt = BASE_TIMESTAMP,
            ),
        )
        assertTrue(insertedId > 0L)

        val duplicateResult = filterLogDao.insertIgnore(
            FilterLogEntity(
                entryUuid = "uuid-restore",
                senderDisplay = "other",
                senderRaw = "+70000000000",
                decision = "DISCARD",
                receivedAt = BASE_TIMESTAMP + 1L,
            ),
        )
        assertEquals(-1L, duplicateResult)
        assertEquals("Code 1234", filterLogDao.getById(insertedId)?.body)

        filterLogDao.setRestoreAfterSmsId("uuid-restore", PREVIOUS_SMS_ID)
        val pending = filterLogDao.getByUuid("uuid-restore")
        assertNotNull(pending)
        assertEquals(PREVIOUS_SMS_ID, pending?.restoreAfterSmsId)
        assertFalse(pending?.isRestored ?: true)

        filterLogDao.markRestored("uuid-restore", RESTORED_SMS_ID)
        val restored = filterLogDao.getByUuid("uuid-restore")
        assertTrue(restored?.isRestored == true)
        assertEquals(RESTORED_SMS_ID, restored?.restoredSmsId)
        assertNull(restored?.restoreAfterSmsId)
        assertEquals(listOf(RESTORED_SMS_ID), filterLogDao.getAllRestoredSmsIds())

        assertEquals(1, filterLogDao.deleteById(insertedId))
        assertNull(filterLogDao.getById(insertedId))

        filterLogDao.insert(
            FilterLogEntity(
                entryUuid = "uuid-clear",
                senderDisplay = "900",
                senderRaw = "900",
                decision = "DISCARD",
                receivedAt = BASE_TIMESTAMP,
            ),
        )
        filterLogDao.clearAll()
        assertEquals(0, filterLogDao.countAll())
    }

    @Test
    fun senderRuleUniqueKeyIsScopedByListTypeAndCountsUpdateReactively() = runTest {
        val inserted = senderRuleDao.insertAllIgnore(
            listOf(
                SenderRuleEntity(
                    listType = SenderListType.ALLOW,
                    normalizedKey = "+79991234567",
                    displayLabel = "8 (999) 123-45-67",
                    kind = SenderKind.PHONE,
                    createdAt = BASE_TIMESTAMP,
                ),
                SenderRuleEntity(
                    listType = SenderListType.ALLOW,
                    normalizedKey = "+79991234567",
                    displayLabel = "+79991234567",
                    kind = SenderKind.PHONE,
                    createdAt = BASE_TIMESTAMP + 1L,
                ),
                SenderRuleEntity(
                    listType = SenderListType.BLOCK,
                    normalizedKey = "+79991234567",
                    displayLabel = "+79991234567",
                    kind = SenderKind.PHONE,
                    createdAt = BASE_TIMESTAMP + 2L,
                ),
                SenderRuleEntity(
                    listType = SenderListType.BLOCK,
                    normalizedKey = "sber",
                    displayLabel = "Sber",
                    kind = SenderKind.ALPHANUMERIC,
                    createdAt = BASE_TIMESTAMP + TIMESTAMP_STEP,
                ),
            ),
        )

        assertTrue(inserted[0] > 0L)
        assertEquals(-1L, inserted[1])
        assertTrue(inserted[2] > 0L)
        assertTrue(inserted[3] > 0L)

        val countsByType = senderRuleDao.observeCounts().first().associate { it.listType to it.count }
        assertEquals(1, countsByType[SenderListType.ALLOW])
        assertEquals(2, countsByType[SenderListType.BLOCK])
        assertEquals(listOf("+79991234567"), senderRuleDao.getKeysByType(SenderListType.ALLOW))

        val sberRule = senderRuleDao.findByTypeAndKey(SenderListType.BLOCK, "sber")
        assertNotNull(sberRule)
        assertEquals(SenderKind.ALPHANUMERIC, sberRule?.kind)

        val updated = senderRuleDao.update(sberRule!!.copy(displayLabel = "SberBank"))
        assertEquals(1, updated)
        assertEquals("SberBank", senderRuleDao.getById(sberRule.id)?.displayLabel)

        val blockObserved = senderRuleDao.observeByType(SenderListType.BLOCK).first()
        assertEquals(listOf("sber", "+79991234567"), blockObserved.map { it.normalizedKey })

        assertEquals(1, senderRuleDao.deleteById(sberRule.id))
        val updatedCounts = senderRuleDao.observeCounts().first().associate { it.listType to it.count }
        assertEquals(1, updatedCounts[SenderListType.BLOCK])
    }

    @Test
    fun backupDtosRoundTripWithKotlinxSerialization() {
        val json = Json { encodeDefaults = true }
        val original = SenderListsBackup(
            allow = listOf(SenderBackupEntry(key = "+79991234567", label = "8 (999) 123-45-67")),
            block = listOf(SenderBackupEntry(key = "spam", label = "Spam")),
        )

        val encoded = json.encodeToString(SenderListsBackup.serializer(), original)
        val decoded = json.decodeFromString(SenderListsBackup.serializer(), encoded)

        assertEquals(1, decoded.version)
        assertEquals(original, decoded)
    }

    companion object {
        private const val BASE_TIMESTAMP = 1_700_000_000_000L
        private const val SAME_TS_OFFSET = 1_000L
        private const val TIMESTAMP_STEP = 3L
        private const val TOTAL_TRIM_INSERTS = 15
        private const val MAX_TRIM_ENTRIES = 10
        private val SAME_TS_RANGE = 11..12
        private const val PREVIOUS_SMS_ID = 50L
        private const val RESTORED_SMS_ID = 77L
    }
}
