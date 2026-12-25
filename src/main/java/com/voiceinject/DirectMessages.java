package com.voiceinject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Private conversations grouped by player, and the patterns that find DMs in server messages. */
final class DirectMessages {
    static final int MAX_CONVERSATIONS = 20, MAX_MESSAGES = 100, RECENT_LINES = 50;
    static final String NAME = "(?<player>[A-Za-z0-9_]{1,16})", MESSAGE = "(?<message>.+)$";

    record Message(boolean incoming, String text, long time) {}

    static final class Conversation {
        final String player;
        final ArrayDeque<Message> messages = new ArrayDeque<>();
        int unread;
        long lastActivity;
        boolean muted;
        Conversation(String player) { this.player = player; }
    }

    /** A DM format: a pattern with groups named player and message. Incoming when the player sent the message to you. */
    record Format(String pattern, boolean incoming, Pattern compiled) {
        /** The format, or null when the pattern is invalid. */
        static Format of(String pattern, boolean incoming) {
            return problem(pattern) == null ? new Format(pattern, incoming, Pattern.compile(pattern)) : null;
        }
    }

    record Parsed(String player, String message, boolean incoming) {}

    /** Common server formats; anchored at the start so a chat line quoting one cannot pass for a DM. */
    static final List<Format> DEFAULT_FORMATS = List.of(
            Format.of("^\\[" + NAME + " -> me\\] " + MESSAGE, true),
            Format.of("^\\[me -> " + NAME + "\\] " + MESSAGE, false),
            Format.of("^" + NAME + " whispers to you: " + MESSAGE, true),
            Format.of("^You whisper to " + NAME + ": " + MESSAGE, false));

    private final Map<String, Conversation> conversations = new LinkedHashMap<>();
    private final ArrayDeque<String> recentLines = new ArrayDeque<>();
    /** The player who last messaged you, for {reply}; null until someone does. */
    String lastSender;

    /** Adds a message to its player's conversation. Incoming messages from muted players are dropped. */
    void add(String player, boolean incoming, String text, long now) {
        Conversation conversation = conversations.computeIfAbsent(player.toLowerCase(Locale.ROOT), key -> new Conversation(player));
        if (incoming && conversation.muted) return;
        conversation.messages.addLast(new Message(incoming, text, now));
        while (conversation.messages.size() > MAX_MESSAGES) conversation.messages.removeFirst();
        if (incoming) {
            conversation.unread++;
            lastSender = conversation.player;
        }
        conversation.lastActivity = now;
        if (conversations.size() > MAX_CONVERSATIONS) {
            recent().stream().skip(MAX_CONVERSATIONS).toList().forEach(old -> remove(old.player));
        }
    }

    /** Conversations, most recently active first. */
    List<Conversation> recent() {
        return conversations.values().stream().sorted(Comparator.comparingLong((Conversation c) -> c.lastActivity).reversed()).toList();
    }

    Conversation get(String player) {
        return player == null ? null : conversations.get(player.toLowerCase(Locale.ROOT));
    }

    /** Restores a saved conversation, keeping its order and muted state. */
    Conversation restore(String player) {
        return conversations.computeIfAbsent(player.toLowerCase(Locale.ROOT), key -> new Conversation(player));
    }

    void remove(String player) { conversations.remove(player.toLowerCase(Locale.ROOT)); }

    void clear() {
        conversations.clear();
        lastSender = null;
    }

    /** Keeps a received line for the format setup screen; memory only. */
    void remember(String line) {
        if (line.isBlank()) return;
        recentLines.addLast(line);
        while (recentLines.size() > RECENT_LINES) recentLines.removeFirst();
    }

    List<String> recentLines() { return List.copyOf(recentLines); }

    static Parsed parse(String line, List<Format> formats) {
        for (Format format : formats) {
            Matcher matcher = format.compiled().matcher(line);
            if (matcher.find()) {
                String message = matcher.group("message").trim();
                if (!message.isEmpty()) return new Parsed(matcher.group("player"), message, format.incoming());
            }
        }
        return null;
    }

    /** Why a pattern cannot be used, as a translation key suffix, or null when it can. */
    static String problem(String pattern) {
        if (pattern == null || pattern.isBlank()) return "empty";
        if (!pattern.contains("(?<player>") || !pattern.contains("(?<message>")) return "groups";
        try { Pattern.compile(pattern); }
        catch (PatternSyntaxException e) { return "invalid"; }
        return null;
    }

    /** Word positions in a line, as {start, end} pairs, split on spaces. */
    static List<int[]> tokens(String line) {
        List<int[]> tokens = new ArrayList<>();
        Matcher matcher = Pattern.compile("\\S+").matcher(line);
        while (matcher.find()) tokens.add(new int[] {matcher.start(), matcher.end()});
        return tokens;
    }

    /** The player name inside a clicked word: its longest run of name characters, as {start, end}, or null. */
    static int[] nameIn(String line, int[] token) {
        int[] best = null;
        Matcher matcher = Pattern.compile("[A-Za-z0-9_]{1,16}").matcher(line).region(token[0], token[1]);
        while (matcher.find()) if (best == null || matcher.end() - matcher.start() > best[1] - best[0]) best = new int[] {matcher.start(), matcher.end()};
        return best;
    }

    /**
     * Builds a pattern from a sample line with the player name at [nameStart, nameEnd) and the message from
     * messageStart on. The text before the name and between name and message is kept literally, except that runs
     * of digits (timestamps) match any digits. Null when the message does not come after the name.
     */
    static String buildPattern(String line, int nameStart, int nameEnd, int messageStart) {
        if (nameStart < 0 || nameEnd <= nameStart || messageStart < nameEnd || messageStart >= line.length()) return null;
        return "^" + literal(line.substring(0, nameStart)) + NAME + literal(line.substring(nameEnd, messageStart)) + MESSAGE;
    }

    private static String literal(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isDigit(c)) {
                while (i + 1 < text.length() && Character.isDigit(text.charAt(i + 1))) i++;
                out.append("\\d+");
            } else {
                if ("\\.[]{}()*+?^$|".indexOf(c) >= 0) out.append('\\');
                out.append(c);
            }
        }
        return out.toString();
    }
}
