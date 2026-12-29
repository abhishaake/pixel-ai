package com.av.pixel.help;

import com.av.pixel.jobs.JobService.About;
import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Something a person of our team has to read. */
@Data
@Accessors(chain = true)
@Document(collection = "help_requests")
public class HelpRequest {

    public enum Kind { report, help }

    public enum State { open, done }

    @Id
    private String id;
    private String userCode;
    private Kind kind;
    /** A short word of the app, such as credits, or the reason of a report */
    private String topic;
    @ToString.Exclude
    private String text;
    /** The item it is about. Empty when it never became one. */
    private String job;
    private Date at;
    private State state;
    /** The item as it is now, for whoever reads this. Null when it is gone. Never in the database. */
    @Transient
    private About about;
}
