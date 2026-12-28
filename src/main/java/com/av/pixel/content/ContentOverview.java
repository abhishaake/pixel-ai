package com.av.pixel.content;

import com.av.pixel.content.ContentCheck.Price;
import com.av.pixel.content.Problems.Problem;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.exception.Error;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** What the lists of the admin page show next to each draft, and what is wrong with a single one while it is being written. */
@Service
public class ContentOverview {

    private static final Set<String> WITH_ID = Set.of("effects", "models", "campaigns");
    private static final Set<String> WITHOUT_ID = Set.of("home", "store");

    private final ContentConfig config;
    private final ContentDrafts drafts;
    private final ContentPublisher publisher;
    private final Clock clock;

    @Autowired
    public ContentOverview (ContentConfig config, ContentDrafts drafts, ContentPublisher publisher) {
        this(config, drafts, publisher, Clock.systemUTC());
    }

    ContentOverview (ContentConfig config, ContentDrafts drafts, ContentPublisher publisher, Clock clock) {
        this.config = config;
        this.drafts = drafts;
        this.publisher = publisher;
        this.clock = clock;
    }

    /**
     * @param live    it is in the version that is live
     * @param changed it is live, and the next Publish would change it
     * @param off     switched off by hand
     * @param tested  somebody approved a result of exactly this recipe
     */
    public record EffectState (boolean ready, boolean live, boolean changed, boolean off, boolean tested, List<Price> prices) {
    }

    public record ModelState (boolean live, boolean changed, boolean off) {
    }

    /** @param withoutDraft effects and models that are live, but whose draft was removed: from id to name */
    public record Overview (int live, Map<String, EffectState> effects, Map<String, ModelState> models, Map<String, Map<String, String>> withoutDraft) {
    }

    /** @param recipe the fingerprint to approve, or null while there is no recipe */
    public record Checked (List<Problem> problems, List<Price> prices, String recipe, boolean tested) {
    }

    public Overview overview () {
        ContentState state = publisher.state();
        ContentVersion live = publisher.version(state.getLive());
        Content content = drafts.read();
        Content ready = content.withReadyModels();
        JsonNode onPhones = live == null ? null : ContentChanges.file(live, ContentBuilder.CATALOG).path("effects");
        Map<String, EffectState> effects = new LinkedHashMap<>();
        content.effects().forEach((id, effect) -> {
            Effect before = live == null ? null : live.getEffects().get(id);
            effects.put(id, new EffectState(effect.isReady(), before != null,
                    before != null && (!effect.isReady() || ContentChanges.isChanged(before, live.getClips(), onPhones.path(id), effect, content)),
                    state.getOffEffects().contains(id), ContentCheck.isTested(effect, content), ContentCheck.prices(effect, ready)));
        });
        Map<String, ModelState> models = new LinkedHashMap<>();
        content.models().forEach((id, model) -> {
            AiModel before = live == null ? null : live.getModels().get(id);
            models.put(id, new ModelState(before != null, before != null && ContentChanges.isChanged(before, model), state.getOffModels().contains(id)));
        });
        return new Overview(state.getLive(), effects, models, Map.of(
                "effects", withoutDraft(live == null ? Map.of() : live.getEffects(), content.effects(), Effect::getTitle),
                "models", withoutDraft(live == null ? Map.of() : live.getModels(), content.models(), AiModel::getName)));
    }

    private static <T> Map<String, String> withoutDraft (Map<String, T> live, Map<String, T> drafts, Function<T, String> name) {
        Map<String, String> names = new LinkedHashMap<>();
        live.forEach((id, record) -> {
            if (!drafts.containsKey(id)) {
                names.put(id, name.apply(record));
            }
        });
        return names;
    }

    /**
     * @param part effects, models or campaigns with an id, or home or store without one. The record is checked as if it
     *             were ready
     */
    public Checked check (String part, String id) {
        if (!WITHOUT_ID.contains(part) && (!WITH_ID.contains(part) || id == null)) {
            throw new Error(HttpStatus.BAD_REQUEST, "part must be effects, models or campaigns with an id, or home or store");
        }
        Content content = drafts.read();
        Content ready = content.withReadyModels();
        Map<String, ?> records = switch (part) {
            case "effects" -> content.effects();
            case "models" -> content.models();
            case "campaigns" -> content.campaigns();
            default -> null;
        };
        if (records != null && !records.containsKey(id)) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no draft " + id);
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        // A model is looked at itself. Everybody else may only use those that are ready
        List<Problem> problems = ContentCheck.one(part, id, "models".equals(part) ? content : ready, config.isLive(), now);
        if ("models".equals(part)) {
            return new Checked(problems, ContentCheck.prices(content.models().get(id), content), null, false);
        }
        if (!"effects".equals(part)) {
            return new Checked(problems, List.of(), null, false);
        }
        Effect effect = content.effects().get(id);
        return new Checked(problems, ContentCheck.prices(effect, ready), ContentCheck.recipe(effect, content), ContentCheck.isTested(effect, content));
    }
}
