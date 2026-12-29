package com.av.pixel.credits;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What the AI companies cost us on one UTC day, in millionths of a dollar. */
@Data
@Accessors(chain = true)
@Document(collection = "ai_spend")
public class SpendDay {

    /** @param real the true cost, once the job is over */
    public record Entry (String job, String user, long micros, Long real) {
    }

    /** 2027-01-10 */
    @Id
    private String id;
    private long spent;
    private List<Entry> jobs = new ArrayList<>();
    /** Sum of each user */
    private Map<String, Long> users = new HashMap<>();
    /** Percentages that were already reported */
    private List<Integer> alerts = new ArrayList<>();

    Entry of (String job) {
        return jobs.stream().filter(entry -> entry.job().equals(job)).findFirst().orElse(null);
    }
}
