package com.av.pixel.jobs;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** What a file is, told from its first bytes and not from what somebody calls it. */
enum FileType {

    JPEG("image/jpeg", ".jpg"), PNG("image/png", ".png"), WEBP("image/webp", ".webp"), MP4("video/mp4", ".mp4");

    private final String type;
    private final String ending;

    FileType (String type, String ending) {
        this.type = type;
        this.ending = ending;
    }

    String type () {
        return type;
    }

    String ending () {
        return ending;
    }

    /** @return null for anything else */
    static FileType of (byte[] body) {
        if (body == null || body.length < 12) {
            return null;
        }
        String start = new String(body, 0, 12, StandardCharsets.ISO_8859_1);
        if (start.startsWith("\u00ff\u00d8\u00ff")) {
            return JPEG;
        }
        if (start.startsWith("\u0089PNG\r\n")) {
            return PNG;
        }
        if (start.startsWith("RIFF") && start.endsWith("WEBP")) {
            return WEBP;
        }
        return start.startsWith("ftyp", 4) ? MP4 : null;
    }

    static FileType ending (String key) {
        return Arrays.stream(values()).filter(type -> key.endsWith(type.ending)).findFirst().orElseThrow();
    }
}
