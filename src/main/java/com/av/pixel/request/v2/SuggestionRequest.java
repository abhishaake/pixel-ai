package com.av.pixel.request.v2;

import lombok.Data;
import lombok.experimental.Accessors;

/** An idea as the admin page writes it. */
@Data
@Accessors(chain = true)
public class SuggestionRequest {

    String title;

    String body;

    /** Such as effect:lantern-walk */
    String link;

    /** In milliseconds */
    Long from;

    Long to;

    /** As it was read, or null for a new one */
    Long updated;
}
