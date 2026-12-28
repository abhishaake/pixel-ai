package com.av.pixel.auth.admin;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Somebody who is signed in on the admin page. */
@Data
@Accessors(chain = true)
@Document(collection = "admin_sessions")
public class AdminSession {

    /** The SHA-256 of what the browser keeps, so nobody can use what stands in the database. */
    @Id
    @ToString.Exclude
    private String id;
    @ToString.Exclude
    private String email;
    private Date created;
    /** The last request, exact to a minute */
    private Date used;
    private Date ends;
}
