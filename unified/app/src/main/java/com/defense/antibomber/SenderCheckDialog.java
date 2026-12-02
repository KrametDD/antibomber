package com.defense.antibomber;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import org.fossify.messages.R;
import org.fossify.messages.helpers.AntiBomberSettings;

final class SenderCheckDialog {
    private SenderCheckDialog() { }

    static void show(Activity activity) {
        View content = activity.getLayoutInflater().inflate(R.layout.antibomber_sender_check, null);
        EditText input = content.findViewById(R.id.senderCheckInput);
        TextView result = content.findViewById(R.id.senderCheckResult);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.ab_sender_check)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ab_sender_check_run, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            Button check = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            check.setOnClickListener(v -> {
                String sender = input.getText().toString().trim();
                if (SmsDeliveryPolicy.normalizeSender(sender).isEmpty()) {
                    input.setError(activity.getString(R.string.ab_sender_missing));
                    return;
                }
                result.setVisibility(View.VISIBLE);
                if (!SmsAppRole.isHeld(activity)) {
                    result.setText(R.string.ab_role_description);
                    return;
                }

                input.setEnabled(false);
                check.setEnabled(false);
                result.setText(R.string.ab_sender_check_running);
                Context app = activity.getApplicationContext();
                new Thread(() -> {
                    SmsDeliveryPolicy.Decision decision = AntiBomberSettings.inspectSender(app, sender);
                    activity.runOnUiThread(() -> {
                        if (!dialog.isShowing()) return;
                        result.setText(describe(activity, decision));
                        input.setEnabled(true);
                        check.setEnabled(true);
                    });
                }, "inspect-sender").start();
            });
        });
        dialog.show();
    }

    private static String describe(Context context, SmsDeliveryPolicy.Decision decision) {
        int delivery = switch (decision.delivery()) {
            case NORMAL -> R.string.ab_check_normal;
            case ALWAYS_ALLOW -> R.string.ab_check_allow;
            case STORE_WITHOUT_ALERT -> R.string.ab_check_silent;
            case STORE_IN_HISTORY -> R.string.ab_check_history;
            case DISCARD -> R.string.ab_check_discard;
        };
        int reason = switch (decision.reason()) {
            case SHIELD_OFF -> R.string.ab_shield_inactive;
            case ALLOW_LIST -> R.string.ab_check_allow_list;
            case CONTACT -> R.string.ab_check_contact;
            case CONTACTS_UNAVAILABLE -> R.string.ab_check_no_contacts;
            case BLOCK_LIST -> R.string.ab_check_block_list;
            case OUTSIDE_ALLOW_LIST -> R.string.ab_check_outside_allow_list;
        };
        return context.getString(delivery) + "\n" + context.getString(reason);
    }
}
