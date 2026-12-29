package com.av.pixel.request.v2;

import lombok.Data;

/** A message that was tapped. */
@Data
public class OpenedRequest {

    /** ready, failed, idea or offer */
    String kind;

    /** Only for an idea or offer */
    String id;
}
