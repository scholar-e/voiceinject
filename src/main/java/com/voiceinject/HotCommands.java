package com.voiceinject;

import java.util.Arrays;
import java.util.List;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

/** Validation and expansion shared by settings and the send path. */
final class HotCommands {
    static final int LIMIT = 5;
    /**
     * Most commands one hot command may hold, one per line. Vanilla adds 20 to a spam counter per message or
     * command, takes 1 away per tick and kicks above 200 by default; ten commands at the shortest spacing peak at
     * 20 + 9 * (20 - 10) = 110, leaving room for chat sent just before.
     */
    static final int MAX_CHAINED = 10;
    /** Pause before each command after the first, in ticks: a random 0.5 to 0.6 seconds. */
    static final int MIN_SPACING_TICKS = 10, MAX_SPACING_TICKS = 12;
    /** Longest one command can be, matching the server's limit. */
    static final int COMMAND_LENGTH = 256;
    /** Longest a whole hot command can be, room for {@link #MAX_CHAINED} full commands and separators. */
    static final int MAX_LENGTH = MAX_CHAINED * (COMMAND_LENGTH + 2);

    static boolean valid(String value) {
        if (value.isEmpty()) return true;
        if (value.length() > MAX_LENGTH || value.chars().anyMatch(c -> c != '\n' && c != '\r' && (Character.isISOControl(c) || c == 0xA7)))
            return false;
        List<String> commands = split(value);
        return !commands.isEmpty() && commands.size() <= MAX_CHAINED && commands.stream().allMatch(
                command -> command.startsWith("/") && command.length() > 1 && command.length() <= COMMAND_LENGTH);
    }

    /** The commands of a hot command, one per line, trimmed, with blank lines dropped. */
    static List<String> split(String value) {
        return Arrays.stream(value.split("\\R")).map(String::trim).filter(part -> !part.isEmpty()).toList();
    }

    /** A hot command on one line, for chat and the action bar. */
    static String display(String value) {
        return String.join(" | ", split(value));
    }

    static String forSpeech(String command, String speech) {
        if (command.isEmpty()) return speech;
        return command.contains("{text}") ? command.replace("{text}", speech) : command + " " + speech;
    }

    /**
     * Every message one recording sends. {text} is filled in each command that has it; when none has it,
     * the speech is appended to the last command, as a single command without {text} works.
     */
    static List<String> forSpeechAll(String value, String speech) {
        List<String> commands = split(value);
        if (commands.isEmpty()) return List.of(speech);
        if (value.contains("{text}")) return commands.stream().map(command -> command.replace("{text}", speech)).toList();
        int last = commands.size() - 1;
        return IntStream.range(0, commands.size())
                .mapToObj(i -> i == last ? forSpeech(commands.get(i), speech) : commands.get(i)).toList();
    }

    /** Vanilla's spam counter: each message or command adds this, one comes off per tick. */
    static final int SPAM_PER_MESSAGE = 20;
    /** Highest peak we allow; vanilla kicks above 200, and this leaves room for two messages typed by hand. */
    static final int SPAM_BUDGET = 200 - 2 * SPAM_PER_MESSAGE;

    /** Whether a batch of count messages starting now, at the shortest spacing, stays within {@link #SPAM_BUDGET}. */
    static boolean safeToSend(int spam, int count) {
        return spam + SPAM_PER_MESSAGE + (count - 1) * (SPAM_PER_MESSAGE - MIN_SPACING_TICKS) <= SPAM_BUDGET;
    }

    static int spacingTicks(RandomGenerator random) {
        return random.nextInt(MIN_SPACING_TICKS, MAX_SPACING_TICKS + 1);
    }

    static int next(int selected, List<String> commands) {
        return selected + 1 >= commands.size() ? -1 : selected + 1;
    }
}
