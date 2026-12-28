package com.av.pixel.credits;

/** Stops somebody who keeps sending work that we pay for and that can never be delivered. */
public interface Tries {

    /** True until the next UTC day when there were too many. */
    boolean reached (String userCode);

    /**
     * For a job that reached the AI company and was not delivered. Safe to repeat.
     *
     * @param refused because of what is in the photo, the words or the result
     */
    void ended (String userCode, String jobKey, boolean refused, long costMicros);

    /** Counts one more own idea to check, because each check costs money. @return false when there were enough today */
    boolean idea (String userCode);

    /** Counts one more use of "Improve my words". @param most of today. @return false when there were enough */
    boolean better (String userCode, int most);

    /** Counts one more report or question. @return false when there were enough today */
    boolean help (String userCode);
}
