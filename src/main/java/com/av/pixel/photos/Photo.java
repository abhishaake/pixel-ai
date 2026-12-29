package com.av.pixel.photos;

import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** One photo or clip a user sent. Only the clean copy is ever used: upright, smaller, without place or other details. */
@Data
@Accessors(chain = true)
@Document(collection = "photos")
public class Photo {

    public enum State { SENDING, CHECKED, DELETED }

    /** The kind of a video whose movement is copied */
    public static final String CLIP = "clip";

    @Id
    private String id;
    private String userCode;
    private State state;
    /** clip, or null for a photo */
    private String kind;

    /** What the phone sent. Deleted as soon as the clean copy exists. */
    private String rawKey;
    private int rawBytes;

    private String key;
    private String smallKey;
    private int width;
    private int height;
    /** Length of a clip */
    private Integer millis;
    private PhotoFindings findings;
    /** Why a clip was refused, so that the same answer can be given again */
    private String reason;
    /** How often the check of a clip began. Each one takes long and costs money. */
    private int tries;
    /** Whether a well-known person is in it. Null until an effect needs to know, because each question costs money. */
    private Boolean known;

    private Date created;
    /** Deleted after this. Moves forward when a job uses it. */
    private Date keepUntil;

    /** Not called isClip, or the database would keep it as one more field. */
    public boolean ofClip () {
        return CLIP.equals(kind);
    }
}
