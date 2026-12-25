package com.voiceinject;

import java.util.List;

public final class HotCommandsTest {
    public static void main(String[] args) {
        equal(HotCommands.forSpeech("/msg Alex {text}", "hello there"), "/msg Alex hello there");
        equal(HotCommands.forSpeech("/msg Alex", "hello"), "/msg Alex hello");
        equal(HotCommands.forSpeech("", "hello"), "hello");
        equal(HotCommands.forSpeech("/msg Alex {text}", "$5 \\ home"), "/msg Alex $5 \\ home");
        List<String> commands = List.of("/home", "/msg Alex {text}");
        if (HotCommands.next(-1, commands) != 0 || HotCommands.next(0, commands) != 1
                || HotCommands.next(1, commands) != -1 || HotCommands.next(-1, List.of()) != -1)
            throw new AssertionError("cycling must include normal chat and wrap");
        for (String valid : List.of("", "/home", "/msg Alex {text}"))
            if (!HotCommands.valid(valid)) throw new AssertionError(valid);
        for (String invalid : List.of("home", "/", "/home\u0007", "/" + "a".repeat(256)))
            if (HotCommands.valid(invalid)) throw new AssertionError("accepted invalid command");
        // One command per line: one recording, several commands of any kind.
        equal(HotCommands.forSpeechAll("/msg Alex {text}\n/msg Sam {text}", "on my way"),
                List.of("/msg Alex on my way", "/msg Sam on my way"));
        equal(HotCommands.forSpeechAll("/home\r\n/msg Alex {text}\n", "back soon"), List.of("/home", "/msg Alex back soon"));
        equal(HotCommands.forSpeechAll("/home\n/msg Alex", "hi"), List.of("/home", "/msg Alex hi"));
        equal(HotCommands.forSpeechAll("/msg Alex {text}", "a\nb"), List.of("/msg Alex a\nb"));
        equal(HotCommands.forSpeechAll("/msg Alex", "hi"), List.of("/msg Alex hi"));
        equal(HotCommands.forSpeechAll("", "hello"), List.of("hello"));
        equal(HotCommands.split("/home\n /spawn \n\n  \n"), List.of("/home", "/spawn"));
        equal(HotCommands.split("/home"), List.of("/home"));
        equal(HotCommands.display("/home\n/msg Alex {text}"), "/home | /msg Alex {text}");
        String full = "/" + "a".repeat(255);
        for (String valid : List.of("/home\n/msg Alex {text}", "/home\n", "/a\n/b\n/c\n/d\n/e\n/f\n/g\n/h\n/i\n/j", full + "\n" + full, "/tellraw @s {\"text\":\"a;b\"}"))
            if (!HotCommands.valid(valid)) throw new AssertionError(valid);
        for (String invalid : List.of("/home\nspawn", "/home\n/", "\n", "/a\n/b\n/c\n/d\n/e\n/f\n/g\n/h\n/i\n/j\n/k", full + "a\n/home", "/home\t/op Alex"))
            if (HotCommands.valid(invalid)) throw new AssertionError("accepted invalid chain " + invalid);
        java.util.Random random = new java.util.Random(1);
        java.util.Set<Integer> seen = new java.util.TreeSet<>();
        for (int i = 0; i < 1000; i++) seen.add(HotCommands.spacingTicks(random, 10, 16));
        equal(List.copyOf(seen), List.of(10, 11, 12, 13, 14, 15, 16));
        equal(HotCommands.spacingTicks(random, 12, 5), 12);
        // A full ten-command chain from rest is allowed at the default spacing; a second one right after it is not.
        if (!HotCommands.safeToSend(0, HotCommands.MAX_CHAINED, 10) || HotCommands.safeToSend(110, HotCommands.MAX_CHAINED, 10)
                || !HotCommands.safeToSend(140, 1, 10) || HotCommands.safeToSend(141, 1, 10))
            throw new AssertionError("spam budget");
        // Shorter spacing leaves less room: ten commands 0.1 s apart would pass vanilla's kick limit.
        if (HotCommands.safeToSend(0, HotCommands.MAX_CHAINED, 2) || !HotCommands.safeToSend(0, 5, 2))
            throw new AssertionError("spam budget at short spacing");
        java.util.Map<String, String> values = new java.util.HashMap<>();
        values.put("x", "10"); values.put("name", "Steve"); values.put("reply", null);
        equal(HotCommands.fill("/msg Alex at {x} from {name}: {text}", values), "/msg Alex at 10 from Steve: {text}");
        equal(HotCommands.fill("/msg {reply} {text}", values), "/msg {reply} {text}");
        System.out.println("Hot command tests passed");
    }
    private static void equal(Object actual, Object expected) {
        if (!actual.equals(expected)) throw new AssertionError(actual);
    }
}
