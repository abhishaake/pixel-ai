package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/** An uploaded picture or clip. A new upload with the same name gets a new file, so older versions keep theirs. */
@Data
@Accessors(chain = true)
@Document(collection = "media_assets")
public class MediaAsset {

    /** Its name, such as fx/hug/poster */
    @Id
    private String id;

    /** Where the file is, such as media/fx/hug/poster-1f2e3d4c5b6a7980.webp */
    private String key;
    private String type;
    private long bytes;
    private int width;
    private int height;
    private Integer millis;

    /** A tiny blurred version (BlurHash), shown until the picture is there */
    private String blur;

    /** How far down the important part is, in percent, for when the picture is cropped */
    private Integer focus;
    private boolean hidden;
    private Date updated;
}
