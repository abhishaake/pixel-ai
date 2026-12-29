package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;

/** The code of a friend who told somebody about the app. */
@Data
public class FriendRequest {

    String code;

    /** A token of Apple's DeviceCheck */
    @ToString.Exclude
    String device;
}
