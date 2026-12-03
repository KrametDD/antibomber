package com.defense.antibomber;

import com.defense.antibomber.domain.NormalizedSender;
import com.defense.antibomber.domain.PhoneNormalizer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SenderListEntries {
    private SenderListEntries() { }

    static LinkedHashMap<String, String> read(String lines) {
        LinkedHashMap<String, String> entries = new LinkedHashMap<>();
        if (lines == null || lines.isEmpty()) return entries;
        for (String line : lines.split("\\R", -1)) {
            NormalizedSender normalized = PhoneNormalizer.normalize(line);
            if (!normalized.getKey().isEmpty()) {
                entries.putIfAbsent(normalized.getKey(), normalized.getDisplayLabel());
            }
        }
        return entries;
    }

    static List<String> search(Map<String, String> entries, String query) {
        List<String> matches = new ArrayList<>();
        if (entries == null || entries.isEmpty()) return matches;
        entries.forEach((key, label) -> {
            if (PhoneNormalizer.matchesSearch(query, key, label)) matches.add(label);
        });
        return matches;
    }
}
