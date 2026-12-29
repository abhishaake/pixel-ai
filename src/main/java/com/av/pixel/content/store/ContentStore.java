package com.av.pixel.content.store;

/** Where published files go. The CDN reads the public part. */
public interface ContentStore {

    /** @param forever true for a file that never changes, false for the manifest */
    void put (String key, byte[] body, String type, boolean forever);

    /** For files only our server may read, such as the clips whose movement we copy. */
    void putPrivate (String key, byte[] body, String type);

    boolean has (String key);

    boolean hasPrivate (String key);

    /** @return null when there is no such file */
    byte[] get (String key);
}
