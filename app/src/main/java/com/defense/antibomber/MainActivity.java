package com.defense.antibomber;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.provider.Telephony;
import android.text.InputType;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private TextView tvShieldStatus;
    private TextView tvShieldDesc;
    private Switch switchShield;
    private TextView tvBlockedCount;
    private LinearLayout layoutPermissionWarning;
    private Button btnGrantPermission;
    private Button btnClearLog;
    private Button btnPause;
    private ListView listBlockedLog;
    private TextView tvEmptyLog;

    private SharedPreferences prefs;
    private final List<BlockedLogItem> logItems = new ArrayList<>();
    private LogAdapter adapter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshShield = this::updateShieldUI;
    private final SharedPreferences.OnSharedPreferenceChangeListener logChanged = (preferences, key) -> {
        if (AntiBomberService.KEY_BLOCKED_LOG.equals(key)) refreshData();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(AntiBomberService.PREFS_NAME, Context.MODE_PRIVATE);
        AntiBomberService.migrateLog(prefs);

        initViews();
        setupListeners();
    }

    private void initViews() {
        tvShieldStatus = findViewById(R.id.tvShieldStatus);
        tvShieldDesc = findViewById(R.id.tvShieldDesc);
        switchShield = findViewById(R.id.switchShield);
        tvBlockedCount = findViewById(R.id.tvBlockedCount);
        layoutPermissionWarning = findViewById(R.id.layoutPermissionWarning);
        btnGrantPermission = findViewById(R.id.btnGrantPermission);
        btnClearLog = findViewById(R.id.btnClearLog);
        btnPause = findViewById(R.id.btnPause);
        listBlockedLog = findViewById(R.id.listBlockedLog);
        tvEmptyLog = findViewById(R.id.tvEmptyLog);

        adapter = new LogAdapter(this, logItems);
        listBlockedLog.setAdapter(adapter);

        boolean isShieldEnabled = prefs.getBoolean(AntiBomberService.KEY_SHIELD_ENABLED, true);
        switchShield.setChecked(isShieldEnabled);
    }

    private void setupListeners() {
        switchShield.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit().putBoolean(AntiBomberService.KEY_SHIELD_ENABLED, isChecked).apply();
            AntiBomberService.pauseUntil = 0;
            AntiBomberService.resetFilter();
            updateShieldUI();
        });

        findViewById(R.id.btnSenderLists).setOnClickListener(v -> editSenderLists());
        btnPause.setOnClickListener(v -> {
            long now = SystemClock.elapsedRealtime();
            AntiBomberService.pauseUntil = AntiBomberService.pauseUntil > now
                    ? 0 : now + AntiBomberService.PAUSE_MS;
            AntiBomberService.resetFilter();
            updateShieldUI();
        });

        btnGrantPermission.setOnClickListener(v -> {
            Intent intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            startActivity(intent);
        });

        btnClearLog.setOnClickListener(v -> {
            prefs.edit()
                    .putInt(AntiBomberService.KEY_BLOCKED_COUNT, 0)
                    .putString(AntiBomberService.KEY_BLOCKED_LOG, "[]")
                    .apply();
            refreshData();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        AntiBomberService.connectionListeners.add(refreshShield);
        prefs.registerOnSharedPreferenceChangeListener(logChanged);
        updateShieldUI();
        refreshData();
    }

    @Override
    protected void onPause() {
        AntiBomberService.connectionListeners.remove(refreshShield);
        prefs.unregisterOnSharedPreferenceChangeListener(logChanged);
        handler.removeCallbacks(refreshShield);
        super.onPause();
    }

    private boolean isNotificationServiceEnabled() {
        ComponentName service = new ComponentName(this, AntiBomberService.class);
        final String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (!TextUtils.isEmpty(flat)) {
            final String[] names = flat.split(":");
            for (String name : names) {
                final ComponentName cn = ComponentName.unflattenFromString(name);
                if (service.equals(cn)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void updateShieldUI() {
        boolean permitted = isNotificationServiceEnabled();
        boolean enabled = switchShield.isChecked();
        boolean connected = permitted && AntiBomberService.connected;
        boolean smsConfigured = connected && Telephony.Sms.getDefaultSmsPackage(this) != null;
        long pauseRemaining = AntiBomberService.pauseUntil - SystemClock.elapsedRealtime();
        boolean paused = pauseRemaining > 0;
        handler.removeCallbacks(refreshShield);
        if (paused) handler.postDelayed(refreshShield, pauseRemaining);
        layoutPermissionWarning.setVisibility(permitted ? View.GONE : View.VISIBLE);
        btnPause.setEnabled(enabled && smsConfigured);
        btnPause.setText(paused ? R.string.resume_filter : R.string.pause_filter);

        int status;
        int description;
        if (!enabled) {
            status = R.string.shield_inactive;
            description = R.string.shield_desc_inactive;
        } else if (!permitted) {
            status = R.string.shield_no_access;
            description = R.string.perm_warning;
        } else if (!connected) {
            status = R.string.shield_connecting;
            description = R.string.shield_desc_connecting;
        } else if (!smsConfigured) {
            status = R.string.shield_no_sms;
            description = R.string.shield_desc_no_sms;
        } else if (paused) {
            status = R.string.shield_paused;
            description = R.string.shield_desc_paused;
        } else {
            status = R.string.shield_active;
            description = R.string.shield_desc_active;
        }
        int color = status == R.string.shield_active ? R.color.shield_green : R.color.shield_red;
        tvShieldStatus.setText(status);
        tvShieldStatus.setTextColor(getColor(color));
        tvShieldDesc.setText(description);
    }

    private void editSenderLists() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout fields = new LinearLayout(this);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        fields.setPadding(padding, 0, padding, 0);
        fields.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(fields);
        EditText allowed = addListField(fields, R.string.allow_list, AntiBomberService.KEY_ALLOW_LIST);
        EditText blocked = addListField(fields, R.string.block_list, AntiBomberService.KEY_BLOCK_LIST);
        new AlertDialog.Builder(this)
                .setTitle(R.string.sender_lists)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.save_lists, (dialog, which) -> {
                    prefs.edit()
                            .putString(AntiBomberService.KEY_ALLOW_LIST, allowed.getText().toString())
                            .putString(AntiBomberService.KEY_BLOCK_LIST, blocked.getText().toString())
                            .apply();
                    AntiBomberService.resetFilter();
                })
                .show();
    }

    private EditText addListField(LinearLayout fields, int labelId, String key) {
        TextView label = new TextView(this);
        label.setText(labelId);
        fields.addView(label);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setMinLines(2);
        field.setHint(R.string.sender_hint);
        field.setText(prefs.getString(key, ""));
        fields.addView(field);
        return field;
    }

    private void refreshData() {
        int blockedCount = prefs.getInt(AntiBomberService.KEY_BLOCKED_COUNT, 0);
        tvBlockedCount.setText(String.valueOf(blockedCount));

        logItems.clear();
        String rawLog = prefs.getString(AntiBomberService.KEY_BLOCKED_LOG, "[]");
        try {
            JSONArray arr = new JSONArray(rawLog);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                String sender = obj.optString("sender", "");
                String reason = obj.optString("reason", "");
                int description = R.string.log_hidden;
                if (SpamAnalyzer.Decision.HIDE_SENDER.name().equals(reason)) description = R.string.log_blacklist;
                if (SpamAnalyzer.Decision.HIDE_BURST.name().equals(reason)) description = R.string.log_burst;
                logItems.add(new BlockedLogItem(
                        sender.isEmpty() ? getString(R.string.unknown_sender) : sender,
                        getString(description),
                        obj.optString("time", "")
                ));
            }
        } catch (Exception ignored) {}

        adapter.notifyDataSetChanged();

        if (logItems.isEmpty()) {
            listBlockedLog.setVisibility(View.GONE);
            tvEmptyLog.setVisibility(View.VISIBLE);
        } else {
            listBlockedLog.setVisibility(View.VISIBLE);
            tvEmptyLog.setVisibility(View.GONE);
        }
    }

    private static class LogAdapter extends ArrayAdapter<BlockedLogItem> {
        public LogAdapter(Context context, List<BlockedLogItem> items) {
            super(context, 0, items);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(getContext()).inflate(R.layout.item_blocked_log, parent, false);
            }
            BlockedLogItem item = getItem(position);
            if (item != null) {
                TextView tvSender = convertView.findViewById(R.id.tvLogSender);
                TextView tvTime = convertView.findViewById(R.id.tvLogTime);
                TextView tvText = convertView.findViewById(R.id.tvLogText);

                tvSender.setText(item.getSender());
                tvTime.setText(item.getTime());
                tvText.setText(item.getText());
            }
            return convertView;
        }
    }
}
