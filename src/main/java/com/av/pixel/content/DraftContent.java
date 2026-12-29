package com.av.pixel.content;

import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.Recipe.Step;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The same as {@link LiveContent}, but from the drafts, so that an effect can be tried out before anybody gets it.
 * Only for tests of an admin, never for users.
 */
@Service
@AllArgsConstructor
public class DraftContent {

    /** No version has this number */
    public static final int DRAFT = 0;

    private final ContentDrafts drafts;

    /**
     * The switches are not asked: an effect is often off because somebody is repairing it.
     *
     * @return the effect as it is written now, with the fingerprint of its recipe. Empty when there is none, or it has no
     * recipe, or a model, clip or music of ours that it names is not there or not ready
     */
    public Optional<LiveEffect> effect (String id) {
        Content all = drafts.read();
        Content content = all.withReadyModels();
        Effect effect = content.effects().get(id);
        if (effect == null || effect.getForm() == null || effect.getRecipe() == null || effect.getRecipe().getSteps() == null
                || effect.getRecipe().getSteps().isEmpty()) {
            return Optional.empty();
        }
        Map<String, String> clips = new LinkedHashMap<>();
        for (Step step : ContentCheck.allSteps(effect.getRecipe())) {
            if (!content.models().containsKey(step.getModel()) || content.models().get(step.getModel()).tier(step.getTier()) == null) {
                return Optional.empty();
            }
        }
        for (String name : ContentCheck.privateFiles(effect.getRecipe())) {
            if (!content.media().containsKey(name)) {
                return Optional.empty();
            }
            clips.put(name, content.media().get(name).getKey());
        }
        List<Step> free = effect.isFree() ? effect.getRecipe().getFree() : List.of();
        return Optional.of(new LiveEffect(DRAFT, ContentCheck.fingerprint(effect, all), effect, effect.getRecipe().getSteps(), free, content.models(), clips));
    }
}
