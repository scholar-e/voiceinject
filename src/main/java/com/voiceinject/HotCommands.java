package com.voiceinject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Validation and expansion shared by settings and the send path. */
final class HotCommands {
    static final int LIMIT = 5;
    /** Most players one group message may reach; keeps a burst of commands under vanilla's spam kick. */
    static final int MAX_RECIPIENTS = 5;
    /** Direct-message commands whose first argument may list several players, as in {@code /msg Alex,Sam {text}}. */
    private static final Set<String> DIRECT_MESSAGE = Set.of("msg", "tell", "w");

    static boolean valid(String value) {
        if (value.isEmpty()) return true;
        if (!value.startsWith("/") || value.length() <= 1 || value.length() > 256
                || value.chars().anyMatch(c -> Character.isISOControl(c) || c == 0xA7)) return false;
        List<String> recipients = recipients(value);
        return recipients == null || (!recipients.isEmpty() && recipients.size() <= MAX_RECIPIENTS
                && recipients.stream().noneMatch(String::isEmpty));
    }

    static String forSpeech(String command, String speech) {
        if (command.isEmpty()) return speech;
        return command.contains("{text}") ? command.replace("{text}", speech) : command + " " + speech;
    }

    /** One command per recipient for group messages; any other command is returned unchanged. */
    static List<String> expand(String command) {
        List<String> recipients = recipients(command);
        if (recipients == null) return List.of(command);
        Map<String, String> unique = new LinkedHashMap<>();
        for (String recipient : recipients) unique.putIfAbsent(recipient.toLowerCase(Locale.ROOT), recipient);
        String[] parts = command.split(" ", 3);
        String rest = parts.length > 2 ? " " + parts[2] : "";
        List<String> commands = new ArrayList<>();
        for (String recipient : unique.values()) commands.add(parts[0] + " " + recipient + rest);
        return List.copyOf(commands);
    }

    /** Every message a recording sends: the speech inserted into each expanded command. */
    static List<String> forSpeechAll(String command, String speech) {
        return expand(command).stream().map(each -> forSpeech(each, speech)).toList();
    }

    static int next(int selected, List<String> commands) {
        return selected + 1 >= commands.size() ? -1 : selected + 1;
    }

    /** The comma-separated recipient list of a group message, or null when the command is not one. */
    private static List<String> recipients(String command) {
        if (!command.startsWith("/")) return null;
        String[] parts = command.split(" ", 3);
        if (parts.length < 2 || !DIRECT_MESSAGE.contains(parts[0].substring(1).toLowerCase(Locale.ROOT))
                || !parts[1].contains(",")) return null;
        return List.of(parts[1].split(",", -1));
    }
}
