package com.defense.antibomber;

import org.fossify.messages.R;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.provider.Settings;
import android.provider.Telephony;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.SearchView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int REQUEST_SMS_ROLE = 100;
    private static final int REQUEST_CONTACTS = 101;
    private static final String KEY_REQUESTED_CONTACTS = "requested_contacts";

    private TextView tvShieldStatus;
    private TextView tvShieldDesc;
    private Switch switchShield;
    private TextView tvBlockedCount;
    private Button btnClearLog;
    private Button btnSmsRole;
    private Button btnDefaultApps;
    private Button btnNotifications;
    private Button btnContacts;
    private Button deliveryMode;
    private CharSequence[] deliveryModes;
    private CheckBox keepIntercepted;
    private ListView listBlockedLog;
    private SearchView historySearch;
    private TextView tvEmptyLog;

    private SharedPreferences prefs;
    private final GitHubUpdater updater = new GitHubUpdater();
    private final List<BlockedLogItem> logItems = new ArrayList<>();
    private LogAdapter adapter;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsChanged = (preferences, key) -> {
        if (FilterLog.KEY_BLOCKED_LOG.equals(key)) refreshData();
        if (FilterLog.KEY_SHIELD_ENABLED.equals(key)) {
            switchShield.setChecked(preferences.getBoolean(key, false));
            updateShieldUI();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_antibomber);
        if (Build.VERSION.SDK_INT >= 35) {
            View root = findViewById(R.id.antibomberRoot);
            int left = root.getPaddingLeft();
            int top = root.getPaddingTop();
            int right = root.getPaddingRight();
            int bottom = root.getPaddingBottom();
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom);
                return insets;
            });
        }

        prefs = getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE);
        FilterLog.migrateLog(prefs);

        initViews();
        setupListeners();
    }

    private void initViews() {
        listBlockedLog = findViewById(R.id.listBlockedLog);
        View dashboard = getLayoutInflater().inflate(R.layout.antibomber_dashboard_header, listBlockedLog, false);
        listBlockedLog.addHeaderView(dashboard, null, false);
        listBlockedLog.setItemsCanFocus(true);

        tvShieldStatus = dashboard.findViewById(R.id.tvShieldStatus);
        tvShieldDesc = dashboard.findViewById(R.id.tvShieldDesc);
        switchShield = dashboard.findViewById(R.id.switchShield);
        tvBlockedCount = dashboard.findViewById(R.id.tvBlockedCount);
        btnClearLog = dashboard.findViewById(R.id.btnClearLog);
        btnSmsRole = dashboard.findViewById(R.id.btnSmsRole);
        btnDefaultApps = dashboard.findViewById(R.id.btnDefaultApps);
        btnNotifications = dashboard.findViewById(R.id.btnNotifications);
        btnContacts = dashboard.findViewById(R.id.btnContacts);
        deliveryMode = dashboard.findViewById(R.id.deliveryMode);
        keepIntercepted = dashboard.findViewById(R.id.keepIntercepted);
        tvEmptyLog = dashboard.findViewById(R.id.tvEmptyLog);
        historySearch = dashboard.findViewById(R.id.historySearch);
        dashboard.findViewById(R.id.btnSenderLists).setOnClickListener(v ->
                startActivity(new Intent(this, SenderListsActivity.class)));
        dashboard.findViewById(R.id.btnSenderCheck).setOnClickListener(v -> SenderCheckDialog.show(this));
        Button btnCheckUpdates = dashboard.findViewById(R.id.btnCheckUpdates);
        btnCheckUpdates.setText(getString(R.string.ab_check_updates, GitHubUpdater.getCurrentVersionName(this)));
        btnCheckUpdates.setOnClickListener(v -> updater.checkForUpdates(this));

        adapter = new LogAdapter(this, logItems);
        listBlockedLog.setAdapter(adapter);

        boolean isShieldEnabled = prefs.getBoolean(FilterLog.KEY_SHIELD_ENABLED, false);
        switchShield.setChecked(isShieldEnabled);
        deliveryModes = getResources().getTextArray(R.array.ab_delivery_modes);
        keepIntercepted.setChecked(keepInterceptedInHistory());
    }

    private void setupListeners() {
        switchShield.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (prefs.getBoolean(FilterLog.KEY_SHIELD_ENABLED, false) != isChecked) {
                prefs.edit().putBoolean(FilterLog.KEY_SHIELD_ENABLED, isChecked).apply();
            }
        });
        historySearch.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override public boolean onQueryTextSubmit(String query) {
                historySearch.clearFocus();
                return true;
            }

            @Override public boolean onQueryTextChange(String query) {
                refreshData();
                return true;
            }
        });

        deliveryMode.setOnClickListener(v -> chooseDeliveryMode());
        keepIntercepted.setOnCheckedChangeListener((button, checked) -> {
            if (keepInterceptedInHistory() != checked) {
                prefs.edit().putBoolean(FilterLog.KEY_KEEP_INTERCEPTED, checked).apply();
                updateShieldUI();
            }
        });
        btnSmsRole.setOnClickListener(v -> openSmsOrRequestRole());
        btnDefaultApps.setOnClickListener(v -> openDefaultApps());
        btnNotifications.setOnClickListener(v -> startActivity(
                new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));
        btnContacts.setOnClickListener(v -> requestContactsAccess());

        listBlockedLog.setOnItemClickListener((parent, row, position, id) -> {
            Object item = parent.getItemAtPosition(position);
            if (item instanceof BlockedLogItem) openLogItem((BlockedLogItem) item);
        });
        btnClearLog.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.ab_clear_log_title)
                .setMessage(R.string.ab_clear_log_description)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ab_clear_log, (dialog, which) -> FilterLog.clear(prefs))
                .show());
    }

    @Override
    protected void onResume() {
        super.onResume();
        prefs.registerOnSharedPreferenceChangeListener(settingsChanged);
        switchShield.setChecked(prefs.getBoolean(FilterLog.KEY_SHIELD_ENABLED, false));
        keepIntercepted.setChecked(keepInterceptedInHistory());
        updateShieldUI();
        refreshData();
        updater.resumePendingInstall(this);
    }

    @Override
    protected void onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingsChanged);
        super.onPause();
    }

    private SmsDeliveryPolicy.Mode currentMode() {
        return SmsDeliveryPolicy.readMode(prefs.getString(FilterLog.KEY_DELIVERY_MODE, null));
    }

    private void chooseDeliveryMode() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.ab_delivery_mode)
                .setSingleChoiceItems(deliveryModes, currentMode().ordinal(), (dialog, position) -> {
                    SmsDeliveryPolicy.Mode selected = SmsDeliveryPolicy.Mode.values()[position];
                    prefs.edit().putString(FilterLog.KEY_DELIVERY_MODE, selected.name())
                            .putBoolean(FilterLog.KEY_KEEP_INTERCEPTED, keepInterceptedInHistory()).apply();
                    updateShieldUI();
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private boolean keepInterceptedInHistory() {
        String storedMode = prefs.getString(FilterLog.KEY_DELIVERY_MODE, null);
        return prefs.getBoolean(FilterLog.KEY_KEEP_INTERCEPTED, SmsDeliveryPolicy.isLegacyHistoryMode(storedMode));
    }

    private boolean allowPhonebook() {
        return prefs.getBoolean(FilterLog.KEY_ALLOW_CONTACTS, true);
    }

    private void requestContactsAccess() {
        String permission = Manifest.permission.READ_CONTACTS;
        if (prefs.getBoolean(KEY_REQUESTED_CONTACTS, false) && !shouldShowRequestPermissionRationale(permission)) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } else {
            requestPermissions(new String[]{permission}, REQUEST_CONTACTS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CONTACTS && grantResults.length > 0) {
            prefs.edit().putBoolean(KEY_REQUESTED_CONTACTS, true).apply();
            updateShieldUI();
        }
    }

    private void updateShieldUI() {
        boolean ownsSms = SmsAppRole.isHeld(this);
        boolean enabled = switchShield.isChecked();
        NotificationManager notifications = getSystemService(NotificationManager.class);
        boolean canNotify = notifications != null && notifications.areNotificationsEnabled();
        boolean allowContacts = allowPhonebook();
        boolean contactsUnavailable = allowContacts
                && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED;
        SmsDeliveryPolicy.Mode mode = currentMode();
        boolean discardOutside = mode == SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST;
        deliveryMode.setText(deliveryModes[mode.ordinal()]);
        keepIntercepted.setVisibility(discardOutside ? View.VISIBLE : View.GONE);
        btnSmsRole.setText(ownsSms ? R.string.ab_open_inbox : R.string.ab_set_sms_default);
        btnDefaultApps.setVisibility(ownsSms ? View.VISIBLE : View.GONE);
        btnNotifications.setVisibility(ownsSms && !canNotify ? View.VISIBLE : View.GONE);
        btnContacts.setVisibility(ownsSms && contactsUnavailable ? View.VISIBLE : View.GONE);

        int status;
        int description;
        int color;
        if (!ownsSms) {
            status = enabled ? R.string.ab_role_required : R.string.ab_shield_inactive;
            description = R.string.ab_role_description;
            color = R.color.ab_attention;
        } else if (!enabled) {
            status = R.string.ab_shield_inactive;
            description = R.string.ab_shield_desc_inactive;
            color = R.color.ab_text_primary;
        } else {
            status = R.string.ab_shield_active;
            color = R.color.ab_shield_green;
            if (contactsUnavailable) {
                description = discardOutside && keepInterceptedInHistory()
                        ? R.string.ab_contacts_unavailable_history : R.string.ab_contacts_unavailable_description;
            } else if (!canNotify) {
                description = R.string.ab_notify_disabled_description;
            } else if (!allowContacts && !SmsDeliveryPolicy.hasEntries(prefs.getString(FilterLog.KEY_ALLOW_LIST, ""))) {
                description = R.string.ab_empty_allow_list_description;
            } else {
                description = allowContacts ? R.string.ab_shield_desc_active_contacts : R.string.ab_shield_desc_active;
            }
        }
        tvShieldStatus.setText(status);
        tvShieldStatus.setTextColor(getColor(color));
        tvShieldDesc.setText(description);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_SMS_ROLE) updateShieldUI();
        if (requestCode == GitHubUpdater.REQUEST_INSTALL_PERMISSION) updater.resumePendingInstall(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && btnSmsRole != null) updateShieldUI();
    }

    private void openSmsOrRequestRole() {
        if (SmsAppRole.isHeld(this)) {
            startActivity(new Intent(this, org.fossify.messages.activities.MainActivity.class));
            return;
        }
        Intent request;
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = getSystemService(RoleManager.class);
            if (roles == null || !roles.isRoleAvailable(RoleManager.ROLE_SMS)) {
                Toast.makeText(this, R.string.ab_role_unavailable, Toast.LENGTH_LONG).show();
                openDefaultApps();
                return;
            }
            request = roles.createRequestRoleIntent(RoleManager.ROLE_SMS);
        } else {
            request = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                    .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, getPackageName());
        }
        try {
            startActivityForResult(request, REQUEST_SMS_ROLE);
        } catch (ActivityNotFoundException e) {
            openDefaultApps();
        }
    }

    private void openDefaultApps() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void refreshData() {
        int blockedCount = prefs.getInt(FilterLog.KEY_BLOCKED_COUNT, 0);
        tvBlockedCount.setText(getResources().getQuantityString(R.plurals.ab_filter_count, blockedCount, blockedCount));
        tvBlockedCount.setVisibility(blockedCount > 0 ? View.VISIBLE : View.GONE);

        logItems.clear();
        String query = historySearch.getQuery().toString().trim();
        boolean hasHistory = false;
        String rawLog = prefs.getString(FilterLog.KEY_BLOCKED_LOG, "[]");
        try {
            JSONArray arr = new JSONArray(rawLog);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                hasHistory = true;
                String sender = obj.optString("sender", "");
                String reason = obj.optString("reason", "");
                String body = obj.optString("body", null);
                boolean restored = obj.optLong(FilterLog.RESTORED_SMS_ID) > 0;
                BlockedLogItem item = new BlockedLogItem(
                        sender.isEmpty() ? getString(R.string.ab_unknown_sender) : sender,
                        getString(restored ? R.string.ab_sms_restored : logDescription(reason, body)),
                        obj.optString("time", ""),
                        body,
                        restored ? null : obj.optString(FilterLog.ENTRY_ID, null),
                        obj.optString(FilterLog.ENTRY_ADDRESS, null)
                );
                if (query.isEmpty() || item.matches(query)) logItems.add(item);
            }
        } catch (JSONException ignored) { }

        adapter.notifyDataSetChanged();

        historySearch.setVisibility(hasHistory ? View.VISIBLE : View.GONE);
        tvEmptyLog.setText(hasHistory && !query.isEmpty() ? R.string.ab_senders_no_matches : R.string.ab_empty_log);
        tvEmptyLog.setVisibility(logItems.isEmpty() ? View.VISIBLE : View.GONE);
        btnClearLog.setVisibility(blockedCount > 0 || hasHistory ? View.VISIBLE : View.GONE);
    }

    private int logDescription(String reason, String body) {
        if (body != null) return R.string.ab_log_intercepted;
        if (SmsDeliveryPolicy.Delivery.DISCARD.name().equals(reason)) return R.string.ab_log_discarded;
        if (SmsDeliveryPolicy.Delivery.STORE_WITHOUT_ALERT.name().equals(reason)) return R.string.ab_log_silenced;
        return R.string.ab_log_hidden;
    }

    private void openLogItem(BlockedLogItem item) {
        if (item == null || item.getBody() == null) return;
        String body = item.getBody();
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.ab_intercepted_sms)
                .setMessage(body.isEmpty() ? getText(R.string.ab_empty_sms) : body);
        String address = item.getAddress();
        if (address != null) {
            builder.setNeutralButton(R.string.ab_allow_sender, (dialog, which) -> allowSender(address));
        }
        String restoreId = item.getRestoreId();
        if (restoreId == null) {
            builder.setPositiveButton(android.R.string.ok, null).show();
            return;
        }

        AlertDialog dialog = builder.setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ab_restore_sms, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> restoreSms(dialog, restoreId)));
        dialog.show();
    }

    private void allowSender(String address) {
        Map<String, String> sender = SenderListEntries.read(address);
        if (sender.size() != 1) return;
        Map<String, String> allowed = SenderListEntries.read(prefs.getString(FilterLog.KEY_ALLOW_LIST, ""));
        Map.Entry<String, String> entry = sender.entrySet().iterator().next();
        boolean added = allowed.putIfAbsent(entry.getKey(), entry.getValue()) == null;
        if (added) prefs.edit().putString(FilterLog.KEY_ALLOW_LIST, String.join("\n", allowed.values())).apply();
        updateShieldUI();
        Toast.makeText(this, added ? R.string.ab_sender_allowed : R.string.ab_sender_duplicate, Toast.LENGTH_SHORT).show();
    }

    private void restoreSms(AlertDialog dialog, String restoreId) {
        if (!SmsAppRole.isHeld(this)) {
            Toast.makeText(this, R.string.ab_role_description, Toast.LENGTH_LONG).show();
            return;
        }
        Button restore = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        restore.setEnabled(false);
        Context app = getApplicationContext();
        new Thread(() -> {
            boolean restored = FilterLog.restoreToInbox(app, restoreId);
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                if (restored) dialog.dismiss();
                else restore.setEnabled(true);
                Toast.makeText(this, restored ? R.string.ab_sms_restored : R.string.ab_sms_restore_failed,
                        Toast.LENGTH_LONG).show();
            });
        }, "restore-sms").start();
    }

    private static class LogAdapter extends ArrayAdapter<BlockedLogItem> {
        public LogAdapter(Context context, List<BlockedLogItem> items) {
            super(context, 0, items);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(getContext()).inflate(R.layout.item_antibomber_log, parent, false);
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
