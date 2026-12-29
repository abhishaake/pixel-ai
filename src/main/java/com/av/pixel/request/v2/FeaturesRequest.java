package com.av.pixel.request.v2;

import lombok.Data;
import lombok.experimental.Accessors;

/** What is switched on. */
@Data
@Accessors(chain = true)
public class FeaturesRequest {

    /** As it was read, or null */
    Long updated;

    Boolean ready;

    Boolean ideas;

    Boolean weekly;

    Boolean friend;
}
