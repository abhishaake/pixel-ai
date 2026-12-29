package com.av.pixel.jobs;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.List;

/** Free pictures of one UTC day: those that run and those that were delivered. */
@Data
@Accessors(chain = true)
@Document(collection = "free_days")
public class FreeDay {

    /** 2027-01-10 */
    @Id
    private String id;
    private List<String> jobs = new ArrayList<>();
}
