package com.av.pixel.safety;

import java.util.List;

/** Looks at pictures and words. UNKNOWN means it could not look. That is never treated as fine or as refused. */
public interface SafetyCheck {

    enum Verdict { FINE, REFUSED, UNKNOWN }

    /** @param share how much of the picture the face fills, 0 to 1 */
    record Face (int youngest, int oldest, double share) {
    }

    record PhotoFindings (Verdict verdict, List<Face> faces) {
    }

    PhotoFindings photo (byte[] jpeg);

    /** @param strict also refuse underwear, kisses, weapons and the like, for effects that ask for it */
    Verdict picture (byte[] jpeg, boolean strict);

    /** REFUSED when it shows somebody who is well known. */
    Verdict people (byte[] jpeg);

    Verdict words (String words);
}
