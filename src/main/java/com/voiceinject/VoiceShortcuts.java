package com.voiceinject;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Voice macros (a whole recording that is one phrase runs a command) and word replacements, edited as "phrase = value" lines. */
final class VoiceShortcuts {
    private VoiceShortcuts() {}

    /** Lowercase words separated by single spaces, the form Vosk produces and phrases are stored in. */
    static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}']+", " ").trim();
    }

    /**
     * The macro command for a prediction, or null. A macro without {text} needs the prediction to be exactly its
     * phrase; one with {text} needs the prediction to start with its phrase, and the rest of the speech, with
     * replacements applied, fills {text}. Exact matches win, then the longest phrase.
     */
    static String macro(String prediction, Map<String, String> macros, Map<String, String> replacements) {
        String spoken = normalize(prediction);
        String exact = macros.get(spoken);
        if (exact != null && !exact.contains("{text}")) return exact;
        String best = null;
        for (var entry : macros.entrySet()) {
            String phrase = entry.getKey();
            if (!entry.getValue().contains("{text}") || !spoken.startsWith(phrase + " ")) continue;
            if (best == null || phrase.length() > best.length()) best = phrase;
        }
        if (best == null) return null;
        return macros.get(best).replace("{text}", replace(spoken.substring(best.length() + 1), replacements));
    }

    /** Replaces each phrase where it stands as whole words, ignoring case; longer phrases win over shorter ones inside them. */
    static String replace(String text, Map<String, String> replacements) {
        if (replacements.isEmpty()) return text;
        String alternatives = replacements.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed())
                .map(phrase -> Pattern.quote(phrase).replace(" ", "\\E\\s+\\Q")).reduce((a, b) -> a + "|" + b).orElseThrow();
        Matcher matcher = Pattern.compile("(?<![\\p{L}\\p{N}'])(?:" + alternatives + ")(?![\\p{L}\\p{N}'])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        // One pass, so a replacement's own words are never replaced again.
        return matcher.replaceAll(match -> Matcher.quoteReplacement(replacements.get(normalize(match.group()))));
    }

    /** The 1-based number of the first line that is not "phrase = value" with a valid value, or 0 when all are fine. */
    static int badLine(String text, Predicate<String> validValue) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            int split = lines[i].indexOf('=');
            if (split < 0 || normalize(lines[i].substring(0, split)).isEmpty() || !validValue.test(lines[i].substring(split + 1).trim())) return i + 1;
        }
        return 0;
    }

    /** The lines of text, already checked by {@link #badLine}, as phrase to value; a repeated phrase keeps its last value. */
    static Map<String, String> parse(String text) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            int split = line.indexOf('=');
            if (split >= 0) result.put(normalize(line.substring(0, split)), line.substring(split + 1).trim());
        }
        return result;
    }

    static String format(Map<String, String> shortcuts) {
        StringBuilder text = new StringBuilder();
        shortcuts.forEach((phrase, value) -> text.append(phrase).append(" = ").append(value).append('\n'));
        return text.toString();
    }
}
