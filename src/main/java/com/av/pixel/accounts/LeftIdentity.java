package com.av.pixel.accounts;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Somebody with this identity deleted an account. It gives no first credits for a year, and somebody we stopped stays stopped. */
@Data
@Accessors(chain = true)
@Document(collection = "left_identities")
public class LeftIdentity {

    /** Fingerprint of the provider and its id for this person */
    @Id
    private String id;
    private Date at;
    /** Why this person was stopped at that time, or null */
    private String stopped;
}
