package org.fossify.messages.helpers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.PhoneLookup
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.SmsDeliveryPolicy.ContactStatus

object AntiBomberSettings {
    fun onSms(context: Context, address: String) = inspectSender(context, address).delivery()

    @JvmStatic
    fun inspectSender(context: Context, address: String): SmsDeliveryPolicy.Decision {
        val prefs = context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE).all
        val storedMode = prefs[FilterLog.KEY_DELIVERY_MODE] as? String
        val keepInHistory = prefs[FilterLog.KEY_KEEP_INTERCEPTED] as? Boolean
            ?: SmsDeliveryPolicy.isLegacyHistoryMode(storedMode)
        return SmsDeliveryPolicy.evaluate(
            prefs[FilterLog.KEY_SHIELD_ENABLED] == true,
            SmsDeliveryPolicy.readMode(storedMode),
            keepInHistory,
            prefs[FilterLog.KEY_ALLOW_LIST] as? String ?: "",
            prefs[FilterLog.KEY_BLOCK_LIST] as? String ?: "",
            address
        ) {
            if (prefs[FilterLog.KEY_ALLOW_CONTACTS] == false) ContactStatus.NOT_FOUND
            else phonebookStatus(context, address)
        }
    }

    private fun phonebookStatus(context: Context, address: String): ContactStatus {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ContactStatus.UNAVAILABLE
        }
        val uri = PhoneLookup.CONTENT_FILTER_URI.buildUpon().appendPath(address).build()
        return try {
            context.contentResolver.query(uri, arrayOf(PhoneLookup._ID), null, null, null)?.use { contacts ->
                if (contacts.moveToFirst()) ContactStatus.ALLOWED else ContactStatus.NOT_FOUND
            } ?: ContactStatus.UNAVAILABLE
        } catch (_: RuntimeException) {
            ContactStatus.UNAVAILABLE
        }
    }
}
