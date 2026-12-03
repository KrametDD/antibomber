package com.defense.antibomber;

import com.defense.antibomber.domain.PhoneNormalizer;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public final class SmsDeliveryPolicy {
    public enum Mode { SILENT, DISCARD_BLOCKED, DISCARD_OUTSIDE_ALLOWLIST }
    public enum Delivery { NORMAL, ALWAYS_ALLOW, DISCARD, STORE_WITHOUT_ALERT, STORE_IN_HISTORY }
    public enum ContactStatus { ALLOWED, NOT_FOUND, UNAVAILABLE }
    public enum Reason { SHIELD_OFF, ALLOW_LIST, CONTACT, CONTACTS_UNAVAILABLE, BLOCK_LIST, OUTSIDE_ALLOW_LIST }
    public record Decision(Delivery delivery, Reason reason) { }

    private static final Pattern LINE_BREAK = Pattern.compile("\\R");
    private static final Pattern PHONE_NUMBER = Pattern.compile("\\+?[0-9]+");

    private SmsDeliveryPolicy() { }

    public static Decision evaluate(boolean enabled, Mode mode, boolean keepInHistory, String allowList,
                                    String blockList, String sender, Supplier<ContactStatus> contactLookup) {
        if (!enabled) return new Decision(Delivery.NORMAL, Reason.SHIELD_OFF);
        return evaluate(enabled, mode, keepInHistory, parseList(allowList), parseList(blockList),
                sender, PhoneNormalizer.DEFAULT_REGION, contactLookup);
    }

    public static Decision evaluate(boolean enabled, Mode mode, boolean keepInHistory,
                                    Set<String> normalizedAllowList, Set<String> normalizedBlockList,
                                    String sender, Supplier<ContactStatus> contactLookup) {
        return evaluate(enabled, mode, keepInHistory, normalizedAllowList, normalizedBlockList,
                sender, PhoneNormalizer.DEFAULT_REGION, contactLookup);
    }

    public static Decision evaluate(boolean enabled, Mode mode, boolean keepInHistory,
                                    Set<String> normalizedAllowList, Set<String> normalizedBlockList,
                                    String sender, String defaultRegion,
                                    Supplier<ContactStatus> contactLookup) {
        if (!enabled) return new Decision(Delivery.NORMAL, Reason.SHIELD_OFF);

        Mode effectiveMode = mode != null ? mode : Mode.SILENT;
        boolean discardOutside = effectiveMode == Mode.DISCARD_OUTSIDE_ALLOWLIST;
        boolean archive = discardOutside && keepInHistory;
        String address = normalizeSender(sender, defaultRegion);
        boolean hasAddress = !address.isEmpty();

        if (hasAddress && normalizedAllowList != null && normalizedAllowList.contains(address)) {
            return new Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST);
        }
        if (hasAddress && PHONE_NUMBER.matcher(address).matches() && contactLookup != null) {
            ContactStatus contact = contactLookup.get();
            if (contact == ContactStatus.ALLOWED) return new Decision(Delivery.ALWAYS_ALLOW, Reason.CONTACT);
            if (contact == ContactStatus.UNAVAILABLE) {
                Delivery delivery = archive ? Delivery.STORE_IN_HISTORY : Delivery.STORE_WITHOUT_ALERT;
                return new Decision(delivery, Reason.CONTACTS_UNAVAILABLE);
            }
        }
        if (discardOutside) {
            return new Decision(archive ? Delivery.STORE_IN_HISTORY : Delivery.DISCARD, Reason.OUTSIDE_ALLOW_LIST);
        }
        if (effectiveMode == Mode.DISCARD_BLOCKED && hasAddress
                && normalizedBlockList != null && normalizedBlockList.contains(address)) {
            return new Decision(Delivery.DISCARD, Reason.BLOCK_LIST);
        }
        return new Decision(Delivery.STORE_WITHOUT_ALERT, Reason.OUTSIDE_ALLOW_LIST);
    }

    public static boolean hasEntries(String list) {
        return !parseList(list).isEmpty();
    }

    public static Mode readMode(String storedValue) {
        if (isLegacyHistoryMode(storedValue)) return Mode.DISCARD_OUTSIDE_ALLOWLIST;
        for (Mode mode : Mode.values()) {
            if (mode.name().equals(storedValue)) return mode;
        }
        return Mode.SILENT;
    }

    public static boolean isLegacyHistoryMode(String storedValue) {
        return "KEEP_IN_HISTORY".equals(storedValue);
    }

    private static Set<String> parseList(String list) {
        if (list == null || list.isEmpty()) return Collections.emptySet();
        Set<String> senders = new HashSet<>();
        for (String line : LINE_BREAK.split(list, -1)) {
            String sender = normalizeSender(line);
            if (!sender.isEmpty()) senders.add(sender);
        }
        return senders;
    }

    static String normalizeSender(String sender) {
        return PhoneNormalizer.normalizeKey(sender);
    }

    static String normalizeSender(String sender, String defaultRegion) {
        return PhoneNormalizer.normalizeKey(sender, defaultRegion);
    }
}
