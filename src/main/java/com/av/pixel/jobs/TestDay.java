package com.av.pixel.jobs;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** What tests from the admin page cost on one UTC day. Never given back, also when a test fails. */
@Data
@Accessors(chain = true)
@Document(collection = "test_days")
public class TestDay {

    /** 2027-01-10 */
    @Id
    private String id;
    /** In millionths of a dollar */
    private long spent;
    private int tests;
}
