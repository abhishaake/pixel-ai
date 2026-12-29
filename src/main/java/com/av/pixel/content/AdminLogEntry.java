package com.av.pixel.content;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Who changed what. Never edited or removed by the server. */
@Data
@Accessors(chain = true)
@Document(collection = "admin_log")
public class AdminLogEntry {

    @Id
    private String id;
    private Date at;
    /** The email of whoever is signed in on the admin page, key for a script, or server. Lines from before 8.0 have none. */
    private String who;
    private String action;
    private String detail;
}
