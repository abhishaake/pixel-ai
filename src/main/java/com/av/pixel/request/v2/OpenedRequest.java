package com.av.pixel.request.v2;

import lombok.Data;

/** A message that was tapped. */
@Data
public class OpenedRequest {

    /** ready, failed or idea */
    String kind;

    /** Only for an idea */
    String id;
}
