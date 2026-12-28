package com.av.pixel.accounts;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** How many guests started in one hour, from one address or in total. Deleted after two hours. */
@Data
@Accessors(chain = true)
@Document(collection = "session_counts")
public class SessionCount {

    /** 2027-01-10T12: and a fingerprint of the address, or all */
    @Id
    private String id;
    private int count;
    private Date at;
}
