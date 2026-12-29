package com.av.pixel.jobs;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** A photo or clip of the owner for trying out effects. It stays until somebody deletes it. */
@Data
@Accessors(chain = true)
@Document(collection = "test_photos")
public class TestPhoto {

    @Id
    private String id;
    private String name;
    /** clip, or null for a photo */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String kind;
    /** The clean copy: upright, without the place */
    @JsonIgnore
    private String key;
    /** A picture of a clip */
    @JsonIgnore
    private String smallKey;
    private int width;
    private int height;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer millis;
    private Date created;
}
