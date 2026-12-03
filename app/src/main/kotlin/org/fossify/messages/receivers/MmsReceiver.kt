package org.fossify.messages.receivers

import android.content.Context
import android.net.Uri
import android.util.Log
import com.bumptech.glide.Glide
import com.defense.antibomber.SmsDeliveryPolicy.Delivery
import com.defense.antibomber.data.AntiBomberRepository
import com.klinker.android.send_message.MmsReceivedReceiver
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.ContactLookupResult
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.messages.R
import org.fossify.messages.extensions.getConversations
import org.fossify.messages.extensions.getLatestMMS
import org.fossify.messages.extensions.getMMS
import org.fossify.messages.extensions.getNameFromAddress
import org.fossify.messages.extensions.insertOrUpdateConversation
import org.fossify.messages.extensions.shouldUnarchive
import org.fossify.messages.extensions.showReceivedMessageNotification
import org.fossify.messages.extensions.updateConversationArchivedStatus
import org.fossify.messages.helpers.AntiBomberSettings
import org.fossify.messages.helpers.ReceiverUtils.isMessageFilteredOut
import org.fossify.messages.helpers.refreshConversations
import org.fossify.messages.helpers.refreshMessages
import org.fossify.messages.models.Message

class MmsReceiver : MmsReceivedReceiver() {

    override fun isAddressBlocked(context: Context, address: String): Boolean {
        val appContext = context.applicationContext ?: context
        val decision = AntiBomberSettings.inspectSender(appContext, address)
        return when (decision.delivery()) {
            Delivery.DISCARD, Delivery.STORE_IN_HISTORY -> {
                AntiBomberRepository.getInstance(appContext).recordEvent(
                    senderRaw = address,
                    decision = decision.delivery(),
                    reason = decision.reason(),
                )
                true
            }

            Delivery.ALWAYS_ALLOW, Delivery.STORE_WITHOUT_ALERT -> false

            Delivery.NORMAL -> isBlockedByFossify(context, address)
        }
    }

    override fun isContentBlocked(context: Context, content: String): Boolean {
        val appContext = context.applicationContext ?: context
        if (AntiBomberRepository.getInstance(appContext).isShieldEnabled()) {
            return false
        }
        return isMessageFilteredOut(context, content)
    }

    override fun onMessageReceived(context: Context, messageUri: Uri?) {
        val mms = if (messageUri != null) {
            context.getMMS(messageUri)
        } else {
            context.getLatestMMS()
        } ?: return

        val address = mms.getSender()?.phoneNumbers?.firstOrNull()?.normalizedNumber ?: mms.senderPhoneNumber
        val size = context.resources.getDimension(R.dimen.notification_large_icon_size).toInt()
        ensureBackgroundThread {
            handleMmsMessage(context, mms, size, address)
        }
    }

    override fun onError(context: Context, error: String) {
        context.showErrorToast(context.getString(R.string.couldnt_download_mms))
    }

    internal fun handleMmsMessage(
        context: Context,
        mms: Message,
        size: Int,
        address: String,
    ) {
        val appContext = context.applicationContext ?: context
        val decision = AntiBomberSettings.inspectSender(appContext, address)
        val delivery = decision.delivery()
        val notify = delivery == Delivery.NORMAL || delivery == Delivery.ALWAYS_ALLOW

        if (notify) {
            showMmsNotification(context, mms, size, address)
        } else {
            AntiBomberRepository.getInstance(appContext).recordEvent(
                senderRaw = address,
                decision = Delivery.STORE_WITHOUT_ALERT,
                reason = decision.reason(),
            )
        }

        context.getConversations(mms.threadId).firstOrNull()?.let { conversation ->
            runCatching { context.insertOrUpdateConversation(conversation) }
        }
        if (context.shouldUnarchive()) {
            context.updateConversationArchivedStatus(mms.threadId, false)
        }
        refreshMessages()
        refreshConversations()
    }

    private fun isBlockedByFossify(context: Context, address: String): Boolean {
        if (context.isNumberBlocked(address)) return true
        if (context.baseConfig.blockUnknownNumbers) {
            val privateCursor = context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
            val result = SimpleContactsHelper(context).existsSync(address, privateCursor)
            return result == ContactLookupResult.NotFound
        }
        return false
    }

    private fun showMmsNotification(
        context: Context,
        mms: Message,
        size: Int,
        address: String,
    ) {
        val glideBitmap = try {
            Glide.with(context)
                .asBitmap()
                .load(mms.attachment!!.attachments.first().getUri())
                .centerCrop()
                .into(size, size)
                .get()
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось загрузить превью MMS", e)
            null
        }

        val senderName = context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true).use {
            context.getNameFromAddress(address, it)
        }

        context.showReceivedMessageNotification(
            messageId = mms.id,
            isMms = true,
            address = address,
            senderName = senderName,
            body = mms.body,
            threadId = mms.threadId,
            bitmap = glideBitmap,
        )
    }

    companion object {
        private const val TAG = "AntiBomber"
    }
}
