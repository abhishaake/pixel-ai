package com.av.pixel.safety;

/** Lays music under a finished video that came back without sound. */
public interface Music {

    /**
     * Throws {@link Busy} when another try can work.
     *
     * @param music  shorter than the video, it begins again; longer, it fades out
     * @param millis length of the video
     * @return the same pictures with this music, or null when one of the two files cannot be used
     */
    byte[] under (byte[] video, byte[] music, int millis);
}
