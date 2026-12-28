package com.av.pixel.request.v2;

import lombok.Data;

@Data
public class GiftRequest {

    /** Chosen by whoever asks. Sending the same one again gives nothing more. */
    String id;

    Integer credits;

    String reason;
}
