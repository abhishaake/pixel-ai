package com.av.pixel.credits;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Jobs of one user on one UTC day that cost us money and gave nothing. Kept for a week. */
@Data
@Accessors(chain = true)
@Document(collection = "user_tries")
public class UserTries {

    /** userCode:2027-01-10 */
    @Id
    private String id;
    private int refused;
    private int all;
    private long micros;
    private List<String> jobs = new ArrayList<>();
    /** Own ideas that were checked */
    private int ideas;
    /** Uses of "Improve my words" */
    private int betters;
    /** Reports and questions to us */
    private int helps;
    private Date at;
}
