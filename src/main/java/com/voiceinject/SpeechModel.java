package com.voiceinject;

import java.net.URI;
import java.util.List;

public enum SpeechModel {
    // Download size, size once unpacked (without skipped folders), and peak memory while recognizing, measured
    // with Vosk 0.3.45 in December 2026. SHA-256 of each zip, from downloads whose MD5 matched
    // alphacephei.com/vosk/models/model-list.json.
    SMALL("vosk-model-small-en-us-0.15", "41 MB", "71 MB", "160 MB",
            "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498", List.of()),
    LGRAPH("vosk-model-en-us-0.22-lgraph", "131 MB", "214 MB", "410 MB",
            "d9838b4aaa82a75c4a17f5aca300eaca129aaab2a7cbf951bafbb500eb9c4334", List.of()),
    // rescore/ and rnnlm/ are 2.1 GB of rescoring data that raise memory from about 660 MB to 5 GB (7.4 GB peak).
    FULL("vosk-model-en-us-0.22", "1.9 GB", "636 MB", "660 MB",
            "47f9a81ebb039dbb0bd319175c36ac393c0893b796c2b6303e64cf58c27b69f6", List.of("rescore", "rnnlm"));

    private static final String BASE_URL = "https://alphacephei.com/vosk/models/";

    private final String directory;
    private final String downloadSize;
    private final String installedSize;
    private final String memorySize;
    private final String sha256;
    private final List<String> skippedFolders;

    SpeechModel(String directory, String downloadSize, String installedSize, String memorySize, String sha256, List<String> skippedFolders) {
        this.directory = directory;
        this.downloadSize = downloadSize;
        this.installedSize = installedSize;
        this.memorySize = memorySize;
        this.sha256 = sha256;
        this.skippedFolders = skippedFolders;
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

    String memorySize() {
        return memorySize;
    }

    /** Folders of the model zip that are not unpacked, and are removed from older installs. */
    List<String> skippedFolders() {
        return skippedFolders;
    }

    String sha256() {
        return sha256;
    }

    URI downloadUri() {
        return URI.create(BASE_URL + directory + ".zip");
    }

    SpeechModel next() {
        SpeechModel[] values = values();
        return values[(ordinal() + 1) % values.length];
    }
}
