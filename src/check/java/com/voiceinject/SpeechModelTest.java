package com.voiceinject;

public final class SpeechModelTest {
    public static void main(String[] args) {
        if (SpeechModel.SMALL.next() != SpeechModel.LGRAPH
                || SpeechModel.LGRAPH.next() != SpeechModel.FULL
                || SpeechModel.FULL.next() != SpeechModel.SMALL) {
            throw new AssertionError("model selector must cycle through every model");
        }
        for (SpeechModel model : SpeechModel.values()) {
            String expectedFile = model.directory() + ".zip";
            if (!model.downloadUri().getPath().endsWith(expectedFile)) {
                throw new AssertionError("wrong download for " + model);
            }
            if (!model.sha256().matches("[0-9a-f]{64}")) throw new AssertionError("bad checksum for " + model);
        }
        // The download consent screen shows these lines for every model.
        String lang;
        try (var in = SpeechModelTest.class.getResourceAsStream("/assets/voiceinject/lang/en_us.json")) {
            if (in == null) throw new AssertionError("missing en_us.json");
            lang = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        for (SpeechModel model : SpeechModel.values()) {
            String key = "voiceinject.model." + model.name().toLowerCase(java.util.Locale.ROOT);
            for (String suffix : new String[] {"", ".pros", ".cons"}) {
                if (!lang.contains("\"" + key + suffix + "\"")) {
                    throw new AssertionError("missing translation " + key + suffix);
                }
            }
        }
        System.out.println("Speech model tests passed");
    }
}
