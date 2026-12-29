package com.av.pixel.accounts;

/** The job the app shows: the running one, or the last finished one that nobody has seen yet. */
public interface MeJob {

    /** @return null when there is none */
    Object current (String userCode);
}
