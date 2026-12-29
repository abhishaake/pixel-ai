package com.av.pixel.content;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.HomeLayout;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.draft.StorePage;
import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Everything that belonged to one Publish, never changed afterwards. It also keeps the prompts, prices and models of
 * that moment, so going back restores what the server does and not only what the phone shows.
 */
@Data
@Accessors(chain = true)
@Document(collection = "content_versions")
public class ContentVersion {

    /** channel-number, such as live-12 */
    @Id
    private String id;
    private String channel;
    private int number;
    private Date created;
    private String note;
    private List<String> changes;

    /** Name (home, catalog, store) and its file */
    private Map<String, PublishedFile> files;
    private Map<String, Effect> effects;
    private Map<String, AiModel> models;

    /** Name of each private clip and the file it stood for, so a new upload cannot change what is live */
    private Map<String, String> clips;
    /** Effect and the fingerprint of its recipe, for approving a result made with this version */
    private Map<String, String> recipes;

    /** The drafts of that moment, also those that were not ready, so {@link ContentDrafts#restore} can bring them back. Empty in old versions. */
    private HomeLayout home;
    private StorePage store;
    private Map<String, Campaign> campaigns;
    private Map<String, MediaAsset> media;

    /** Only for bringing drafts back. Everybody else reads a version without them. */
    static final String[] DRAFTS = {"home", "store", "campaigns", "media"};

    public static String id (String channel, int number) {
        return channel + "-" + number;
    }

    @Data
    @Accessors(chain = true)
    public static class PublishedFile {
        private String key;
        /** Kept, so a file that went missing can be written again */
        private String json;
    }
}
