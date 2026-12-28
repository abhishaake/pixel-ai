package com.av.pixel.photos;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** How many photos were checked on one UTC day, on all servers together. */
@Data
@Accessors(chain = true)
@Document(collection = "photo_days")
public class PhotoDay {

    /** 2027-01-10 */
    @Id
    private String id;
    private int count;
}
