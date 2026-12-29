package com.av.pixel.accounts;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** How often something was done in one hour, from one address or in total: new guests, and reports of steps. Deleted after two hours. */
@Data
@Accessors(chain = true)
@Document(collection = "session_counts")
public class SessionCount {

    /** 2027-01-10T12: and a fingerprint of the address, or all. Reports of steps have steps: before the fingerprint */
    @Id
    private String id;
    private int count;
    private Date at;
}
