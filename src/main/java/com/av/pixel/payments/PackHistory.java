package com.av.pixel.payments;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** Every pack that was ever published. Its credits never change, because somebody may have paid and not sent it yet. */
@Data
@Accessors(chain = true)
@Document(collection = "pack_history")
public class PackHistory {

    /** Product id in App Store Connect */
    @Id
    private String id;
    private int credits;
    private Date at;
}
