package com.defense.antibomber;

import java.util.HashSet;
import java.util.Locale;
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
    private static final Pattern WHITESPACE = Pattern.compile("[\\p{Zs}\\s]+");
    private static final Pattern PHONE = Pattern.compile("\\+?[0-9(). -]+");
    private static final Pattern PHONE_NUMBER = Pattern.compile("\\+?[0-9]+");
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[(). -]");

    private SmsDeliveryPolicy() { }

    public static Decision evaluate(boolean enabled, Mode mode, boolean keepInHistory, String allowList,
                                    String blockList, String sender, Supplier<ContactStatus> contactLookup) {
        if (!enabled) return new Decision(Delivery.NORMAL, Reason.SHIELD_OFF);

        boolean discardOutside = mode == Mode.DISCARD_OUTSIDE_ALLOWLIST;
        boolean archive = discardOutside && keepInHistory;
        String address = normalizeSender(sender);
        if (parseList(allowList).contains(address)) return new Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST);
        if (PHONE_NUMBER.matcher(address).matches()) {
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
        if (mode == Mode.DISCARD_BLOCKED && parseList(blockList).contains(address)) {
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
        Set<String> senders = new HashSet<>();
        for (String line : LINE_BREAK.split(list, -1)) {
            String sender = normalizeSender(line);
            if (!sender.isEmpty()) senders.add(sender);
        }
        return senders;
    }

    static String normalizeSender(String sender) {
        String name = WHITESPACE.matcher(sender).replaceAll(" ").trim().toLowerCase(Locale.ROOT);
        return PHONE.matcher(name).matches() ? PHONE_SEPARATORS.matcher(name).replaceAll("") : name;
    }
}
