package org.fossify.messages.helpers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.PhoneLookup
import android.util.Log
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.SmsDeliveryPolicy.ContactStatus
import com.defense.antibomber.data.AntiBomberRepository

object AntiBomberSettings {
    private const val TAG = "AntiBomber"

    fun onSms(context: Context, address: String): SmsDeliveryPolicy.Delivery =
        inspectSender(context, address).delivery()

    @JvmStatic
    fun inspectSender(context: Context, address: String): SmsDeliveryPolicy.Decision {
        return AntiBomberRepository.getInstance(context).evaluateIncoming(address) {
            phonebookStatus(context, address)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun phonebookStatus(context: Context, address: String): ContactStatus {
        if (address.isBlank()) return ContactStatus.NOT_FOUND
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ContactStatus.UNAVAILABLE
        }
        val uri = PhoneLookup.CONTENT_FILTER_URI.buildUpon().appendPath(address).build()
        return try {
            context.contentResolver.query(uri, arrayOf(PhoneLookup._ID), null, null, null)?.use { contacts ->
                if (contacts.moveToFirst()) ContactStatus.ALLOWED else ContactStatus.NOT_FOUND
            } ?: ContactStatus.UNAVAILABLE
        } catch (e: RuntimeException) {
            Log.w(TAG, "Не удалось проверить отправителя в контактах", e)
            ContactStatus.UNAVAILABLE
        }
    }
}
