package com.voiceinject;

import java.net.URI;

public enum SpeechModel {
    // Sizes measured from the published zips: download size, then size once unpacked.
    SMALL("vosk-model-small-en-us-0.15", "41 MB", "71 MB"),
    LGRAPH("vosk-model-en-us-0.22-lgraph", "131 MB", "214 MB"),
    FULL("vosk-model-en-us-0.22", "1.9 GB", "2.9 GB");

    private static final String BASE_URL = "https://alphacephei.com/vosk/models/";

    private final String directory;
    private final String downloadSize;
    private final String installedSize;

    SpeechModel(String directory, String downloadSize, String installedSize) {
        this.directory = directory;
        this.downloadSize = downloadSize;
        this.installedSize = installedSize;
    }

    String directory() {
        return directory;
    }

    String downloadSize() {
        return downloadSize;
    }

    String installedSize() {
        return installedSize;
    }

    URI downloadUri() {
        return URI.create(BASE_URL + directory + ".zip");
    }

    SpeechModel next() {
        SpeechModel[] values = values();
        return values[(ordinal() + 1) % values.length];
    }
}
