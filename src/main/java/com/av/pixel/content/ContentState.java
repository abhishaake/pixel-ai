package com.av.pixel.content;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.List;

/**
 * What is live now. This one record is the truth, and it only changes in single steps, so two people or two servers
 * cannot mix it up. The manifest that phones read is a copy of it.
 */
@Data
@Accessors(chain = true)
@Document(collection = "content_state")
public class ContentState {

    /** The channel: test or live */
    @Id
    private String id;

    /** 0 before the first Publish */
    private int live;

    /** Versions that were live before, oldest first. Going back takes the last one. */
    private List<Integer> past = new ArrayList<>();
    /** Every version that was ever live */
    private List<Integer> wasLive = new ArrayList<>();
    private int lastNumber;

    /** Goes up with every change, also when going back. A phone ignores a manifest older than the one it has. */
    private long serial;

    /** Switched off by hand. Stays off after a Publish or going back. */
    private List<String> offEffects = new ArrayList<>();
    private List<String> offModels = new ArrayList<>();
    /** Nothing new of the 8.0 app begins. What runs may finish. */
    private boolean offMaking;
    /** Nobody gets the free picture. */
    private boolean offFree;
    /** Phones get a credits file without the places for ads. */
    private boolean offAds;
    /** Nobody sees the sheet that asks before photos go to an AI company, except who said stop. */
    private boolean offConsent;
}
