package com.av.pixel.request.v2;

import com.av.pixel.offers.OfferSettings.Pair;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.List;

/** Special offers as the admin page changes them. What is left out stays as it is. */
@Data
@Accessors(chain = true)
public class OfferRequest {

    /** As it was read, or null */
    Long updated;

    Boolean on;

    /** Messages that go out by themselves */
    Boolean messages;

    /** Hours */
    Integer wait;

    Integer hours;

    Integer days;

    /** All of them */
    List<Pair> pairs;
}
