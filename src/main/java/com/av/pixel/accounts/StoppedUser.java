package com.av.pixel.accounts;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Somebody who may not make anything new, because we said so. */
@Data
@Accessors(chain = true)
@Document(collection = "stopped_users")
public class StoppedUser {

    @Id
    private String userCode;
    /** Only for us. The person never sees it */
    private String reason;
    private Date at;
}
