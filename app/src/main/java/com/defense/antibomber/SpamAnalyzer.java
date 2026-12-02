package com.defense.antibomber;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

final class SpamAnalyzer {
    enum Decision { PASS, HIDE_SENDER, HIDE_BURST, HIDE_DUPLICATE }

    private static final Pattern CODE = Pattern.compile("(?<![\\p{L}\\p{N}])[0-9]{4,8}(?![\\p{L}\\p{N}])");
    private static final Pattern KEYWORD = Pattern.compile(
            "(?iu)\\b(?:код\\p{L}*|code|парол\\p{L}*|password|подтвержд\\p{L}*|otp|verification)\\b|никому не сообщ"
    );
    private static final long WINDOW_MS = 30_000;
    private static final long BURST_MS = 10 * 60_000;
    private static final int THRESHOLD = 3;
    private static final int MAX_SEEN = 512;

    private final ArrayDeque<Long> recentCodes = new ArrayDeque<>();
    private final LinkedHashMap<Integer, Seen> seen = new LinkedHashMap<>();
    private long burstUntil;

    private static final class Seen {
        final long time;
        boolean hidden;

        Seen(long time) { this.time = time; }
    }

    Decision classify(String sender, String address, String body, Set<String> allowed,
                      Set<String> blocked, boolean automaticEnabled, long now) {
        String name = normalizeSender(sender);
        String number = normalizeSender(address);
        if (allowed.contains(name) || allowed.contains(number)) return Decision.PASS;

        boolean isBlockedSender = blocked.contains(name) || blocked.contains(number);
        String text = body == null ? "" : body.trim();
        if (!isBlockedSender && (!automaticEnabled || !CODE.matcher(text).find()
                || !KEYWORD.matcher(text).find())) {
            return Decision.PASS;
        }

        Iterator<Seen> arrivals = seen.values().iterator();
        while (arrivals.hasNext()) {
            if (now - arrivals.next().time < BURST_MS) break;
            arrivals.remove();
        }
        // Retain a fingerprint in memory so reposts do not count as new codes.
        int fingerprint = Objects.hash(number.isEmpty() ? name : number, text);
        Seen previous = seen.get(fingerprint);
        if (previous != null) {
            return isBlockedSender || (previous.hidden && now < burstUntil)
                    ? Decision.HIDE_DUPLICATE : Decision.PASS;
        }

        if (seen.size() == MAX_SEEN) {
            Iterator<Seen> oldest = seen.values().iterator();
            oldest.next();
            oldest.remove();
        }
        Seen current = new Seen(now);
        seen.put(fingerprint, current);
        if (isBlockedSender) return Decision.HIDE_SENDER;

        while (!recentCodes.isEmpty() && now - recentCodes.peekFirst() > WINDOW_MS) {
            recentCodes.removeFirst();
        }
        recentCodes.addLast(now);
        if (recentCodes.size() >= THRESHOLD) {
            burstUntil = now + BURST_MS;
            recentCodes.removeFirst();
        }
        current.hidden = now < burstUntil;
        return current.hidden ? Decision.HIDE_BURST : Decision.PASS;
    }

    void reset() {
        recentCodes.clear();
        seen.clear();
        burstUntil = 0;
    }

    static String normalizeSender(String sender) {
        if (sender == null) return "";
        String name = sender.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (name.matches("\\+?[0-9() -]+")) return name.replaceAll("[() -]", "");
        return name;
    }

    static Set<String> parseSenders(String list) {
        if (list == null || list.trim().isEmpty()) return Collections.emptySet();
        Set<String> result = new HashSet<>();
        for (String line : list.split("\\R")) {
            String name = normalizeSender(line);
            if (!name.isEmpty()) result.add(name);
        }
        return result;
    }
}
