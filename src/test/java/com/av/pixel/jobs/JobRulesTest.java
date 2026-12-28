package com.av.pixel.jobs;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.FormPiece.Option;
import com.av.pixel.content.draft.Recipe;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.content.draft.Recipe.Variant;
import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.LiveContent.LiveModel;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.jobs.JobRules.Answers;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobRulesTest {

    private static final AiModel PAINTER = new AiModel().setId("painter").setKind("image").setProvider("fal").setEndpoint("a/b/edit").setTextEndpoint("a/b")
            .setPhotoField("image_urls").setMaxPhotos(4).setShapeWithPhoto(true)
            .setShapes(List.of(new AiModel.Shape().setId("tall").setSettings(Map.of("aspect_ratio", "9:16")),
                    new AiModel.Shape().setId("wide").setSettings(Map.of("aspect_ratio", "16:9"))))
            .setTiers(List.of(tier("small", 10), tier("big", 20)));

    /** Every kind of question an app can ask. */
    private static final Effect EFFECT = new Effect().setId("all").setTitle("All").setKind("image").setCredits(200).setForm(List.of(
            new FormPiece().setType("photo").setKey("photo").setSubject("person"),
            new FormPiece().setType("choice").setKey("style").setOptions(List.of(new Option().setId("oil"), new Option().setId("ink"))),
            new FormPiece().setType("quality").setKey("size").setOptions(List.of(new Option().setId("small").setCredits(140),
                    new Option().setId("standard").setCredits(200))),
            new FormPiece().setType("shape").setKey("shape").setOptions(List.of(new Option().setId("tall"), new Option().setId("wide"))),
            new FormPiece().setType("words").setKey("name").setMax(10),
            new FormPiece().setType("words").setKey("note").setMax(10).setOptional(true),
            new FormPiece().setType("switch").setKey("snow")))
            .setRecipe(new Recipe().setTimeLimitSeconds(120)
                    .setSteps(List.of(new Step().setModel("painter").setTier("big").setPrompt("{{style}} for {{name}}{{note}}. {{snow}}").setImages(List.of("photo"))))
                    .setBackup(List.of(new Step().setModel("painter").setTier("big").setPrompt("again {{name}}").setImages(List.of("photo"))))
                    .setVariants(List.of(new Variant().setKey("size").setOption("small").setStep(1).setTier("small")))
                    .setTexts(Map.of("style", Map.of("oil", "In oil", "ink", "In ink"), "snow", Map.of("true", "It snows."))));

    private static AiModel.Tier tier (String id, long cost) {
        return new AiModel.Tier().setId(id).setCostMicros(cost).setSettings(Map.of("aspect_ratio", "1:1"));
    }

    private static StartJobRequest request () {
        return new StartJobRequest().setPhotos(new HashMap<>(Map.of("photo", "p1")))
                .setOptions(new HashMap<>(Map.of("style", "ink", "size", "small", "shape", "wide")))
                .setWords(new HashMap<>(Map.of("name", "Asha"))).setSwitches(new HashMap<>(Map.of("snow", true)));
    }

    private static LiveEffect live (List<Step> steps) {
        return new LiveEffect(1, "print", EFFECT, steps, List.of(), Map.of("painter", PAINTER), Map.of());
    }

    private static Job plan (StartJobRequest request) {
        return JobRules.plan(live(EFFECT.getRecipe().getSteps()), JobRules.read(EFFECT, request));
    }

    private static void isRefused (String code, StartJobRequest request) {
        assertEquals(code, assertThrows(Refusal.class, () -> JobRules.read(EFFECT, request)).getData().get("code"));
    }

    @Test
    void priceAndTierComeFromTheSameOption () {
        Job small = plan(request());
        assertEquals(140, small.getCredits());
        assertEquals("small", small.getNormal().getFirst().getTier());
        StartJobRequest standard = request();
        standard.getOptions().put("size", "standard");
        assertEquals(200, plan(standard).getCredits());
        assertEquals("big", plan(standard).getNormal().getFirst().getTier());
    }

    @Test
    void copiesEverythingWithTheAnswersFilledIn () {
        Job job = plan(request());
        assertEquals("In ink for Asha. It snows.", job.getNormal().getFirst().getPrompt());
        assertEquals("again Asha", job.getBackup().getFirst().getPrompt());
        assertEquals("big", job.getBackup().getFirst().getTier(), "choices for a tier are only about the normal steps");
        assertEquals(Map.of("aspect_ratio", "16:9"), job.getNormal().getFirst().getSettings());
        assertEquals("{{style}} for {{name}}{{note}}. {{snow}}", EFFECT.getRecipe().getSteps().getFirst().getPrompt(), "the content itself stays as it is");
        assertEquals(Path.NORMAL, job.getPath());
        assertEquals(120, job.getLimitSeconds());
        StartJobRequest noSnow = request();
        noSnow.getSwitches().clear();
        assertEquals("In ink for Asha. ", plan(noSnow).getNormal().getFirst().getPrompt(), "a switch nobody touched is off, as in the app");
    }

    @Test
    void startsWithTheBackupWhenTheLiveContentSaysSo () {
        assertEquals(Path.BACKUP, JobRules.plan(live(EFFECT.getRecipe().getBackup()), JobRules.read(EFFECT, request())).getPath());
    }

    @Test
    void takesExactlyTheKeysOfTheForm () {
        StartJobRequest request = request();
        request.getOptions().put("style", "chalk");
        isRefused("form", request);
        request = request();
        request.getOptions().remove("style");
        isRefused("form", request);
        request = request();
        request.getOptions().put("other", "ink");
        isRefused("form", request);
        request = request();
        request.getPhotos().put("other", "p2");
        isRefused("form", request);
        request = request();
        request.getPhotos().clear();
        isRefused("form", request);
        request = request();
        request.getSwitches().put("rain", true);
        isRefused("form", request);
        request = request();
        request.getWords().put("photo", "x");
        isRefused("form", request);
        isRefused("form", new StartJobRequest());
    }

    @Test
    void theMusicIsCopiedIntoTheJob () {
        Effect effect = new Effect().setId("dance").setKind("video").setCredits(200)
                .setRecipe(new Recipe().setSteps(EFFECT.getRecipe().getSteps()).setFree(EFFECT.getRecipe().getBackup()).setMusic("ref/music/beat"));
        LiveEffect live = new LiveEffect(1, "print", effect, effect.getRecipe().getSteps(), effect.getRecipe().getFree(), Map.of("painter", PAINTER), Map.of("ref/music/beat", "media/beat.mp4"));
        Answers answers = new Answers(Map.of(), Map.of(), Map.of(), Map.of());
        Job job = JobRules.plan(live, answers);
        assertEquals("media/beat.mp4", job.getMusic());
        assertEquals("media/beat.mp4", JobRules.planTest(live, answers, "normal").orElseThrow().getMusic(), "whoever approves it hears it");
        JobRules.makeFree(job, live, answers);
        assertEquals("media/beat.mp4", job.getMusic());
        assertNull(plan(request()).getMusic());
    }

    @Test
    void wordsAreNeededShortAndClean () {
        StartJobRequest request = request();
        request.getWords().put("name", "12345678901");
        isRefused("form", request);
        request.getWords().put("name", " ");
        isRefused("form", request);
        request.getWords().put("name", "{{ }}");
        isRefused("words", request);
        request.getWords().put("name", "e" + "\u0301".repeat(500));
        isRefused("form", request);
        request.getWords().put("name", "{{note}}\n");
        request.getWords().put("note", "1234567890");
        Answers answers = JobRules.read(EFFECT, request);
        assertEquals(Map.of("name", "note", "note", "1234567890"), answers.words());
    }

    @Test
    void idsAreStrict () {
        JobRules.checkId("0f8fad5b-d9cb-469f-a165-70867728950e");
        for (String id : new String[]{null, "", "0F8FAD5B-D9CB-469F-A165-70867728950E", "0f8fad5b-d9cb-469f-a165-70867728950e ", "0f8fad5bd9cb469fa16570867728950e",
                "0f8fad5b-d9cb-469f-a165-70867728950e\n"}) {
            assertThrows(Refusal.class, () -> JobRules.checkId(id));
        }
    }

    @Test
    void someEffectsAreOnlyForAdults () {
        Effect adults = new Effect().setAdultsOnly(true);
        Effect everybody = new Effect();
        FormPiece person = new FormPiece().setSubject("person");
        FormPiece pet = new FormPiece().setSubject("pet");
        assertEquals("face", problem(adults, person));
        assertNull(problem(adults, person, new Face(18, 22, .2)));
        assertEquals("adult", problem(adults, person, new Face(17, 22, .2)));
        assertEquals("adult", problem(adults, person, new Face(30, 40, .5), new Face(4, 8, .01)), "every face counts, also a small one");
        assertNull(problem(adults, pet));
        assertEquals("adult", problem(adults, pet, new Face(4, 8, .2)), "or a child could be sent as a pet");
        assertEquals("adult", problem(adults, new FormPiece().setSubject("any"), new Face(4, 8, .2)));
        assertNull(problem(everybody, person, new Face(4, 8, .5)));
        assertEquals("unsafe", JobRules.photoProblem(everybody, pet, new PhotoFindings(Verdict.REFUSED, List.of()), 20));
    }

    @Test
    void someEffectsNeedOneFace () {
        Effect one = new Effect().setChecks(List.of("one-face"));
        FormPiece person = new FormPiece().setSubject("person");
        assertEquals("face", problem(one, person));
        assertNull(problem(one, person, new Face(25, 35, .3)));
        assertEquals("faces", problem(one, person, new Face(25, 35, .1), new Face(25, 35, .29)));
        assertNull(problem(one, person, new Face(25, 35, .09), new Face(25, 35, .3), new Face(25, 35, .05)), "somebody in the background");
        assertEquals("faces", problem(one, person, new Face(25, 35, 0), new Face(25, 35, 0)));
        assertNull(problem(one, new FormPiece().setSubject("any")), "only a photo of a person");
        assertEquals("adult", problem(new Effect().setAdultsOnly(true).setChecks(List.of("one-face")), person, new Face(4, 8, .01), new Face(25, 35, .3)));
    }

    @Test
    void aPetIsNoPerson () {
        Effect pets = new Effect().setChecks(List.of("no-face"));
        for (String subject : List.of("pet", "any")) {
            FormPiece piece = new FormPiece().setSubject(subject);
            assertEquals("person", problem(pets, piece, new Face(4, 8, .01)));
            assertNull(problem(pets, piece, new Face(4, 8, .009)));
            assertNull(problem(pets, piece));
            assertNull(problem(new Effect(), piece, new Face(4, 8, .3)), "only when the effect asks");
        }
        assertNull(problem(pets, new FormPiece().setSubject("person"), new Face(4, 8, .3)));
    }

    @Test
    void theClipOfTheUserIsOneOfThePhotos () {
        Effect effect = new Effect().setId("dance").setKind("video").setCredits(200).setChecks(List.of("strict")).setForm(List.of(
                new FormPiece().setType("photo").setKey("photo").setSubject("person"), new FormPiece().setType("clip").setKey("moves").setMax(5)))
                .setRecipe(new Recipe().setSteps(List.of(new Step().setModel("painter").setTier("big").setImages(List.of("photo")).setClip("moves"))));
        assertThrows(Refusal.class, () -> JobRules.read(effect, new StartJobRequest().setPhotos(Map.of("photo", "p1"))));
        Answers answers = JobRules.read(effect, new StartJobRequest().setPhotos(Map.of("photo", "p1", "moves", "c1")));
        Job job = JobRules.plan(new LiveEffect(1, "print", effect, effect.getRecipe().getSteps(), List.of(), Map.of("painter", PAINTER), Map.of()), answers);
        assertEquals(Map.of("photo", "p1", "moves", "c1"), job.getPhotos());
        assertEquals(Map.of(), job.getClips());
        assertEquals("moves", job.getNormal().getFirst().getClip());
        assertEquals(List.of("strict"), job.getChecks());
        assertNull(plan(request()).getChecks());
    }

    private static String problem (Effect effect, FormPiece piece, Face... faces) {
        return JobRules.photoProblem(effect, piece, new PhotoFindings(Verdict.FINE, List.of(faces)), 20);
    }

    /** With the real models: whatever the app can choose there makes a request the company knows. */
    @Test
    void everyModelOfThePageTakesAnOwnIdea () {
        List<AiModel> shown = new Kit().models.values().stream().filter(AiModel::isShown).toList();
        assertTrue(shown.size() > 8, "only " + shown.size());
        for (AiModel model : shown) {
            for (AiModel.Tier tier : model.getTiers().stream().filter(one -> one.getCredits() != null).toList()) {
                for (boolean withPhoto : new boolean[]{false, true}) {
                    if ((withPhoto ? model.getEndpoint() : model.getTextEndpoint()) == null) {
                        continue;
                    }
                    boolean hasShape = !withPhoto || model.isShapeWithPhoto();
                    String shape = hasShape ? model.getShapes().getFirst().getId() : null;
                    StartJobRequest request = new StartJobRequest().setWords(Map.of("idea", "A fox")).setPhotos(withPhoto ? Map.of("photo", "p1") : null);
                    Job job = JobRules.plan(new LiveModel(3, model), tier, JobRules.read(model, request), shape);
                    assertEquals(tier.getCredits(), job.getCredits());
                    assertEquals("video".equals(model.getKind()) ? 480 : 180, job.getLimitSeconds());
                    JobInput input = JobInput.of(job.getNormal().getFirst(), model, name -> "https://photo.test/" + name, clip -> null);
                    assertEquals(withPhoto ? model.getEndpoint() : model.getTextEndpoint(), input.endpoint());
                    assertEquals("A fox", input.input().get("prompt"));
                    assertEquals(withPhoto, model.getPhotoField() != null && input.input().containsKey(model.getPhotoField()));
                    assertTrue(!hasShape || input.input().entrySet().containsAll(model.getShapes().getFirst().getSettings().entrySet()), model.getId());
                }
            }
        }
    }
}
