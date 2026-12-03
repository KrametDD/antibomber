package org.fossify.messages.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SmsDeliveryPolicy.Delivery
import com.defense.antibomber.SmsDeliveryPolicy.Reason
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.helpers.ContactLookupResult
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.SimpleContact
import org.fossify.messages.extensions.getConversations
import org.fossify.messages.extensions.getNameFromAddress
import org.fossify.messages.extensions.getNotificationBitmap
import org.fossify.messages.extensions.getThreadId
import org.fossify.messages.extensions.insertNewSMS
import org.fossify.messages.extensions.insertOrUpdateConversation
import org.fossify.messages.extensions.messagesDB
import org.fossify.messages.extensions.shouldUnarchive
import org.fossify.messages.extensions.showReceivedMessageNotification
import org.fossify.messages.extensions.updateConversationArchivedStatus
import org.fossify.messages.helpers.AntiBomberSettings
import org.fossify.messages.helpers.ReceiverUtils.isMessageFilteredOut
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.models.Message

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val appContext = context.applicationContext ?: context

        ensureBackgroundThread {
            try {
                handleSmsIntent(appContext, intent)
            } finally {
                pending?.finish()
            }
        }
    }

    internal fun handleSmsIntent(appContext: Context, intent: Intent) {
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (parts.isEmpty()) return

        val address = parts.firstNotNullOfOrNull { it.originatingAddress?.takeIf(String::isNotBlank) }.orEmpty()
        val body = buildString { parts.forEach { append(it.messageBody.orEmpty()) } }
        val subject = parts.last().pseudoSubject.orEmpty()
        val subscriptionId = intent.getIntExtra("subscription", -1)
        val status = parts.last().status
        processIncomingSms(
            appContext = appContext,
            sms = IncomingSms(
                address = address,
                body = body,
                subject = subject,
                date = System.currentTimeMillis(),
                subscriptionId = subscriptionId,
                status = status,
            ),
        )
    }

    internal fun processIncomingSms(
        appContext: Context,
        address: String,
        body: String,
        subject: String = "",
        date: Long = System.currentTimeMillis(),
        subscriptionId: Int = -1,
        status: Int = Telephony.Sms.STATUS_NONE,
    ) {
        processIncomingSms(
            appContext = appContext,
            sms = IncomingSms(
                address = address,
                body = body,
                subject = subject,
                date = date,
                subscriptionId = subscriptionId,
                status = status,
            ),
        )
    }

    private fun processIncomingSms(appContext: Context, sms: IncomingSms) {
        val decision = AntiBomberSettings.inspectSender(appContext, sms.address)
        val delivery = decision.delivery()
        val reason = decision.reason()

        when (delivery) {
            Delivery.DISCARD -> {
                FilterLog.record(appContext, sms.address, delivery, reason)
            }

            Delivery.NORMAL -> {
                if (sms.address.isBlank() || isFilteredByFossify(appContext, sms.address, sms.body)) return
                deliverToInbox(appContext, sms, showNotification = true)
            }

            Delivery.ALWAYS_ALLOW -> {
                deliverToInbox(appContext, sms, showNotification = true)
            }

            Delivery.STORE_IN_HISTORY -> {
                val stored = FilterLog.storeInHistory(
                    appContext,
                    sms.address,
                    sms.body,
                    sms.subject,
                    sms.date,
                    sms.subscriptionId,
                    reason,
                )
                if (!stored && sms.address.isNotBlank()) {
                    deliverSilently(appContext, sms, reason, quarantineOnInvalidThread = false)
                }
            }

            Delivery.STORE_WITHOUT_ALERT -> {
                deliverSilently(appContext, sms, reason, quarantineOnInvalidThread = true)
            }
        }
    }

    private fun isFilteredByFossify(appContext: Context, address: String, body: String): Boolean {
        if (isMessageFilteredOut(appContext, body)) return true
        if (appContext.isNumberBlocked(address)) return true
        if (appContext.baseConfig.blockUnknownNumbers) {
            val privateCursor =
                appContext.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
            val result = SimpleContactsHelper(appContext).existsSync(address, privateCursor)
            if (result == ContactLookupResult.NotFound) return true
        }
        return false
    }

    private fun deliverToInbox(appContext: Context, sms: IncomingSms, showNotification: Boolean) {
        val threadId = appContext.getThreadId(sms.address)
        handleMessageSync(
            context = appContext,
            address = sms.address,
            subject = sms.subject,
            body = sms.body,
            date = sms.date,
            threadId = threadId,
            subscriptionId = sms.subscriptionId,
            status = sms.status,
            showNotification = showNotification,
        )
    }

    private fun deliverSilently(
        appContext: Context,
        sms: IncomingSms,
        reason: Reason,
        quarantineOnInvalidThread: Boolean,
    ) {
        val threadId = if (sms.address.isBlank()) 0L else appContext.getThreadId(sms.address)
        if (sms.address.isBlank() || threadId <= 0L) {
            if (quarantineOnInvalidThread) {
                FilterLog.storeInHistory(
                    appContext,
                    sms.address,
                    sms.body,
                    sms.subject,
                    sms.date,
                    sms.subscriptionId,
                    reason,
                )
            }
            return
        }
        handleMessageSync(
            context = appContext,
            address = sms.address,
            subject = sms.subject,
            body = sms.body,
            date = sms.date,
            threadId = threadId,
            subscriptionId = sms.subscriptionId,
            status = sms.status,
            showNotification = false,
        )
        FilterLog.record(appContext, sms.address, Delivery.STORE_WITHOUT_ALERT, reason)
    }

    private data class IncomingSms(
        val address: String,
        val body: String,
        val subject: String,
        val date: Long,
        val subscriptionId: Int,
        val status: Int,
    )

    private fun handleMessageSync(
        context: Context,
        address: String,
        subject: String,
        body: String,
        date: Long,
        read: Int = 0,
        threadId: Long,
        type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
        subscriptionId: Int,
        status: Int,
        showNotification: Boolean
    ) {
        val photoUri = SimpleContactsHelper(context).getPhotoUriFromPhoneNumber(address)

        val newMessageId = context.insertNewSMS(
            address = address,
            subject = subject,
            body = body,
            date = date,
            read = read,
            threadId = threadId,
            type = type,
            subscriptionId = subscriptionId
        )

        context.getConversations(threadId).firstOrNull()?.let { conv ->
            runCatching { context.insertOrUpdateConversation(conv) }
        }

        val senderName = context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true).use {
            context.getNameFromAddress(address, it)
        }

        val participant = SimpleContact(
            rawId = 0,
            contactId = 0,
            name = senderName,
            photoUri = photoUri,
            phoneNumbers = arrayListOf(PhoneNumber(value = address, type = 0, label = "", normalizedNumber = address)),
            birthdays = ArrayList(),
            anniversaries = ArrayList()
        )

        val message = Message(
            id = newMessageId,
            body = body,
            type = type,
            status = status,
            participants = arrayListOf(participant),
            date = (date / 1000).toInt(),
            read = false,
            threadId = threadId,
            isMMS = false,
            attachment = null,
            senderPhoneNumber = address,
            senderName = senderName,
            senderPhotoUri = photoUri,
            subscriptionId = subscriptionId
        )

        context.messagesDB.insertOrUpdate(message)

        if (context.shouldUnarchive()) {
            context.updateConversationArchivedStatus(threadId, false)
        }

        refreshMessages()
        refreshConversations()
        if (showNotification) {
            context.showReceivedMessageNotification(
                messageId = newMessageId,
                isMms = false,
                address = address,
                senderName = senderName,
                body = body,
                threadId = threadId,
                bitmap = context.getNotificationBitmap(photoUri)
            )
        }
    }
}
