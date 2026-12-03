package com.defense.antibomber.data

import android.content.Context
import android.provider.Telephony
import android.util.Log
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.SimpleContact
import org.fossify.messages.extensions.getConversations
import org.fossify.messages.extensions.getNameFromAddress
import org.fossify.messages.extensions.getThreadId
import org.fossify.messages.extensions.insertNewSMS
import org.fossify.messages.extensions.insertOrUpdateConversation
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.extensions.shouldUnarchive
import org.fossify.messages.extensions.updateConversationArchivedStatus
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.models.Message

class AndroidSmsInboxRestorer(context: Context) : SmsInboxRestorer {
    private val appContext: Context = context.applicationContext ?: context

    override fun findExistingInboxSms(
        address: String,
        body: String,
        receivedAt: Long,
        afterSmsId: Long,
        excludedIds: Set<Long>,
    ): Long? {
        if (address.isBlank()) return null

        val threadId = appContext.getThreadId(address)
        if (threadId <= 0L) return null

        val selection = "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.BODY} = ? " +
            "AND ${Telephony.Sms.DATE} = ? AND ${Telephony.Sms.THREAD_ID} = ? " +
            "AND ${Telephony.Sms._ID} > ?"
        val selectionArgs = arrayOf(
            address,
            body,
            receivedAt.toString(),
            threadId.toString(),
            afterSmsId.toString(),
        )

        return runCatching {
            val cursor = appContext.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                selection,
                selectionArgs,
                "${Telephony.Sms._ID} DESC",
            )
            if (cursor == null) {
                Log.w(TAG, "SMS provider returned null cursor while looking up restored SMS")
                return@runCatching null
            }
            cursor.use {
                while (it.moveToNext()) {
                    val id = it.getLong(0)
                    if (!excludedIds.contains(id)) {
                        return@runCatching id
                    }
                }
                0L
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to query SMS inbox for existing restored message", error)
        }.getOrNull()
    }

    override fun insertUnreadAndSyncInbox(
        address: String,
        body: String,
        subject: String,
        receivedAt: Long,
        subscriptionId: Int,
    ): Long? {
        if (address.isBlank()) return null

        val threadId = appContext.getThreadId(address)
        if (threadId <= 0L) return null

        val newMessageId = runCatching {
            appContext.insertNewSMS(
                address = address,
                subject = subject,
                body = body,
                date = receivedAt,
                read = SMS_UNREAD,
                threadId = threadId,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subscriptionId = subscriptionId,
            )
        }.onFailure { error ->
            Log.w(TAG, "Failed to insert restored SMS into telephony provider", error)
        }.getOrDefault(0L)
        if (newMessageId <= 0L) return null

        syncInboxCache(
            messageId = newMessageId,
            address = address,
            body = body,
            receivedAt = receivedAt,
            threadId = threadId,
            subscriptionId = subscriptionId,
        )
        return newMessageId
    }

    override fun syncExistingInboxSms(
        smsId: Long,
        address: String,
        body: String,
        receivedAt: Long,
        subscriptionId: Int,
    ) {
        if (smsId <= 0L || address.isBlank()) return

        val threadId = appContext.getThreadId(address)
        if (threadId <= 0L) return

        syncInboxCache(
            messageId = smsId,
            address = address,
            body = body,
            receivedAt = receivedAt,
            threadId = threadId,
            subscriptionId = subscriptionId,
        )
    }

    private fun syncInboxCache(
        messageId: Long,
        address: String,
        body: String,
        receivedAt: Long,
        threadId: Long,
        subscriptionId: Int,
    ) {
        runCatching {
            appContext.getConversations(threadId).firstOrNull()?.let { conversation ->
                appContext.insertOrUpdateConversation(conversation)
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to sync Fossify conversation cache for thread $threadId", error)
        }

        val photoUri = resolvePhotoUri(address)
        val senderName = resolveSenderName(address)

        val participant = SimpleContact(
            rawId = 0,
            contactId = 0,
            name = senderName,
            photoUri = photoUri,
            phoneNumbers = arrayListOf(
                PhoneNumber(value = address, type = 0, label = "", normalizedNumber = address),
            ),
            birthdays = ArrayList(),
            anniversaries = ArrayList(),
        )

        val message = Message(
            id = messageId,
            body = body,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            status = Telephony.Sms.STATUS_NONE,
            participants = arrayListOf(participant),
            date = (receivedAt / MILLIS_PER_SECOND).toInt(),
            read = false,
            threadId = threadId,
            isMMS = false,
            attachment = null,
            senderPhoneNumber = address,
            senderName = senderName,
            senderPhotoUri = photoUri,
            subscriptionId = subscriptionId,
        )

        runCatching {
            appContext.messagesDB.insertOrUpdate(message)
        }.onFailure { error ->
            Log.w(TAG, "Failed to sync Fossify message cache for message $messageId", error)
        }

        runCatching {
            if (appContext.shouldUnarchive()) {
                appContext.updateConversationArchivedStatus(threadId, false)
            }
        }.onFailure { error ->
            Log.w(TAG, "Failed to update conversation archived status for thread $threadId", error)
        }

        runCatching {
            refreshMessages()
            refreshConversations()
        }.onFailure { error ->
            Log.w(TAG, "Failed to post inbox refresh events for thread $threadId", error)
        }
    }

    private fun resolvePhotoUri(address: String): String {
        return runCatching {
            SimpleContactsHelper(appContext).getPhotoUriFromPhoneNumber(address)
        }.onFailure { error ->
            Log.w(TAG, "Failed to resolve contact photo for restored SMS", error)
        }.getOrDefault("")
    }

    private fun resolveSenderName(address: String): String {
        return runCatching {
            appContext.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true).use { cursor ->
                appContext.getNameFromAddress(address, cursor)
            }.ifBlank { address }
        }.onFailure { error ->
            Log.w(TAG, "Failed to resolve contact name for restored SMS", error)
        }.getOrDefault(address)
    }

    companion object {
        private const val TAG = "AntiBomber"
        private const val SMS_UNREAD = 0
        private const val MILLIS_PER_SECOND = 1000L
    }
}
