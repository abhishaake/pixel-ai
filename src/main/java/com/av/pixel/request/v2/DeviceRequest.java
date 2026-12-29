package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

/** A phone that may get messages, and which ones. */
@Data
@Accessors(chain = true)
public class DeviceRequest {

    /** Apple's address of this phone */
    @ToString.Exclude
    String token;

    /** True when the app was started from Xcode */
    Boolean sandbox;

    /** Such as Asia/Kolkata */
    String zone;

    String lang;

    String version;

    /** Tell me when my items are ready */
    Boolean work;

    /** Tell me about new effects */
    Boolean ideas;

    /** And about lower prices. Counts only together with ideas. Older apps do not send it */
    Boolean offers;

    /** When a reminder of the phone itself will come, in milliseconds, or null */
    Long planned;
}
