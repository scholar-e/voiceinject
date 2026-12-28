package com.voiceinject;

import java.util.Map;

public final class VoiceShortcutsTest {
    public static void main(String[] args) {
        Map<String, String> macros = VoiceShortcuts.parse("Home = /home\n\ngo to spawn=/spawn\n");
        equal(macros, Map.of("home", "/home", "go to spawn", "/spawn"));
        equal(VoiceShortcuts.macro("home", macros), "/home");
        equal(VoiceShortcuts.macro(" Go  to spawn ", macros), "/spawn");
        // Only a recording that is exactly the phrase runs the macro.
        equal(VoiceShortcuts.macro("go home", macros), null);

        Map<String, String> names = VoiceShortcuts.parse("alex = Alex_123\nsam = xX_Sam_Xx\nsam smith = SamS\n");
        equal(VoiceShortcuts.replace("tell alex and Sam hi", names), "tell Alex_123 and xX_Sam_Xx hi");
        equal(VoiceShortcuts.replace("alexander met sam smith", names), "alexander met SamS");
        equal(VoiceShortcuts.replace("nothing here", Map.of()), "nothing here");
        // Replacement text with $ or \ is inserted as written, and never replaced again.
        equal(VoiceShortcuts.replace("pay alex", Map.of("alex", "$1 alex\\")), "pay $1 alex\\");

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
