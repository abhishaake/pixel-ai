package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** The credits page: which packs are shown, in which order, and the words around them. */
@Data
@Accessors(chain = true)
@Document(collection = "store_pages")
public class StorePage {

    public static final String STORE = "store";

    @Id
    private String id = STORE;
    private String title;
    private String line;
    private List<Pack> packs = new ArrayList<>();
    private Links links;
    /** Empty: no ads at all */
    private Ads ads;
    private Date updated;

    /** Our own pages on the web. The app opens them in the browser. */
    @Data
    @Accessors(chain = true)
    public static class Links {
        private String terms;
        private String privacy;
        private String help;
        /** Which photos somebody may use */
        private String rules;
        /** Which companies get photos and words */
        private String companies;
        /** The page of the app in the App Store, for what people send to friends. Null: they send no address */
        private String app;
    }

    /** Where ads may stand. Who bought credits never sees one. */
    @Data
    @Accessors(chain = true)
    public static class Ads {
        private boolean home;
        private boolean afterResult;
    }

    @Data
    @Accessors(chain = true)
    public static class Pack {
        /** Product id in App Store Connect. Apple shows the price, so ours is only used for the margin. */
        private String productId;
        private int credits;
        private int usdCents;
        private String badge;
        private String line;
    }
}
