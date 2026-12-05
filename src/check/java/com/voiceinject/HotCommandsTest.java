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
        // Group messages: one recording, one command per player.
        equal(HotCommands.forSpeechAll("/msg Alex,Sam {text}", "on my way"),
                List.of("/msg Alex on my way", "/msg Sam on my way"));
        equal(HotCommands.forSpeechAll("/tell Alex,Sam", "hi"), List.of("/tell Alex hi", "/tell Sam hi"));
        equal(HotCommands.forSpeechAll("/W Alex,alex,Sam {text}!", "go"), List.of("/W Alex go!", "/W Sam go!"));
        equal(HotCommands.forSpeechAll("/msg Alex {text}", "a, b"), List.of("/msg Alex a, b"));
        equal(HotCommands.forSpeechAll("", "hello"), List.of("hello"));
        equal(HotCommands.expand("/msg Alex,Sam ready"), List.of("/msg Alex ready", "/msg Sam ready"));
        equal(HotCommands.expand("/msg Alex,Sam"), List.of("/msg Alex", "/msg Sam"));
        equal(HotCommands.expand("/tp 1,2 3"), List.of("/tp 1,2 3"));
        equal(HotCommands.expand("/home"), List.of("/home"));
        for (String valid : List.of("/msg Alex,Sam {text}", "/tell A,B,C,D,E", "/tp 1,,2"))
            if (!HotCommands.valid(valid)) throw new AssertionError(valid);
        for (String invalid : List.of("/msg Alex,,Sam {text}", "/msg Alex, {text}", "/msg ,Alex", "/tell A,B,C,D,E,F"))
            if (HotCommands.valid(invalid)) throw new AssertionError("accepted invalid group " + invalid);
        System.out.println("Hot command tests passed");
    }
    private static void equal(Object actual, Object expected) {
        if (!actual.equals(expected)) throw new AssertionError(actual);
    }
}
