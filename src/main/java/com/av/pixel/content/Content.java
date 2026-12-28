package com.av.pixel.content;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.HomeLayout;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.draft.StorePage;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * All drafts at one moment. Each map goes from id to record, in the order in which it is shown.
 *
 * @param packCredits what each product id gives that was ever for sale. This can never change
 */
public record Content (Map<String, Effect> effects,
                       Map<String, AiModel> models,
                       HomeLayout home,
                       Map<String, Campaign> campaigns,
                       StorePage store,
                       Map<String, MediaAsset> media,
                       Map<String, Integer> packCredits) {

    /** Without models that are still being written. */
    public Content withReadyModels () {
        Map<String, AiModel> ready = new LinkedHashMap<>();
        models.values().stream().filter(AiModel::isReady).forEach(model -> ready.put(model.getId(), model));
        return new Content(effects, ready, home, campaigns, store, media, packCredits);
    }

    /** Changes with every edit, so a Publish can tell that it sends exactly what was looked at. */
    public String fingerprint () {
        Map<String, String> files = new HashMap<>();
        media.forEach((name, asset) -> files.put(name, asset.getKey() + " " + asset.getFocus()));
        return ContentJson.fingerprint(List.of(effects.values(), models.values(), campaigns.values(), files,
                String.valueOf(home == null ? null : ContentJson.fingerprint(home)), String.valueOf(store == null ? null : ContentJson.fingerprint(store))));
    }

    /** Something the CDN can show as a picture. */
    public boolean hasPublicPicture (Object name) {
        MediaAsset asset = name instanceof String text ? media.get(text) : null;
        return asset != null && !asset.isHidden() && MediaProbe.WEBP.equals(asset.getType());
    }

    public boolean hasReadyEffect (Object id) {
        return id instanceof String name && effects.containsKey(name) && effects.get(name).isReady();
    }
}
