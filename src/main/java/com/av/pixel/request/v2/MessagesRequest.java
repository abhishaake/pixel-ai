package com.av.pixel.request.v2;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.Map;

/** Texts of messages about finished items. */
@Data
@Accessors(chain = true)
public class MessagesRequest {

    /** As it was read, or null */
    Long updated;

    Map<String, String> texts;
}
