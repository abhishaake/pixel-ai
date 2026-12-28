package com.av.pixel.engines;

import lombok.Getter;

/** Carries only a code: the original error can repeat the address of a private file. */
@Getter
public class DownloadFailed extends RuntimeException {

    /** False when asking again cannot help: wrong address, too large, or no longer there. */
    private final boolean worthTryingAgain;

    public DownloadFailed (String code, boolean worthTryingAgain) {
        super(code);
        this.worthTryingAgain = worthTryingAgain;
    }
}
