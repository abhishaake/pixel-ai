package com.av.pixel.notices;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Which ideas somebody got, so that nobody gets too many. */
@Data
@Accessors(chain = true)
@Document(collection = "idea_people")
public class IdeaPerson {

    /** The first of all codes of this person */
    @Id
    private String id;
    private String userCode;
    /** Nothing comes before this */
    private Date next;
    private List<String> given = new ArrayList<>();
    /** How many in a row were not opened */
    private int unopened;
    private Date updated;
}
