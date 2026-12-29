package com.av.pixel.request.v2;

import lombok.Data;
import lombok.experimental.Accessors;

/** What happened to the card of an offer. Only true counts. */
@Data
@Accessors(chain = true)
public class OfferSeenRequest {

    String id;

    /** It was on the screen */
    Boolean seen;

    /** It was closed on Home */
    Boolean hidden;
}
