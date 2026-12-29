package com.av.pixel.health;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** One kind of fault that somebody has to look at, however often it happened. */
@Data
@Accessors(chain = true)
@Document(collection = "admin_notes")
public class Note {

    /** Stands for the place in our code and its sentence, without names and numbers */
    @Id
    private String id;
    /** As it was the last time */
    private String text;
    private int count;
    private Date first;
    private Date last;
    /** When somebody looked at it. Empty again as soon as it happens again. */
    private Date done;
}
