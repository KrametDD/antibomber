package com.defense.antibomber;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SenderListEntries {
    private SenderListEntries() { }

    static LinkedHashMap<String, String> read(String lines) {
        LinkedHashMap<String, String> entries = new LinkedHashMap<>();
        for (String line : lines.split("\\R")) {
            String label = line.trim();
            String key = SmsDeliveryPolicy.normalizeSender(label);
            if (!key.isEmpty()) entries.putIfAbsent(key, label);
        }
        return entries;
    }

    static List<String> search(Map<String, String> entries, String query) {
        String normalizedQuery = SmsDeliveryPolicy.normalizeSender(query);
        List<String> matches = new ArrayList<>();
        entries.forEach((key, label) -> {
            if (key.contains(normalizedQuery)) matches.add(label);
        });
        return matches;
    }
}
