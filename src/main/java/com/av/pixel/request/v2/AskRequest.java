package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

@Data
@Accessors(chain = true)
public class AskRequest {

    /** A short word of the app, such as credits */
    String topic;

    @ToString.Exclude
    String text;

    /** Id of an item, also of an old one. May be missing. */
    String job;
}
