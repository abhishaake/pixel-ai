package com.av.pixel.safety;

import java.util.List;

/** For development without Amazon: every picture is fine and shows one adult. Words are checked as always. */
class TrustCheck implements SafetyCheck {

    /** Smaller than a face that counts as a person in a photo of a pet or a thing, so that these can be tried out too. */
    private static final double SHARE = 0.005;

    @Override
    public PhotoFindings photo (byte[] jpeg) {
        return new PhotoFindings(Verdict.FINE, List.of(new Face(30, 40, SHARE)));
    }

    @Override
    public Verdict picture (byte[] jpeg, boolean strict) {
        return Verdict.FINE;
    }

    @Override
    public Verdict people (byte[] jpeg) {
        return Verdict.FINE;
    }

    @Override
    public Verdict words (String words) {
        return TextCheck.isFine(words) ? Verdict.FINE : Verdict.REFUSED;
    }
}
