package com.av.pixel.dao;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/**
 * One purchase or one watched ad that was turned into credits. The id contains the store's own transaction id, and
 * the database allows each id once, so nothing can be paid out twice.
 */
@Data
@Accessors(chain = true)
@Document(collection = "credit_claims")
public class CreditClaim {

    @Id
    String id;

    String userCode;

    String packageId;

    Integer credits;

    Date created;

    /** Empty while the credits are being added. A repeat then finishes the work. */
    Date creditedAt;

    /** Whether the buyer was told that these credits are new. That happens once. */
    Boolean told;
}
