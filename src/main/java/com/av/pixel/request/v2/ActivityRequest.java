package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

/** Apple's address of the progress on one lock screen. */
@Data
@Accessors(chain = true)
public class ActivityRequest {

    @ToString.Exclude
    String token;

    Boolean sandbox;
}
