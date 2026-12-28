package com.av.pixel.safety;

/** Reads what somebody wrote for an own idea. It goes to the AI company as it is, so this is stricter than the check of a name in an effect. */
public interface IdeaCheck {

    /** LANGUAGE: not English, so nobody could check it. UNKNOWN: it could not look. That is never treated as fine or as refused. */
    enum Answer { FINE, LANGUAGE, UNSAFE, UNKNOWN }

    Answer look (String words);

    /** Then it cannot be checked as a whole. English never gets there, but thousands of emoji do. */
    static boolean isTooLong (String words) {
        return AmazonWords.pieces(words).size() > AmazonWords.MOST_PIECES;
    }
}
