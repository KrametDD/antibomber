package com.defense.antibomber.data

import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.models.Events
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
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
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AndroidSmsInboxRestorerTest {

    private lateinit var context: Context
    private lateinit var restorer: AndroidSmsInboxRestorer
    private lateinit var smsProvider: FakeSmsContentProvider
    private lateinit var threadsProvider: FakeThreadsContentProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = FakeSmsContentProvider()
        threadsProvider = FakeThreadsContentProvider(threadId = TEST_THREAD_ID)
        ShadowContentResolver.registerProviderInternal("sms", smsProvider)
        ShadowContentResolver.registerProviderInternal("mms-sms", threadsProvider)
        ShadowContentResolver.registerProviderInternal(
            ContactsContract.AUTHORITY,
            ThrowingContactsProvider(),
        )
        restorer = AndroidSmsInboxRestorer(context)
    }

    @Test
    fun rejectsBlankAddressAndInvalidThreadId() {
        assertNull(restorer.findExistingInboxSms(address = "  ", body = "Hi", receivedAt = TEST_TIMESTAMP_MS))
        assertNull(
            restorer.insertUnreadAndSyncInbox(
                address = "",
                body = "Hi",
                subject = "",
                receivedAt = TEST_TIMESTAMP_MS,
                subscriptionId = -1,
            ),
        )

        threadsProvider.threadId = 0L
        assertNull(
            restorer.insertUnreadAndSyncInbox(
                address = "+79991234567",
                body = "Hi",
                subject = "",
                receivedAt = TEST_TIMESTAMP_MS,
                subscriptionId = -1,
            ),
        )
    }

    @Test
    fun insertsUnreadSmsSyncsFossifyCacheAndHandlesContactsSecurityException() {
        val eventRecorder = RefreshEventRecorder()
        EventBus.getDefault().register(eventRecorder)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val smsId = executor.submit(
                Callable {
                    restorer.insertUnreadAndSyncInbox(
                        address = "+79991234567",
                        body = "Verification 4242",
                        subject = "Subj",
                        receivedAt = TEST_TIMESTAMP_MS,
                        subscriptionId = TEST_SUBSCRIPTION_ID,
                    )
                },
            ).get()

            assertEquals(FIRST_INSERTED_SMS_ID, smsId)

            val inserted = smsProvider.lastInsertedValues
            assertNotNull(inserted)
            assertEquals("+79991234567", inserted?.getAsString(Telephony.Sms.ADDRESS))
            assertEquals("Verification 4242", inserted?.getAsString(Telephony.Sms.BODY))
            assertEquals("Subj", inserted?.getAsString(Telephony.Sms.SUBJECT))
            assertEquals(TEST_TIMESTAMP_MS, inserted?.getAsLong(Telephony.Sms.DATE))
            assertEquals(0, inserted?.getAsInteger(Telephony.Sms.READ))
            assertEquals(Telephony.Sms.MESSAGE_TYPE_INBOX, inserted?.getAsInteger(Telephony.Sms.TYPE))
            assertEquals(TEST_THREAD_ID, inserted?.getAsLong(Telephony.Sms.THREAD_ID))
            assertEquals(TEST_SUBSCRIPTION_ID, inserted?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID))

            val cachedMessages = executor.submit(
                Callable { context.messagesDB.getThreadMessages(TEST_THREAD_ID) },
            ).get()
            val cached = cachedMessages.firstOrNull { it.id == FIRST_INSERTED_SMS_ID }
            assertNotNull(cached)
            assertFalse(cached?.read ?: true)
            assertFalse(cached?.isMMS ?: true)
            assertEquals(Telephony.Sms.STATUS_NONE, cached?.status)
            assertEquals((TEST_TIMESTAMP_MS / MILLIS_PER_SECOND).toInt(), cached?.date)
            assertEquals("+79991234567", cached?.senderName)
            assertEquals("", cached?.senderPhotoUri)

            assertTrue(eventRecorder.refreshedMessages)
            assertTrue(eventRecorder.refreshedConversations)
        } finally {
            EventBus.getDefault().unregister(eventRecorder)
            executor.shutdownNow()
        }
    }

    @Test
    fun findExistingInboxSmsRespectsExcludedIdsAndNullCursor() {
        smsProvider.queryIds = listOf(SECOND_SMS_ID, FIRST_INSERTED_SMS_ID)

        val found = restorer.findExistingInboxSms(
            address = "+79991234567",
            body = "Hello",
            receivedAt = TEST_TIMESTAMP_MS,
            afterSmsId = 0L,
            excludedIds = setOf(SECOND_SMS_ID),
        )
        assertEquals(FIRST_INSERTED_SMS_ID, found)

        val allExcluded = restorer.findExistingInboxSms(
            address = "+79991234567",
            body = "Hello",
            receivedAt = TEST_TIMESTAMP_MS,
            afterSmsId = 0L,
            excludedIds = setOf(FIRST_INSERTED_SMS_ID, SECOND_SMS_ID),
        )
        assertEquals(0L, allExcluded)

        smsProvider.returnNullCursor = true
        val unavailable = restorer.findExistingInboxSms(
            address = "+79991234567",
            body = "Hello",
            receivedAt = TEST_TIMESTAMP_MS,
        )
        assertNull(unavailable)
    }

    private class FakeSmsContentProvider : ContentProvider() {
        var nextId: Long = FIRST_INSERTED_SMS_ID
        var lastInsertedValues: ContentValues? = null
        var queryIds: List<Long> = emptyList()
        var returnNullCursor: Boolean = false

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            lastInsertedValues = values?.let { ContentValues(it) }
            val id = nextId++
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            if (returnNullCursor) return null
            val cursor = MatrixCursor(arrayOf(Telephony.Sms._ID))
            queryIds.forEach { id -> cursor.addRow(arrayOf(id)) }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun getType(uri: Uri): String? = null
    }

    private class FakeThreadsContentProvider(var threadId: Long) : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cursor = MatrixCursor(arrayOf(Telephony.Threads._ID))
            if (threadId > 0L) {
                cursor.addRow(arrayOf(threadId))
            }
            return cursor
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun getType(uri: Uri): String? = null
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

    private class ThrowingContactsProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            throw SecurityException("READ_CONTACTS denied in test")
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun getType(uri: Uri): String? = null
    }

    companion object {
        private const val TEST_THREAD_ID = 17L
        private const val FIRST_INSERTED_SMS_ID = 101L
        private const val SECOND_SMS_ID = 102L
        private const val TEST_SUBSCRIPTION_ID = 3
        private const val TEST_TIMESTAMP_MS = 1_700_000_123_456L
        private const val MILLIS_PER_SECOND = 1000L
    }
}
