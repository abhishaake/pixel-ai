package com.av.pixel.payments;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.List;

/** Test purchases of one UTC day. */
@Data
@Accessors(chain = true)
@Document(collection = "sandbox_days")
public class SandboxDay {

    public record Claim (String claim, String user) {
    }

    /** 2027-01-10 */
    @Id
    private String id;
    private List<Claim> claims = new ArrayList<>();
    /** That the day is full was already reported */
    private Boolean told;
}
