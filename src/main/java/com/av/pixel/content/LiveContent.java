package com.av.pixel.content;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.Recipe.Step;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the server itself uses to make an effect: the price, prompts and models of the live version, never a draft.
 * The switches are read each time, so an effect that was switched off stops at once.
 */
@Service
@AllArgsConstructor
public class LiveContent {

    private final ContentPublisher publisher;

    /**
     * @param recipe the fingerprint to keep with a result, so that a person can approve exactly this recipe
     * @param steps  the normal steps, or the backup when a model of the normal ones is switched off
     * @param free   the steps for the free picture, empty when it is not offered or is switched off
     * @param clips  name of each private clip or music and its file
     */
    public record LiveEffect (int version, String recipe, Effect effect, List<Step> steps, List<Step> free, Map<String, AiModel> models,
                              Map<String, String> clips) {
    }

    public record LiveModel (int version, AiModel model) {
    }

    /** Whether somebody switched all making off for now */
    public boolean isMakingOff () {
        return publisher.state().isOffMaking();
    }

    /** For somebody's own idea. @return empty when it is not offered there or is switched off */
    public Optional<LiveModel> model (String id) {
        ContentState state = publisher.state();
        ContentVersion version = publisher.version(state.getLive());
        AiModel model = version == null ? null : version.getModels().get(id);
        if (model == null || !model.isReady() || !model.isShown() || state.getOffModels().contains(id)
                || model.getTiers().stream().allMatch(tier -> tier.getCredits() == null)) {
            return Optional.empty();
        }
        return Optional.of(new LiveModel(version.getNumber(), model));
    }

    /** For links that phones open, such as effect:pet-dance. @return what is wrong with it, or null when it leads somewhere now */
    public String linkProblem (String link) {
        String[] parts = StringUtils.defaultString(link).split(":", 2);
        String target = parts.length < 2 ? "" : parts[1];
        return switch (parts[0]) {
            case "effect" -> effect(target).isPresent() ? null : "This effect is not live";
            case "group" -> !groups().contains(target) ? "There is no such group"
                    : effects().stream().anyMatch(effect -> target.equals(effect.getGroup())) ? null : "Nothing in this group is live";
            case "model" -> model(target).isPresent() ? null : "This model is not live";
            case "page" -> ContentRules.PAGES.contains(target) ? null : "There is no such page";
            case "search" -> !AppSearch.find(effects(), target).isEmpty() ? null : "This search finds nothing";
            default -> "It must begin with effect: group: model: page: or search:";
        };
    }

    private List<Effect> effects () {
        ContentState state = publisher.state();
        ContentVersion version = publisher.version(state.getLive());
        return version == null ? List.of() : version.getEffects().values().stream().filter(effect -> ContentPublisher.isAvailable(effect, state)).toList();
    }

    /** As the phones got them. */
    private List<String> groups () {
        ContentVersion version = publisher.version(publisher.state().getLive());
        List<String> groups = new ArrayList<>();
        if (version != null) {
            ContentJson.read(version.getFiles().get(ContentBuilder.HOME).getJson()).path("groups").forEach(group -> groups.add(group.asText()));
        }
        return groups;
    }

    /** @return empty when it is not live or is switched off */
    public Optional<LiveEffect> effect (String id) {
        ContentState state = publisher.state();
        ContentVersion version = publisher.version(state.getLive());
        Effect effect = version == null ? null : version.getEffects().get(id);
        if (effect == null || !ContentPublisher.isAvailable(effect, state)) {
            return Optional.empty();
        }
        List<Step> steps = ContentPublisher.works(effect.getRecipe().getSteps(), state) ? effect.getRecipe().getSteps() : effect.getRecipe().getBackup();
        List<Step> free = effect.isFree() && !state.isOffFree() && ContentPublisher.works(effect.getRecipe().getFree(), state) ? effect.getRecipe().getFree() : List.of();
        return Optional.of(new LiveEffect(version.getNumber(), version.getRecipes().get(id), effect, steps, free, version.getModels(), version.getClips()));
    }
}
