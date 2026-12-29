package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** A festival: extra sections and a look for Home, between two dates. */
@Data
@Accessors(chain = true)
@Document(collection = "campaigns")
public class Campaign {

    @Id
    private String id;
    private boolean ready;
    private String name;
    private String from;
    private String to;

    /** Only in these countries, or everywhere but there. Null means everywhere, and never both. An unknown country is not in any list. */
    private List<String> countries;
    private List<String> notIn;

    /** The festival's sections come right after this section of the everyday Home. */
    private String after;
    private List<Section> sections = new ArrayList<>();
    private Look look;
    private Date updated;

    @Data
    @Accessors(chain = true)
    public static class Look {
        /** Colours such as #1a0b2e */
        private String background;
        private String accent;
        private String second;
        /** Name of an uploaded picture */
        private String header;
        /** none, snow, confetti, lights, hearts, petals or fireworks */
        private String animation;
    }
}
