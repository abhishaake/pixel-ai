package com.av.pixel.files;

import java.time.Duration;
import java.util.Map;

/** Files of users: only our server can open them. Others need a link that ends by itself. */
public interface PrivateFiles {

    /** Every file of a user starts with this. Nothing else may be deleted. */
    String USER = "user/";

    record Upload (String url, Map<String, String> headers) {
    }

    void put (String key, byte[] body, String type);

    /** @return null when there is no such file */
    byte[] get (String key);

    void delete (String key);

    /** For the phone. */
    String link (String key, Duration lasts);

    /** For the AI company: a link that ends, or during development the file itself as a data URI. */
    String forEngine (String key, String type, Duration lasts);

    /** Lets a phone send exactly one file of this size and type. */
    Upload upload (String key, String type, int bytes, Duration lasts);
}
