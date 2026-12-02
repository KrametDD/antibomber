package com.defense.antibomber;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.Build;
import android.os.Bundle;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioGroup;
import android.widget.SearchView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import org.fossify.messages.R;

import java.util.LinkedHashMap;
import java.util.Map;

public class SenderListsActivity extends ComponentActivity {
    private static final String STATE_TAB = "selected_tab";
    private static final String STATE_QUERY = "sender_query";
    private static final String STATE_CONTACT_LIST = "contact_list";

    private final ActivityResultLauncher<Intent> contactPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), this::addSelectedContact);

    private SharedPreferences prefs;
    private RadioGroup tabs;
    private SearchView search;
    private CheckBox phonebook;
    private View blockHint;
    private ListView list;
    private TextView empty;
    private ArrayAdapter<String> adapter;
    private Map<String, String> entries;
    private String pendingContactList;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_sender_lists);
        if (Build.VERSION.SDK_INT >= 35) {
            View root = findViewById(R.id.senderListsRoot);
            int padding = root.getPaddingLeft();
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(padding + safe.left, padding + safe.top,
                        padding + safe.right, padding + safe.bottom);
                return insets;
            });
        }

        prefs = getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE);
        tabs = findViewById(R.id.senderListTabs);
        search = findViewById(R.id.searchSenders);
        phonebook = findViewById(R.id.allowPhonebook);
        blockHint = findViewById(R.id.blockPriorityHint);
        list = findViewById(R.id.senderEntries);
        empty = findViewById(R.id.emptySenderEntries);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        list.setAdapter(adapter);
        list.setEmptyView(empty);

        if (state != null) {
            tabs.check(state.getInt(STATE_TAB, R.id.allowTab));
            search.setQuery(state.getString(STATE_QUERY, ""), false);
            pendingContactList = state.getString(STATE_CONTACT_LIST);
        }
        phonebook.setChecked(prefs.getBoolean(FilterLog.KEY_ALLOW_CONTACTS, true));
        reloadList();

        tabs.setOnCheckedChangeListener((group, checkedId) -> reloadList());
        phonebook.setOnCheckedChangeListener((button, checked) ->
                prefs.edit().putBoolean(FilterLog.KEY_ALLOW_CONTACTS, checked).apply());
        search.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override public boolean onQueryTextSubmit(String query) {
                search.clearFocus();
                return true;
            }

            @Override public boolean onQueryTextChange(String query) {
                showMatches();
                return true;
            }
        });
        findViewById(R.id.senderListsBack).setOnClickListener(v -> finish());
        findViewById(R.id.addSender).setOnClickListener(v -> editSender(activeList(), null));
        findViewById(R.id.addFromContacts).setOnClickListener(v -> pickContact());
        list.setOnItemClickListener((parent, view, position, id) -> editSender(activeList(), adapter.getItem(position)));
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt(STATE_TAB, tabs.getCheckedRadioButtonId());
        state.putString(STATE_QUERY, search.getQuery().toString());
        state.putString(STATE_CONTACT_LIST, pendingContactList);
    }

    private String activeList() {
        return tabs.getCheckedRadioButtonId() == R.id.blockTab ? FilterLog.KEY_BLOCK_LIST : FilterLog.KEY_ALLOW_LIST;
    }

    private LinkedHashMap<String, String> readList(String key) {
        return SenderListEntries.read(prefs.getString(key, ""));
    }

    private void reloadList() {
        String key = activeList();
        boolean isAllowList = FilterLog.KEY_ALLOW_LIST.equals(key);
        phonebook.setVisibility(isAllowList ? View.VISIBLE : View.GONE);
        blockHint.setVisibility(isAllowList ? View.GONE : View.VISIBLE);
        entries = readList(key);
        showMatches();
    }

    private void showMatches() {
        String query = search.getQuery().toString();
        empty.setText(query.trim().isEmpty() ? R.string.ab_senders_empty : R.string.ab_senders_no_matches);
        adapter.setNotifyOnChange(false);
        adapter.clear();
        adapter.addAll(SenderListEntries.search(entries, query));
        adapter.notifyDataSetChanged();
    }

    private void editSender(String key, String original) {
        boolean adding = original == null;
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (adding ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        field.setMaxLines(adding ? 6 : 1);
        field.setHint(adding ? R.string.ab_sender_hint : R.string.ab_sender_single_hint);
        if (!adding) {
            field.setText(original);
            field.selectAll();
        }
        LinearLayout container = new LinearLayout(this);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, 0, padding, 0);
        container.addView(field, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(adding ? R.string.ab_add_sender : R.string.ab_edit_sender)
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(adding ? R.string.ab_add_sender : R.string.ab_save_lists, null);
        if (!adding) builder.setNeutralButton(R.string.ab_remove_sender, (dialog, which) -> {
            Map<String, String> updated = readList(key);
            updated.remove(SmsDeliveryPolicy.normalizeSender(original));
            saveList(key, updated);
        });

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Map<String, String> submitted = SenderListEntries.read(field.getText().toString());
            if (submitted.isEmpty() || (!adding && submitted.size() != 1)) {
                int message = submitted.isEmpty() ? R.string.ab_sender_missing : R.string.ab_sender_one_entry;
                field.setError(getString(message));
                return;
            }
            boolean saved = adding ? addEntries(key, submitted) : replaceEntry(key, original, submitted);
            if (saved) dialog.dismiss();
            else field.setError(getString(R.string.ab_sender_duplicate));
        }));
        field.requestFocus();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
        dialog.show();
    }

    private boolean addEntries(String key, Map<String, String> additions) {
        Map<String, String> updated = readList(key);
        int size = updated.size();
        additions.forEach(updated::putIfAbsent);
        if (updated.size() == size) return false;
        if (activeList().equals(key)) search.setQuery("", false);
        saveList(key, updated);
        if (activeList().equals(key)) list.setSelection(adapter.getCount() - 1);
        return true;
    }

    private boolean replaceEntry(String key, String original, Map<String, String> replacement) {
        Map<String, String> current = readList(key);
        String originalKey = SmsDeliveryPolicy.normalizeSender(original);
        Map.Entry<String, String> sender = replacement.entrySet().iterator().next();
        if (!originalKey.equals(sender.getKey()) && current.containsKey(sender.getKey())) return false;

        Map<String, String> updated = new LinkedHashMap<>();
        current.forEach((oldKey, label) -> {
            if (oldKey.equals(originalKey)) updated.put(sender.getKey(), sender.getValue());
            else updated.put(oldKey, label);
        });
        saveList(key, updated);
        return true;
    }

    private void saveList(String key, Map<String, String> updated) {
        prefs.edit().putString(key, String.join("\n", updated.values())).apply();
        if (activeList().equals(key)) reloadList();
    }

    private void pickContact() {
        pendingContactList = activeList();
        try {
            contactPicker.launch(new Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE));
        } catch (ActivityNotFoundException e) {
            pendingContactList = null;
            Toast.makeText(this, R.string.ab_picker_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    private void addSelectedContact(ActivityResult result) {
        String key = pendingContactList;
        pendingContactList = null;
        Intent data = result.getData();
        if (key == null || result.getResultCode() != Activity.RESULT_OK || data == null || data.getData() == null) return;

        try (Cursor cursor = getContentResolver().query(data.getData(), new String[]{Phone.NUMBER}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                Map<String, String> number = SenderListEntries.read(cursor.getString(0));
                if (!number.isEmpty()) {
                    int message = addEntries(key, number) ? R.string.ab_sender_added : R.string.ab_sender_duplicate;
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
                    return;
                }
            }
        } catch (RuntimeException ignored) { }
        Toast.makeText(this, R.string.ab_picker_no_number, Toast.LENGTH_SHORT).show();
    }
}
