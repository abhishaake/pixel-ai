package com.av.pixel.numbers;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** When somebody was here first, and whether they came back. */
@Data
@Accessors(chain = true)
@Document(collection = "visits")
public class Visit {

    /** The user code */
    @Id
    private String id;
    private String userCode;
    /** 2027-01-10, in UTC */
    private String first;
    /** Was here on the next day */
    private Boolean day1;
    /** Was here 7 to 13 days later */
    private Boolean day7;
    /** Was here 30 to 36 days later */
    private Boolean day30;
    /** The last visit. The record goes 90 days after it */
    private Date at;
}
