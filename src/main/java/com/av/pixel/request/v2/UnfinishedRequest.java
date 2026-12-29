package com.av.pixel.request.v2;

import lombok.Data;
import lombok.experimental.Accessors;

/** A pack whose payment window was closed, or whose payment failed. */
@Data
@Accessors(chain = true)
public class UnfinishedRequest {

    String productId;

    /** Seconds since then, by the phone */
    Double ago;
}
