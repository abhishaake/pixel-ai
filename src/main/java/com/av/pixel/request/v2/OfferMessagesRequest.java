package com.av.pixel.request.v2;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.List;

/** Who gets a message about a lower price. */
@Data
@Accessors(chain = true)
public class OfferMessagesRequest {

    /** Codes of users, as they stood on the page */
    List<String> codes;
}
