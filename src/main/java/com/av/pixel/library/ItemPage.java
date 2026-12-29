package com.av.pixel.library;

import com.av.pixel.exception.Refusal;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/** Some items of the Library, newest first. @param next where the next page begins, empty on the last one */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ItemPage (List<Map<String, Object>> items, String next) {

    public static final int SIZE = 24;

    /** @param kind video, image or null for both */
    public static void checkKind (String kind) {
        if (kind != null && !kind.equals("video") && !kind.equals("image")) {
            throw Refusal.form();
        }
    }
}
