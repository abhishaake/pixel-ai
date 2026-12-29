package com.av.pixel.jobs;

import com.av.pixel.content.ContentJson;
import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.request.v2.StartJobRequest;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** All effects and models of 8.0 as docs/ios-revamp/content/content.py of the app repository writes them, but with invented prompts and addresses. */
final class Kit {

    final Map<String, Effect> effects = new LinkedHashMap<>();
    final Map<String, AiModel> models = new LinkedHashMap<>();

    Kit () {
        try (InputStream in = Kit.class.getResourceAsStream("/jobs/kit.json")) {
            JsonNode json = ContentJson.read(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            json.get("effects").forEach(node -> {
                Effect effect = ContentJson.convert(node, Effect.class, "effects");
                effects.put(effect.getId(), effect);
            });
            json.get("models").forEach(node -> {
                AiModel model = ContentJson.convert(node, AiModel.class, "models");
                models.put(model.getId(), model);
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    LiveEffect live (Effect effect) {
        return live(effect, effect.getRecipe().getSteps());
    }

    LiveEffect live (Effect effect, List<Step> steps) {
        Map<String, String> clips = new LinkedHashMap<>();
        effect.getRecipe().getSteps().stream().filter(step -> step.getClip() != null)
                .forEach(step -> clips.put(step.getClip(), "media/" + step.getClip() + "-x.mp4"));
        return new LiveEffect(3, "recipe-print", effect, steps, List.of(), models, clips);
    }

    /** What the app sends when somebody only adds the photos: for each choice the option that costs what the effect costs. */
    static StartJobRequest filled (Effect effect, String id) {
        Map<String, String> photos = new LinkedHashMap<>();
        Map<String, String> options = new LinkedHashMap<>();
        Map<String, String> words = new LinkedHashMap<>();
        Integer credits = null;
        for (FormPiece piece : effect.getForm()) {
            if ("photo".equals(piece.getType())) {
                photos.put(piece.getKey(), "photo-" + piece.getKey());
            } else if ("words".equals(piece.getType())) {
                words.put(piece.getKey(), "Happy birthday");
            } else if (piece.getOptions() != null) {
                FormPiece.Option usual = piece.getOptions().stream().filter(option -> Integer.valueOf(effect.getCredits()).equals(option.getCredits()))
                        .findFirst().orElse(piece.getOptions().getFirst());
                options.put(piece.getKey(), usual.getId());
                credits = usual.getCredits() == null ? credits : usual.getCredits();
            }
        }
        return new StartJobRequest().setId(id).setEffect(effect.getId()).setPhotos(photos).setOptions(options).setWords(words)
                .setSwitches(Map.of()).setCredits(credits == null ? effect.getCredits() : credits).setFree(false);
    }
}
