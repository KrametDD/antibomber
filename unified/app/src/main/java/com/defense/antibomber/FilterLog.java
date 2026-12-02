package com.defense.antibomber;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.provider.Telephony.Sms;
import android.util.Log;

import org.fossify.messages.extensions.ContextKt;
import org.fossify.messages.helpers.ConstantsKt;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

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
    private static final String KEY_LOG_METADATA_ONLY = "log_metadata_only";
    private static final String RESTORE_AFTER_SMS_ID = "restore_after_sms_id";
    private static final int MAX_ENTRIES = 100;

    private FilterLog() { }

    public static void record(Context context, String sender, SmsDeliveryPolicy.Delivery decision) {
        append(context, sender, decision, null, "", System.currentTimeMillis(), -1);
    }

    public static boolean storeInHistory(Context context, String sender, String body, String subject,
                                         long receivedAt, int subscriptionId) {
        return append(context, sender, SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY, body, subject,
                receivedAt, subscriptionId);
    }

    private static synchronized boolean append(Context context, String sender,
                                               SmsDeliveryPolicy.Delivery decision, String body,
                                               String subject, long receivedAt, int subscriptionId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        migrateLog(prefs);
        String previousLog = prefs.getString(KEY_BLOCKED_LOG, "[]");
        int previousCount = prefs.getInt(KEY_BLOCKED_COUNT, 0);
        try {
            JSONArray previous = new JSONArray(previousLog);
            JSONArray entries = new JSONArray();
            String time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(receivedAt));
            JSONObject item = new JSONObject().put("sender", maskDigits(sender))
                    .put("reason", decision.name()).put("time", time);
            if (body != null) {
                item.put(ENTRY_ID, UUID.randomUUID().toString()).put(ENTRY_ADDRESS, sender)
                        .put("body", body).put("subject", subject).put("received_at", receivedAt)
                        .put("subscription_id", subscriptionId);
            }
            entries.put(item);
            for (int i = 0; i < Math.min(previous.length(), MAX_ENTRIES - 1); i++) {
                JSONObject entry = previous.optJSONObject(i);
                if (entry != null) entries.put(entry);
            }
            SharedPreferences.Editor update = prefs.edit().putInt(KEY_BLOCKED_COUNT, previousCount + 1)
                    .putString(KEY_BLOCKED_LOG, entries.toString());
            if (body == null) {
                update.apply();
                return true;
            }

            // The receiver can skip the inbox once the only copy has been written to disk.
            if (update.commit()) return true;
            prefs.edit().putInt(KEY_BLOCKED_COUNT, previousCount)
                    .putString(KEY_BLOCKED_LOG, previousLog).apply();
        } catch (JSONException e) {
            Log.w("AntiBomber", "Не удалось обновить журнал фильтра");
        }
        return false;
    }

    static synchronized boolean restoreToInbox(Context context, String entryId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String previousLog = prefs.getString(KEY_BLOCKED_LOG, "[]");
        try {
            JSONArray entries = new JSONArray(previousLog);
            JSONObject entry = null;
            Set<Long> restoredIds = new HashSet<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject candidate = entries.optJSONObject(i);
                if (candidate == null) continue;
                if (entryId.equals(candidate.optString(ENTRY_ID))) entry = candidate;
                long restoredId = candidate.optLong(RESTORED_SMS_ID);
                if (restoredId > 0) restoredIds.add(restoredId);
            }
            if (entry == null) return false;
            if (entry.optLong(RESTORED_SMS_ID) > 0) return true;

            String address = entry.getString(ENTRY_ADDRESS);
            String body = entry.getString("body");
            long receivedAt = entry.getLong("received_at");
            long threadId = ContextKt.getThreadId(context, address);
            if (threadId <= 0) return false;

            long inboxId = 0;
            if (entry.has(RESTORE_AFTER_SMS_ID)) {
                // Recover an insertion that completed before the history entry could be updated.
                inboxId = findInboxSms(context, address, body, receivedAt, threadId,
                        entry.getLong(RESTORE_AFTER_SMS_ID), restoredIds);
            } else {
                long previousId = findInboxSms(context, address, body, receivedAt, threadId,
                        0L, Collections.emptySet());
                entry.put(RESTORE_AFTER_SMS_ID, previousId);
                if (!prefs.edit().putString(KEY_BLOCKED_LOG, entries.toString()).commit()) {
                    prefs.edit().putString(KEY_BLOCKED_LOG, previousLog).apply();
                    return false;
                }
            }

            if (inboxId <= 0) {
                inboxId = ContextKt.insertNewSMS(context, address, entry.optString("subject"), body,
                        receivedAt, 1, threadId, Sms.MESSAGE_TYPE_INBOX, entry.optInt("subscription_id", -1));
                if (inboxId <= 0) return false;
            }

            entry.put(RESTORED_SMS_ID, inboxId);
            entry.remove(RESTORE_AFTER_SMS_ID);
            entry.remove("subject");
            entry.remove("received_at");
            entry.remove("subscription_id");
            prefs.edit().putString(KEY_BLOCKED_LOG, entries.toString()).apply();
            refreshInbox(context, threadId);
            return true;
        } catch (JSONException | RuntimeException e) {
            Log.w("AntiBomber", "Не удалось вернуть СМС во входящие");
            return false;
        }
    }

    private static long findInboxSms(Context context, String address, String body, long date,
                                     long threadId, long afterId, Set<Long> restoredIds) {
        String selection = Sms.ADDRESS + " = ? AND " + Sms.BODY + " = ? AND " + Sms.DATE
                + " = ? AND " + Sms.THREAD_ID + " = ? AND " + Sms._ID + " > ?";
        String[] args = {address, body, Long.toString(date), Long.toString(threadId), Long.toString(afterId)};
        try (Cursor cursor = context.getContentResolver().query(Sms.Inbox.CONTENT_URI, new String[]{Sms._ID},
                selection, args, Sms._ID + " DESC")) {
            if (cursor == null) throw new IllegalStateException("SMS provider unavailable");
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                if (!restoredIds.contains(id)) return id;
            }
            return 0L;
        }
    }

    private static void refreshInbox(Context context, long threadId) {
        try {
            if (ContextKt.shouldUnarchive(context)) ContextKt.updateConversationArchivedStatus(context, threadId, false);
        } catch (RuntimeException e) {
            Log.w("AntiBomber", "Не удалось обновить состояние переписки");
        }
        ConstantsKt.refreshMessages();
        ConstantsKt.refreshConversations();
    }

    static synchronized void clear(SharedPreferences prefs) {
        prefs.edit().putInt(KEY_BLOCKED_COUNT, 0).putString(KEY_BLOCKED_LOG, "[]").apply();
    }

    static synchronized void migrateLog(SharedPreferences prefs) {
        if (prefs.getBoolean(KEY_LOG_METADATA_ONLY, false)) return;
        JSONArray cleaned = new JSONArray();
        try {
            JSONArray previous = new JSONArray(prefs.getString(KEY_BLOCKED_LOG, "[]"));
            for (int i = 0; i < Math.min(previous.length(), MAX_ENTRIES); i++) {
                JSONObject entry = previous.optJSONObject(i);
                if (entry == null) continue;
                cleaned.put(new JSONObject().put("sender", maskDigits(entry.optString("sender", "")))
                        .put("time", entry.optString("time", "")));
            }
        } catch (JSONException e) {
            Log.w("AntiBomber", "Старый журнал не удалось прочитать");
        }
        prefs.edit().putString(KEY_BLOCKED_LOG, cleaned.toString())
                .putBoolean(KEY_LOG_METADATA_ONLY, true).apply();
    }

    private static String maskDigits(String sender) {
        return sender.replaceAll("\\p{Nd}{4,}", "••••");
    }
}
