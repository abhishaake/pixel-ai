package com.av.pixel.numbers;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Somebody did something on this day. Once for each person, name and day, and nothing about what exactly. */
@Data
@Accessors(chain = true)
@Document(collection = "events")
public class Event {

    /** userCode:name:day */
    @Id
    private String id;
    private String userCode;
    private String name;
    /** 2027-01-10, in UTC */
    private String day;
    private Date at;
}
