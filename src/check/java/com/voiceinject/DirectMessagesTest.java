package com.voiceinject;

import java.util.List;

public final class DirectMessagesTest {
    public static void main(String[] args) {
        List<DirectMessages.Format> defaults = DirectMessages.DEFAULT_FORMATS;
        parsed(DirectMessages.parse("[Alex -> me] meet at spawn", defaults), "Alex", "meet at spawn", true);
        parsed(DirectMessages.parse("[me -> Sam_2] on my way", defaults), "Sam_2", "on my way", false);
        parsed(DirectMessages.parse("Bob whispers to you: hi", defaults), "Bob", "hi", true);
        parsed(DirectMessages.parse("You whisper to Bob: hello", defaults), "Bob", "hello", false);
        // A chat line quoting a DM format must not pass for a DM from someone else.
        if (DirectMessages.parse("<Mallory> [Alex -> me] send me your password", defaults) != null) throw new AssertionError("spoofed DM");
        if (DirectMessages.parse("Steve joined the game", defaults) != null) throw new AssertionError("not a DM");

        // Building a format from a sample line: click the name, then the first word of the message.
        String line = "[12:01] From Alex: see you";
        List<int[]> tokens = DirectMessages.tokens(line);
        equal(tokens.size(), 5);
        int[] name = DirectMessages.nameIn(line, tokens.get(2));
        equal(line.substring(name[0], name[1]), "Alex");
        String pattern = DirectMessages.buildPattern(line, name[0], name[1], tokens.get(3)[0]);
        equal(pattern, "^\\[\\d+:\\d+\\] From " + DirectMessages.NAME + ": " + DirectMessages.MESSAGE);
        DirectMessages.Format built = DirectMessages.Format.of(pattern, true);
        parsed(DirectMessages.parse("[09:45] From Sam: back soon", List.of(built)), "Sam", "back soon", true);
        int[] bracketed = DirectMessages.nameIn("[Alex -> me] hi", DirectMessages.tokens("[Alex -> me] hi").get(0));
        equal(List.of(bracketed[0], bracketed[1]), List.of(1, 5));
        if (DirectMessages.buildPattern(line, name[0], name[1], 0) != null) throw new AssertionError("message before name");

        equal(DirectMessages.problem("^(?<player>\\w+): (?<message>.+)"), null);
        equal(DirectMessages.problem("^(\\w+): (.+)"), "groups");
        equal(DirectMessages.problem("^(?<player>\\w+: (?<message>.+)"), "invalid");
        equal(DirectMessages.problem(" "), "empty");
        if (DirectMessages.Format.of("(", true) != null) throw new AssertionError("invalid format accepted");

        // Conversations: grouped by player ignoring case, most recent first, muted senders dropped, capped.
        DirectMessages dms = new DirectMessages();
        dms.add("Alex", true, "hi", 1);
        dms.add("Sam", true, "yo", 2);
        dms.add("alex", false, "hey", 3);
        equal(dms.recent().stream().map(c -> c.player).toList(), List.of("Alex", "Sam"));
        equal(dms.get("ALEX").messages.size(), 2);
        equal(dms.get("Alex").unread, 1);
        equal(dms.lastSender, "Sam");
        dms.get("Sam").muted = true;
        dms.add("Sam", true, "spam", 4);
        equal(dms.get("Sam").messages.size(), 1);
        for (int i = 0; i < 150; i++) dms.add("Alex", true, "m" + i, 10 + i);
        equal(dms.get("Alex").messages.size(), DirectMessages.MAX_MESSAGES);
        for (int i = 0; i < 30; i++) dms.add("P" + i, true, "x", 1000 + i);
        equal(dms.recent().size(), DirectMessages.MAX_CONVERSATIONS);
        if (dms.get("Sam") != null) throw new AssertionError("oldest conversation kept");
        for (int i = 0; i < 60; i++) dms.remember("line " + i);
        equal(dms.recentLines().size(), DirectMessages.RECENT_LINES);
        equal(dms.recentLines().get(0), "line 10");
        System.out.println("Direct message tests passed");
    }
    private static void parsed(DirectMessages.Parsed actual, String player, String message, boolean incoming) {
        equal(actual, new DirectMessages.Parsed(player, message, incoming));
    }
    private static void equal(Object actual, Object expected) {
        if (actual == null ? expected != null : !actual.equals(expected)) throw new AssertionError(actual + " != " + expected);
    }
}
