package com.av.pixel.jobs;

import com.av.pixel.content.ContentRules;
import com.av.pixel.content.LiveContent.LiveEffect;
import com.av.pixel.content.LiveContent.LiveModel;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.AiModel.Shape;
import com.av.pixel.content.draft.AiModel.Tier;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.FormPiece.Option;
import com.av.pixel.content.draft.Recipe;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.content.draft.Recipe.Variant;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Job.Agreed;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.photos.ClipCheck;
import com.av.pixel.request.v2.StartJobRequest;
import com.av.pixel.safety.IdeaCheck.Answer;
import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Checks what somebody filled in against the form of the effect, and works out the price and the steps from it. */
final class JobRules {

    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    /** The app uses the same number when a form piece names none. */
    private static final int USUAL_LENGTH = 200;

    static final String IDEA = "idea";
    private static final String TEST = "test:";
    /** The same limits as in the recipes of the effects */
    private static final int VIDEO_SECONDS = 480;
    private static final int IMAGE_SECONDS = 180;
    /** From this share of the picture on it counts as a face of a person in a photo of a pet or a thing. */
    private static final double A_FACE = 0.01;
    private static final int CLEARLY_BIGGER = 3;

    private JobRules () {
    }

    record Answers (Map<String, String> photos, Map<String, String> options, Map<String, String> words, Map<String, Boolean> switches) {
    }

    static void checkId (String id) {
        if (id == null || !ID.matcher(id).matches()) {
            throw form();
        }
    }

    static Refusal form () {
        return Refusal.form();
    }

    /** Takes exactly the keys of the form. A photo is only its id here: whether it can be used is decided later. */
    static Answers read (Effect effect, StartJobRequest request) {
        Map<String, String> photos = copy(request.getPhotos());
        Map<String, String> options = copy(request.getOptions());
        Map<String, String> words = copy(request.getWords());
        Map<String, Boolean> switches = copy(request.getSwitches());
        Answers answers = new Answers(new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
        for (FormPiece piece : effect.getForm()) {
            String key = piece.getKey();
            boolean optional = Boolean.TRUE.equals(piece.getOptional());
            switch (piece.getType()) {
                case "photo", ContentRules.CLIP -> {
                    String photo = photos.remove(key);
                    need(photo != null && !photo.isBlank() || photo == null && optional);
                    if (photo != null) {
                        answers.photos().put(key, photo);
                    }
                }
                case "words" -> {
                    int max = piece.getMax() == null ? USUAL_LENGTH : piece.getMax();
                    answers.words().put(key, clean(key, words.remove(key), max, optional));
                }
                case "switch" -> answers.switches().put(key, Boolean.TRUE.equals(switches.remove(key)));
                default -> {
                    String chosen = options.remove(key);
                    need(option(piece, chosen) != null);
                    answers.options().put(key, chosen);
                }
            }
        }
        need(photos.isEmpty() && options.isEmpty() && words.isEmpty() && switches.isEmpty());
        effect.getForm().stream().filter(piece -> ContentRules.isMust(piece) && !answers.switches().get(piece.getKey())).findFirst().ifPresent(piece -> {
            throw new Refusal(HttpStatus.UNPROCESSABLE_ENTITY, "agree", "Please confirm this first.").with("key", piece.getKey());
        });
        return answers;
    }

    /** What the user confirmed, in the words that stood there. {@link #read} let nobody through without it. @return null when nothing was asked */
    static List<Agreed> agreed (Effect effect, Date at) {
        List<Agreed> agreed = effect.getForm().stream().filter(ContentRules::isMust)
                .map(piece -> new Agreed().setKey(piece.getKey()).setLabel(piece.getLabel()).setAt(at)).toList();
        return agreed.isEmpty() ? null : agreed;
    }

    private static String clean (String key, String sent, int max, boolean optional) {
        String text = Objects.requireNonNullElse(sent, "");
        need(Prompt.fits(text, max));
        need(optional || !text.isBlank());
        String clean = Prompt.clean(text);
        if (clean.isEmpty() && !optional) {
            throw words(key);
        }
        return clean;
    }

    /** An own idea has the same form for every model: one text, and photos if the model takes them. */
    static Answers read (AiModel model, StartJobRequest request) {
        Map<String, String> sent = copy(request.getPhotos());
        Map<String, String> words = copy(request.getWords());
        need(copy(request.getOptions()).isEmpty() && copy(request.getSwitches()).isEmpty());
        need(!isBlank(sent.isEmpty() ? model.getTextEndpoint() : model.getEndpoint()) && sent.size() <= model.mostPhotos());
        Map<String, String> photos = new LinkedHashMap<>();
        for (int number = 1; number <= sent.size(); number++) {
            String key = number == 1 ? "photo" : "photo" + number;
            need(!isBlank(sent.get(key)));
            photos.put(key, sent.get(key));
        }
        String idea = clean(IDEA, words.remove(IDEA), model.getMaxWords(), false);
        need(words.isEmpty());
        return new Answers(photos, Map.of(), Map.of(IDEA, idea), Map.of());
    }

    static Refusal words (String key) {
        return new Refusal(HttpStatus.UNPROCESSABLE_ENTITY, "words", "We can't use these words. Please write something else.").with("key", key);
    }

    /** @param answer LANGUAGE or UNSAFE */
    static Refusal idea (Answer answer) {
        return answer == Answer.UNSAFE ? words(IDEA).with("reason", "unsafe") : new Refusal(HttpStatus.UNPROCESSABLE_ENTITY, "words",
                "Please write your idea in English. We can't check other languages yet.").with("key", IDEA).with("reason", "language");
    }

    static Refusal price (int credits) {
        return new Refusal(HttpStatus.CONFLICT, "price", "The price has changed. Please look at it again.").with("credits", credits);
    }

    static Refusal later () {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", "We can't make this right now. Please try again later.");
    }

    /** The app counts in the same way, see Answers.price in form_view.dart. */
    static int price (Effect effect, Answers answers) {
        return effect.getForm().stream().filter(ContentRules::hasPrices).findFirst()
                .map(piece -> option(piece, answers.options().get(piece.getKey())))
                .map(Option::getCredits).orElse(effect.getCredits());
    }

    /** Copies everything the work needs into the job, so a Publish in between changes nothing. */
    static Job plan (LiveEffect live, Answers answers) {
        Effect effect = live.effect();
        Recipe recipe = effect.getRecipe();
        List<Step> normal = steps(recipe.getSteps(), recipe.getVariants(), effect, live.models(), answers);
        List<Step> backup = steps(recipe.getBackup(), List.of(), effect, live.models(), answers);
        return withSteps(new Job(), live, normal, backup).setEffect(effect.getId()).setTitle(effect.getTitle()).setKind(effect.getKind())
                .setCredits(price(effect, answers)).setContentVersion(live.version()).setRecipe(live.recipe())
                .setPhotos(answers.photos())
                .setLimitSeconds(recipe.getTimeLimitSeconds())
                // A model of the normal steps is switched off right now
                .setPath(live.steps().equals(recipe.getSteps()) ? Path.NORMAL : Path.BACKUP);
    }

    /**
     * For a test of an admin: exactly these steps and no others, so nobody looks at a result that was made in another way.
     *
     * @param kind normal, backup or free. A free one is not marked as free, because that would use up the free picture of a phone
     * @return empty when the recipe has no such steps
     */
    static Optional<Job> planTest (LiveEffect live, Answers answers, String kind) {
        Effect effect = live.effect();
        Recipe recipe = effect.getRecipe();
        List<Step> chosen = switch (kind) {
            case "normal" -> steps(recipe.getSteps(), recipe.getVariants(), effect, live.models(), answers);
            case "backup" -> steps(recipe.getBackup(), List.of(), effect, live.models(), answers);
            case "free" -> steps(recipe.getFree(), List.of(), effect, live.models(), answers);
            default -> throw form();
        };
        return chosen.isEmpty() ? Optional.empty() : Optional.of(withSteps(new Job(), live, chosen, List.of())
                // Not the plain id: an effect that is switched off can be tried out, and tests say nothing about the usual time
                .setEffect(TEST + effect.getId()).setTitle(effect.getTitle()).setKind(effect.getKind()).setCredits(price(effect, answers))
                .setContentVersion(live.version()).setRecipe(live.recipe()).setPhotos(answers.photos())
                .setLimitSeconds(recipe.getTimeLimitSeconds()).setPath(Path.NORMAL));
    }

    /** The free picture is made in its own cheap way, without a backup and without other sizes. */
    static void makeFree (Job job, LiveEffect live, Answers answers) {
        withSteps(job, live, steps(live.free(), List.of(), live.effect(), live.models(), answers), List.of()).setPath(Path.NORMAL).setFree(true);
    }

    private static Job withSteps (Job job, LiveEffect live, List<Step> normal, List<Step> backup) {
        Map<String, AiModel> models = new LinkedHashMap<>();
        Map<String, String> clips = new LinkedHashMap<>();
        for (List<Step> steps : List.of(normal, backup)) {
            for (Step step : steps) {
                models.put(step.getModel(), live.models().get(step.getModel()));
                if (step.getClip() != null && !ContentRules.isFormClip(step.getClip())) {
                    clips.put(step.getClip(), live.clips().get(step.getClip()));
                }
            }
        }
        String music = live.effect().getRecipe().getMusic();
        return job.setNormal(normal).setBackup(backup).setModels(models).setClips(clips).setMusic(music == null ? null : live.clips().get(music))
                .setChecks(live.effect().getChecks());
    }

    /** One step with exactly the words of the user. When it does not work there is no second way, and the credits go back. */
    static Job plan (LiveModel live, Tier tier, Answers answers, String shape) {
        AiModel model = live.model();
        Step step = new Step().setModel(model.getId()).setTier(tier.getId()).setPrompt(answers.words().get(IDEA))
                .setImages(List.copyOf(answers.photos().keySet())).setSettings(shape(model, answers, shape));
        return new Job().setModel(model.getId()).setTitle("Your idea").setKind(model.getKind()).setCredits(tier.getCredits())
                .setContentVersion(live.version()).setPhotos(answers.photos()).setNormal(List.of(step))
                .setModels(new LinkedHashMap<>(Map.of(model.getId(), model)))
                .setLimitSeconds("video".equals(model.getKind()) ? VIDEO_SECONDS : IMAGE_SECONDS).setPath(Path.NORMAL);
    }

    private static Map<String, Object> shape (AiModel model, Answers answers, String chosen) {
        if (!answers.photos().isEmpty() && !model.isShapeWithPhoto()) {
            // The result gets the shape of the photo
            return Map.of();
        }
        Shape shape = model.getShapes().stream().filter(one -> one.getId().equals(chosen)).findFirst().orElse(null);
        need(shape != null || model.getShapes().isEmpty());
        return shape == null ? Map.of() : shape.getSettings();
    }

    private static List<Step> steps (List<Step> steps, List<Variant> variants, Effect effect, Map<String, AiModel> models, Answers answers) {
        Map<String, String> values = values(effect, answers);
        List<Step> filled = new ArrayList<>();
        for (Step step : steps) {
            int number = filled.size() + 1;
            String tier = variants.stream()
                    .filter(variant -> variant.getStep() == number && variant.getOption().equals(answers.options().get(variant.getKey())))
                    .map(Variant::getTier).findFirst().orElse(step.getTier());
            Map<String, Object> settings = new HashMap<>(step.getSettings());
            settings.putAll(shape(effect, models.get(step.getModel()), answers));
            filled.add(new Step().setModel(step.getModel()).setTier(tier).setPrompt(Prompt.fill(step.getPrompt(), values))
                    .setImages(step.getImages().stream().filter(name -> isThere(name, answers)).toList())
                    .setEndImage(step.getEndImage() != null && isThere(step.getEndImage(), answers) ? step.getEndImage() : null)
                    .setClip(step.getClip()).setSettings(settings));
        }
        return filled;
    }

    private static boolean isThere (String picture, Answers answers) {
        // No form key may start with step, see ContentRules
        return picture.startsWith("step") || answers.photos().containsKey(picture);
    }

    /** What stands at {{key}} for this user. A switch uses the texts true and false. */
    private static Map<String, String> values (Effect effect, Answers answers) {
        Map<String, String> values = new HashMap<>(answers.words());
        Map<String, Map<String, String>> texts = effect.getRecipe().getTexts();
        answers.options().forEach((key, option) -> values.put(key, texts.getOrDefault(key, Map.of()).getOrDefault(option, "")));
        answers.switches().forEach((key, on) -> values.put(key, texts.getOrDefault(key, Map.of()).getOrDefault(String.valueOf(on), "")));
        return values;
    }

    /** A shape in the form has the id of a shape of the model. */
    private static Map<String, Object> shape (Effect effect, AiModel model, Answers answers) {
        Map<String, Object> settings = new HashMap<>();
        effect.getForm().stream().filter(piece -> "shape".equals(piece.getType())).map(piece -> answers.options().get(piece.getKey()))
                .forEach(chosen -> model.getShapes().stream().filter(shape -> shape.getId().equals(chosen))
                        .forEach(shape -> settings.putAll(shape.getSettings())));
        return settings;
    }

    /**
     * Each job looks again at what was found in the photo, because an effect can be for adults only or ask for more checks.
     *
     * @return why it cannot be used, or null
     */
    static String photoProblem (Effect effect, FormPiece piece, PhotoFindings findings, int adultAge) {
        List<Face> faces = findings.faces() == null ? List.of() : findings.faces();
        boolean isPerson = "person".equals(piece.getSubject());
        if (findings.verdict() == Verdict.REFUSED) {
            return "unsafe";
        }
        // Before everything else: these effects are often not for adults only
        if (!isPerson && has(effect.getChecks(), ContentRules.NO_FACE) && faces.stream().anyMatch(face -> face.share() >= A_FACE)) {
            return "person";
        }
        boolean oneFace = isPerson && has(effect.getChecks(), ContentRules.ONE_FACE);
        if (isPerson && (effect.isAdultsOnly() || oneFace) && faces.isEmpty()) {
            return "face";
        }
        if (oneFace && !hasOneFace(faces)) {
            return "faces";
        }
        // Also when it should be a pet or a thing, or a child could be sent as one
        return effect.isAdultsOnly() ? photoProblem(findings, adultAge) : null;
    }

    /** Or one that is clearly the biggest, so that nobody in the background is taken. */
    private static boolean hasOneFace (List<Face> faces) {
        List<Double> shares = faces.stream().map(Face::share).sorted(Comparator.reverseOrder()).toList();
        return shares.size() == 1 || shares.getFirst() > 0 && shares.getFirst() >= CLEARLY_BIGGER * shares.get(1);
    }

    /** For an own idea: a photo without a face is fine, but whoever is in it must be an adult. */
    static String photoProblem (PhotoFindings findings, int adultAge) {
        if (findings.verdict() == Verdict.REFUSED) {
            return "unsafe";
        }
        return findings.faces() == null || ClipCheck.areAdults(findings.faces(), adultAge) ? null : "adult";
    }

    static boolean has (List<String> checks, String name) {
        return checks != null && checks.contains(name);
    }

    static Set<AiModel> models (Job job, List<Step> steps) {
        return steps.stream().map(step -> job.getModels().get(step.getModel())).collect(Collectors.toSet());
    }

    private static Option option (FormPiece piece, String id) {
        return piece.getOptions() == null ? null
                : piece.getOptions().stream().filter(option -> option.getId().equals(id)).findFirst().orElse(null);
    }

    private static boolean isBlank (String text) {
        return text == null || text.isBlank();
    }

    private static <T> Map<String, T> copy (Map<String, T> sent) {
        return sent == null ? new HashMap<>() : new HashMap<>(sent);
    }

    private static void need (boolean isRight) {
        if (!isRight) {
            throw form();
        }
    }
}
