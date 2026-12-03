package com.defense.antibomber;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.defense.antibomber.data.AntiBomberRepository;

public final class FilterLog {
    public static final String PREFS_NAME = "AntiBomberPrefs";
    public static final String KEY_SHIELD_ENABLED = "strict_shield_enabled";
    public static final String KEY_DELIVERY_MODE = "strict_delivery_mode";
    public static final String KEY_KEEP_INTERCEPTED = "keep_intercepted";
    public static final String KEY_ALLOW_LIST = "allow_list";
    public static final String KEY_ALLOW_CONTACTS = "allow_phonebook";
    public static final String KEY_BLOCK_LIST = "block_list";
    static final String KEY_BLOCKED_COUNT = "blocked_count";
    static final String KEY_BLOCKED_LOG = "blocked_log_json";
    static final String ENTRY_ID = "entry_id";
    static final String ENTRY_ADDRESS = "address";
    static final String RESTORED_SMS_ID = "restored_sms_id";

    private static final String TAG = "AntiBomber";

    private FilterLog() { }

    public static void record(Context context, String sender, SmsDeliveryPolicy.Delivery decision) {
        record(context, sender, decision, null);
    }

    public static void record(Context context, String sender, SmsDeliveryPolicy.Delivery decision,
                              SmsDeliveryPolicy.Reason reason) {
        if (context == null || decision == null) return;
        try {
            AntiBomberRepository.getInstance(context).recordEvent(sender, decision, reason);
        } catch (RuntimeException e) {
            Log.w(TAG, "Не удалось обновить журнал фильтра", e);
        }
    }

    public static boolean storeInHistory(Context context, String sender, String body, String subject,
                                         long receivedAt, int subscriptionId) {
        return storeInHistory(context, sender, body, subject, receivedAt, subscriptionId, null);
    }

    public static boolean storeInHistory(Context context, String sender, String body, String subject,
                                         long receivedAt, int subscriptionId, SmsDeliveryPolicy.Reason reason) {
        if (context == null) return false;
        try {
            String safeBody = body != null ? body : "";
            String safeSubject = subject != null ? subject : "";
            return AntiBomberRepository.getInstance(context).storeIntercepted(
                    sender, safeBody, safeSubject, receivedAt, subscriptionId, reason);
        } catch (RuntimeException e) {
            Log.w(TAG, "Не удалось сохранить перехваченное СМС в журнал", e);
            return false;
        }
    }

    public static boolean restoreToInbox(Context context, String entryId) {
        if (context == null || entryId == null) return false;
        try {
            return AntiBomberRepository.getInstance(context).restoreToInbox(entryId);
        } catch (RuntimeException e) {
            Log.w(TAG, "Не удалось вернуть СМС во входящие", e);
            return false;
        }
    }

    public static synchronized void clear(SharedPreferences prefs) {
        if (prefs != null) {
            prefs.edit().putInt(KEY_BLOCKED_COUNT, 0).putString(KEY_BLOCKED_LOG, "[]").apply();
        }
        AntiBomberRepository.clearLogAsyncIfInitialized();
    }

    public static synchronized void migrateLog(SharedPreferences prefs) {
        // Одноразовая транзакционная миграция blocked_log_json выполняется в AntiBomberRepository.
    }
}
