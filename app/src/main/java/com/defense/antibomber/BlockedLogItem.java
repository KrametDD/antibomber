package com.defense.antibomber;

public class BlockedLogItem {
    private final String sender;
    private final String text;
    private final String time;

    public BlockedLogItem(String sender, String text, String time) {
        this.sender = sender;
        this.text = text;
        this.time = time;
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
}
