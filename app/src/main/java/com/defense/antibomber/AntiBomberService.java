package com.defense.antibomber;

import android.app.Notification;
import android.app.Person;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Build;
import android.os.Parcelable;
import android.os.SystemClock;
import android.provider.Telephony;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class AntiBomberService extends NotificationListenerService {

    private static final String TAG = "AntiBomberService";
    public static final String PREFS_NAME = "AntiBomberPrefs";
    public static final String KEY_SHIELD_ENABLED = "shield_enabled";
    public static final String KEY_BLOCKED_COUNT = "blocked_count";
    public static final String KEY_BLOCKED_LOG = "blocked_log_json";
    static final String KEY_ALLOW_LIST = "allow_list";
    static final String KEY_BLOCK_LIST = "block_list";
    private static final String KEY_LOG_METADATA_ONLY = "log_metadata_only";
    private static final SpamAnalyzer analyzer = new SpamAnalyzer();
    // Both the listener service and the settings screen run on the app's main thread.
    static final Set<Runnable> connectionListeners = new LinkedHashSet<>();
    static final long PAUSE_MS = 120_000;
    static boolean connected;
    static long pauseUntil;

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        migrateLog(getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE));
        connected = true;
        connectionListeners.forEach(Runnable::run);
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        connected = false;
        resetFilter();
        connectionListeners.forEach(Runnable::run);
    }

    static void resetFilter() {
        analyzer.reset();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long now = SystemClock.elapsedRealtime();
        if (!prefs.getBoolean(KEY_SHIELD_ENABLED, true)) return;

        String smsPackage = Telephony.Sms.getDefaultSmsPackage(this);
        if (!sbn.getPackageName().equals(smsPackage)) return;

        Notification notification = sbn.getNotification();
        if (notification == null || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;

        Bundle extras = notification.extras;
        if (extras == null || extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)) return;

        // Извлекаем заголовок (обычно отправитель СМС) и текст сообщения
        CharSequence titleSeq = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textSeq = extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigTextSeq = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);

        String sender = titleSeq != null ? titleSeq.toString() : "";
        String address = "";
        String body = bigTextSeq != null && bigTextSeq.length() > 0 ? bigTextSeq.toString()
                : (textSeq != null ? textSeq.toString() : "");
        if (Build.VERSION.SDK_INT >= 30) {
            Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (messages != null && messages.length > 0) {
                List<Notification.MessagingStyle.Message> entries =
                        Notification.MessagingStyle.Message.getMessagesFromBundleArray(messages);
                if (entries.isEmpty()) return;
                Notification.MessagingStyle.Message newest = entries.get(0);
                for (Notification.MessagingStyle.Message message : entries) {
                    if (message.getTimestamp() >= newest.getTimestamp()) newest = message;
                }
                Person person = newest.getSenderPerson();
                if (person == null) return; // MessagingStyle uses null for an outgoing message.
                if (person.getName() != null && person.getName().length() > 0) {
                    sender = person.getName().toString();
                }
                String uri = person.getUri();
                if (uri != null && uri.startsWith("tel:")) address = uri.substring(4);
                body = newest.getText() == null ? "" : newest.getText().toString();
            }
        }
        Set<String> allowed = SpamAnalyzer.parseSenders(prefs.getString(KEY_ALLOW_LIST, ""));
        Set<String> blocked = SpamAnalyzer.parseSenders(prefs.getString(KEY_BLOCK_LIST, ""));
        SpamAnalyzer.Decision decision = analyzer.classify(sender, address, body, allowed, blocked,
                now >= pauseUntil, now);
        if (decision == SpamAnalyzer.Decision.PASS) return;

        cancelNotification(sbn.getKey());
        if (decision != SpamAnalyzer.Decision.HIDE_DUPLICATE) saveBlockedMessage(prefs, sender, decision);
    }

    private void saveBlockedMessage(SharedPreferences prefs, String sender, SpamAnalyzer.Decision decision) {
        try {
            int currentCount = prefs.getInt(KEY_BLOCKED_COUNT, 0) + 1;
            String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());

            String rawLog = prefs.getString(KEY_BLOCKED_LOG, "[]");
            JSONArray logArray = new JSONArray(rawLog);

            JSONObject item = new JSONObject();
            item.put("sender", maskDigits(sender));
            item.put("reason", decision.name());
            item.put("time", time);

            // Добавляем в начало списка (последние сверху), храним до 100 записей
            JSONArray newArray = new JSONArray();
            newArray.put(item);
            for (int i = 0; i < Math.min(logArray.length(), 99); i++) {
                newArray.put(logArray.getJSONObject(i));
            }

            prefs.edit()
                    .putInt(KEY_BLOCKED_COUNT, currentCount)
                    .putString(KEY_BLOCKED_LOG, newArray.toString())
                    .apply();

        } catch (JSONException e) {
            Log.e(TAG, "Не удалось сохранить запись в журнал");
        }
    }

    static void migrateLog(SharedPreferences prefs) {
        if (prefs.getBoolean(KEY_LOG_METADATA_ONLY, false)) return;
        JSONArray cleaned = new JSONArray();
        try {
            JSONArray old = new JSONArray(prefs.getString(KEY_BLOCKED_LOG, "[]"));
            for (int i = 0; i < Math.min(old.length(), 100); i++) {
                JSONObject item = old.optJSONObject(i);
                if (item == null) continue;
                JSONObject entry = new JSONObject();
                entry.put("sender", maskDigits(item.optString("sender", "")));
                entry.put("time", item.optString("time", ""));
                cleaned.put(entry);
            }
        } catch (JSONException e) {
            Log.w(TAG, "Старый журнал не удалось прочитать");
        }
        prefs.edit().putString(KEY_BLOCKED_LOG, cleaned.toString())
                .putBoolean(KEY_LOG_METADATA_ONLY, true).apply();
    }

    private static String maskDigits(String sender) {
        return sender.replaceAll("\\p{Nd}{4,}", "••••");
    }
}
