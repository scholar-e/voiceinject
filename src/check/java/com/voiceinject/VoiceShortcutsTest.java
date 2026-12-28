package com.voiceinject;

import java.util.Map;

public final class VoiceShortcutsTest {
    public static void main(String[] args) {
        Map<String, String> macros = VoiceShortcuts.parse("Home = /home\n\ngo to spawn=/spawn\n");
        equal(macros, Map.of("home", "/home", "go to spawn", "/spawn"));
        equal(VoiceShortcuts.macro("home", macros, Map.of()), "/home");
        equal(VoiceShortcuts.macro(" Go  to spawn ", macros, Map.of()), "/spawn");
        // Only a recording that is exactly the phrase runs the macro.
        equal(VoiceShortcuts.macro("go home", macros, Map.of()), null);

        Map<String, String> names = VoiceShortcuts.parse("alex = Alex_123\nsam = xX_Sam_Xx\nsam smith = SamS\n");
        equal(VoiceShortcuts.replace("tell alex and Sam hi", names), "tell Alex_123 and xX_Sam_Xx hi");
        equal(VoiceShortcuts.replace("alexander met sam smith", names), "alexander met SamS");
        equal(VoiceShortcuts.replace("nothing here", Map.of()), "nothing here");
        // Replacement text with $ or \ is inserted as written, and never replaced again.
        equal(VoiceShortcuts.replace("pay alex", Map.of("alex", "$1 alex\\")), "pay $1 alex\\");

        // A macro with {text} takes the rest of the speech, replacements applied; the longest phrase wins.
        Map<String, String> prefixed = VoiceShortcuts.parse("message = /msg {text}\nmessage all = /broadcast {text}\nhome = /home\n");
        equal(VoiceShortcuts.macro("message sam meet at spawn", prefixed, names), "/msg xX_Sam_Xx meet at spawn");
        equal(VoiceShortcuts.macro("message all hello", prefixed, names), "/broadcast hello");
        equal(VoiceShortcuts.macro("message", prefixed, names), null);
        equal(VoiceShortcuts.macro("messages sam", prefixed, names), null);
        equal(VoiceShortcuts.macro("home", prefixed, names), "/home");

        equal(VoiceShortcuts.badLine("home = /home\nno equals sign", value -> value.startsWith("/")), 2);
        equal(VoiceShortcuts.badLine(" = /home", value -> true), 1);
        equal(VoiceShortcuts.badLine("home = home", value -> value.startsWith("/")), 1);
        equal(VoiceShortcuts.badLine("home = /home\n\n", value -> value.startsWith("/")), 0);
        equal(VoiceShortcuts.parse(VoiceShortcuts.format(names)), names);
        System.out.println("Voice shortcut tests passed");
    }
    private static void equal(Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) throw new AssertionError(actual + " != " + expected);
    }
}
