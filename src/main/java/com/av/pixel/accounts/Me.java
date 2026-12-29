package com.av.pixel.accounts;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What the app knows about its user.
 *
 * @param credits what can be spent now
 * @param held    set aside for the running job, not part of credits
 * @param who     new, unpaid or paid
 * @param freePictures 1 when a free picture could be made now
 * @param storeId goes along with purchases, so Apple can tell us who bought
 * @param consent the agreed version, or 0
 * @param stopped true when this person said: stop sending my photos. Otherwise left out
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Me (int credits, int held, int freePictures, String who, int consent, Boolean stopped, boolean guest, String storeId, Object job) {

    public Me with (Object job) {
        return new Me(credits, held, freePictures, who, consent, stopped, guest, storeId, job);
    }
}
