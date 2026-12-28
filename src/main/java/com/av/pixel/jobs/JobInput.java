package com.av.pixel.jobs;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Recipe.Step;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** What one step sends to its model, in the words of that model. The model record knows them, so a new model needs no code. */
record JobInput (String endpoint, Map<String, Object> input) {

    /**
     * @param picture from the key of a photo, or step1, to an address the company can open
     * @param clip    from the name of a clip of ours, or the key of one in the form, to such an address
     */
    static JobInput of (Step step, AiModel model, UnaryOperator<String> picture, UnaryOperator<String> clip) {
        boolean fromWords = step.getImages().isEmpty();
        Map<String, Object> input = new LinkedHashMap<>(model.tier(step.getTier()).getSettings());
        input.putAll(step.getSettings());
        if (!fromWords && !model.isShapeWithPhoto()) {
            // The result gets the shape of the photo, and some models refuse a field they do not have there
            model.getShapes().forEach(shape -> input.keySet().removeAll(shape.getSettings().keySet()));
        }
        if (step.getPrompt() != null && !step.getPrompt().isBlank()) {
            input.put("prompt", step.getPrompt());
        }
        if (!fromWords) {
            List<String> pictures = step.getImages().stream().map(picture).toList();
            input.put(model.getPhotoField(), model.getPhotoField().endsWith("s") ? pictures : pictures.getFirst());
        }
        if (step.getEndImage() != null) {
            input.put(model.getEndField(), picture.apply(step.getEndImage()));
        }
        if (step.getClip() != null) {
            input.put(model.getClipField(), clip.apply(step.getClip()));
        }
        return new JobInput(fromWords ? model.getTextEndpoint() : model.getEndpoint(), input);
    }
}
