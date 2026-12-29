package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

@Data
@Accessors(chain = true)
public class ReportRequest {

    /** A short word of the app, such as quality */
    String reason;

    @ToString.Exclude
    String details;
}
