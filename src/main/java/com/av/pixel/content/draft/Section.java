package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One block on Home. What {@code data} may hold for each type is in {@code ContentRules}. */
@Data
@Accessors(chain = true)
public class Section {

    private String id;
    private String type;
    private int v = 1;
    private Map<String, Object> data = new LinkedHashMap<>();
    private Show show;

    /** Checked by the phone itself, so it also works without internet. Times are the phone's local time. */
    @Data
    @Accessors(chain = true)
    public static class Show {
        private String from;
        private String to;
        /** all, or any of: new, unpaid, paid */
        private List<String> who;
        private String minApp;
        /** Only in these countries, or everywhere but there. Null means everywhere, or as the festival it belongs to. */
        private List<String> countries;
        private List<String> notIn;
    }
}
