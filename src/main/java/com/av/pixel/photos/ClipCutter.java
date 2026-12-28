package com.av.pixel.photos;

/** Makes a clip shorter, so that nobody pays an AI company for more than was asked for. */
public interface ClipCutter {

    /**
     * Throws {@link com.av.pixel.safety.Busy} when another try can work.
     *
     * @return the first seconds of it, or null when the clip cannot be read
     */
    byte[] cut (byte[] clip, int seconds);
}
