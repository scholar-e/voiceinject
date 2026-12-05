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
        for (String invalid : List.of("home", "/", "/home\n/op Alex", "/" + "a".repeat(256)))
            if (HotCommands.valid(invalid)) throw new AssertionError("accepted invalid command");
        // Commands chained with semicolons: one recording, several commands of any kind.
        equal(HotCommands.forSpeechAll("/msg Alex {text}; /msg Sam {text}", "on my way"),
                List.of("/msg Alex on my way", "/msg Sam on my way"));
        equal(HotCommands.forSpeechAll("/home; /msg Alex {text};", "back soon"), List.of("/home", "/msg Alex back soon"));
        equal(HotCommands.forSpeechAll("/home; /msg Alex", "hi"), List.of("/home", "/msg Alex hi"));
        equal(HotCommands.forSpeechAll("/msg Alex {text}", "a; b"), List.of("/msg Alex a; b"));
        equal(HotCommands.forSpeechAll("/msg Alex", "hi"), List.of("/msg Alex hi"));
        equal(HotCommands.forSpeechAll("", "hello"), List.of("hello"));
        equal(HotCommands.split("/home;/spawn ; ;"), List.of("/home", "/spawn"));
        equal(HotCommands.split("/home"), List.of("/home"));
        String full = "/" + "a".repeat(255);
        for (String valid : List.of("/home; /msg Alex {text}", "/home;", "/a;/b;/c;/d;/e", full + ";" + full))
            if (!HotCommands.valid(valid)) throw new AssertionError(valid);
        for (String invalid : List.of("/home; spawn", "/home; /", ";", "/a;/b;/c;/d;/e;/f", full + "a; /home"))
            if (HotCommands.valid(invalid)) throw new AssertionError("accepted invalid chain " + invalid);
        System.out.println("Hot command tests passed");
    }
    private static void equal(Object actual, Object expected) {
        if (!actual.equals(expected)) throw new AssertionError(actual);
    }
}
