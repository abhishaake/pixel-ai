package com.av.pixel.jobs;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.request.v2.StartJobRequest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobInputTest {

    private final Kit kit = new Kit();

    private List<JobInput> inputs (Effect effect, StartJobRequest request) {
        Job job = JobRules.plan(kit.live(effect), JobRules.read(effect, request));
        assertEquals(request.getCredits(), job.getCredits(), effect.getId());
        List<JobInput> inputs = new ArrayList<>();
        for (Step step : job.getNormal()) {
            AiModel model = job.getModels().get(step.getModel());
            assertNotNull(model.tier(step.getTier()), effect.getId());
            inputs.add(JobInput.of(step, model, name -> "link:" + name, clip -> "clip:" + job.getClips().get(clip)));
        }
        return inputs;
    }

    /** The bodies that docs/ios-revamp/samples/make/make.py really sent to the same models, without the prompt. */
    private static final Map<String, Object> H3 = Map.of("duration", 5, "resolution", "768P", "prompt_expansion_mode", "disabled",
            "generate_audio", true, "enable_safety_checker", true);
    private static final Map<String, Object> DREAM = Map.of("trim_first_second", true, "enable_safety_checker", true);

    @Test
    void everyEffectOfTheKitSendsWhatItsModelsKnow () {
        assertEquals(48, kit.effects.size());
        int videos = 0;
        for (Effect effect : kit.effects.values()) {
            List<JobInput> inputs = inputs(effect, Kit.filled(effect, null));
            for (int i = 0; i < inputs.size(); i++) {
                String at = effect.getId() + " step " + (i + 1);
                Step step = effect.getRecipe().getSteps().get(i);
                Map<String, Object> input = new HashMap<>(inputs.get(i).input());
                Object prompt = input.remove("prompt");
                List<String> links = step.getImages().stream().map(name -> "link:" + name).toList();
                Map<String, Object> wanted = new HashMap<>();
                switch (step.getModel()) {
                    case "h3-max-turbo" -> {
                        assertEquals("company/h3-max-turbo/with-photo", inputs.get(i).endpoint(), at);
                        wanted.putAll(H3);
                        wanted.put("image_url", links.getFirst());
                        if (step.getEndImage() != null) {
                            wanted.put("end_image_url", "link:" + step.getEndImage());
                        }
                        videos++;
                    }
                    case "dreamactor-2" -> {
                        assertEquals("company/dreamactor-2/with-photo", inputs.get(i).endpoint(), at);
                        wanted.putAll(DREAM);
                        wanted.put("image_url", links.getFirst());
                        wanted.put("video_url", "clip:media/" + step.getClip() + "-x.mp4");
                        videos++;
                    }
                    case "nano-banana-3" -> wanted.putAll(Map.of("aspect_ratio", "9:16", "resolution", "1K", "image_urls", links));
                    case "seedream-5-5" -> wanted.putAll(Map.of("image_size", Map.of("width", 1088, "height", 1920), "image_urls", links));
                    case "gpt-image-2-6" -> wanted.putAll(Map.of("image_size", Map.of("width", 1088, "height", 1920), "quality", "medium", "image_urls", links));
                    case "seedvr-2" -> wanted.putAll(Map.of("upscale_mode", "factor", "upscale_factor", 2, "image_url", links.getFirst()));
                    default -> throw new AssertionError("a new model in the kit: " + step.getModel());
                }
                assertEquals(wanted, input, at);
                if (Set.of("dreamactor-2", "seedvr-2").contains(step.getModel())) {
                    assertEquals(null, prompt, at + " takes no prompt");
                } else {
                    assertFalse(((String) prompt).isBlank(), at);
                    assertFalse(((String) prompt).contains("{{"), at);
                }
            }
        }
        assertTrue(videos > 20, "only " + videos);
    }

    /** This repository is public. The real prompts and addresses are only in the database. */
    @Test
    void theKitHasNoRealPrompt () {
        for (Effect effect : kit.effects.values()) {
            Stream.of(effect.getRecipe().getSteps(), effect.getRecipe().getBackup(), effect.getRecipe().getFree()).flatMap(List::stream)
                    .map(Step::getPrompt).filter(Objects::nonNull)
                    .forEach(prompt -> assertTrue(prompt.startsWith("Invented words for " + effect.getId() + ", ") && prompt.length() < 150, effect.getId()));
        }
        kit.models.values().forEach(model -> Stream.of(model.getEndpoint(), model.getTextEndpoint()).filter(Objects::nonNull)
                .forEach(address -> assertTrue(address.startsWith("company/"), model.getId())));
    }

    @Test
    void theSmallVideoUsesTheSmallTier () {
        Effect effect = kit.effects.get("squishy-toy-me");
        StartJobRequest request = Kit.filled(effect, null).setOptions(Map.of("size", "small")).setCredits(140);
        assertEquals("480P", inputs(effect, request).getFirst().input().get("resolution"));
    }

    @Test
    void usesTheWordsOfTheModel () {
        AiModel model = new AiModel().setEndpoint("x/with").setTextEndpoint("x/words").setPhotoField("start_image_url").setEndField("last").setClipField("moves")
                .setShapes(List.of(new AiModel.Shape().setId("tall").setSettings(Map.of("ratio", "9:16"))))
                .setTiers(List.of(new AiModel.Tier().setId("t").setSettings(Map.of("a", 1, "seed", 1))));
        Step step = new Step().setModel("m").setTier("t").setPrompt("p").setImages(List.of("photo")).setEndImage("step1").setClip("c")
                .setSettings(Map.of("ratio", "9:16", "seed", 7));
        JobInput input = JobInput.of(step, model, name -> "link:" + name, clip -> "clip:" + clip);
        assertEquals("x/with", input.endpoint());
        assertEquals(Map.of("a", 1, "seed", 7, "prompt", "p", "start_image_url", "link:photo", "last", "link:step1", "moves", "clip:c"), input.input(),
                "with a photo this model takes no shape");
        assertEquals("9:16", JobInput.of(step, model.setShapeWithPhoto(true), name -> name, clip -> clip).input().get("ratio"));
        model.setShapeWithPhoto(false).setPhotoField("image_urls");
        assertEquals(List.of("link:photo"), JobInput.of(step, model, name -> "link:" + name, clip -> clip).input().get("image_urls"));

        // The key of a clip in the form goes the same way
        assertEquals("clip:myMoves", JobInput.of(step.setClip("myMoves"), model, name -> name, clip -> "clip:" + clip).input().get("moves"));

        JobInput words = JobInput.of(new Step().setTier("t").setPrompt("p").setSettings(Map.of("ratio", "9:16")), model, name -> name, clip -> clip);
        assertEquals("x/words", words.endpoint());
        assertEquals(Map.of("a", 1, "seed", 1, "prompt", "p", "ratio", "9:16"), words.input());
    }
}
