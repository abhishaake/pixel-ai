package com.av.pixel.safety;

import com.av.pixel.safety.SafetyCheck.Verdict;

/** Measures and checks a file an AI model made. */
public interface ResultCheck {

    /**
     * @param poster   a JPEG to show while the result loads, null unless the verdict is FINE
     * @param isBroken only with UNKNOWN: the reason seems to be the file itself, not a checker or a server that is away
     */
    record Result (Verdict verdict, byte[] poster, String type, int width, int height, Integer millis, boolean isBroken) {
    }

    /** False when this server cannot look inside videos. */
    boolean canCheckVideos ();

    /**
     * @param kind          video or image
     * @param noKnownPeople also refuse it when it shows somebody who is well known
     * @param strict        see {@link SafetyCheck#picture}
     * @param transparent   a picture that was asked for without a background. With one it counts as broken
     */
    Result check (byte[] file, String kind, boolean noKnownPeople, boolean strict, boolean transparent);
}
