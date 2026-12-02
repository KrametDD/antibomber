package com.defense.antibomber;

import java.util.Locale;

public class BlockedLogItem {
    private final String sender;
    private final String text;
    private final String time;
    private final String body;
    private final String restoreId;
    private final String address;

    public BlockedLogItem(String sender, String text, String time, String body, String restoreId, String address) {
        this.sender = sender;
        this.text = text;
        this.time = time;
        this.body = body;
        this.restoreId = restoreId;
        this.address = address;
    }

    public String getSender() {
        return sender;
    }

    public String getText() {
        return text;
    }

    public String getTime() {
        return time;
    }

    public String getBody() {
        return body;
    }

    public String getRestoreId() {
        return restoreId;
    }

    public String getAddress() {
        return address;
    }

    boolean matches(String query) {
        String textQuery = query.toLowerCase(Locale.ROOT);
        if (sender.toLowerCase(Locale.ROOT).contains(textQuery)
                || (body != null && body.toLowerCase(Locale.ROOT).contains(textQuery))) return true;

        String senderQuery = SmsDeliveryPolicy.normalizeSender(query);
        return address != null && !senderQuery.isEmpty()
                && SmsDeliveryPolicy.normalizeSender(address).contains(senderQuery);
    }
}
