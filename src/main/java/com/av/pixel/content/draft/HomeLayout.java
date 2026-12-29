package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** The everyday Home. Festivals are added to it by {@link Campaign}. */
@Data
@Accessors(chain = true)
@Document(collection = "home_layouts")
public class HomeLayout {

    public static final String HOME = "home";

    @Id
    private String id = HOME;

    /** Effect groups in the order they are shown. */
    private List<String> groups = new ArrayList<>();

    /** Words the search page suggests before somebody types. */
    private List<String> searches = new ArrayList<>();
    private List<Section> sections = new ArrayList<>();

    /** Times of the year that an effect can name, so that their dates are in one place. */
    private List<Season> seasons = new ArrayList<>();
    private Date updated;

    @Data
    @Accessors(chain = true)
    public static class Season {
        private String id;
        private String name;
        private List<Window> windows = new ArrayList<>();
    }

    /** The phone's local time. From counts, to does not. */
    @Data
    @Accessors(chain = true)
    public static class Window {
        private String from;
        private String to;
        /** Such as GB. Null means every country that no other window of this season names. */
        private List<String> countries;
    }
}
