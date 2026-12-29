package com.av.pixel.numbers;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** How many phones did something. Only a sum: nothing here belongs to a person or a phone. */
@Data
@Accessors(chain = true)
@Document(collection = "step_sums")
public class StepSum {

    /** kind:day:name */
    @Id
    private String id;
    /** first: phones that opened 8.0 for the first time on this day and ever did it. day: phones that did it on this day */
    private String kind;
    /** 2027-01-10, in UTC */
    private String day;
    private String name;
    private long count;
    /** The last change. The record goes 90 days after it */
    private Date at;
}
