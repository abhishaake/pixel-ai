package com.av.pixel.files;

import java.util.regex.Pattern;

final class FileKeys {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*(/[A-Za-z0-9][A-Za-z0-9_.-]*)*");

    private FileKeys () {
    }

    static String safe (String key) {
        if (key == null || key.length() > 300 || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("Not a proper file name");
        }
        return key;
    }

    /** For everything that changes files: other files in the same place, like private clips, can only be read. */
    static String ofUser (String key) {
        if (!safe(key).startsWith(PrivateFiles.USER)) {
            throw new IllegalArgumentException("Not a file of a user");
        }
        return key;
    }
}
