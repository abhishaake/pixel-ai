package com.av.pixel.notices;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.stereotype.Component;

import java.util.Date;

/** What is switched on. Read from the database each time, so a change works at once on all servers. */
@Component
@AllArgsConstructor
public class Features {

    static final String ID = "features";

    private final MongoTemplate mongoTemplate;

    /** What is not in the record is as it stands here. */
    @Data
    @Accessors(chain = true)
    @Document(collection = "features")
    public static class Switches {

        @Id
        private String id = ID;
        /** Messages about finished items */
        private boolean ready = true;
        /** Suggestions, for those who want them */
        private boolean ideas = true;
        /** A free picture each week */
        private boolean weekly;
        /** Bring a friend */
        private boolean friend;
        private Date updated;
    }

    public Switches now () {
        Switches row = mongoTemplate.findById(ID, Switches.class);
        return row == null ? new Switches() : row;
    }
}
